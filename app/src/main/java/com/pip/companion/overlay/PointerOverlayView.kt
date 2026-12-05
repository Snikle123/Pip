package com.pip.companion.overlay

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
    private val label: String?
) : View(context) {

    private val density = resources.displayMetrics.density
    private var progress = 0.25f

    private val backdropRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 12f * density
        color = Color.parseColor("#B30F172A")
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f * density
        color = Color.parseColor("#38BDF8")
    }

    private val coreRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        color = Color.parseColor("#FDE047")
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F00F172A")
    }

    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.parseColor("#FDE047")
    }

    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1100L
        repeatMode = ValueAnimator.RESTART
        repeatCount = ValueAnimator.INFINITE
        interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener {
            progress = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (ValueAnimator.areAnimatorsEnabled()) {
            animator.start()
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val cx = width * normalizedX
        val cy = height * normalizedY

        val baseRadius = 30f * density
        val outerRadius = baseRadius + (progress * 26f * density)

        canvas.drawCircle(cx, cy, baseRadius, backdropRingPaint)

        glowPaint.alpha = ((1f - progress) * 230f).toInt().coerceIn(40, 255)
        canvas.drawCircle(cx, cy, outerRadius, glowPaint)

        coreRingPaint.alpha = 255
        canvas.drawCircle(cx, cy, baseRadius, coreRingPaint)

        if (!label.isNullOrBlank()) {
            val textWidth = pillTextPaint.measureText(label)
            val padH = 14f * density
            val pillH = 28f * density
            val pillW = textWidth + padH * 2
            val pillY = (cy - baseRadius - pillH - 14f * density).coerceAtLeast(24f * density)
            val pillX = (cx - pillW / 2f).coerceIn(12f * density, (width - pillW - 12f * density).coerceAtLeast(12f * density))

            val rect = RectF(pillX, pillY, pillX + pillW, pillY + pillH)
            canvas.drawRoundRect(rect, 14f * density, 14f * density, pillBgPaint)
            canvas.drawRoundRect(rect, 14f * density, 14f * density, pillBorderPaint)
            canvas.drawText(label, rect.centerX(), rect.centerY() + (5f * density), pillTextPaint)
        }
    }
}