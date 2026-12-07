package com.buildsession.betterYAMF.common

import com.buildsession.betterYAMF.common.model.Config
import com.buildsession.betterYAMF.manager.services.YAMFManagerProxy

/**
 * Single way of changing a setting.
 *
 * Screens used to keep a copy of the config parsed when they were created and
 * wrote the whole object back on every change. A screen that had been open for
 * a while could therefore undo whatever was changed somewhere else, which is
 * why the sidebar jumped back to its previous width after toggling it off and
 * on. Reading the live config first and writing only the change avoids that.
 */
object ConfigStore {

    fun read(): Config = gson.fromJson(YAMFManagerProxy.configJson, Config::class.java)

    fun update(block: (Config) -> Unit) {
        val current = read()
        block(current)
        YAMFManagerProxy.updateConfig(gson.toJson(current))
    }
}
