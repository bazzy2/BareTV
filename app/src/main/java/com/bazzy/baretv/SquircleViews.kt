package com.bazzy.baretv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

object SquircleMath {
    fun buildSquirclePath(outPath: Path, rect: RectF, exponent: Double = 4.6, steps: Int = 64) {
        outPath.reset()
        val cx = rect.centerX().toDouble()
        val cy = rect.centerY().toDouble()
        val a = (rect.width() * 0.5).toDouble()
        val b = (rect.height() * 0.5).toDouble()
        if (a <= 0.0 || b <= 0.0) return

        val power = 2.0 / exponent
        for (i in 0..steps) {
            val theta = (2.0 * PI * i) / steps
            val ct = cos(theta)
            val st = sin(theta)
            val x = cx + a * sign(ct) * abs(ct).pow(power)
            val y = cy + b * sign(st) * abs(st).pow(power)
            if (i == 0) outPath.moveTo(x.toFloat(), y.toFloat())
            else outPath.lineTo(x.toFloat(), y.toFloat())
        }
        outPath.close()
    }

    fun extractDominantDarkColor(drawable: Drawable?, fallback: Int = Color.parseColor("#181C26")): Int {
        if (drawable == null) return fallback
        return try {
            val sampleSize = 24
            val bmp = Bitmap.createBitmap(sampleSize, sampleSize, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            drawable.setBounds(0, 0, sampleSize, sampleSize)
            drawable.draw(c)

            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var count = 0L
            for (y in 2 until sampleSize - 2) {
                for (x in 2 until sampleSize - 2) {
                    val px = bmp.getPixel(x, y)
                    val a = Color.alpha(px)
                    if (a < 128) continue
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    // Skip near-pure white or near-pure black for richer color
                    if (r > 235 && g > 235 && b > 235) continue
                    if (r < 18 && g < 18 && b < 18) continue
                    rSum += r
                    gSum += g
                    bSum += b
                    count++
                }
            }
            bmp.recycle()
            if (count == 0L) return fallback
            val avgR = (rSum / count).toInt()
            val avgG = (gSum / count).toInt()
            val avgB = (bSum / count).toInt()
            val hsv = FloatArray(3)
            Color.RGBToHSV(avgR, avgG, avgB, hsv)
            hsv[1] = hsv[1].coerceIn(0.30f, 0.72f)
            hsv[2] = hsv[2].coerceIn(0.16f, 0.28f)
            Color.HSVToColor(hsv)
        } catch (_: Exception) {
            fallback
        }
    }
}

/**
 * Pure tvOS 16:9 card (256x144dp): THE ICON/BANNER ITSELF IS THE CARD.
 * - True superellipse (squircle) clipping, 24dp feel, ZERO borders, ZERO gray glass backing.
 * - Renders high-res android:banner full-bleed OR crisp centered icon (50% height) on dark dominant surface.
 * - Focus: subtle 8% top-left-to-bottom-right white specular reflection + wide soft shadow.
 */
class SquircleBannerCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var bannerDrawable: Drawable? = null
    private var bannerBitmap: Bitmap? = null
    private var fallbackIcon: Drawable? = null
    private var surfaceColor: Int = Color.parseColor("#161922")
    private var isBannerMode: Boolean = true
    private var specularAlpha: Float = 0f

    private val clipPath = Path()
    private val rectF = RectF()
    private val srcRect = Rect()
    private val dstRect = Rect()

