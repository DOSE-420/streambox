package com.streambox.audio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.sin

enum class IconKind { WAVE, SPEAKER, WIFI, TUNE, CLOCK, MONITOR, PHONE, CHEVRON, CHECK, ALERT }

/** Small stroke icons drawn with Canvas (no image files), drawn on a 24 x 24 grid. */
class IconView(
    context: Context,
    private val kind: IconKind,
    color: Int,
    private val sizeDp: Int = 22
) : View(context) {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.8f
        this.color = color
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    fun setTint(color: Int) {
        stroke.color = color
        fill.color = color
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val px = (sizeDp * resources.displayMetrics.density).toInt()
        setMeasuredDimension(px, px)
    }

    override fun onDraw(c: Canvas) {
        val s = width / 24f
        c.save()
        c.scale(s, s)
        when (kind) {
            IconKind.WAVE -> {
                val bars = arrayOf(
                    floatArrayOf(4f, 9f, 15f), floatArrayOf(8f, 6f, 18f), floatArrayOf(12f, 3f, 21f),
                    floatArrayOf(16f, 6f, 18f), floatArrayOf(20f, 9f, 15f)
                )
                for (b in bars) c.drawLine(b[0], b[1], b[0], b[2], stroke)
            }
            IconKind.SPEAKER -> {
                val p = Path().apply {
                    moveTo(3f, 9f); lineTo(7f, 9f); lineTo(12f, 5f); lineTo(12f, 19f); lineTo(7f, 15f); lineTo(3f, 15f); close()
                }
                c.drawPath(p, stroke)
                c.drawArc(RectF(9f, 8f, 17f, 16f), -50f, 100f, false, stroke)
                c.drawArc(RectF(5f, 4f, 21f, 20f), -50f, 100f, false, stroke)
            }
            IconKind.WIFI -> {
                for (r in floatArrayOf(4f, 8f, 12f)) {
                    c.drawArc(RectF(12f - r, 19f - r, 12f + r, 19f + r), 225f, 90f, false, stroke)
                }
                c.drawCircle(12f, 19f, 1.4f, fill)
            }
            IconKind.TUNE -> {
                val rows = arrayOf(floatArrayOf(6f, 15f), floatArrayOf(12f, 8f), floatArrayOf(18f, 14f))
                for (r in rows) {
                    c.drawLine(4f, r[0], r[1] - 2.6f, r[0], stroke)
                    c.drawLine(r[1] + 2.6f, r[0], 20f, r[0], stroke)
                    c.drawCircle(r[1], r[0], 2.3f, stroke)
                }
            }
            IconKind.CLOCK -> {
                c.drawCircle(12f, 12f, 9f, stroke)
                c.drawLine(12f, 7f, 12f, 12f, stroke)
                c.drawLine(12f, 12f, 16f, 14f, stroke)
            }
            IconKind.MONITOR -> {
                c.drawRoundRect(RectF(3f, 4f, 21f, 16f), 2f, 2f, stroke)
                c.drawLine(12f, 16f, 12f, 20f, stroke)
                c.drawLine(8f, 20f, 16f, 20f, stroke)
            }
            IconKind.PHONE -> {
                c.drawRoundRect(RectF(7f, 2f, 17f, 22f), 2.5f, 2.5f, stroke)
                c.drawLine(11f, 19f, 13f, 19f, stroke)
            }
            IconKind.CHEVRON -> {
                val p = Path().apply { moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f) }
                c.drawPath(p, stroke)
            }
            IconKind.CHECK -> {
                val p = Path().apply { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f) }
                c.drawPath(p, stroke)
            }
            IconKind.ALERT -> {
                val p = Path().apply { moveTo(12f, 3f); lineTo(22f, 20f); lineTo(2f, 20f); close() }
                c.drawPath(p, stroke)
                c.drawLine(12f, 9f, 12f, 14f, stroke)
                c.drawCircle(12f, 17f, 0.9f, fill)
            }
        }
        c.restore()
    }
}

/** Equalizer bars that dance while audio is streaming and rest flat otherwise. */
class EqView(context: Context, private val barColor: Int, private val restColor: Int) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private var phase = 0f
    private var active = false

    private val animator = ValueAnimator.ofFloat(0f, (2 * Math.PI).toFloat()).apply {
        duration = 1600
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    fun setActive(on: Boolean) {
        if (on == active) return
        active = on
        if (on && isAttachedToWindow) animator.start() else animator.cancel()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val n = 28
        val w = width.toFloat()
        val h = height.toFloat()
        val slot = w / n
        val barW = slot * 0.56f
        paint.color = if (active) barColor else restColor

        for (i in 0 until n) {
            val level = if (active) {
                val a = abs(sin(phase * (1f + (i % 5) * 0.35f) + i * 0.6f))
                val envelope = 0.45f + 0.55f * abs(sin(i * 0.23f + 0.8f))
                0.14f + 0.86f * a * envelope
            } else {
                0.12f
            }
            val barH = h * level
            val left = i * slot + (slot - barW) / 2f
            rect.set(left, (h - barH) / 2f, left + barW, (h + barH) / 2f)
            c.drawRoundRect(rect, barW / 2f, barW / 2f, paint)
        }
    }
}
