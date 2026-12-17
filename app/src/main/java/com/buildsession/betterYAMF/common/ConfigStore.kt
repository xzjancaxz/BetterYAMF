package com.buildsession.betterYAMF.common

import android.content.Context
import android.os.Build
import com.buildsession.betterYAMF.common.model.Config
import com.buildsession.betterYAMF.common.model.ConfigValidator
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy
import com.buildsession.betterYAMF.manager.utils.AppContext

/**
 * Single way of changing a setting.
 *
 * Reads the live config from the module, normalizes it with ConfigValidator,
 * and caches the last successfully applied copy so a cold-started overlay can
 * use it before the module binder is linked. Writes are cached only when the
 * module actually accepted them; an unavailable binder never leaves a stale
 * cached value that silently reverts later.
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

    private fun normalize(config: Config): Config {
        val densityDpi = runCatching {
            AppContext.context.resources.displayMetrics.densityDpi
        }.getOrDefault(0)
        return runCatching {
            ConfigValidator.normalize(config, densityDpi, Build.VERSION.SDK_INT)
        }.getOrDefault(config)
    }

    private fun parse(json: String?): Config? {
        if (json.isNullOrBlank() || json == "{}") return null
        return runCatching { gson.fromJson(json, Config::class.java) }
            .getOrNull()?.let { normalize(it) }
    }

    fun read(): Config {
        val remote = runCatching { YAMFManagerProxy.configJson }.getOrNull()
        parse(remote)?.let { config ->
            cache(gson.toJson(config))
            return config
        }
        val cached = runCatching { prefs()?.getString(KEY_JSON, null) }.getOrNull()
        return parse(cached) ?: normalize(Config())
    }

    /** Last successfully applied config, used by boot/restore before the binder is ready. */
    fun readCached(): Config? {
        val cached = runCatching { prefs()?.getString(KEY_JSON, null) }.getOrNull()
        return parse(cached)
    }

    /** Replaces the whole config (used by Reset). Returns whether it was accepted. */
    fun set(config: Config): Boolean {
        val normalized = normalize(config)
        val json = gson.toJson(normalized)
        val applied = YAMFManagerProxy.isLinked && YAMFManagerProxy.updateConfigSafe(json)
        if (applied) cache(json)
        return applied
    }

    fun update(block: (Config) -> Unit) {
        val current = read()
        block(current)
        set(current)
    }
}
