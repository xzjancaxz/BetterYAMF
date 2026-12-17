package com.buildsession.betterYAMF.common.model

import android.hardware.display.DisplayManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigValidatorTest {
    private val publicFlag = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC

    @Test
    fun emptyFileUsesDefaultsWithoutLegacyInversion() {
        val result = ConfigValidator.loadAndMigrate("", 400, 34)
        assertEquals(0, result.config.surfaceView)
        assertEquals(2, result.config.schemaVersion)
        assertFalse(result.needsWrite)
        assertFalse(result.migratedLegacy)
    }

    @Test
    fun legacyWithoutSchemaInvertsSurfaceOnlyWhenPresent() {
        val raw = """{"surfaceView":0,"flags":0,"reduceDPI":100}"""
        val result = ConfigValidator.loadAndMigrate(raw, 400, 34)
        assertEquals(1, result.config.surfaceView)
        assertEquals(2, result.config.schemaVersion)
        assertTrue(result.config.flags and publicFlag != 0)
        assertTrue(result.needsWrite)
        assertTrue(result.migratedLegacy)

        val rawWithoutSurface = """{"flags":0,"reduceDPI":100}"""
        val result2 = ConfigValidator.loadAndMigrate(rawWithoutSurface, 400, 34)
        assertEquals(0, result2.config.surfaceView)
        assertTrue(result2.migratedLegacy)
    }

    @Test
    fun schemaOneKeepsSurfaceAndAddsPublicFlag() {
        val raw = """{"schemaVersion":1,"surfaceView":0,"flags":0}"""
        val result = ConfigValidator.loadAndMigrate(raw, 400, 34)
        assertEquals(0, result.config.surfaceView)
        assertEquals(2, result.config.schemaVersion)
        assertTrue(result.config.flags and publicFlag != 0)
        assertTrue(result.needsWrite)
    }

    @Test
    fun schemaTwoIsPreservedAndOutOfRangeValuesClamped() {
        val raw = """{"schemaVersion":2,"windowMode":7,"surfaceView":9,"dropCorner":9,"gestureUpPercent":200,"gestureSidePercent":0,"windowRoundedCorner":99,"sidebarWidth":99,"sidebarBarHeight":1,"sidebarTransparency":150,"sidebarOpenMode":9,"defaultWindowWidth":99999,"defaultWindowHeight":1,"animationSpeed":333}"""
        val result = ConfigValidator.loadAndMigrate(raw, 400, 34)
        assertEquals(1, result.config.windowMode)
        assertEquals(1, result.config.surfaceView)
        assertEquals(3, result.config.dropCorner)
        assertEquals(50, result.config.gestureUpPercent)
        assertEquals(10, result.config.gestureSidePercent)
        assertEquals(50, result.config.windowRoundedCorner)
        assertEquals(16, result.config.sidebarWidth)
        assertEquals(40, result.config.sidebarBarHeight)
        assertEquals(100, result.config.sidebarTransparency)
        assertEquals(0, result.config.sidebarOpenMode)
        assertEquals(4000, result.config.defaultWindowWidth)
        assertEquals(100, result.config.defaultWindowHeight)
        assertEquals(300f, result.config.animationSpeed)
        assertTrue(result.needsWrite)
    }

    @Test
    fun reduceDpiCannotGoNegativeAtLowDensity() {
        val low = ConfigValidator.normalize(Config(reduceDPI = 500), 60, 34)
        assertEquals(0, low.reduceDPI)
        val normal = ConfigValidator.normalize(Config(reduceDPI = 999), 400, 34)
        assertEquals(328, normal.reduceDPI)
    }

    @Test
    fun api37ForcesLegacyWindowMode() {
        val result = ConfigValidator.normalize(Config(windowMode = 1), 400, 37)
        assertEquals(0, result.windowMode)
    }

    @Test
    fun corruptOrNullValuesFallBackSafely() {
        val corrupt = ConfigValidator.loadAndMigrate("{not json", 400, 34)
        assertEquals(ConfigValidator.normalize(Config(), 400, 34), corrupt.config)
        val raw = """{"schemaVersion":2,"hookLauncher":null,"favApps":null}"""
        val nulls = ConfigValidator.loadAndMigrate(raw, 400, 34)
        assertTrue(nulls.config.hookLauncher.hookRecents)
        assertTrue(nulls.config.favApps.isEmpty())
    }
}
