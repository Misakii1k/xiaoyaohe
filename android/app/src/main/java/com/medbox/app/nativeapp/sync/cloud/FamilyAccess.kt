package com.medbox.app.nativeapp.sync.cloud

import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository as Stock
import com.medbox.app.nativeapp.data.repository.InventoryUnitRules
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine as Schedule
import com.medbox.app.nativeapp.domain.schedule.MedicationOccurrence
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal data class Relative(
    val family: String, val name: String, val uid: String, val username: String, val scope: String,
    val publicKey: String, val rights: Int, val mine: Int, val isOwner: Boolean
) {
    val mayAssist get() = rights and 2 != 0
    val canRequest get() = mine and 2 != 0
    val title get() = "$name · $username"
}

@Serializable
internal data class FamilyDose(
    val id: String, val time: String, val due: Long, val dose: String = "", val state: String
) {
    val status get() = when (state) { "taken" -> "已服"; "skipped" -> "跳过"; else -> "未确认" }
}
@Serializable
internal data class FamilyMed(
    val name: String, val dose: String, val stock: String, val low: Boolean, val expiry: String,
    val items: List<FamilyDose>
)
@Serializable
internal data class FamilyCard(val day: String, val meds: List<FamilyMed>)
internal data class FamilyRequest(val peer: Relative, val seq: Long, val label: String, val dose: MedicationOccurrence)
internal data class FamilyRoster(
    val peers: List<Relative> = emptyList(), val invitations: List<Relative> = emptyList(),
    val pending: List<FamilyRequest> = emptyList()
)

private fun JSONArray.rows() = List(length()) { getJSONObject(it) }

internal fun parseMembers(me: String, members: JSONArray): List<Relative> {
    val all = members.rows()
    val own = all.filter { it.getString("uid") == me }.associateBy { it.getString("family") }
    return all.mapNotNull { row ->
        val family = row.getString("family")
        val mine = own[family] ?: return@mapNotNull null
        Relative(family, row.getString("name"), row.getString("uid"), row.getString("username"),
            row.getString("scope"), row.getString("publicKey"), row.getInt("rights"),
            mine.getInt("rights"), mine.getString("owner") == me)
    }
}

internal class FamilyAccess(private val app: NativeAppContainer) {
    private val client = app.cloudSyncClient
    private val me by lazy { checkNotNull(client.getStoredSession()) }
    private suspend fun verify() {
        check(me.id.isNotBlank() && me == client.getStoredSession() &&
            me.id == app.preferencesStore.snapshot().cloudOwnerId) { "账号已变更" }
    }
    private suspend fun call(path: String, body: JSONObject = JSONObject()): JSONObject {
        verify()
        return client.postJson("/family/$path", body, me.token).also { verify() }
    }
    private fun target(peer: Relative) = JSONObject().put("family", peer.family).put("recipient", peer.uid)
    private suspend fun members(): List<Relative> {
        val result = call("list")
        return parseMembers(me.id, result.getJSONArray("members"))
    }
    private suspend fun authorize(peer: Relative) {
        check(peer in members()) { "授权已变更" }
    }
    private fun key(peer: Relative) = CloudCrypto.deriveEcdhSharedKeyBase64Url(peer.publicKey, me.privateKey)
    private fun decode(peer: Relative, kind: String, post: JSONObject): String {
        check(post.getString("kind") == kind && post.getString("sender") == peer.uid &&
            post.getString("family") == peer.family)
        return CloudCrypto.openFamilyPayload(key(peer), peer.family, peer.uid, me.id, kind, post.getString("body"))
    }
    private suspend fun send(peer: Relative, kind: String, text: String) {
        authorize(peer)
        val sealed = CloudCrypto.sealFamilyPayload(key(peer), peer.family, me.id, peer.uid, kind, text)
        call("send", target(peer).put("scope", peer.scope).put("kind", kind).put("body", sealed))
    }

