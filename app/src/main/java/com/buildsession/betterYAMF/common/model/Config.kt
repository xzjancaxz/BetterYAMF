package com.buildsession.betterYAMF.common.model

data class Config(
    var schemaVersion: Int = 2,
    var reduceDPI: Int = 100,
    /*
     * VIRTUAL_DISPLAY_FLAG_PUBLIC                          1 << 0
     * VIRTUAL_DISPLAY_FLAG_SECURE                          1 << 2
     * VIRTUAL_DISPLAY_FLAG_ROTATES_WITH_CONTENT            1 << 7
     * VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS  1 << 9
     * VIRTUAL_DISPLAY_FLAG_TRUSTED                         1 << 10
     */
    var flags: Int = 1669,
    var coloredController: Boolean = true,
    /*
     * 0: move task only
     * 1: start activity only
     * 2: move task, failback to start activity
    */
    var windowfy: Int = 2,
    /*
     * 0: SurfaceView (lower latency, recommended)
     * 1: TextureView (compatibility fallback)
    */
    var surfaceView: Int = 0,
    /*
     * 0: Virtual Display (Legacy)
     * 1: Native Freeform (Smooth)
    */
    var windowMode: Int = 0,
    var showImeInWindow: Boolean = false,
    var defaultWindowWidth: Int = 300,
    var defaultWindowHeight: Int = 400,
    var hookLauncher: HookLauncher = HookLauncher(),
    /* Sidebar side: the bar only lives against an edge, never mid screen. */
    var sidebarOnRight: Boolean = true,
    var portraitY: Int = 842,
    var landscapeY: Int = 81,
    var favApps: MutableList<FavApps> = mutableListOf(),
    var launchSideBarAtBoot: Boolean = true,
    var enableSidebar: Boolean = true,
    var sidebarTransparency: Int = 40,
    /* Width of the sidebar bar, in dp. */
    var sidebarWidth: Int = 5,
    /* Height of the collapsed sidebar handle bar, in dp. */
    var sidebarBarHeight: Int = 50,
    /* 0: tap the collapsed bar, 1: swipe inward from the edge. */
    var sidebarOpenMode: Int = 1,
    var windowRoundedCorner: Int = 10,
    /* Target corner for the freeform gesture: 0 top-right, 1 top-left, 2 bottom-right, 3 bottom-left. */
    var dropCorner: Int = 2,
    /* Gesture tuning, in percent. How far up before the corner gesture arms,
       and how much sideways compared to that climb. */
    var gestureUpPercent: Int = 15,
    var gestureSidePercent: Int = 30,
    var animationSpeed: Float = 5100f,
    var forcePreventRelaunch: Boolean = true
) {
    data class HookLauncher(
        var hookRecents: Boolean = true,
        var hookTaskbar: Boolean = false,
        var hookPopup: Boolean = false,
        var hookTransientTaskbar: Boolean = false,
    )
}
