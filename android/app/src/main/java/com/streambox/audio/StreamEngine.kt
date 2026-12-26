package com.streambox.audio

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class Phase { IDLE, CONNECTING, BUFFERING, STREAMING, RECONNECTING }

data class EngineState(
    val phase: Phase = Phase.IDLE,
    val device: Device? = null,
    val bufferMs: Int = 0,
    val lost: Long = 0,
    val glitches: Long = 0,
    val quality: String = ""
)

/**
 * Owns the connection to the PC: control channel, UDP receive, playout, auto-reconnect.
 * It is process-wide; [StreamService] keeps the process alive and shows the notification,
 * the activity just observes [state].
 */
object StreamEngine {

    private lateinit var appContext: Context

    private val generation = AtomicInteger(0)
    private val listeners = CopyOnWriteArrayList<(EngineState) -> Unit>()

    @Volatile var state = EngineState()
        private set

    @Volatile private var activeTcp: Socket? = null
    @Volatile private var activeUdp: DatagramSocket? = null
    @Volatile private var playout: Playout? = null

    @Volatile var latencyMode = LatencyMode.BALANCED
        private set
    @Volatile private var volume = 1f          // slider position squared, so low volumes are finer
    @Volatile private var focusFactor = 1f     // 0 while a call has audio focus, 0.25 while ducked

    fun init(ctx: Context) {
        if (::appContext.isInitialized) return
        appContext = ctx.applicationContext
        latencyMode = Prefs.latencyMode(appContext)
        setVolume(Prefs.volume(appContext))
    }

    // ---- observers ----

    fun addListener(l: (EngineState) -> Unit) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeListener(l: (EngineState) -> Unit) {
        listeners.remove(l)
    }

    private fun setState(s: EngineState) {
        state = s
        for (l in listeners) l(s)
    }

    // ---- controls ----

    /** 0..100 */
    fun setVolume(percent: Int) {
        val f = percent.coerceIn(0, 100) / 100f
        volume = f * f
        applyGain()
    }

    fun setFocusFactor(f: Float) {
        focusFactor = f
        applyGain()
    }

    fun setLatencyMode(mode: LatencyMode) {
        latencyMode = mode
        Prefs.setLatencyMode(appContext, mode)
    }

    private fun applyGain() {
        playout?.setGain(volume * focusFactor)
    }

    fun connect(device: Device) {
        val gen = synchronized(this) {
            closeActive()
            generation.incrementAndGet()
        }
        setState(EngineState(Phase.CONNECTING, device))
        Thread({ connectionLoop(device, gen) }, "streambox-connection").also {
            it.isDaemon = true
            it.start()
        }
    }

    fun disconnect() {
        synchronized(this) {
            generation.incrementAndGet()
            closeActive()
            playout = null
        }
        setState(EngineState())
    }

    // ---- internals ----

    private fun current(gen: Int) = generation.get() == gen

    private fun closeActive() {
        try { activeTcp?.close() } catch (e: Exception) { }
        try { activeUdp?.close() } catch (e: Exception) { }
    }

    /** Remember sockets so [disconnect] can close them, unless this session is already stale. */
    private fun register(gen: Int, tcp: Socket?, udp: DatagramSocket?): Boolean = synchronized(this) {
        if (!current(gen)) return@synchronized false
        if (tcp != null) activeTcp = tcp
        if (udp != null) activeUdp = udp
        true
    }

    private fun setStateIf(gen: Int, s: EngineState) {
        if (current(gen)) setState(s)
    }

    /** Connect, stream until the link drops, wait 2 s, repeat until the user disconnects. */
    private fun connectionLoop(device: Device, gen: Int) {
        var first = true
        while (current(gen)) {
            setStateIf(gen, EngineState(if (first) Phase.CONNECTING else Phase.RECONNECTING, device))
            try {
                runSession(device, gen)
            } catch (e: Exception) {
                // could not connect, or the link dropped: fall through to retry
            }
            first = false
            if (!current(gen)) break

            setStateIf(gen, EngineState(Phase.RECONNECTING, device))
            var waited = 0
            while (waited < 2000 && current(gen)) {
                Thread.sleep(100)
                waited += 100
            }
        }
    }

