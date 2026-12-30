package com.graviti.client.ui

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator

/**
 * Lightweight animated "marching ants" border drawable for HUD Layout Editor Mode.
 * Uses DashPathEffect(floatArrayOf(16f, 10f), phase) driven by a single ValueAnimator.
 * Calling stop() immediately cancels the animator so gameplay uses 0% CPU.
 */
class MarchingAntsDrawable(
    private val bgColor: Int,
    private val cornerRadiusPx: Float,
    private val strokeWidthPx: Float,
    private val isOval: Boolean = false
) : Drawable() {

    private val rectF = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = bgColor
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
    }

    private var phase = 0f
    private var animator: ValueAnimator? = null

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val inset = strokeWidthPx * 0.6f
        rectF.set(
            bounds.left + inset,
            bounds.top + inset,
            bounds.right - inset,
            bounds.bottom - inset
        )
        borderPaint.shader = LinearGradient(
            rectF.left, rectF.top, rectF.right, rectF.bottom,
            Color.parseColor("#22D3EE"),
            Color.parseColor("#7C5CFF"),
            Shader.TileMode.CLAMP
        )
    }

    fun start() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 26f).apply {
            duration = 600L
            interpolator = LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim ->
                phase = anim.animatedValue as Float
                borderPaint.pathEffect = DashPathEffect(DASH_PATTERN, phase)
                invalidateSelf()
            }
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
    }

    override fun draw(canvas: Canvas) {
        if (isOval) {
            val radius = minOf(rectF.width(), rectF.height()) * 0.5f
            canvas.drawCircle(rectF.centerX(), rectF.centerY(), radius, bgPaint)
            canvas.drawCircle(rectF.centerX(), rectF.centerY(), radius, borderPaint)
        } else {
            canvas.drawRoundRect(rectF, cornerRadiusPx, cornerRadiusPx, bgPaint)
            canvas.drawRoundRect(rectF, cornerRadiusPx, cornerRadiusPx, borderPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        bgPaint.alpha = alpha
        borderPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private val DASH_PATTERN = floatArrayOf(16f, 10f)
    }
}
