package com.medbox.app.nativeapp.ui.theme

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medbox.app.nativeapp.data.preferences.ThemeAccent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MedboxDesignTokensTest {

    @Test
    fun manualAccentsKeepThemedControlsReadableInBothModes() {
        for (dark in listOf(false, true)) {
            val schemes = ThemeAccent.entries.map { accentScheme(it, dark) }
            assertEquals(ThemeAccent.entries.size, schemes.map { it.primary }.distinct().size)
            for (scheme in schemes) with(scheme) {
                assertTrue(contrastRatio(primary, onPrimary) >= 4.5)
                assertTrue(contrastRatio(primaryContainer, onPrimaryContainer) >= 4.5)
                assertTrue(contrastRatio(secondaryContainer, onSecondaryContainer) >= 4.5)
                assertTrue(contrastRatio(surfaceContainer, onSurfaceVariant) >= 4.5)
            }
        }
    }

    @Test
    fun lightAndDarkBrandColorPairsMeetWcagAaContrast() {
        assertTrue(
            "Light primary/onPrimary contrast must be >= 4.5",
            contrastRatio(MedboxLightColorScheme.onPrimary, MedboxLightColorScheme.primary) >= 4.5
        )
        assertTrue(
            "Light primaryContainer/onPrimaryContainer contrast must be >= 4.5",
            contrastRatio(MedboxLightColorScheme.onPrimaryContainer, MedboxLightColorScheme.primaryContainer) >= 4.5
        )
        assertTrue(
            "Light surface/onSurface contrast must be >= 4.5",
            contrastRatio(MedboxLightColorScheme.onSurface, MedboxLightColorScheme.surface) >= 4.5
        )
        assertTrue(
            "Light surfaceContainer/onSurfaceVariant contrast must be >= 4.5",
            contrastRatio(MedboxLightColorScheme.onSurfaceVariant, MedboxLightColorScheme.surfaceContainer) >= 4.5
        )
        assertTrue(
            "Dark primary/onPrimary contrast must be >= 4.5",
            contrastRatio(MedboxDarkColorScheme.onPrimary, MedboxDarkColorScheme.primary) >= 4.5
        )
        assertTrue(
            "Dark primaryContainer/onPrimaryContainer contrast must be >= 4.5",
            contrastRatio(MedboxDarkColorScheme.onPrimaryContainer, MedboxDarkColorScheme.primaryContainer) >= 4.5
        )
        assertTrue(
            "Dark surface/onSurface contrast must be >= 4.5",
            contrastRatio(MedboxDarkColorScheme.onSurface, MedboxDarkColorScheme.surface) >= 4.5
        )
        assertTrue(
            "Dark surfaceContainer/onSurfaceVariant contrast must be >= 4.5",
            contrastRatio(MedboxDarkColorScheme.onSurfaceVariant, MedboxDarkColorScheme.surfaceContainer) >= 4.5
        )
    }

    @Test
    fun semanticTonesAndSlotAccentsMeetContrastAndOpaqueSurfaceRules() {
        listOf(MedboxLightExtendedColors, MedboxDarkExtendedColors).forEachIndexed { idx, ext ->
            val mode = if (idx == 0) "light" else "dark"
            val tones = listOf("ok" to ext.ok, "warn" to ext.warn, "danger" to ext.danger, "info" to ext.info)
            tones.forEach { (name, tone) ->
                assertEquals("$mode $name bg must be opaque solid surface", 1f, tone.bg.alpha, 0.001f)
                assertTrue(
                    "$mode $name contrast must be >= 4.5",
                    contrastRatio(tone.fg, tone.bg) >= 4.5
                )
            }
            val slots = listOf(
                "morning" to ext.morning,
                "noon" to ext.noon,
                "evening" to ext.evening,
                "bedtime" to ext.bedtime
            )
            slots.forEach { (name, accent) ->
                assertEquals("$mode slot $name bg must be opaque solid surface", 1f, accent.bg.alpha, 0.001f)
                assertTrue(
                    "$mode slot $name contrast must be >= 4.5",
                    contrastRatio(accent.fg, accent.bg) >= 4.5
                )
            }
            // Status danger color must stay distinct from brand primary
            val primary = if (idx == 0) MedboxLightColorScheme.primary else MedboxDarkColorScheme.primary
            assertNotEquals(primary, ext.danger.fg)
            assertNotEquals(primary, ext.warn.fg)
        }
    }

    @Test
    fun typographySeparatesCompactCaptionsFromBodyAndCareMode() {
        val standard = medboxTypography(careMode = false)
        val care = medboxTypography(careMode = true)

        val primarySizes = listOf(
            standard.displayLarge.fontSize,
            standard.headlineLarge.fontSize,
            standard.headlineMedium.fontSize,
            standard.titleLarge.fontSize,
            standard.titleMedium.fontSize,
            standard.titleSmall.fontSize,
            standard.bodyLarge.fontSize,
            standard.bodyMedium.fontSize,
            standard.labelLarge.fontSize
        )
        primarySizes.forEach { size ->
            assertTrue("Font size $size must be >= 14.sp", size >= 14.sp)
        }
        assertEquals(24.sp, standard.headlineLarge.fontSize)
        assertEquals(16.sp, standard.titleMedium.fontSize)
        assertEquals(14.sp, standard.bodyMedium.fontSize)
        assertEquals(13.sp, standard.bodySmall.fontSize)
        assertEquals(12.sp, standard.labelMedium.fontSize)
        assertEquals(12.sp, standard.labelSmall.fontSize)
        assertTrue(care.labelSmall.fontSize >= 17.sp)
        assertTrue("Care mode bodyLarge must scale up", care.bodyLarge.fontSize > standard.bodyLarge.fontSize)
        assertTrue("Care mode labelMedium must scale up", care.labelMedium.fontSize > standard.labelMedium.fontSize)
        assertEquals("tnum", standard.displayLarge.fontFeatureSettings)
        assertEquals("tnum", standard.headlineLarge.fontFeatureSettings)
        assertEquals("tnum", standard.labelLarge.fontFeatureSettings)
    }

    @Test
    fun touchTargetsAndShapeScaleMatchDesignSpec() {
        assertEquals(48.dp, MedboxTouchTargets.Standard)
        assertTrue(MedboxTouchTargets.CareMode >= 52.dp)
        assertEquals(4.dp, MedboxShapeRadii.ExtraSmall)
        assertEquals(8.dp, MedboxShapeRadii.Small)
        assertEquals(12.dp, MedboxShapeRadii.Medium)
        assertEquals(16.dp, MedboxShapeRadii.Large)
        assertEquals(28.dp, MedboxShapeRadii.ExtraLarge)
    }
}
