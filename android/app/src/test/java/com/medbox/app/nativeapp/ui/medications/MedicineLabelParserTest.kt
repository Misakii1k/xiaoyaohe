package com.medbox.app.nativeapp.ui.medications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicineLabelParserTest {
    @Test fun mixedCharactersInDosageFormsAreNormalized() {
        val parsed = MedicineLabelParser.parse("布洛芬緩释膠囊\n規格 0.3g").single()
        assertEquals("布洛芬缓释胶囊", parsed.name)
        assertEquals("0.3g", parsed.dosageText)
    }

    @Test fun boxLinesPreserveStrengthAndApprovalWithoutDose() {
        val result = MedicineLabelParser.parse(
            "【通用名称】盐酸二甲双胍缓释片\n规格：0.5g × 10片/板 × 3板\n国药准字H12345678\n每次2片，每日1次"
        ).single()
        assertEquals("盐酸二甲双胍缓释片", result.name)
        assertEquals("0.5g × 30片", result.dosageText)
        assertEquals("国药准字H12345678", result.approvalNumber)
        assertEquals(30, result.packageQuantity)
        assertNull(result.boxes)
    }

    @Test fun receiptKeepsSameNameDifferentStrengthsSeparate() {
        val results = MedicineLabelParser.parse(
            "门诊处方笺\n1. 阿托伐他汀钙片 10mg×14片 2盒\n2. 阿托伐他汀钙片 20mg × 7片 1盒\n合计 124.00"
        )
        assertEquals(listOf("阿托伐他汀钙片", "阿托伐他汀钙片"), results.map { it.name })
        assertEquals(listOf("10mg × 14片", "20mg × 7片"), results.map { it.dosageText })
        assertEquals(listOf(2, 1), results.map { it.boxes })
    }

    @Test fun numbersAndDoseInstructionsNeverBecomeStock() {
        val results = MedicineLabelParser.parse("布洛芬缓释胶囊 0.3g 每次2粒\n螺内酯片\n20mg\n10片")
        assertNull(results.first().packageQuantity)
        assertEquals("20mg × 10片", results.last().dosageText)
        assertTrue(MedicineLabelParser.parse("每次2片\n20mg\n14片\n生产批号：123456").isEmpty())
    }
}
