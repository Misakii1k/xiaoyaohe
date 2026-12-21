package com.medbox.app.nativeapp.ui.inventory

import com.medbox.app.nativeapp.domain.inventory.StockHealthStatus
import com.medbox.app.nativeapp.ui.medications.ScannedMedicine
import org.junit.Assert.*
import org.junit.Test

class RestockReviewTest {
    private val item = InventoryMedCardUi("m", "测试片", "5mg", 5.0, "片", 20.0, "盒",
        1.0, 5, null, StockHealthStatus.Low, "偏低", "", null, false)
    private val row = ScannedMedicine("测试片", "5mg", "", 20, "片", 2, "测试片 5mg 20片 2盒")

    @Test fun matchingRequiresUniqueNameAndCompatibleStrength() {
        assertEquals(item, matchStock(row, listOf(item)))
        assertNull(matchStock(row, listOf(item, item.copy(medId = "b"))))
        assertNull(matchStock(row.copy(dosageText = "10mg"), listOf(item)))
        assertNull(matchStock(row.copy(dosageText = ""), listOf(item, item.copy(dosageText = "10mg"))))
    }
    @Test fun neverAssumeAPackageWhenQuantityOrUnitIsUnclear() {
        assertEquals(40.0, scannedQuantity(row, item), 0.0)
        assertEquals(0.0, scannedQuantity(row.copy(boxes = null), item), 0.0)
        assertEquals(0.0, scannedQuantity(row.copy(unit = "袋"), item), 0.0)
        assertEquals(0.0, scannedQuantity(row.copy(packageQuantity = 12), item), 0.0)
    }
}
