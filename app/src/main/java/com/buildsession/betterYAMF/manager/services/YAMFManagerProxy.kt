package com.buildsession.betterYAMF.manager.services

import android.os.IBinder
import android.os.IBinder.DeathRecipient
import android.util.Log
import com.buildsession.betterYAMF.common.model.AppInfo
import com.buildsession.betterYAMF.xposed.IAppIconCallback
import com.buildsession.betterYAMF.xposed.IAppListCallback
import com.buildsession.betterYAMF.xposed.IOpenCountListener
import com.buildsession.betterYAMF.xposed.IYAMFManager
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

object YAMFManagerProxy : IYAMFManager, DeathRecipient {
    private const val TAG = "reYAMFManagerProxy"

    private class ServiceProxy(private val obj: IYAMFManager) : InvocationHandler {
        private val lastCallFailed = ThreadLocal.withInitial { false }

        override fun invoke(proxy: Any?, method: Method, args: Array<out Any?>?): Any? {
            lastCallFailed.set(false)
            return try {
                val result = method.invoke(obj, *args.orEmpty())
                // Never log token values (or other credential-like results).
                if (method.name == "getLauncherToken") {
                    Log.i(TAG, "Call service method getLauncherToken")
                } else if (result == null) {
                    Log.i(TAG, "Call service method ${method.name}")
                } else {
                    Log.i(
                        TAG,
                        "Call service method ${method.name} with result " + result.toString().take(20)
                    )
                }
                result
            } catch (throwable: Throwable) {
                lastCallFailed.set(true)
                Log.w(TAG, "Call service method ${method.name} failed", throwable)
                when (method.returnType) {
                    Int::class.javaPrimitiveType -> if (method.name == "getUid") -1 else 0
                    Long::class.javaPrimitiveType -> 0L
                    Boolean::class.javaPrimitiveType -> false
                    else -> null
                }
            }
        }

        fun didLastCallFail(): Boolean = lastCallFailed.get() == true
    }

    @Volatile
    private var service: IYAMFManager? = null

    @Volatile
    private var handler: ServiceProxy? = null

    fun linkService(binder: IBinder) {
        val proxy = ServiceProxy(IYAMFManager.Stub.asInterface(binder))
        handler = proxy
        service = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(IYAMFManager::class.java),
            proxy
        ) as IYAMFManager
        runCatching { binder.linkToDeath(this, 0) }
    }

    override fun binderDied() {
        service = null
        handler = null
        Log.e(TAG, "Binder died")
    }

    override fun asBinder() = service?.asBinder()

    override fun getVersionName(): String? {
        return service?.versionName
    }

    override fun getVersionCode() = service?.versionCode ?: 0

    override fun getUid() = service?.uid ?: -1

    override fun createWindow() {
        service?.createWindow()
    }

    override fun getBuildTime(): Long {
        return service?.buildTime ?: 0
    }

    override fun getConfigJson(): String {
        return service?.configJson ?: "{}"
    }

    override fun updateConfig(newConfig: String) {
        service?.updateConfig(newConfig)
    }

    /**
     * Delivers a config update and reports whether the module binder actually
     * accepted it. ConfigStore only caches a write when this returns true, so an
     * early update before the binder is linked cannot silently reappear later.
     */
    fun updateConfigSafe(newConfig: String): Boolean {
        val current = service ?: return false
        val proxy = handler ?: return false
        current.updateConfig(newConfig)
        return !proxy.didLastCallFail()
    }

    override fun getOpenWindowCount(): Int = service?.openWindowCount ?: 0

    override fun registerOpenCountListener(iOpenCountListener: IOpenCountListener) {
        service?.registerOpenCountListener(iOpenCountListener)
    }

    override fun unregisterOpenCountListener(iOpenCountListener: IOpenCountListener) {
        service?.unregisterOpenCountListener(iOpenCountListener)
    }

    override fun currentToWindow() {
        service?.currentToWindow()
    }

    override fun resetAllWindow() {
        service?.resetAllWindow()
    }

    override fun getAppList(): List<AppInfo?>? {
        return service?.getAppList()
    }

    override fun createWindowUserspace(appInfo: AppInfo?) {
        service?.createWindowUserspace(appInfo)
    }

    val isLinked: Boolean
        get() = service != null

    override fun getAppListAsync(callback: IAppListCallback) {
        val current = service
        if (current == null) {
            // Never leave the sidebar/app-list spinner waiting forever when
            // the Xposed service is not linked yet.
            runCatching { callback.onAppListFinished() }
            return
        }
        current.getAppListAsync(callback)
    }

    override fun getAppIcon(callback: IAppIconCallback, appInfo: AppInfo) {
        service?.getAppIcon(callback, appInfo)
    }

    override fun collapseStatusBarPanel() {
        service?.collapseStatusBarPanel()
    }

    override fun getLauncherToken(): String? {
        return runCatching { service?.getLauncherToken() }.getOrNull()
    }
}
