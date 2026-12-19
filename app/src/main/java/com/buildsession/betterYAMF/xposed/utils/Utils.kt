package com.buildsession.betterYAMF.xposed.utils

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.ActivityTaskManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.ContextParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.IPackageManagerHidden
import android.content.res.Resources
import android.os.Bundle
import android.os.UserHandle
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.github.kyuubiran.ezxhelper.utils.argTypes
import com.github.kyuubiran.ezxhelper.utils.args
import com.github.kyuubiran.ezxhelper.utils.invokeMethod
import com.github.kyuubiran.ezxhelper.utils.newInstance
import com.buildsession.betterYAMF.common.model.StartCmd
import com.buildsession.betterYAMF.common.onException
import com.buildsession.betterYAMF.xposed.services.YAMFManager
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import kotlin.math.roundToInt

fun log(tag: String, message: String) {
    XposedBridge.log("[$tag] $message")
}

fun log(tag: String, message: String, t: Throwable) {
    XposedBridge.log("[$tag] $message")
    XposedBridge.log(t)
}

@SuppressLint("MissingPermission")
fun moveTask(taskId: Int, displayId: Int) {
    // moveTaskToFront(taskId, 0) used to follow this call and could put the task
    // back on the default display: the virtual display stayed empty (black window)
    // and the hybrid fallback never ran because nothing was thrown.
    Instances.activityTaskManager.moveRootTaskToDisplay(taskId, displayId)
}

fun Number.dpToPx() =
    TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, this.toFloat(), Resources.getSystem().displayMetrics
    )

val emptyContextParams = ContextParams.Builder().build()

fun Context.createContext() = createContext(emptyContextParams)

fun startActivityIntent(
    context: Context,
    intent: Intent,
    userId: Int,
    displayId: Int
) {
    context.invokeMethod(
        "startActivityAsUser",
        args(
            Intent(intent).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            ActivityOptions.makeBasic().apply {
                launchDisplayId = displayId
                this.invokeMethod("setCallerDisplayId", args(displayId), argTypes(Integer.TYPE))
            }.toBundle(),
            UserHandle::class.java.newInstance(
                args(userId),
                argTypes(Integer.TYPE)
            )
        ), argTypes(Intent::class.java, Bundle::class.java, UserHandle::class.java)
    )
}

fun startActivity(
    context: Context,
    componentName: ComponentName,
    userId: Int,
    displayId: Int,
    extraFlags: Int = 0
) {
    context.invokeMethod(
        "startActivityAsUser",
        args(
            Intent().apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (extraFlags != 0) addFlags(extraFlags)
                component = componentName
                `package` = component!!.packageName
                // ACTION_VIEW made apps treat the launch as a deep link. Games with
                // a singleTask landscape activity simply closed a second
                // later. This is the intent a launcher sends.
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_LAUNCHER)
            },
            ActivityOptions.makeBasic().apply {
                launchDisplayId = displayId
                this.invokeMethod("setCallerDisplayId", args(displayId), argTypes(Integer.TYPE))
            }.toBundle(),
            UserHandle::class.java.newInstance(
                args(userId),
                argTypes(Integer.TYPE)
            )
        ), argTypes(Intent::class.java, Bundle::class.java, UserHandle::class.java)
    )
}

fun moveToDisplay(context: Context, taskId: Int, componentName: ComponentName, userId: Int, displayId: Int) {
    when (YAMFManager.config.windowfy) {
        0 -> {
            runCatching {
                moveTask(taskId, displayId)
            }.onException {
                TipUtil.showToast("Unable to move task $taskId")
            }
        }
        1 -> {
            runCatching {
                startActivity(context, componentName, userId, displayId)
            }.onException {
                TipUtil.showToast("Unable to start activity $componentName")
            }
        }
        2 -> {
            moveTaskVerified(context, StartCmd(componentName, userId, taskId), displayId)
        }
    }
}

/**
 * Moves [cmd]'s task to [displayId] and checks that it really became the visible
 * root task there. A move can fail without throwing (the task stays behind on the
 * display the launcher overview holds it), which used to leave a black window, so
 * when the task is not on top after a short delay a fresh activity is launched on
 * that display instead.
 */
fun moveTaskVerified(context: Context, cmd: StartCmd, displayId: Int) {
    val taskId = cmd.taskId ?: return
    val moved = runCatching { moveTask(taskId, displayId) }.isSuccess
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        val onTop = runCatching {
            getTopRootTask(displayId)?.let { task ->
                XposedHelpers.getIntField(task, "taskId") == taskId
            } ?: false
        }.getOrDefault(false)
        if (moved && onTop) return@postDelayed
        val componentName = cmd.componentName
        if (componentName == null) {
            log("Utils", "task $taskId did not reach display $displayId")
            return@postDelayed
        }
        runCatching {
            startActivity(context, componentName, cmd.userId ?: 0, displayId)
        }.onException {
            TipUtil.showToast("can't start activity $componentName")
        }
    }, 400)
}

