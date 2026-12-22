package com.medbox.app.nativeapp.data.repository

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure Kotlin parity port of stock rounding & dose-unit compatibility rules
 * from `src/features/inventory.ts` (`areDoseUnitsCompatible`, `roundStock`, `isMedicationExpiredOn`).
 */
object InventoryUnitRules {

    private val COUNT_UNIT_FAMILY = setOf("片", "粒", "颗", "丸")
    private val CONTAINER_UNITS = setOf("盒", "瓶", "板", "袋", "支", "罐", "桶", "管")

    fun roundStock(value: Double): Double {
        if (!value.isFinite()) return 0.0
        val rounded = (value * 1000.0).roundToLong() / 1000.0
        return if (abs(rounded) < 1e-9) 0.0 else rounded
    }

    fun normalizeUnit(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return when (trimmed.lowercase()) {
            "ml", "毫升" -> "ml"
            "mg", "毫克" -> "mg"
            "g", "克" -> "g"
            "mcg", "μg", "ug", "微克" -> "mcg"
            else -> trimmed
        }
    }

    /**
     * Rules:
     * - `片 / 粒 / 颗 / 丸` belong to the same countable family and are mutually compatible.
     * - Volume/mass synonyms normalize (`毫升↔ml`, `毫克↔mg`, `克↔g`, `微克/μg/ug↔mcg`).
     * - Container units (`盒/瓶/板/袋/支/罐/桶/管`) require exact literal equality and never cross-convert.
     */
    fun areDoseUnitsCompatible(doseUnit: String?, inventoryUnit: String?): Boolean {
        val a = normalizeUnit(doseUnit)
        val b = normalizeUnit(inventoryUnit)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        if (a in CONTAINER_UNITS || b in CONTAINER_UNITS) return false
        return a in COUNT_UNIT_FAMILY && b in COUNT_UNIT_FAMILY
    }

    /**
     * Expiry semantics from `src/domain/medicationSchedule.ts`:
     * a medication remains valid throughout its expiry local date and expires the next day.
     */
    fun isExpiredOn(expiryLocalDate: String?, localDate: String): Boolean {
        val expiry = expiryLocalDate?.trim().orEmpty()
        if (expiry.length != 10) return false
        return expiry < localDate
    }

    fun isSameStock(a: Double, b: Double): Boolean = abs(roundStock(a) - roundStock(b)) < 1e-6
}