    private fun runSession(device: Device, gen: Int) {
        val tcp = Socket()
        val udp = DatagramSocket()
        val active = AtomicBoolean(true)
        var rxThread: Thread? = null
        var playThread: Thread? = null

        try {
            if (!register(gen, tcp, udp)) return

            tcp.connect(InetSocketAddress(device.host, device.port), 4000)
            tcp.tcpNoDelay = true
            tcp.soTimeout = 1000
            udp.receiveBufferSize = 256 * 1024
            udp.soTimeout = 500

            val reader = BufferedReader(InputStreamReader(tcp.getInputStream(), Charsets.UTF_8))
            val out = tcp.getOutputStream()
            fun send(line: String) {
                out.write((line + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
            }

            // handshake
            send("HELLO|${udp.localPort}|${Build.MODEL.replace('|', ' ')}|${Prefs.quality(appContext)}|${Prefs.sampleRate(appContext)}")
            val deadline = SystemClock.elapsedRealtime() + 5000
            var reply: String? = null
            while (reply == null && current(gen)) {
                try {
                    reply = reader.readLine() ?: throw IOException("PC closed the connection")
                } catch (e: SocketTimeoutException) {
                    if (SystemClock.elapsedRealtime() > deadline) throw e
                }
            }
            if (reply == null || !reply.startsWith("OK")) throw IOException("PC refused the connection")

            // audio pipeline: the PC tells us the codec and frame size it chose
            val fields = reply.split('|')
            val pcmCodec = fields.getOrNull(2) == "pcm"
            val sampleRate = (fields.getOrNull(4)?.toIntOrNull() ?: Protocol.DEFAULT_SAMPLE_RATE).coerceIn(8000, 192000)
            val frameSamples = (fields.getOrNull(3)?.toIntOrNull() ?: (sampleRate / 100)).coerceIn(60, 1200)
            val quality = (if (pcmCodec) "Lossless " else "Opus ") + Options.rateText(sampleRate)
            val jitter = JitterBuffer(frameSamples * 1000.0 / sampleRate)
            val p = Playout(
                jitter = jitter,
                pcmCodec = pcmCodec,
                frameSamples = frameSamples,
                sampleRate = sampleRate,
                burstFrames = outputBurstFrames(),
                minMs = { latencyMode.minMs },
                maxMs = { latencyMode.maxMs },
                isActive = { active.get() && current(gen) },
                onUpdate = { s ->
                    setStateIf(
                        gen,
                        EngineState(
                            phase = if (s.streaming) Phase.STREAMING else Phase.BUFFERING,
                            device = device,
                            bufferMs = s.bufferMs,
                            lost = s.lost,
                            glitches = s.glitches,
                            quality = quality
                        )
                    )
                }
            )
            p.setGain(volume * focusFactor)
            synchronized(this) { if (current(gen)) playout = p }
            setStateIf(gen, EngineState(Phase.BUFFERING, device, quality = quality))

            rxThread = Thread({ receiveLoop(udp, jitter, active) }, "streambox-rx").also {
                it.isDaemon = true
                it.start()
            }
            playThread = Thread({ p.run() }, "streambox-play").also {
                it.isDaemon = true
                it.start()
            }

            // control loop: keep-alive in both directions
            var lastRx = SystemClock.elapsedRealtime()
            var lastPing = lastRx
            while (current(gen)) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastPing >= Protocol.PING_INTERVAL_MS) {
                    send("PING")
                    lastPing = now
                }
                try {
                    reader.readLine() ?: throw IOException("PC closed the connection")
                    lastRx = SystemClock.elapsedRealtime()
                } catch (e: SocketTimeoutException) {
                    if (SystemClock.elapsedRealtime() - lastRx > Protocol.DEAD_AFTER_MS) {
                        throw IOException("PC stopped responding")
                    }
                }
            }
        } finally {
            active.set(false)
            try { udp.close() } catch (e: Exception) { }
            try { tcp.close() } catch (e: Exception) { }
            try { rxThread?.join(1500) } catch (e: Exception) { }
            try { playThread?.join(1500) } catch (e: Exception) { }
        }
    }

    private fun receiveLoop(udp: DatagramSocket, jitter: JitterBuffer, active: AtomicBoolean) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = ByteArray(2048)
        val pkt = DatagramPacket(buf, buf.size)

        while (active.get()) {
            try {
                pkt.length = buf.size
                udp.receive(pkt)
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: IOException) {
                break
            }
            val arrivalMs = SystemClock.elapsedRealtimeNanos() / 1_000_000.0
            if (pkt.length <= 4) continue

            val seq = (buf[0].toLong() and 0xFF) or
                ((buf[1].toLong() and 0xFF) shl 8) or
                ((buf[2].toLong() and 0xFF) shl 16) or
                ((buf[3].toLong() and 0xFF) shl 24)
            jitter.put(seq, buf, 4, pkt.length - 4, arrivalMs)
        }
    }

    private fun outputBurstFrames(): Int {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 256
    }
}
