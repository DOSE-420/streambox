package com.streambox.audio

/**
 * Wire protocol (shared with the Windows app):
 *
 *  Discovery  UDP broadcast from the PC, port 5003, once per second:  STREAMBOX1|name|controlPort
 *  Control    TCP to the PC, port 5005, newline-delimited text:
 *               phone -> PC   HELLO|udpPort|deviceName|kbps|rate   (kbps: -1 = PC default, 0 = lossless; rate: 0 = PC default)
 *               PC -> phone   OK|pcName|codec|packetSamples|sampleRate   (codec: opus or pcm)
 *               both ways     PING   (every 2 s; 6 s of silence = connection dead)
 *  Audio      UDP PC -> phone:  [uint32 sequence, little-endian][Opus packet]
 *             opus: stereo, 10 ms frames at 48/24/16 kHz; pcm: lossless 16-bit stereo at any selectable rate.
 */
object Protocol {
    const val DISCOVERY_PORT = 5003
    const val DEFAULT_CONTROL_PORT = 5005

    const val DEFAULT_SAMPLE_RATE = 48000
    const val CHANNELS = 2

    const val BEACON_PREFIX = "STREAMBOX1"
    const val PING_INTERVAL_MS = 2000L
    const val DEAD_AFTER_MS = 6000L
}

data class Device(val name: String, val host: String, val port: Int)

/**
 * Floor and ceiling for the receive buffer, in milliseconds. The app measures Wi-Fi jitter
 * continuously and sits as low as the network allows, never below [minMs] or above [maxMs].
 */
enum class LatencyMode(val label: String, val minMs: Int, val maxMs: Int) {
    LOWEST("Lowest latency (adaptive)", 10, 80),
    LOW("Low latency", 20, 120),
    BALANCED("Balanced", 40, 160),
    STABLE("Stable (weak Wi-Fi)", 80, 300)
}

/** Choices shown in the app. 0 / -1 mean "use whatever the PC is set to". */
object Options {
    val rates = listOf(0, 48000, 44100, 96000, 24000, 16000)
    val rateLabels = listOf("Auto", "48 kHz", "44.1 kHz", "96 kHz", "24 kHz", "16 kHz")

    val qualities = listOf(-1, 256, 192, 128, 0)
    val qualityLabels = listOf("Auto", "Max", "High", "Standard", "Lossless")

    fun rateText(hz: Int) = if (hz % 1000 == 0) "${hz / 1000} kHz" else String.format("%.1f kHz", hz / 1000.0)
}