fun StartCmd.startAuto(displayId: Int) {
    fun startFresh() {
        val user = userId ?: 0
        val originalIntent = launchIntent
        if (originalIntent != null) {
            runCatching {
                startActivityIntent(Instances.systemContext, originalIntent, user, displayId)
            }.onException {
                TipUtil.showToast("can't start activity ${originalIntent.component}")
            }
            return
        }
        val component = componentName ?: return
        runCatching {
            startActivity(Instances.systemContext, component, user, displayId)
        }.onException {
            TipUtil.showToast("can't start activity $component")
        }
    }
    if (launchIntent != null) {
        // Redirected external link: always open a fresh activity in this new
        // window with the original Intent (action/data/extras) preserved.
        startFresh()
        return
    }
    // Honour the Launch Method setting:
    // 0 Move Task   -> move the existing task to the display (fall back to a
    //                  fresh activity only when no task is known, e.g. App List)
    // 1 Start Activity -> always launch a fresh activity on the display
    // 2 Hybrid      -> try moving the task, verify it became visible on top, and
    //                  fall back to a fresh activity when it did not
    when (YAMFManager.config.windowfy) {
        0 -> {
            if (canMoveTask) {
                runCatching { moveTask(taskId!!, displayId) }.onException {
                    TipUtil.showToast("Unable to move task $taskId")
                }
            } else {
                startFresh()
            }
        }
        1 -> {
            if (canStartActivity) startFresh()
            else if (canMoveTask) moveTaskVerified(Instances.systemContext, this, displayId)
        }
        else -> {
            if (canMoveTask) {
                moveTaskVerified(Instances.systemContext, this, displayId)
            } else if (canStartActivity) {
                startFresh()
            }
        }
    }
}

fun getTopRootTask(displayId: Int): ActivityTaskManager.RootTaskInfo? {
    Instances.activityTaskManager.getAllRootTaskInfosOnDisplay(displayId).forEach { task ->
        if (task.visible) return task
    }
    return null
}

fun Context.registerReceiver(action: String, onReceive: BroadcastReceiver.(Context, Intent) -> Unit) {
    registerReceiver(object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            onReceive(this, context, intent)
        }
    }, IntentFilterCompat(action), Context.RECEIVER_EXPORTED)
}

private fun IntentFilterCompat(action: String) = android.content.IntentFilter(action)

val ActivityInfo.componentName: ComponentName
    get() = ComponentName(packageName, name)

fun IPackageManagerHidden.getActivityInfoCompat(className: ComponentName, flags: Int, userId: Int): ActivityInfo =
    getActivityInfo(className, flags.toLong(), userId)

fun vibratePhone(context: Context) {
    val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    vibrator.vibrate(VibrationEffect.createOneShot(5, VibrationEffect.DEFAULT_AMPLITUDE))
}

private fun animationDuration(context: Context, fallbackDuration: Long): Long {
    val systemScale = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
    }.getOrDefault(1f).coerceAtLeast(0f)

    val configured = runCatching { YAMFManager.config.animationSpeed }.getOrDefault(5100f)
    val base = if (configured < 5100f) configured.toLong().coerceAtLeast(0L) else fallbackDuration
    return (base * systemScale).roundToInt().toLong()
}

fun animateResize(
    view: View,
    startWidth: Int,
    endWidth: Int,
    startHeight: Int,
    endHeight: Int,
    context: Context,
    baseDuration: Long = 300L,
    onUpdate: ((width: Int, height: Int) -> Unit)? = null,
    onEnd: (() -> Unit)? = null
) {
    val duration = animationDuration(context, baseDuration)
    val layoutParams = view.layoutParams

    fun applyFrame(fraction: Float) {
        val width = (startWidth + (endWidth - startWidth) * fraction).roundToInt()
        val height = (startHeight + (endHeight - startHeight) * fraction).roundToInt()
        if (layoutParams.width != width || layoutParams.height != height) {
            layoutParams.width = width
            layoutParams.height = height
            // Width and height are committed together so each animation frame causes
            // at most one layout pass instead of two independent passes.
            view.layoutParams = layoutParams
        }
        onUpdate?.invoke(width, height)
    }

    if (duration <= 0L || (startWidth == endWidth && startHeight == endHeight)) {
        applyFrame(1f)
        onEnd?.invoke()
        return
    }

    ValueAnimator.ofFloat(0f, 1f).apply {
        this.duration = duration
        interpolator = DecelerateInterpolator()
        addUpdateListener { applyFrame(it.animatedFraction) }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                applyFrame(1f)
                onEnd?.invoke()
            }
        })
        start()
    }
}

fun animateScaleThenResize(
    view: View,
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    pivotX: Float,
    pivotY: Float,
    endWidth: Int,
    endHeight: Int,
    context: Context,
    baseDuration: Long = 300L,
    onEnd: (() -> Unit)? = null
) {
    val duration = animationDuration(context, baseDuration)
    val params = view.layoutParams

    fun finish() {
        params.width = endWidth
        params.height = endHeight
        view.layoutParams = params
        view.scaleX = 1f
        view.scaleY = 1f
        onEnd?.invoke()
    }

    view.animate().cancel()
    view.pivotX = view.width * pivotX
    view.pivotY = view.height * pivotY
    view.scaleX = startX
    view.scaleY = startY

    if (duration <= 0L) {
        finish()
        return
    }

    // Property animation stays on the rendering path and avoids rebuilding the
    // hierarchy during the transition. Resize is committed only once at the end.
    view.animate()
        .scaleX(endX)
        .scaleY(endY)
        .setDuration(duration)
        .setInterpolator(DecelerateInterpolator())
        .withLayer()
        .withEndAction(::finish)
        .start()
}

fun animateAlpha(view: View, startAlpha: Float, endAlpha: Float, onEnd: (() -> Unit)? = null) {
    view.animate().cancel()
    if (endAlpha > 0f) view.visibility = View.VISIBLE
    view.alpha = startAlpha

    view.animate()
        .alpha(endAlpha)
        .setDuration(180L)
        .setInterpolator(DecelerateInterpolator())
        .withLayer()
        .withEndAction {
            view.alpha = endAlpha
            view.visibility = if (endAlpha <= 0f) View.GONE else View.VISIBLE
            onEnd?.invoke()
        }
        .start()
}
