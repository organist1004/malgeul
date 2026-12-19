package com.jaewon.malgeul

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.sin

/**
 * 전사 중 파형 표시 (v0.8, 0.8 공개 베타 필수 항목).
 *
 * 플로팅 아이콘이 작아도 "지금 전사 중"임이 또렷이 읽혀야 한다는
 * 재원씨 기준에 맞춘 전용 뷰 — 회전 스피너 대신 막대 5개가 물결처럼
 * 오르내린다. 대기 상태의 흰 마이크와 번갈아 같은 자리에 표시되며,
 * 전사가 끝나면 마이크로 돌아간다 (상태 전이가 플로팅 안에서 완결).
 *
 * 애니메이션은 표시 중일 때만 돌고, 뷰가 떨어지면 스스로 멈춘다.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val barRect = RectF()
    private var animator: ValueAnimator? = null
    private var phase: Float = 0f

    fun startAnimation() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, (2 * Math.PI).toFloat()).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopAnimation() {
        animator?.cancel()
        animator = null
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val barCount = 5
        val barWidth = w / (barCount * 2f - 1f)
        val gap = barWidth
        val radius = barWidth / 2f
        for (i in 0 until barCount) {
            // 가운데 막대가 가장 크고, 위상이 조금씩 어긋나 물결로 읽힌다.
            val centerWeight = 1f - abs(i - (barCount - 1) / 2f) / barCount
            val wave = 0.30f + 0.70f * abs(sin(phase + i * 0.85f))
            val barHeight = (h * wave * (0.55f + 0.45f * centerWeight))
                .coerceAtLeast(barWidth)
            val left = i * (barWidth + gap)
            val top = (h - barHeight) / 2f
            barRect.set(left, top, left + barWidth, top + barHeight)
            canvas.drawRoundRect(barRect, radius, radius, paint)
        }
    }
}
