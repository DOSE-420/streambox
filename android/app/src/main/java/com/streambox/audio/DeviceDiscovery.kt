package com.streambox.audio

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * Listens for the PC's once-per-second broadcast beacon and keeps a list of PCs
 * heard in the last few seconds. [onChanged] is called from a background thread.
 */
class DeviceDiscovery(private val onChanged: (List<Device>) -> Unit) {

    private class Seen(var device: Device, var lastSeen: Long)

    @Volatile private var running = false
    @Volatile private var socket: DatagramSocket? = null
    private var thread: Thread? = null
    private val seen = LinkedHashMap<String, Seen>()   // only touched by the discovery thread

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "streambox-discovery").also {
            it.isDaemon = true
            it.start()
        }
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (e: Exception) { }
        thread = null
    }

    private fun loop() {
        while (running) {
            var s: DatagramSocket? = null
            try {
                val sock = DatagramSocket(null as java.net.SocketAddress?).apply {
                    reuseAddress = true
                    soTimeout = 1000
                    bind(InetSocketAddress(Protocol.DISCOVERY_PORT))
                }
                s = sock
                socket = sock

                val buf = ByteArray(256)
                val pkt = DatagramPacket(buf, buf.size)

                while (running) {
                    var changed = prune()
                    pkt.length = buf.size
                    try {
                        sock.receive(pkt)
                        changed = handle(String(buf, 0, pkt.length, Charsets.UTF_8), pkt.address.hostAddress ?: "") || changed
                    } catch (e: SocketTimeoutException) {
                        // just time to prune
                    }
                    if (changed) publish()
                }
            } catch (e: Exception) {
                if (running) {
                    try { Thread.sleep(1000) } catch (ie: InterruptedException) { return }
                }
            } finally {
                try { s?.close() } catch (e: Exception) { }
            }
        }
    }

    private fun handle(text: String, host: String): Boolean {
        val parts = text.trim().split('|')
        if (parts.size < 3 || parts[0] != Protocol.BEACON_PREFIX || host.isEmpty()) return false
        val port = parts[2].toIntOrNull() ?: return false
        val device = Device(parts[1], host, port)
        val key = "$host:$port"
        val now = System.currentTimeMillis()

        val existing = seen[key]
        return if (existing == null) {
            seen[key] = Seen(device, now)
            true
        } else {
            existing.lastSeen = now
            if (existing.device != device) {
                existing.device = device
                true
            } else false
        }
    }

    private fun prune(): Boolean {
        val cutoff = System.currentTimeMillis() - 4000
        val it = seen.entries.iterator()
        var removed = false
        while (it.hasNext()) {
            if (it.next().value.lastSeen < cutoff) {
                it.remove()
                removed = true
            }
        }
        return removed
    }

    private fun publish() {
        onChanged(seen.values.map { it.device })
    }
}
