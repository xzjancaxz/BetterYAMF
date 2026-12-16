package com.buildsession.betterYAMF.common

import android.content.Context
import com.buildsession.betterYAMF.common.model.Config
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy
import com.buildsession.betterYAMF.manager.utils.AppContext

/**
 * Single way of changing a setting.
 *
 * Screens used to keep a copy of the config parsed when they were created and
 * wrote the whole object back on every change. A screen that had been open for
 * a while could therefore undo whatever was changed somewhere else, which is
 * why the sidebar jumped back to its previous width after toggling it off and
 * on. Reading the live config first and writing only the change avoids that.
 *
 * The last valid live config is also cached locally: an overlay/service can be
 * created a few milliseconds before the module binder is linked, and parsing
 * the proxy's "{}" placeholder as a default Config made the bar jump to the
 * default position. The cache only bridges that gap; the module remains the
 * source of truth whenever it is reachable.
 */
object ConfigStore {
    private const val PREFS_NAME = "yamf_config_cache"
    private const val KEY_JSON = "config_json"

    private fun prefs() = runCatching {
        AppContext.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }.getOrNull()

    private fun cache(json: String) {
        runCatching { prefs()?.edit()?.putString(KEY_JSON, json)?.apply() }
    }

    fun read(): Config {
        val remote = YAMFManagerProxy.configJson
        if (!remote.isNullOrBlank() && remote != "{}") {
            runCatching { gson.fromJson(remote, Config::class.java) }.getOrNull()?.let { cfg ->
                cache(remote)
                return cfg
            }
        }
        val cached = runCatching { prefs()?.getString(KEY_JSON, null) }.getOrNull()
        if (!cached.isNullOrBlank()) {
            runCatching { gson.fromJson(cached, Config::class.java) }.getOrNull()?.let { cfg ->
                return cfg
            }
        }
        return Config()
    }

    fun update(block: (Config) -> Unit) {
        val current = read()
        block(current)
        val json = gson.toJson(current)
        YAMFManagerProxy.updateConfig(json)
        cache(json)
    }
}
