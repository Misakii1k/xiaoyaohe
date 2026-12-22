package com.medbox.app.nativeapp.ai

import com.medbox.app.nativeapp.data.entity.MedicationEntity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MedicineImportPreviewTest {
    @Test fun normalizedDuplicatesCannotReplaceAnExistingMedicine() {
        val meds = listOf(MedicationEntity("a", "示例片", "5 mg × 14片", createdAt = 1, updatedAt = 1))
        val args = JSONObject("""{"medications":[
            {"name":"示例片","dosageText":"5mg*14片"},
            {"name":"示例片","dosageText":"10mg×14片"},
            {"name":"示例片","dosageText":"10mg×14片"},
            {"name":"示例片"},
            {"name":"另一种药"}
        ]}""")
        val rows = previewMedicineImport(args, meds)
        assertEquals("药箱已有", rows[0].conflict)
        assertNull(rows[1].conflict)
        assertTrue(rows[1].differentStrength)
        assertEquals("清单重复", rows[2].conflict)
        assertNotNull(rows[3].conflict)
        assertNull(rows[4].dose)
        assertNull(rows[4].remaining)
        assertTrue(rows[4].slots.isEmpty())
        val selected = selectMedicineImports(args, setOf(4, 1))
        assertEquals(listOf("示例片", "另一种药"), previewMedicineImport(selected, meds).map { it.name })
    }

    @Test fun malformedItemsNeverAcquireDefaults() {
        val args = JSONObject("""{"medications":[
            {"name":"甲","slots":["morning"]},
            {"name":"乙","remaining":2},
            {"name":"丙","doseQuantity":"NaN"},
            {"name":"丁","slots":["unknown"]},
            {"name":"戊","doseQuantity":0.5,"doseUnit":"片","slots":["evening"]}
        ]}""")
        val rows = previewMedicineImport(args, emptyList())
        assertTrue(rows.take(4).all { it.conflict != null && it.details.isNotEmpty() })
        assertEquals("每次0.5片 · 晚", rows.last().details)
        val spec = AssistantToolRegistry.ALL_31_TOOL_SPECS.single { it.name == "batch_import_medications" }
        assertTrue(JSONObject(spec.parametersSchemaJson).getJSONObject("properties").has("medications"))
        assertEquals(ToolRiskLevel.HighWrite, spec.risk)
    }
}
