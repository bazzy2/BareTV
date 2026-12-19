package com.bazzy.baretv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin

/**
 * Minimal cinematic-style drifting white micro-particles on pure #000000 black.
 * Zero allocations in onDraw -> locked 60fps.
 */
class WhiteParticlesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val count = 34
    private val baseX = FloatArray(count)
    private val baseY = FloatArray(count)
    private val speedY = FloatArray(count)
    private val driftX = FloatArray(count)
    private val radius = FloatArray(count)
    private val alphaVal = IntArray(count)
    private val phase = FloatArray(count)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var startTimeNs = System.nanoTime()
    private var running = false

    init {
        val d = resources.displayMetrics.density
        for (i in 0 until count) {
            baseX[i] = ((i * 0.6180339f) % 1f)
            baseY[i] = ((i * 0.3819660f + 0.13f) % 1f)
            speedY[i] = 0.008f + (i % 6) * 0.0032f
            driftX[i] = 0.006f + (i % 4) * 0.004f
            radius[i] = (1.1f + (i % 4) * 0.55f) * d
            alphaVal[i] = 28 + (i % 5) * 20 // 28..108 subtle white dust
            phase[i] = i * 1.37f
        }
    }

    fun setAnimating(active: Boolean) {
        if (running == active) return
        running = active
        if (active) {
            startTimeNs = System.nanoTime()
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        val t = (System.nanoTime() - startTimeNs) / 1_000_000_000f

        for (i in 0 until count) {
            // Gently float upward with subtle horizontal wave
            var yNorm = (baseY[i] - t * speedY[i]) % 1f
            if (yNorm < 0f) yNorm += 1f
            var xNorm = (baseX[i] + sin(t * 0.35f + phase[i]) * driftX[i]) % 1f
            if (xNorm < 0f) xNorm += 1f

            // Soft twinkle
            val twinkle = 0.72f + 0.28f * sin(t * 0.9f + phase[i])
            paint.color = Color.argb((alphaVal[i] * twinkle).toInt().coerceIn(10, 140), 255, 255, 255)
            canvas.drawCircle(xNorm * w, yNorm * h, radius[i], paint)
        }

        if (running) {
            postInvalidateOnAnimation()
        }
    }
}
