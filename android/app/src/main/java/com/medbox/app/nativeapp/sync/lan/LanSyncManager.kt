package com.medbox.app.nativeapp.sync.lan

import androidx.room.withTransaction
import com.medbox.app.nativeapp.data.entity.InventoryOperationEntity
import com.medbox.app.lansync.FrameCodec
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.entity.ScheduleRevisionEntity
import com.medbox.app.nativeapp.data.entity.SyncLanMetadataEntity
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import com.medbox.app.nativeapp.sync.cloud.CloudCrypto
import com.medbox.app.nativeapp.sync.cloud.CloudMedicineBundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

@Serializable
data class LanKnownPeer(
    val deviceId: String,
    val deviceName: String,
    val host: String,
    val port: Int = LanSyncManager.DEFAULT_SYNC_PORT,
    val secretBase64Url: String,
    val shareInventory: Boolean = false,
    val lastSyncedAt: Long = 0L
)

@Serializable
data class LanSyncSnapshotPayload(
    val deviceId: String,
    val deviceName: String,
    val hlcCounter: Long,
    val meds: List<MedicationEntity>,
    val rules: List<ReminderRuleEntity>,
    val logs: List<IntakeLogEntity>,
    val revisions: List<ScheduleRevisionEntity>,
    val shareInventory: Boolean = true,
    val inventoryLogs: List<InventoryOperationEntity> = emptyList()
)

data class LanSyncSummary(
    val peerName: String,
    val mergedMedCount: Int,
    val mergedRuleCount: Int,
    val mergedLogCount: Int,
    val conflictCount: Int = 0
) {
    fun message(): String {
        val status = if (conflictCount == 0) "已同步" else "部分同步"
        val pending = if (conflictCount > 0) " · $conflictCount 项冲突保留原值" else ""
        return "$status · 药品 $mergedMedCount · 打卡 $mergedLogCount$pending"
    }
}

/**
 * Pure Android LAN sync manager reusing `FrameCodec` (24 MiB framed TCP) and `LocalIpv4Address`
 * without any Capacitor Plugin bridge. Supports paired peer storage in Keystore, private IPv4 guard,
 * UDP 38474 rediscovery probe, encrypted frame exchange, and atomic Room HLC merge.
 */
