package com.bazzy.baretv

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * Zero-allocation 60fps tvOS ambient background.
 * Pre-builds shaders only when palette/size changes and translates via Matrix in onDraw.
 */
class AmbientBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val baseColor = Color.parseColor("#0B0B0F")
    private var primaryColor = Color.parseColor("#5C1219")
    private var secondaryColor = Color.parseColor("#240B12")

    private var colorAnimator: ValueAnimator? = null
    private val argbEvaluator = ArgbEvaluator()

    private val blobPaint1 = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blobPaint2 = Paint(Paint.ANTI_ALIAS_FLAG)
    private val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shader1: RadialGradient? = null
    private var shader2: RadialGradient? = null
    private val matrix1 = Matrix()
    private val matrix2 = Matrix()

    private var w = 0f
    private var h = 0f
    private var startTimeNs = System.nanoTime()
    private var running = true

    fun transitionToPalette(targetPrimary: Int, targetSecondary: Int) {
        if (targetPrimary == primaryColor && targetSecondary == secondaryColor) return
        colorAnimator?.cancel()
        val startP = primaryColor
        val startS = secondaryColor

        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 500L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                primaryColor = argbEvaluator.evaluate(f, startP, targetPrimary) as Int
                secondaryColor = argbEvaluator.evaluate(f, startS, targetSecondary) as Int
                rebuildBlobShaders()
                invalidate()
            }
            start()
        }
    }

    fun setAnimating(active: Boolean) {
        running = active
        if (active) postInvalidateOnAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        this.w = w.toFloat()
        this.h = h.toFloat()
        vignettePaint.shader = RadialGradient(
            this.w * 0.5f,
            this.h * 0.46f,
            this.w * 0.72f,
            intArrayOf(Color.TRANSPARENT, Color.argb(190, 11, 11, 15)),
            floatArrayOf(0.35f, 1.0f),
            Shader.TileMode.CLAMP
        )
        rebuildBlobShaders()
    }

    private fun rebuildBlobShaders() {
        if (w <= 0f || h <= 0f) return
        val r1 = w * 0.64f
        shader1 = RadialGradient(
            0f, 0f, r1,
            intArrayOf(withAlpha(primaryColor, 150), withAlpha(primaryColor, 58), Color.TRANSPARENT),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        blobPaint1.shader = shader1

        val r2 = w * 0.56f
        shader2 = RadialGradient(
            0f, 0f, r2,
            intArrayOf(withAlpha(secondaryColor, 130), withAlpha(secondaryColor, 40), Color.TRANSPARENT),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
        blobPaint2.shader = shader2
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        running = false
        colorAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(baseColor)
        if (w <= 0f || h <= 0f) return

        val t = (System.nanoTime() - startTimeNs) / 1_000_000_000f

        val x1 = w * (0.36f + 0.05f * sin(t * 0.08f))
        val y1 = h * (0.38f + 0.05f * cos(t * 0.07f))
        shader1?.let {
            matrix1.setTranslate(x1, y1)
            it.setLocalMatrix(matrix1)
            canvas.drawRect(0f, 0f, w, h, blobPaint1)
        }

        val x2 = w * (0.72f + 0.05f * cos(t * 0.06f))
        val y2 = h * (0.64f + 0.05f * sin(t * 0.07f))
        shader2?.let {
            matrix2.setTranslate(x2, y2)
            it.setLocalMatrix(matrix2)
            canvas.drawRect(0f, 0f, w, h, blobPaint2)
        }

        canvas.drawRect(0f, 0f, w, h, vignettePaint)

        if (running) {
            postInvalidateOnAnimation()
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
