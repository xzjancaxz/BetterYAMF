package com.buildsession.betterYAMF.manager.sidebar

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
}
