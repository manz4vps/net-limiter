package com.netlimiter.app

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** Saklar geser: kiri = OFF, kanan = ON. Bisa digeser atau diketuk. */
class SwipeToggle(ctx: Context) : View(ctx) {

    var onToggle: ((Boolean) -> Unit)? = null

    var checked = false
        private set

    var labelOff = "Geser untuk menyalakan  \u203A\u203A\u203A"
    var labelOn = "\u2039\u2039\u2039  Geser untuk mematikan"

    private val d = ctx.resources.displayMetrics.density
    private var p = 0f
    private var dragging = false
    private var moved = false
    private var downX = 0f
    private var startP = 0f
    private var anim: ValueAnimator? = null
    private val ev = ArgbEvaluator()
    private val rect = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 13.5f * d
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * d
        strokeCap = Paint.Cap.ROUND
    }

    private val offTrack = Color.parseColor("#1B2835")
    private val onTrack = Color.parseColor("#17B89C")
    private val offIcon = Color.parseColor("#5E7183")
    private val onIcon = Color.parseColor("#0C7C69")
    private val offText = Color.parseColor("#8FA3B3")

    init {
        isClickable = true
        contentDescription = "Saklar limiter"
    }

    fun isDragging() = dragging

    /** Ubah status dari luar (tanpa memicu callback). */
    fun setChecked(v: Boolean) {
        if (dragging) return
        val atRest = (v && p >= 0.99f) || (!v && p <= 0.01f)
        if (v == checked && atRest) return
        settle(v, false)
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        setMeasuredDimension(
            resolveSize((280 * d).toInt(), wSpec),
            resolveSize((64 * d).toInt(), hSpec)
        )
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = 6f * d
        val r = h / 2f
        val kr = r - pad

        trackPaint.color = ev.evaluate(p, offTrack, onTrack) as Int
        rect.set(0f, 0f, w, h)
        c.drawRoundRect(rect, r, r, trackPaint)

        val minX = pad + kr
        val maxX = w - pad - kr
        val cx = minX + (maxX - minX) * p
        val cy = h / 2f

        val label = if (p < 0.5f) labelOff else labelOn
        val tx = if (p < 0.5f) (cx + kr + w - pad) / 2f else (pad + cx - kr) / 2f
        textPaint.color = ev.evaluate(p, offText, Color.WHITE) as Int
        textPaint.alpha = (70 + 185 * abs(p - 0.5f) * 2f).toInt().coerceIn(0, 255)
        c.drawText(label, tx, cy - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint)

        c.drawCircle(cx, cy, kr, knobPaint)

        iconPaint.color = ev.evaluate(p, offIcon, onIcon) as Int
        val ir = kr * 0.38f
        rect.set(cx - ir, cy - ir, cx + ir, cy + ir)
        c.drawArc(rect, -60f, 300f, false, iconPaint)
        c.drawLine(cx, cy - ir * 1.15f, cx, cy - ir * 0.1f, iconPaint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                anim?.cancel()
                dragging = true
                moved = false
                downX = e.x
                startP = p
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val travel = (width - height).toFloat().coerceAtLeast(1f)
                val dx = e.x - downX
                if (abs(dx) > 6f * d) moved = true
                p = (startP + dx / travel).coerceIn(0f, 1f)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                val target = when {
                    e.actionMasked == MotionEvent.ACTION_CANCEL -> checked
                    !moved -> !checked
                    else -> p >= 0.5f
                }
                settle(target, true)
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    private fun settle(target: Boolean, user: Boolean) {
        val changed = target != checked
        checked = target
        anim?.cancel()
        anim = ValueAnimator.ofFloat(p, if (target) 1f else 0f).apply {
            duration = 160
            addUpdateListener {
                p = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        if (user && changed) {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onToggle?.invoke(target)
        }
    }
}
