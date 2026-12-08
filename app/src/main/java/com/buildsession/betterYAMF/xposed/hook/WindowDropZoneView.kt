package com.buildsession.betterYAMF.xposed.hook

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.View

/**
 * Quarter circle that marks where a window can be dropped. It is drawn from the
 * corner of its own bounds that matches the configured drop corner, so it sits
 * in the right place on all four.
 */
internal class WindowDropZoneView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
        pathEffect = DashPathEffect(floatArrayOf(8 * density, 6 * density), 0f)
    }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
        strokeCap = Paint.Cap.ROUND
    }

    /** 0 top-right, 1 top-left, 2 bottom-right, 3 bottom-left. */
    var corner = 0
        set(value) { if (field != value) { field = value; invalidate() } }

    var highlighted = false
        set(value) { if (field != value) { field = value; invalidate() } }

    override fun onDraw(canvas: Canvas) {
        val inset = 4 * density
        val radius = minOf(width, height).toFloat() - inset
        if (radius <= 0f) return

        val onLeft = corner == 1 || corner == 3
        val onBottom = corner >= 2
        val cx = if (onLeft) 0f else width.toFloat()
        val cy = if (onBottom) height.toFloat() else 0f

        fill.color = if (highlighted) Color.argb(122, 63, 180, 255) else Color.argb(45, 255, 255, 255)
        stroke.color = if (highlighted) Color.argb(245, 190, 236, 255) else Color.argb(180, 255, 255, 255)

        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawCircle(cx, cy, radius, fill)
        canvas.drawCircle(cx, cy, radius, stroke)
        canvas.restore()

        // Small overlapping-window glyph, kept inside the quarter.
        val sx = if (onLeft) 1f else -1f
        val sy = if (onBottom) -1f else 1f
        val gx = cx + sx * radius * .38f
        val gy = cy + sy * radius * .38f
        val size = 13 * density

        canvas.drawRoundRect(
            gx - size * .55f, gy - size * .45f,
            gx + size * .25f, gy + size * .35f,
            2 * density, 2 * density, icon
        )
        canvas.drawRoundRect(
            gx - size * .15f, gy - size * .10f,
            gx + size * .65f, gy + size * .70f,
            2 * density, 2 * density, icon
        )
    }
}
