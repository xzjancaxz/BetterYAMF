package com.buildsession.betterYAMF.manager.sidebar

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager

/**
 * Where the floating sidebar sits on screen.
 *
 * The bar only lives against one edge: dragging it sideways flips the side once
 * its centre crosses the middle of the display, and it never stays mid screen.
 * The vertical offset is free.
 */
object SidebarGeometry {

    /** X offset for a window of [viewWidth] on the requested [onRight] edge. */
    fun sideX(onRight: Boolean, viewWidth: Int, screenWidth: Int): Int =
        if (onRight) (screenWidth - viewWidth).coerceAtLeast(0) else 0

    /** A card whose centre passed the middle of the screen belongs to the right. */
    fun isOnRight(centreX: Int, screenWidth: Int): Boolean =
        centreX > screenWidth / 2

    /** Keeps a window fully on screen. */
    fun clampY(y: Int, contentHeight: Int, screenHeight: Int): Int {
        val max = (screenHeight - contentHeight).coerceAtLeast(0)
        return y.coerceIn(0, max)
    }

    /**
     * Full physical display size, including the display cutout.
     *
     * In landscape this phone has a cutout on the left, so the app's
     * resources.displayMetrics.widthPixels is 2294 instead of 2400. Overlay
     * windows are positioned in full display coordinates, so using the reduced
     * width made the sidebar bar end 106 px before the right edge (the visible
     * gap when rotating to landscape). Prefer the largest reported bounds.
     */
    fun fullScreenSize(context: Context): Pair<Int, Int> {
        val candidates = ArrayList<Pair<Int, Int>>(3)
        runCatching {
            val dm = context.resources.displayMetrics
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                candidates.add(dm.widthPixels to dm.heightPixels)
            }
        }
        runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                candidates.add(bounds.width() to bounds.height())
            }
        }
        runCatching {
            val dm = DisplayMetrics()
            val dmManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = dmManager.getDisplay(Display.DEFAULT_DISPLAY)
            @Suppress("DEPRECATION")
            display?.getRealMetrics(dm)
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                candidates.add(dm.widthPixels to dm.heightPixels)
            }
        }
        return candidates.maxByOrNull { it.first.toLong() * it.second.toLong() } ?: (0 to 0)
    }
}
