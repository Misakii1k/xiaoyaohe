package com.medbox.app.nativeapp.sync.lan

import com.medbox.app.nativeapp.sync.cloud.CloudCrypto
import com.medbox.app.nativeapp.sync.cloud.CloudMedicineBundle
import com.medbox.app.nativeapp.sync.cloud.CloudThreeWayMerger

// A distinct version prevents the old HLC/tombstone client from applying Room snapshots.
internal class LanInvitation private constructor(
    val host: String,
    val port: Int,
    val session: String,
    val expires: Long,
    val inventory: Boolean,
    val secret: ByteArray
) {
    val wire get() = "medbox-lan://join?v=2&host=$host&port=$port&session=$session&expires=$expires" +
        "&inventory=${if (inventory) 1 else 0}#secret=${CloudCrypto.base64UrlEncode(secret)}"

    companion object {
        const val LIFE = 120_000L
        private val pattern = Regex(
            """medbox-lan://join[?]v=2&host=([0-9.]{7,15})&port=([0-9]{4,5})&session=([A-Za-z0-9_-]{22})&expires=([0-9]{13})&inventory=([01])#secret=([A-Za-z0-9_-]{43})"""
        )
        fun create(host: String, port: Int, inventory: Boolean, now: Long = System.currentTimeMillis()): LanInvitation {
            require(LanSyncManager.isPrivateIpv4(host) && port in 1024..65535)
            return LanInvitation(host, port, LanSyncCrypto.createSessionId(), now + LIFE, inventory,
                CloudCrypto.base64UrlDecode(CloudCrypto.randomSecretBase64Url()))
        }

        fun parse(raw: String, now: Long = System.currentTimeMillis()): LanInvitation {
            val m = requireNotNull(pattern.matchEntire(raw)).groupValues
            val code = LanInvitation(m[1], m[2].toInt(), m[3], m[4].toLong(), m[5] == "1", CloudCrypto.base64UrlDecode(m[6]))
            require(code.wire == raw && code.secret.size == 32)
            require(code.host.split('.').all { it.toIntOrNull()?.toString() == it })
            require(LanSyncManager.isPrivateIpv4(code.host) && code.port in 1024..65535)
            require(code.expires > now && code.expires <= now + LIFE + 5000)
            return code
        }
    }
}

internal fun LanSyncSnapshotPayload.forTransfer(inventory: Boolean): LanSyncSnapshotPayload {
    if (inventory) return this
    return copy(
        shareInventory = false,
        inventoryLogs = emptyList(),
        meds = meds.map { it.copy(inventoryJson = null, lastPreDeductedAt = null, preDeductionJson = null, extraJson = null) },
        logs = logs.map { it.copy(inventoryOperationLogId = null, inventoryDelta = null, preDeducted = false, extraJson = null) }
    )
}

internal fun mergeLanData(local: CloudMedicineBundle, remote: CloudMedicineBundle, inventory: Boolean): CloudMedicineBundle {
    val merged = CloudThreeWayMerger.mergeBundle(null, local, remote)
    if (inventory) return merged
    val meds = local.meds.associateBy { it.id }
    val logs = local.logs.associateBy { it.id }
    return merged.copy(
        meds = merged.meds.map { med ->
            val old = meds[med.id]
            med.copy(inventoryJson = old?.inventoryJson, preDeductionJson = old?.preDeductionJson,
                lastPreDeductedAt = old?.lastPreDeductedAt, extraJson = old?.extraJson)
        },
        logs = merged.logs.map { log ->
            val old = logs[log.id]
            log.copy(inventoryOperationLogId = old?.inventoryOperationLogId, inventoryDelta = old?.inventoryDelta,
                preDeducted = old?.preDeducted ?: false, extraJson = old?.extraJson)
        },
        inventoryLogs = local.inventoryLogs
    )
}
