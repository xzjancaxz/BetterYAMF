package com.buildsession.betterYAMF.xposed.services

import android.app.ActivityManagerHidden
import android.content.AttributionSource
import android.content.pm.IPackageManager
import android.os.Binder
import android.os.Bundle
import android.os.ServiceManager
import com.buildsession.betterYAMF.BuildConfig
import com.buildsession.betterYAMF.xposed.utils.log
import rikka.hidden.compat.ActivityManagerApis
import rikka.hidden.compat.adapter.UidObserverAdapter
import java.util.concurrent.atomic.AtomicBoolean

object UserService {
    const val TAG = "reYAMFUserService"
    const val PROVIDER_AUTHORITY = "com.buildsession.betterYAMF.ServiceProvider"
    private const val RETRY_ATTEMPTS = 10
    private const val RETRY_DELAY_MS = 500L

    private var appUid = -1
    private val retrying = AtomicBoolean(false)

    private val uidObserver = object : UidObserverAdapter() {
        override fun onUidActive(uid: Int) {
            if (uid != appUid) return
            // The app process can become active before its provider is ready.
            // Retry on a daemon thread with backoff instead of giving up after
            // one failed getContentProviderExternal/call.
            if (!retrying.compareAndSet(false, true)) return
            val thread = Thread({
                try {
                    for (attempt in 0 until RETRY_ATTEMPTS) {
                        if (sendBinderOnce()) {
                            // log(TAG, "Send binder to app")
                            return@Thread
                        }
                        if (attempt + 1 < RETRY_ATTEMPTS) {
                            runCatching { Thread.sleep(RETRY_DELAY_MS) }
                        }
                    }
                    log(TAG, "Failed to send binder to app after $RETRY_ATTEMPTS attempts")
                } finally {
                    retrying.set(false)
                }
            }, "yamf-provider-link")
            thread.isDaemon = true
            thread.start()
        }
    }

    private fun sendBinderOnce(): Boolean {
        val token = Binder()
        return try {
            val provider = ActivityManagerApis.getContentProviderExternal(
                PROVIDER_AUTHORITY,
                0,
                token,
                null
            )
            if (provider == null) {
                log(TAG, "Failed to get content provider")
                return false
            }
            val extras = Bundle()
            extras.putBinder("binder", YAMFManager)
            val attr = AttributionSource.Builder(1000).setPackageName("android").build()
            val reply = provider.call(attr, PROVIDER_AUTHORITY, "", null, extras)
            if (reply == null) {
                log(TAG, "Failed to send binder to app")
                return false
            }
            true
        } catch (e: Throwable) {
            log(TAG, "Failed to send binder to app", e)
            false
        } finally {
            runCatching {
                ActivityManagerApis.removeContentProviderExternal(PROVIDER_AUTHORITY, token)
            }
        }
    }

    fun register(pms: IPackageManager) {
        appUid = pms.getPackageUid(BuildConfig.APPLICATION_ID, 0L, 0)
        waitSystemService("activity")
        ActivityManagerApis.registerUidObserver(
            uidObserver,
            ActivityManagerHidden.UID_OBSERVER_ACTIVE,
            ActivityManagerHidden.PROCESS_STATE_UNKNOWN,
            null
        )
    }

    private fun waitSystemService(name: String) {
        while (ServiceManager.getService(name) == null) {
            Thread.sleep(1000)
        }
    }
}
