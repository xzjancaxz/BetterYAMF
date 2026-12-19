package com.buildsession.betterYAMF.common.model

import android.content.ComponentName
import android.content.Intent

data class StartCmd(
    val componentName: ComponentName? = null,
    val userId: Int? = null,
    val taskId: Int? = null,
    val fromGesture: Boolean = false,
    val fromRecents: Boolean = false,
    val launchIntent: Intent? = null
) {
    val canStartActivity
        get() = componentName != null && userId != null

    val canMoveTask
        get() = taskId != null && taskId != 0
}
