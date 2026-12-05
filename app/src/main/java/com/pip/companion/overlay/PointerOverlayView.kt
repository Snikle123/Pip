package com.pip.companion.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator

class PointerOverlayView(
    context: Context,
    private val normalizedX: Float,
    private val normalizedY: Float,
    private val label: String?,
    private val onFinished: () -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private var progress = 0f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f * density
        color = Color.parseColor("#38BDF8")
    }

    private val coreRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        color = Color.parseColor("#FDE047")
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#E60F172A")
    }

    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 3600L
        interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener {
            progress = it.animatedValue as Float
            invalidate()
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                onFinished()
            }
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * normalizedX
        val cy = height * normalizedY

        val fadeAlpha = when {
            progress < 0.12f -> progress / 0.12f
            progress > 0.80f -> (1f - progress) / 0.20f
            else -> 1f
        }.coerceIn(0f, 1f)

        val pulseWave = ((progress * 3f) % 1f)
        val baseRadius = 26f * density
        val outerRadius = baseRadius + (pulseWave * 30f * density)

        glowPaint.alpha = ((1f - pulseWave) * 190 * fadeAlpha).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, outerRadius, glowPaint)

        coreRingPaint.alpha = (255 * fadeAlpha).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, baseRadius * (0.92f + 0.14f * kotlin.math.sin(progress * 18f)), coreRingPaint)

        if (!label.isNullOrBlank()) {
            val textWidth = pillTextPaint.measureText(label)
            val padH = 12f * density
            val padV = 7f * density
            val pillH = 26f * density
            val pillW = textWidth + padH * 2
            val pillY = (cy - baseRadius - pillH - 12f * density).coerceAtLeast(24f * density)
            val pillX = (cx - pillW / 2f).coerceIn(12f * density, width - pillW - 12f * density)

            pillBgPaint.alpha = (230 * fadeAlpha).toInt()
            pillTextPaint.alpha = (255 * fadeAlpha).toInt()

            val rect = RectF(pillX, pillY, pillX + pillW, pillY + pillH)
            canvas.drawRoundRect(rect, 13f * density, 13f * density, pillBgPaint)
            canvas.drawText(label, rect.centerX(), rect.centerY() + (4.5f * density), pillTextPaint)
        }
    }
}