class LanSyncManager(
    private val db: MedboxDatabase,
    private val secretStore: NativeSecretStore,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    fun listKnownPeers(): List<LanKnownPeer> {
        val raw = runCatching { secretStore.get(NativeSecretStore.Keys.LAN_KNOWN_PEERS) }.getOrNull() ?: return emptyList()
        return runCatching { MedboxJson.decodeFromString<List<LanKnownPeer>>(raw) }.getOrDefault(emptyList())
    }

    fun upsertKnownPeer(peer: LanKnownPeer) {
        val updated = listKnownPeers().filterNot { it.deviceId == peer.deviceId } + peer
        secretStore.put(NativeSecretStore.Keys.LAN_KNOWN_PEERS, MedboxJson.encodeToString(updated))
    }

    fun removeKnownPeer(deviceId: String) {
        val updated = listKnownPeers().filterNot { it.deviceId == deviceId }
        secretStore.put(NativeSecretStore.Keys.LAN_KNOWN_PEERS, MedboxJson.encodeToString(updated))
    }

    fun getLocalPrivateIpv4(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
        // Android can keep cellular and VPN interfaces active alongside Wi-Fi.
        for (iface in interfaces.toList().sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }) {
            if (!iface.isUp || iface.isLoopback) continue
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    val host = addr.hostAddress
                    if (!host.isNullOrBlank() && isPrivateIpv4(host)) return@runCatching host
                }
            }
        }
        null
    }.getOrNull()

    suspend fun exportLocalSnapshot(deviceId: String, deviceName: String, shareInventory: Boolean = true): LanSyncSnapshotPayload = db.withTransaction {
        val counter = (db.syncMetadataDao().getLanMetadata("hlc:counter")?.payloadJson?.toLongOrNull() ?: 0L) + 1L
        LanSyncSnapshotPayload(
            deviceId = deviceId,
            deviceName = deviceName,
            hlcCounter = counter,
            meds = db.medicationDao().listAll(),
            rules = db.reminderRuleDao().listAll(),
            logs = db.intakeLogDao().listAll(),
            revisions = db.scheduleRevisionDao().listAll(),
            inventoryLogs = if (shareInventory) db.inventoryOperationDao().listAll() else emptyList()
        ).forTransfer(shareInventory)
    }

    suspend fun mergeRemoteSnapshotAtomically(remote: LanSyncSnapshotPayload): LanSyncSummary = db.withTransaction {
        val localBundle = CloudMedicineBundle(
            meds = db.medicationDao().listAll(),
            rules = db.reminderRuleDao().listAll(),
            logs = db.intakeLogDao().listAll(),
            inventoryLogs = db.inventoryOperationDao().listAll(),
            scheduleRevisions = db.scheduleRevisionDao().listAll()
        )
        val remoteBundle = CloudMedicineBundle(
            meds = remote.meds,
            rules = remote.rules,
            logs = remote.logs,
            inventoryLogs = remote.inventoryLogs,
            scheduleRevisions = remote.revisions
        )
        val (merged, conflicts) = smartLanMerge(localBundle, remoteBundle, remote.shareInventory)
        val now = clock()
        fun <T> changes(before: List<T>, after: List<T>, id: (T) -> String): List<T> {
            val old = before.associateBy(id)
            return after.filter { old[id(it)] != it }
        }
        if (remote.shareInventory) db.inventoryOperationDao().upsertAll(
            changes(localBundle.inventoryLogs, merged.inventoryLogs) { it.id }
        )
        db.medicationDao().upsertAll(changes(localBundle.meds, merged.meds) { it.id })
        db.reminderRuleDao().upsertAll(changes(localBundle.rules, merged.rules) { it.id })
        db.intakeLogDao().upsertAll(changes(localBundle.logs, merged.logs) { it.id })
        db.scheduleRevisionDao().insertAllIfAbsent(
            changes(localBundle.scheduleRevisions, merged.scheduleRevisions) { it.id }
        )
        val previous = db.syncMetadataDao().getLanMetadata("hlc:counter")?.payloadJson?.toLongOrNull() ?: 0L
        db.syncMetadataDao().upsertLanMetadata(
            SyncLanMetadataEntity(
                key = "hlc:counter",
                payloadJson = maxOf(maxOf(remote.hlcCounter, previous) + 1L, now).toString(),
                updatedAt = now
            )
        )
        LanSyncSummary(
            peerName = remote.deviceName,
            mergedMedCount = merged.meds.count { !it.deleted },
            mergedRuleCount = merged.rules.count { !it.deleted },
            mergedLogCount = merged.logs.count { !it.deleted },
            conflictCount = conflicts
        )
    }

    /**
     * Runs a complete encrypted single-session TCP sync as joiner against [host]:[port] (strictly private IPv4).
     */
    suspend fun syncWithPeerTcp(
        host: String,
        port: Int,
        sessionId: String,
        secretBytes: ByteArray,
        localDeviceId: String,
        localDeviceName: String,
        shareInventory: Boolean = false,
        track: (Socket) -> Unit = {}
    ): LanSyncSummary = withContext(Dispatchers.IO) {
        require(isPrivateIpv4(host) || host == "127.0.0.1") { "只能连接同一局域网内的设备" }
        val key = LanSyncCrypto.deriveSessionKey(secretBytes, sessionId)
        val localSnap = exportLocalSnapshot(localDeviceId, localDeviceName, shareInventory)

        Socket().use { socket ->
            track(socket)
            socket.connect(InetSocketAddress(host, port), 10_000)
            socket.soTimeout = 90_000
            val out = socket.getOutputStream()
            val input = socket.getInputStream()

            val joinFrame = LanSyncCrypto.encryptMessage(
                key = key,
                metadata = LanSyncMessageMetadata(sessionId, "joiner", 1L, "join"),
                payloadJson = MedboxJson.encodeToString(localSnap)
            )
            FrameCodec.writeFrame(out, joinFrame)

            val rawReply = FrameCodec.readFrame(input)
            val decryptedReply = LanSyncCrypto.decryptMessage(
                key = key,
                rawEnvelope = rawReply,
                expected = LanSyncMessageMetadata(sessionId, "host", 2L, "result")
            )
            val remoteSnap = decodeLanSnapshot(decryptedReply)
            require(!remoteSnap.shareInventory || shareInventory)
            val summary = mergeRemoteSnapshotAtomically(remoteSnap.forTransfer(remoteSnap.shareInventory))

            val ackFrame = LanSyncCrypto.encryptMessage(
                key = key,
                metadata = LanSyncMessageMetadata(sessionId, "joiner", 3L, "ack"),
                payloadJson = """{"ok":true}"""
            )
            FrameCodec.writeFrame(out, ackFrame)
            summary
        }
    }

    /**
     * Accepts one incoming encrypted joiner sync over TCP on [serverSocket] and merges atomically.
     */
    suspend fun acceptSingleHostSync(
        serverSocket: ServerSocket,
        sessionId: String,
        secretBytes: ByteArray,
        localDeviceId: String,
        localDeviceName: String,
        shareInventory: Boolean = false,
        track: (Socket) -> Unit = {},
        approve: suspend (String) -> Unit = {}
    ): LanSyncSummary = withContext(Dispatchers.IO) {
        val key = LanSyncCrypto.deriveSessionKey(secretBytes, sessionId)
        serverSocket.accept().use { client ->
            track(client)
            client.soTimeout = 20_000
            val input = client.getInputStream()
            val out = client.getOutputStream()

            val rawJoin = FrameCodec.readFrame(input)
            val decryptedJoin = LanSyncCrypto.decryptMessage(
                key = key,
                rawEnvelope = rawJoin,
                expected = LanSyncMessageMetadata(sessionId, "joiner", 1L, "join")
            )
            val remoteSnap = decodeLanSnapshot(decryptedJoin)
            require(!remoteSnap.shareInventory || shareInventory)
            approve(remoteSnap.deviceName)
            val summary = mergeRemoteSnapshotAtomically(remoteSnap.forTransfer(remoteSnap.shareInventory))

            val mergedLocal = exportLocalSnapshot(localDeviceId, localDeviceName, remoteSnap.shareInventory)
            val resultFrame = LanSyncCrypto.encryptMessage(
                key = key,
                metadata = LanSyncMessageMetadata(sessionId, "host", 2L, "result"),
                payloadJson = MedboxJson.encodeToString(mergedLocal)
            )
            FrameCodec.writeFrame(out, resultFrame)

            val rawAck = FrameCodec.readFrame(input)
            LanSyncCrypto.decryptMessage(
                key = key,
                rawEnvelope = rawAck,
                expected = LanSyncMessageMetadata(sessionId, "joiner", 3L, "ack")
            )
            summary
        }
    }

    /**
     * Broadcasts UDP 38474 `MBLAN1:PROBE` to rediscover a paired peer whose DHCP IP changed.
     */
    suspend fun broadcastDiscoveryProbe(localDeviceId: String): List<String> = withContext(Dispatchers.IO) {
        val found = mutableListOf<String>()
        runCatching {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 1_500
                val msg = "MBLAN1:PROBE:$localDeviceId".toByteArray(Charsets.UTF_8)
                val packet = DatagramPacket(msg, msg.size, InetAddress.getByName("255.255.255.255"), DISCOVERY_UDP_PORT)
                sock.send(packet)
                val buf = ByteArray(1024)
                val resp = DatagramPacket(buf, buf.size)
                val deadline = System.currentTimeMillis() + 1_500L
                while (System.currentTimeMillis() < deadline) {
                    runCatching {
                        sock.receive(resp)
                        val ip = resp.address.hostAddress
                        if (!ip.isNullOrBlank() && isPrivateIpv4(ip) && ip !in found) {
                            found.add(ip)
                        }
                    }.onFailure { break }
                }
            }
        }
        found
    }

    companion object {
        const val DEFAULT_SYNC_PORT = 38472
        const val DISCOVERY_UDP_PORT = 38474

        fun isPrivateIpv4(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return octets[0] == 10 ||
                (octets[0] == 172 && octets[1] in 16..31) ||
                (octets[0] == 192 && octets[1] == 168)
        }
    }
}
