package com.buildsession.betterYAMF.common.model

import android.hardware.display.DisplayManager
import com.buildsession.betterYAMF.common.gson
import com.google.gson.JsonParser
import kotlin.math.roundToInt

/**
 * Single source of truth for config normalization and legacy migration.
 *
 * Used by system_server when loading the file at boot and when accepting
 * updateConfig() from the app, so hand-edited/corrupt configs can never reach
 * window/gesture code with out-of-range values.
 */
object ConfigValidator {
    const val CURRENT_SCHEMA_VERSION = 2

    private const val MAX_FLAGS = (1 shl 14) - 1

    data class MigrationResult(
        val config: Config,
        val needsWrite: Boolean,
        val migratedLegacy: Boolean
    )

    fun normalize(input: Config, densityDpi: Int, sdkInt: Int): Config {
        val maxReduceDpi = if (densityDpi > 72) densityDpi - 72 else 100_000
        val hook = runCatching { input.hookLauncher }.getOrNull() ?: Config.HookLauncher()
        val favApps = runCatching { input.favApps }.getOrNull()
            ?.filterNotNull()
            ?.take(200)
            ?.toMutableList()
            ?: mutableListOf()
        val rawAnimation = runCatching { input.animationSpeed }.getOrDefault(5100f)
        val animationSpeed = if (rawAnimation.isFinite()) {
            ((rawAnimation.coerceIn(0f, 5100f) / 100f).roundToInt() * 100).toFloat()
                .coerceIn(0f, 5100f)
        } else {
            5100f
        }
        return Config(
            schemaVersion = runCatching { input.schemaVersion }
                .getOrDefault(CURRENT_SCHEMA_VERSION)
                .coerceIn(CURRENT_SCHEMA_VERSION, 99),
            reduceDPI = runCatching { input.reduceDPI }.getOrDefault(100)
                .coerceIn(0, maxReduceDpi),
            flags = runCatching { input.flags }.getOrDefault(1669) and MAX_FLAGS,
            coloredController = runCatching { input.coloredController }.getOrDefault(true),
            windowfy = runCatching { input.windowfy }.getOrDefault(2).coerceIn(0, 2),
            surfaceView = runCatching { input.surfaceView }.getOrDefault(0).coerceIn(0, 1),
            windowMode = if (sdkInt >= 37) 0 else
                runCatching { input.windowMode }.getOrDefault(0).coerceIn(0, 1),
            showImeInWindow = runCatching { input.showImeInWindow }.getOrDefault(false),
            defaultWindowWidth = runCatching { input.defaultWindowWidth }.getOrDefault(300)
                .coerceIn(100, 4000),
            defaultWindowHeight = runCatching { input.defaultWindowHeight }.getOrDefault(400)
                .coerceIn(100, 4000),
            hookLauncher = Config.HookLauncher(
                hookRecents = runCatching { hook.hookRecents }.getOrDefault(true),
                hookTaskbar = runCatching { hook.hookTaskbar }.getOrDefault(false),
                hookPopup = runCatching { hook.hookPopup }.getOrDefault(false),
                hookTransientTaskbar = runCatching { hook.hookTransientTaskbar }
                    .getOrDefault(false)
            ),
            sidebarOnRight = runCatching { input.sidebarOnRight }.getOrDefault(true),
            portraitY = runCatching { input.portraitY }.getOrDefault(842)
                .coerceIn(0, 20_000),
            landscapeY = runCatching { input.landscapeY }.getOrDefault(81)
                .coerceIn(0, 20_000),
            favApps = favApps,
            launchSideBarAtBoot = runCatching { input.launchSideBarAtBoot }.getOrDefault(true),
            enableSidebar = runCatching { input.enableSidebar }.getOrDefault(true),
            sidebarTransparency = runCatching { input.sidebarTransparency }.getOrDefault(40)
                .coerceIn(0, 100),
            sidebarWidth = runCatching { input.sidebarWidth }.getOrDefault(5)
                .coerceIn(1, 32),
            sidebarBarHeight = runCatching { input.sidebarBarHeight }.getOrDefault(50)
                .coerceIn(40, 200),
            sidebarOpenMode = if (runCatching { input.sidebarOpenMode }.getOrDefault(1) == 1) 1 else 0,
            windowRoundedCorner = runCatching { input.windowRoundedCorner }.getOrDefault(10)
                .coerceIn(0, 50),
            dropCorner = runCatching { input.dropCorner }.getOrDefault(2).coerceIn(0, 3),
            gestureUpPercent = runCatching { input.gestureUpPercent }.getOrDefault(15)
                .coerceIn(1, 100),
            gestureSidePercent = runCatching { input.gestureSidePercent }.getOrDefault(30)
                .coerceIn(1, 100),
            animationSpeed = animationSpeed,
            forcePreventRelaunch = runCatching { input.forcePreventRelaunch }.getOrDefault(true)
        )
    }

    /**
     * Parses the raw file contents and applies legacy migrations exactly once.
     * - empty/corrupt file -> normalized defaults (no legacy inversion)
     * - JSON without schemaVersion and with surfaceView -> invert legacy mapping
     *   (old 0/1 semantics were swapped), add PUBLIC flag, schema=2
     * - schemaVersion < 2 -> already migrated mapping; only add PUBLIC/schema=2
     * - schemaVersion >= 2 -> preserve values; only clamp invalid ranges
     */
    fun loadAndMigrate(
        rawConfig: String?,
        densityDpi: Int,
        sdkInt: Int
    ): MigrationResult {
        val defaults = normalize(Config(), densityDpi, sdkInt)
        if (rawConfig.isNullOrBlank()) {
            return MigrationResult(defaults, needsWrite = false, migratedLegacy = false)
        }
        val jsonObject = runCatching {
            JsonParser.parseString(rawConfig).asJsonObject
        }.getOrNull() ?: return MigrationResult(defaults, false, false)
        val parsed = runCatching {
            gson.fromJson(jsonObject, Config::class.java)
        }.getOrNull() ?: return MigrationResult(defaults, false, false)

        val hadSchemaVersion = jsonObject.has("schemaVersion")
        val rawVersion = if (hadSchemaVersion) {
            runCatching { jsonObject.get("schemaVersion").asInt }.getOrDefault(0)
        } else {
            0
        }
        var migratedLegacy = false
        if (!hadSchemaVersion) {
            if (jsonObject.has("surfaceView")) {
                parsed.surfaceView = when (parsed.surfaceView) {
                    0 -> 1
                    1 -> 0
                    else -> 0
                }
                migratedLegacy = true
            }
            parsed.flags = parsed.flags or DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
            parsed.schemaVersion = CURRENT_SCHEMA_VERSION
            migratedLegacy = true
        } else if (rawVersion < CURRENT_SCHEMA_VERSION) {
            // schema 1 already ran the legacy surface inversion on a previous boot.
            parsed.flags = parsed.flags or DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
            parsed.schemaVersion = CURRENT_SCHEMA_VERSION
            migratedLegacy = true
        }
        val normalized = normalize(parsed, densityDpi, sdkInt)
        val changed = migratedLegacy || normalized != parsed
        return MigrationResult(normalized, needsWrite = changed, migratedLegacy = migratedLegacy)
    }
}