    suspend fun create(name: String): String {
        call("create", JSONObject().put("name", name))
        return "已创建"
    }
    suspend fun join(code: String): String {
        call("join", JSONObject().put("code", code.removePrefix("xyh-register:")))
        return "已加入"
    }
    suspend fun invite(peer: Relative): String {
        authorize(peer)
        return call("invite", JSONObject().put("family", peer.family)).getString("invite")
    }
    suspend fun grant(peer: Relative): String {
        authorize(peer)
        check(peer.isOwner && peer.uid != me.id)
        call("grant", target(peer).put("rights", peer.rights xor 2))
        return "已更新授权"
    }
    suspend fun unshare(peer: Relative): String {
        authorize(peer)
        call("unshare", target(peer))
        return "已停止分享"
    }
    suspend fun view(peer: Relative): FamilyCard? {
        authorize(peer)
        val post = call("view", target(peer)).optJSONObject("post") ?: return null
        return MedboxJson.decodeFromString<FamilyCard>(decode(peer, "share", post))
    }
    suspend fun request(peer: Relative, occurrence: String): String {
        check(peer.canRequest)
        val latest = checkNotNull(view(peer))
        check(latest.day == LocalDate.now().toString() &&
            latest.meds.flatMap { it.items }.any { it.id == occurrence && it.state == "pending" })
        send(peer, "taken", JSONObject().put("text", "请确认是否已服").put("occurrence", occurrence).toString())
        return "等待本人确认"
    }

    private suspend fun today(): Pair<FamilyCard, Map<String, MedicationOccurrence>> {
        verify()
        val day = LocalDate.now().toString()
        val db = app.database
        val meds = db.medicationDao().listActive()
        val revisions = Schedule.resolveEffectiveRevisions(
            meds, db.reminderRuleDao().listActive(), db.scheduleRevisionDao().listAll(), day
        )
        val doses = Schedule.generateOccurrences(revisions, day, day)
        val bounds = Schedule.localDayBounds(day)
        val logs = db.intakeLogDao().listByDueRange(bounds.first, bounds.second)
        val pending = mutableMapOf<String, MedicationOccurrence>()
        val card = FamilyCard(day, meds.map { med ->
            val stock = Stock.decodeInventory(med.inventoryJson)
            val expiry = stock?.expiryLocalDate ?: med.expiryLocalDate
            val items = doses.filter { it.medId == med.id }.map { dose ->
                val state = Schedule.findLogForOccurrence(dose, logs)?.status ?: "pending"
                if (state == "pending" && !InventoryUnitRules.isExpiredOn(expiry, day)) pending[dose.id] = dose
                val label = if (dose.doseQuantity != null && !dose.doseUnit.isNullOrBlank()) {
                    dose.doseQuantity.toBigDecimal().stripTrailingZeros().toPlainString() + dose.doseUnit
                } else med.amountPerDose
                FamilyDose(dose.id, dose.timeLocal, dose.dueAt, label, state)
            }
            FamilyMed(med.name, med.amountPerDose,
                stock?.let { it.remaining.toBigDecimal().stripTrailingZeros().toPlainString() + it.unit }.orEmpty(),
                stock != null && stock.remaining <= (stock.lowThreshold ?: 0.0), expiry.orEmpty(), items)
        })
        return card to pending
    }

    suspend fun share(peer: Relative): String {
        send(peer, "share", MedboxJson.encodeToString(today().first))
        return "已分享今日药箱"
    }

    suspend fun load(): FamilyRoster {
        val rows = members()
        val peers = rows.filter { it.uid != me.id }
        val invites = rows.filter { it.uid == me.id && it.mine and 4 != 0 }
        if (peers.none { it.mayAssist }) return FamilyRoster(peers, invites)
        val posts = call("inbox").getJSONArray("posts").rows().filter { it.optString("kind") == "taken" }
        if (posts.isEmpty()) return FamilyRoster(peers, invites)
        val (card, current) = today()
        val requests = posts.mapNotNull { post ->
            val peer = peers.firstOrNull {
                it.uid == post.optString("sender") && it.family == post.optString("family") && it.mayAssist
            } ?: return@mapNotNull null
            val message = runCatching { JSONObject(decode(peer, "taken", post)) }.getOrNull() ?: return@mapNotNull null
            val dose = current[message.optString("occurrence")] ?: return@mapNotNull null
            val med = card.meds.firstOrNull { m -> m.items.any { it.id == dose.id } } ?: return@mapNotNull null
            val entry = med.items.first { it.id == dose.id }
            FamilyRequest(peer, post.getLong("seq"), "${med.name} ${entry.time} ${entry.dose}", dose)
        }.distinctBy { it.dose.id }
        return FamilyRoster(peers, invites, requests)
    }

    suspend fun accept(row: FamilyRequest): String {
        check(row in load().pending)
        verify()
        app.intakeUseCases.confirmOccurrence(row.dose)
        return "已记录"
    }
}
