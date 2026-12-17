package com.buildsession.betterYAMF.common

import android.content.res.Resources
import android.util.Log
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.recyclerview.widget.RecyclerView
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

val gson by lazy { Gson() }

fun RecyclerView.resetAdapter() {
    this.adapter = adapter
}

inline fun <T> Result<T>.onException(action: (exception: Exception) -> Unit): Result<T> =
    this.onFailure { t ->
        if (t is Error) throw t
        action(t as Exception)
    }

private val mainExceptionHandler = CoroutineExceptionHandler { _, throwable ->
    Log.e("BetterYAMF", "Unhandled exception in main coroutine", throwable)
}
private val ioExceptionHandler = CoroutineExceptionHandler { _, throwable ->
    Log.e("BetterYAMF", "Unhandled exception in IO coroutine", throwable)
}

// SupervisorJob + exception handler + inner try/catch: system_server entry points
// must never let one failed callback take down the whole Android framework.
private val mainScope =
    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + mainExceptionHandler)
private val ioScope =
    CoroutineScope(SupervisorJob() + Dispatchers.IO + ioExceptionHandler)

fun runMain(block: suspend CoroutineScope.() -> Unit) =
    mainScope.launch {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (throwable: Throwable) {
            Log.e("BetterYAMF", "Uncaught exception in runMain", throwable)
            if (throwable is VirtualMachineError) throw throwable
        }
    }

fun runIO(block: suspend CoroutineScope.() -> Unit) =
    ioScope.launch {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (throwable: Throwable) {
            Log.e("BetterYAMF", "Uncaught exception in runIO", throwable)
            if (throwable is VirtualMachineError) throw throwable
        }
    }

fun Resources.Theme.getAttr(@AttrRes id: Int) =
    TypedValue().apply { resolveAttribute(id, this, true) }
