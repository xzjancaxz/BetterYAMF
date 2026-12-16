package com.buildsession.betterYAMF.xposed.ui.window

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Fills the tiny corner wedge left outside a rounded surface at the top of
 * the window content. The hosted SurfaceView uses a native corner radius that
 * also rounds its top corners at the header/content seam; without this fill
 * the wallpaper behind the window leaked through those corners. The view is
 * placed after the SurfaceView/TextureView so its wedge is drawn over the
 * transparent notch while leaving the visible curved content untouched.
 */
class CornerWedgeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = DEFAULT_COLOR
    }
    private val path = Path()
    private val rect = RectF()
    private var fillColor = DEFAULT_COLOR

    /** Mirror horizontally for the top-right corner. */
    var mirrored: Boolean = false

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
    }

    fun setFillColor(color: Int) {
        if (fillColor != color) {
            fillColor = color
            paint.color = color
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = min(width, height).toFloat()
        if (r <= 0f) return
        rect.set(0f, 0f, r, r)
        path.reset()
        path.moveTo(0f, 0f)
        path.lineTo(r, 0f)
        // Arc from (r, 0) to (0, r) around the corner centre (r, r): this
        // bounds exactly the transparent corner outside the rounded rect.
        path.arcTo(rect, -90f, -90f, false)
        path.close()
        if (mirrored) {
            canvas.save()
            canvas.scale(-1f, 1f, width / 2f, height / 2f)
            canvas.drawPath(path, paint)
            canvas.restore()
        } else {
            canvas.drawPath(path, paint)
        }
    }

    companion object {
        const val DEFAULT_COLOR = 0xFF17181C.toInt()
    }
}
