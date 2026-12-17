package com.buildsession.betterYAMF.manager.providers

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.os.SharedMemory
import android.provider.MediaStore
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy

class ServiceProvider: ContentProvider() {
    override fun onCreate() = false

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ) = null

    override fun getType(uri: Uri) = null

    override fun insert(uri: Uri, values: ContentValues?) = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ) = 0

    private fun closeSharedMemory(extras: Bundle?) {
        if (extras == null) return
        runCatching {
            extras.getParcelable<SharedMemory>("shared")?.close()
        }
    }

    private fun isAllowedLauncherCaller(callingUid: Int): Boolean {
        val ctx = context ?: return false
        val packages = runCatching { ctx.packageManager.getPackagesForUid(callingUid) }
            .getOrNull() ?: return false
        val allowed = setOf(
            "com.motorola.launcher3",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher"
        )
        if (callingPackage !in allowed) return false
        return packages.any { it in allowed }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callingUid = Binder.getCallingUid()
        if (method == "launcher_link") {
            // Only the per-boot token is returned. The raw YAMFManager binder is
            // deliberately not exposed here: HookLauncher never needs it, and
            // handing it to a launcher would bypass the HMAC/nonce bridge.
            if (!isAllowedLauncherCaller(callingUid)) {
                closeSharedMemory(extras)
                return null
            }
            val token = YAMFManagerProxy.getLauncherToken()
            closeSharedMemory(extras)
            if (token == null) return null
            return Bundle().apply { putString("token", token) }
        }
        if (callingUid != Process.SYSTEM_UID) {
            closeSharedMemory(extras)
            return null
        }
        if (callingPackage != "android" || extras == null) {
            closeSharedMemory(extras)
            return null
        }
        if (method == "save_screenshot") {
            val shared = extras.getParcelable<SharedMemory>("shared")
            if (shared == null) {
                return Bundle().apply { putBoolean("saved", false) }
            }
            val rawName = extras.getString("name") ?: "YAMF.png"
            val name = if (rawName.matches(Regex("^YAMF_[0-9_]{8,40}\\.png$"))) {
                rawName
            } else {
                "YAMF.png"
            }
            val saved = runCatching {
                val size = shared.size
                if (size <= 0 || size > 64 * 1024 * 1024) {
                    false
                } else {
                    val bytes = ByteArray(size)
                    shared.mapReadOnly().get(bytes)
                    saveScreenshotBytes(name, bytes)
                }
            }.getOrElse { false }
            runCatching { shared.close() }
            return Bundle().apply { putBoolean("saved", saved) }
        }
        val binder = extras.getBinder("binder") ?: return null
        YAMFManagerProxy.linkService(binder)
        return Bundle()
    }

    private fun saveScreenshotBytes(name: String, bytes: ByteArray): Boolean {
        val resolver = context?.contentResolver ?: return false
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/YAMF"
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { out -> out.write(bytes) }
                ?: throw IllegalStateException("No output stream")
            val done = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            true
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            false
        }
    }
}
