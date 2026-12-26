package com.streambox.audio

import java.util.TreeMap
import kotlin.math.ceil

/**
 * Holds incoming packets keyed by sequence number so they can be played out in order even if
 * the network reorders, delays, or drops some of them. It also measures how late packets arrive
 * so the playout side can run the smallest buffer the Wi-Fi allows.
 *
 * The receive thread calls [put]; the playout thread calls the rest.
 */
class JitterBuffer(private val frameMs: Double) {
    companion object {
        const val EMPTY = 0     // take(): nothing buffered
        const val LOST = -1     // take(): packet missing but newer ones exist -> conceal it
    }

    private val maxFrames = (600 / frameMs).toInt()   // never hold more than 600 ms
    private val maxGap = (300 / frameMs).toInt()      // a gap this large means resync, not concealment

    private val lock = Any()
    private val frames = TreeMap<Long, ByteArray>()
    private var next = -1L

    // jitter estimator: "relative transit time" r = arrival - seq*frameMs. The smallest r in the
    // last 5-10 s is the best-case path; how far a packet's r sits above it is its queueing delay.
    private var curMin = Double.MAX_VALUE
    private var prevMin = Double.MAX_VALUE
    private var windowStart = -1.0
    private var peakDelayMs = 25.0   // start cautious, relax as real data comes in

    /** Packets that arrived after their slot had already been played or concealed. */
    @Volatile var late = 0L
        private set

    fun put(seq: Long, src: ByteArray, off: Int, len: Int, arrivalMs: Double) {
        synchronized(lock) {
            val r = arrivalMs - seq * frameMs
            if (windowStart < 0) windowStart = arrivalMs
            if (arrivalMs - windowStart > 5000) {
                prevMin = curMin
                curMin = Double.MAX_VALUE
                windowStart = arrivalMs
            }
            if (r < curMin) curMin = r
            val delay = (r - minOf(curMin, prevMin)).coerceAtLeast(0.0)
            peakDelayMs = if (delay > peakDelayMs) delay else peakDelayMs + (delay - peakDelayMs) * 0.004

            if (next >= 0 && seq < next) {
                late++
                return
            }
            if (frames.containsKey(seq)) return
            frames[seq] = src.copyOfRange(off, off + len)
            while (frames.size > maxFrames) frames.pollFirstEntry()
        }
    }

    /** Buffer depth (in frames) that would have played recent traffic without a gap. */
    fun suggestedFrames(): Int = synchronized(lock) {
        ceil((peakDelayMs * 1.25 + frameMs * 0.5) / frameMs).toInt().coerceAtLeast(1)
    }

    /** Playable time buffered, in frames, counting gaps that will be concealed. */
    fun ahead(): Int = synchronized(lock) {
        if (frames.isEmpty()) return@synchronized 0
        val start = maxOf(next, frames.firstKey())
        (frames.lastKey() - start + 1).toInt().coerceAtLeast(0)
    }

    /** Start (or restart) playback at the oldest buffered packet. */
    fun align() {
        synchronized(lock) {
            if (frames.isNotEmpty()) next = frames.firstKey()
        }
    }

    /** Drop [n] frames from the front to pull latency back down. */
    fun skip(n: Int) {
        synchronized(lock) {
            if (frames.isEmpty() || n <= 0) return
            next = maxOf(next, frames.firstKey()) + n
            frames.headMap(next).clear()
        }
    }

    /** Copies the next packet into [dst] and returns its length, or [LOST] / [EMPTY]. */
    fun take(dst: ByteArray): Int = synchronized(lock) {
        if (frames.isEmpty()) return@synchronized EMPTY
        if (next < 0) next = frames.firstKey()
        val first = frames.firstKey()
        if (first - next > maxGap) next = first

        val f = frames.remove(next)
        if (f != null) {
            next++
            System.arraycopy(f, 0, dst, 0, f.size)
            return@synchronized f.size
        }
        if (frames.lastKey() > next) {
            next++
            LOST
        } else {
            EMPTY
        }
    }
}
