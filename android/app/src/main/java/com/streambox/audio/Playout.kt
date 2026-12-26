package com.streambox.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import org.concentus.OpusDecoder
import kotlin.math.ceil

/**
 * Pulls packets from the [JitterBuffer], decodes them (Opus or raw lossless PCM), and feeds a
 * low-latency AudioTrack. Runs on its own thread via [run]; AudioTrack.write() blocking paces it.
 *
 * Adaptive behaviour:
 *  - target buffer depth follows the measured Wi-Fi jitter, within the user's latency mode range
 *  - an underrun adds a safety margin ("bump") that fades away after 15 quiet seconds
 *  - missing packets are concealed (Opus decoder PLC, or a short fade for PCM)
 *  - if a burst or clock drift makes the buffer too deep, the excess is skipped to cut latency
 *  - the AudioTrack buffer itself grows if the device reports underruns
 */
class Playout(
    private val jitter: JitterBuffer,
    private val pcmCodec: Boolean,
    private val frameSamples: Int,
    private val sampleRate: Int,
    private val burstFrames: Int,
    private val minMs: () -> Int,
    private val maxMs: () -> Int,
    private val isActive: () -> Boolean,
    private val onUpdate: (Stats) -> Unit
) {
    data class Stats(val streaming: Boolean, val bufferMs: Int, val lost: Long, val glitches: Long)

    companion object {
        private const val DECAY_MS = 15_000L
        private const val STATS_MS = 500L
    }

    private val frameMs = frameSamples * 1000.0 / sampleRate
    private val frameShorts = frameSamples * Protocol.CHANNELS

    @Volatile private var track: AudioTrack? = null
    @Volatile private var gain = 1f

    fun setGain(g: Float) {
        gain = g
        try {
            track?.setVolume(g)
        } catch (e: Exception) {
            // track being rebuilt; the new one picks up [gain]
        }
    }

    private fun msToFrames(ms: Int) = ceil(ms / frameMs).toInt().coerceAtLeast(1)

    fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

        val decoder = if (pcmCodec) null else OpusDecoder(sampleRate, Protocol.CHANNELS)
        var t = newTrack()

        val pkt = ByteArray(2048)
        val pcm = ShortArray(frameShorts)
        val last = ShortArray(frameShorts)
        val silence = ShortArray(frameShorts)
        val skipSlack = msToFrames(25)

        var buffering = true
        var bump = 0
        var consecutiveBad = 0
        var lost = 0L
        var dropped = 0L
        var underruns = 0L
        var lastBad = SystemClock.elapsedRealtime()
        var lastStats = 0L
        var lastTrackUnderruns = t.underrunCount

        try {
            while (isActive()) {
                val now = SystemClock.elapsedRealtime()
                val minF = msToFrames(minMs())
                val maxF = maxOf(minF, msToFrames(maxMs()))
                val floorT = maxOf(minF, jitter.suggestedFrames()).coerceAtMost(maxF)
                bump = bump.coerceIn(0, maxF - floorT)
                val target = floorT + bump

                if (now - lastStats >= STATS_MS) {
                    lastStats = now
                    val trackMs = t.bufferSizeInFrames * 1000 / sampleRate
                    onUpdate(
                        Stats(
                            streaming = !buffering,
                            bufferMs = (jitter.ahead() * frameMs).toInt() + trackMs,
                            lost = lost,
                            glitches = dropped + underruns
                        )
                    )
                }

                if (buffering && jitter.ahead() >= target) {
                    jitter.align()
                    buffering = false
                }

                var out = silence
                if (!buffering) {
                    // Too deep (burst after a stall, or sender clock faster): trim to the target.
                    val excess = jitter.ahead() - (target + skipSlack)
                    if (excess > 0) {
                        jitter.skip(excess)
                        dropped += excess
                    }

                    val n = jitter.take(pkt)
                    when {
                        n > 0 -> {
                            decode(decoder, pkt, n, pcm)
                            consecutiveBad = 0
                        }
                        n == JitterBuffer.LOST -> {
                            lost++
                            lastBad = now
                            conceal(decoder, pcm, last, consecutiveBad++)
                        }
                        else -> {
                            // Ran dry: bridge with concealment, then rebuffer with a bigger cushion.
                            underruns++
                            lastBad = now
                            bump++
                            buffering = true
                            conceal(decoder, pcm, last, consecutiveBad++)
                        }
                    }
                    System.arraycopy(pcm, 0, last, 0, frameShorts)
                    out = pcm

                    if (!buffering && bump > 0 && now - lastBad > DECAY_MS) {
                        bump--
                        lastBad = now
                    }
                }

                val written = t.write(out, 0, out.size)
                if (written < 0) {
                    // Audio route changed (headphones, Bluetooth...) and the track died: rebuild it.
                    try { t.release() } catch (e: Exception) { }
                    t = newTrack()
                    lastTrackUnderruns = t.underrunCount
                    continue
                }

                // Device-level underruns: enlarge the AudioTrack buffer a little.
                val tu = t.underrunCount
                if (tu > lastTrackUnderruns) {
                    lastTrackUnderruns = tu
                    t.setBufferSizeInFrames(
                        minOf(t.bufferCapacityInFrames, t.bufferSizeInFrames + burstFrames)
                    )
                }
            }
        } finally {
            track = null
            try { t.pause(); t.flush() } catch (e: Exception) { }
            try { t.release() } catch (e: Exception) { }
        }
    }

    private fun decode(decoder: OpusDecoder?, data: ByteArray, len: Int, pcm: ShortArray) {
        if (decoder != null) {
            try {
                decoder.decode(data, 0, len, pcm, 0, frameSamples, false)
            } catch (e: Exception) {
                pcm.fill(0)
            }
            return
        }
        // lossless: 16-bit little-endian PCM straight from the wire
        val n = minOf(len / 2, pcm.size)
        var j = 0
        for (i in 0 until n) {
            pcm[i] = ((data[j + 1].toInt() shl 8) or (data[j].toInt() and 0xFF)).toShort()
            j += 2
        }
        if (n < pcm.size) java.util.Arrays.fill(pcm, n, pcm.size, 0.toShort())
    }

    private fun conceal(decoder: OpusDecoder?, pcm: ShortArray, last: ShortArray, consecutive: Int) {
        if (decoder != null) {
            try {
                decoder.decode(null, 0, 0, pcm, 0, frameSamples, false)
            } catch (e: Exception) {
                pcm.fill(0)
            }
        } else if (consecutive == 0) {
            // PCM has nothing to reconstruct from: fade the previous frame out instead of a hard gap
            for (i in pcm.indices) pcm[i] = (last[i] * (pcm.size - i) / pcm.size).toShort()
        } else {
            pcm.fill(0)
        }
    }

    private fun newTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        val capacityBytes = maxOf(minBuf, burstFrames * 4 * 8, frameSamples * 4 * 4)

        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(capacityBytes)
            .build()

        // Start small (two hardware bursts); grows on demand when the device reports underruns.
        t.setBufferSizeInFrames(minOf(t.bufferCapacityInFrames, maxOf(burstFrames * 2, 256)))
        t.setVolume(gain)
        t.play()
        track = t
        return t
    }
}
