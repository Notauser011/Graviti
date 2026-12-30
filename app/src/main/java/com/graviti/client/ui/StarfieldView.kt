package com.graviti.client.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin
import kotlin.random.Random

/**
 * Ultra-lightweight deep-space animated starfield & subtle nebula background.
 * Designed for 60 FPS on Android 8.1 (zero object allocations in onDraw).
 * Automatically pauses when MainActivity.onPause() is called to use 0% CPU in background.
 */
class StarfieldView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val starCount = 72
    private val starX = FloatArray(starCount)
    private val starY = FloatArray(starCount)
    private val starSpeed = FloatArray(starCount)
    private val starRadius = FloatArray(starCount)
    private val starPhase = FloatArray(starCount)
    private val starBaseAlpha = IntArray(starCount)

    private val bgPaint = Paint()
    private val nebulaVioletPaint = Paint()
    private val nebulaCyanPaint = Paint()
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
        color = Color.argb(26, 124, 92, 255)
    }

    private var running = false
    private var lastFrameNanos = 0L
    private var timeSec = 0f
    private var viewW = 1
    private var viewH = 1
    private var initialized = false

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.nanoTime()
            val dt = if (lastFrameNanos == 0L) 0.016f else ((now - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastFrameNanos = now
            updateStars(dt)
            invalidate()
            postDelayed(this, 32L) // ~30-32 FPS gentle drift = silky smooth & ultra low CPU on Android 8.1
        }
    }

    fun resume() {
        if (running) return
        running = true
        lastFrameNanos = 0L
        post(frameRunnable)
    }

    fun pause() {
        running = false
        removeCallbacks(frameRunnable)
    }

    override fun onDetachedFromWindow() {
        pause()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        viewW = w
        viewH = h

        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.parseColor("#0B0F24"),
            Color.parseColor("#05060C"),
            Shader.TileMode.CLAMP
        )

        nebulaVioletPaint.shader = RadialGradient(
            w * 0.25f, h * 0.28f, maxOf(w, h) * 0.52f,
            Color.argb(58, 124, 92, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )

        nebulaCyanPaint.shader = RadialGradient(
            w * 0.78f, h * 0.72f, maxOf(w, h) * 0.48f,
            Color.argb(42, 34, 211, 238),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )

        if (!initialized) {
            val rng = Random(42)
            for (i in 0 until starCount) {
                starX[i] = rng.nextFloat() * w
                starY[i] = rng.nextFloat() * h
                starRadius[i] = 0.9f + rng.nextFloat() * 1.9f
                starSpeed[i] = 6f + rng.nextFloat() * 14f
                starPhase[i] = rng.nextFloat() * 6.283f
                starBaseAlpha[i] = 90 + rng.nextInt(150)
            }
            initialized = true
        }
    }

    private fun updateStars(dt: Float) {
        timeSec += dt
        val h = viewH.toFloat()
        val w = viewW.toFloat()
        for (i in 0 until starCount) {
            var y = starY[i] - starSpeed[i] * dt
            if (y < -4f) {
                y = h + 4f
                starX[i] = (starX[i] + w * 0.37f) % w
            }
            starY[i] = y
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = viewW.toFloat()
        val h = viewH.toFloat()

        canvas.drawRect(0f, 0f, w, h, bgPaint)
        canvas.drawRect(0f, 0f, w, h, nebulaVioletPaint)
        canvas.drawRect(0f, 0f, w, h, nebulaCyanPaint)

        // Subtle orbital rings around center
        val cx = w * 0.5f
        val cy = h * 0.5f
        val minDim = minOf(w, h)
        canvas.drawCircle(cx, cy, minDim * 0.36f, orbitPaint)
        canvas.drawCircle(cx, cy, minDim * 0.52f, orbitPaint)

        // Twinkling drifting stars
        for (i in 0 until starCount) {
            val twinkle = 0.65f + 0.35f * sin(timeSec * 1.6f + starPhase[i])
            starPaint.alpha = (starBaseAlpha[i] * twinkle).toInt().coerceIn(20, 255)
            canvas.drawCircle(starX[i], starY[i], starRadius[i], starPaint)
        }
    }
}
