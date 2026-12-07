package com.buildsession.betterYAMF.manager.sidebar

import com.buildsession.betterYAMF.common.model.Config

/**
 * Where the floating sidebar sits on screen.
 *
 * The sidebar used to be a boolean: left or right edge. It now remembers a real
 * horizontal offset so it can be dropped anywhere, and the side it ends up on
 * decides whether the layout gets mirrored. Until the user moves it for the
 * first time there is no offset yet, and the sidebar starts on the right edge.
 */
object SidebarGeometry {
    const val UNSET = Int.MIN_VALUE

    fun savedX(config: Config, landscape: Boolean): Int =
        if (landscape) config.landscapeX else config.portraitX

    fun isPlaced(config: Config, landscape: Boolean): Boolean =
        savedX(config, landscape) != UNSET

    /**
     * Mirror the sidebar when its centre is on the right half of the display so
     * the rounded corners and the drag handle keep facing inwards.
     */
    fun isMirrored(x: Int, viewWidth: Int, screenWidth: Int): Boolean {
        if (x == UNSET) return true
        return x + viewWidth / 2 > screenWidth / 2
    }

    /**
     * Keeps a window fully on screen. Without this the bar can be dragged past
     * the bottom edge and the menu opened from it ends up half outside.
     */
    fun clampY(y: Int, contentHeight: Int, screenHeight: Int): Int {
        val max = (screenHeight - contentHeight).coerceAtLeast(0)
        return y.coerceIn(0, max)
    }
}
