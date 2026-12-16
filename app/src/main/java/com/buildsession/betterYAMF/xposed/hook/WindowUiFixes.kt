package com.buildsession.betterYAMF.xposed.hook

/**
 * Legacy surface backend migration now lives in ConfigValidator.loadAndMigrate
 * (single owner) so a clean install is not mistakenly mapped and schema 1
 * configs are not inverted twice. This object is kept as a safe no-op for
 * HookSystem's optional initialization call.
 */
object WindowUiFixes {
    fun init() {
        // No runtime hooks are needed here anymore.
    }
}