    private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isFocusable = true
        isClickable = true
        setLayerType(LAYER_TYPE_HARDWARE, null)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val radiusPx = 24f * view.resources.displayMetrics.density
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            outlineSpotShadowColor = Color.argb(95, 0, 0, 0)
            outlineAmbientShadowColor = Color.argb(55, 0, 0, 0)
        }
    }

    fun setBannerDrawable(drawable: Drawable?) {
        isBannerMode = true
        bannerDrawable = drawable
        bannerBitmap = (drawable as? BitmapDrawable)?.bitmap
        fallbackIcon = null
        invalidate()
    }

    fun setBannerBitmap(bitmap: Bitmap?) {
        isBannerMode = true
        bannerBitmap = bitmap
        bannerDrawable = null
        fallbackIcon = null
        invalidate()
    }

    fun setIconOnDarkSurface(icon: Drawable?, darkSurfaceColor: Int) {
        isBannerMode = false
        bannerDrawable = null
        bannerBitmap = null
        fallbackIcon = icon
        surfaceColor = darkSurfaceColor
        invalidate()
    }

    fun setSpecularStrength(strength: Float) {
        specularAlpha = strength.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rectF.set(0f, 0f, w.toFloat(), h.toFloat())
        SquircleMath.buildSquirclePath(clipPath, rectF, 4.6, 64)
        // Top-left to bottom-right 8% white specular sheen (alpha 21/255 ≈ 8.2%)
        specularPaint.shader = LinearGradient(
            0f, 0f, w * 0.85f, h * 0.85f,
            intArrayOf(
                Color.argb(21, 255, 255, 255),
                Color.argb(8, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.42f, 0.88f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return

        val save = canvas.save()
        canvas.clipPath(clipPath)

        surfacePaint.color = surfaceColor
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), surfacePaint)

        if (isBannerMode) {
            val bmp = bannerBitmap
            if (bmp != null && !bmp.isRecycled) {
                drawCenterCropBitmap(canvas, bmp)
            } else {
                bannerDrawable?.let { d ->
                    d.isFilterBitmap = true
                    drawCenterCropDrawable(canvas, d)
                }
            }
        } else {
            // Flat dark dominant surface + crisp centered icon at 50% card height
            fallbackIcon?.let { d ->
                d.isFilterBitmap = true
                val targetH = (height * 0.50f).toInt()
                val iw = d.intrinsicWidth
                val ih = d.intrinsicHeight
                val targetW = if (iw > 0 && ih > 0) {
                    (targetH * (iw.toFloat() / ih.toFloat())).toInt().coerceAtMost((width * 0.72f).toInt())
                } else {
                    targetH
                }
                val left = (width - targetW) / 2
                val top = (height - targetH) / 2
                d.setBounds(left, top, left + targetW, top + targetH)
                d.draw(canvas)
            }
        }

        if (specularAlpha > 0.01f) {
            specularPaint.alpha = (specularAlpha * 255).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), specularPaint)
        }

        canvas.restoreToCount(save)
    }

    private fun drawCenterCropBitmap(canvas: Canvas, bmp: Bitmap) {
        val bw = bmp.width
        val bh = bmp.height
        if (bw <= 0 || bh <= 0) return
        val viewRatio = width.toFloat() / height.toFloat()
        val bmpRatio = bw.toFloat() / bh.toFloat()
        if (bmpRatio > viewRatio) {
            val cropW = (bh * viewRatio).toInt()
            val xOff = (bw - cropW) / 2
            srcRect.set(xOff, 0, xOff + cropW, bh)
        } else {
            val cropH = (bw / viewRatio).toInt()
            val yOff = (bh - cropH) / 2
            srcRect.set(0, yOff, bw, yOff + cropH)
        }
        dstRect.set(0, 0, width, height)
        canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
    }

    private fun drawCenterCropDrawable(canvas: Canvas, d: Drawable) {
        val iw = d.intrinsicWidth
        val ih = d.intrinsicHeight
        if (iw > 0 && ih > 0) {
            val scale = maxOf(width.toFloat() / iw, height.toFloat() / ih)
            val dw = (iw * scale).toInt()
            val dh = (ih * scale).toInt()
            val left = (width - dw) / 2
            val top = (height - dh) / 2
            d.setBounds(left, top, left + dw, top + dh)
        } else {
            d.setBounds(0, 0, width, height)
        }
        d.draw(canvas)
    }
}
