package com.buildsession.betterYAMF.common.model

data class Config(
    var schemaVersion: Int = 1,
    var reduceDPI: Int = 50,
    /*
     * VIRTUAL_DISPLAY_FLAG_SECURE                          1 << 2
     * VIRTUAL_DISPLAY_FLAG_ROTATES_WITH_CONTENT            1 << 7
     * VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS  1 << 9
     * VIRTUAL_DISPLAY_FLAG_TRUSTED                         1 << 10
     */
    var flags: Int = 1668,
    var coloredController: Boolean = false,
    /*
     * 0: move task only
     * 1: start activity only
     * 2: move task, failback to start activity
    */
    var windowfy: Int = 0,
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
    var recentBackHome: Boolean = false,
    var showImeInWindow: Boolean = false,
    var defaultWindowWidth: Int = 280,
    var defaultWindowHeight: Int = 380,
    var hookLauncher: HookLauncher = HookLauncher(),
    var showForceShowIME: Boolean = false,
    /* Sidebar side: the bar only lives against an edge, never mid screen. */
    var sidebarOnRight: Boolean = true,
    var portraitY: Int = 0,
    var landscapeY: Int = 0,
    var favApps: MutableList<FavApps> = mutableListOf(),
    var launchSideBarAtBoot: Boolean = false,
    var enableSidebar: Boolean = true,
    var sidebarTransparency: Int = 80,
    /* Width of the sidebar bar, in dp. */
    var sidebarWidth: Int = 4,
    var windowRoundedCorner: Int = 20,
    /* Target corner for the freeform gesture: 0 top-right, 1 top-left, 2 bottom-right, 3 bottom-left. */
    var dropCorner: Int = 0,
    /* Gesture tuning, in percent. How far up before the corner gesture arms,
       and how much sideways compared to that climb. */
    var gestureUpPercent: Int = 20,
    var gestureSidePercent: Int = 35,
    var animationSpeed: Float = 5100f,
    var forcePreventRelaunch: Boolean = false
) {
    data class HookLauncher(
        var hookRecents: Boolean = true,
        var hookTaskbar: Boolean = true,
        var hookPopup: Boolean = true,
        var hookTransientTaskbar: Boolean = false,
    )
}
