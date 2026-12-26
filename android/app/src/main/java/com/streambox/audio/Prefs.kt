package com.streambox.audio

import android.content.Context

object Prefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("streambox", Context.MODE_PRIVATE)

    fun volume(ctx: Context): Int = sp(ctx).getInt("volume", 100)
    fun setVolume(ctx: Context, percent: Int) = sp(ctx).edit().putInt("volume", percent).apply()

    fun latencyMode(ctx: Context): LatencyMode =
        runCatching { LatencyMode.valueOf(sp(ctx).getString("latency", "") ?: "") }
            .getOrDefault(LatencyMode.LOWEST)

    fun setLatencyMode(ctx: Context, mode: LatencyMode) =
        sp(ctx).edit().putString("latency", mode.name).apply()

    fun manualHost(ctx: Context): String = sp(ctx).getString("manualHost", "") ?: ""
    fun setManualHost(ctx: Context, host: String) = sp(ctx).edit().putString("manualHost", host).apply()

    /** Opus kbps requested from the PC: -1 = PC default, 0 = lossless. */
    fun quality(ctx: Context): Int = sp(ctx).getInt("quality", -1)
    fun setQuality(ctx: Context, kbps: Int) = sp(ctx).edit().putInt("quality", kbps).apply()

    /** Sample rate requested from the PC in Hz; 0 = PC default. */
    fun sampleRate(ctx: Context): Int = sp(ctx).getInt("sampleRate", 0)
    fun setSampleRate(ctx: Context, hz: Int) = sp(ctx).edit().putInt("sampleRate", hz).apply()
}
