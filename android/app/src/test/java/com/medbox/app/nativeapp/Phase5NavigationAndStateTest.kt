package com.medbox.app.nativeapp

import com.medbox.app.nativeapp.ui.medications.MedCategoryFilter
import com.medbox.app.nativeapp.ui.medications.MedEditViewModel
import com.medbox.app.nativeapp.ui.medications.MedSortOption
import com.medbox.app.nativeapp.ui.navigation.PrimaryDestination
import com.medbox.app.nativeapp.ui.navigation.SecondaryRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase5NavigationAndStateTest {

    @Test
    fun primaryDestinationsMatchParityContractExactly() {
        val routes = PrimaryDestination.entries.map { it.route }
        val labels = PrimaryDestination.entries.map { it.label }
        assertEquals(listOf("today", "meds", "scan", "inventory", "settings"), routes)
        assertEquals(listOf("今日", "药品", "分药", "库存", "我的"), labels)
    }

    @Test
    fun secondaryRouteBuildersProduceExpectedPatterns() {
        assertEquals("meds/edit/med_123", SecondaryRoutes.medEdit("med_123"))
        assertTrue(SecondaryRoutes.MED_EDIT_PATTERN.contains("{medId}"))
        assertEquals("assistant", SecondaryRoutes.ASSISTANT)
        assertEquals("history", SecondaryRoutes.HISTORY)
        assertEquals("migration", SecondaryRoutes.MIGRATION)
    }

    @Test
    fun medEditUnitsAndFiltersCoverExpectedChineseMedicalUnits() {
        assertTrue(MedEditViewModel.DOSE_UNITS.containsAll(listOf("片", "粒", "袋", "支", "ml", "mg")))
        assertTrue(MedEditViewModel.PACKAGE_UNITS.containsAll(listOf("盒", "瓶", "板", "袋", "支")))
        assertEquals(4, MedCategoryFilter.entries.size)
        assertEquals(4, MedSortOption.entries.size)
    }
}
