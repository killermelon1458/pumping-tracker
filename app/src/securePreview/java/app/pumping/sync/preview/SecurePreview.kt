package app.pumping.sync.preview

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.R
import app.pumping.data.Allocation
import app.pumping.data.Feeding
import app.pumping.data.FeedingWithdrawalRequest
import app.pumping.data.PumpDatabase
import app.pumping.data.Repository
import app.pumping.data.Session
import app.pumping.data.saveFeeding
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.ResultCode
import app.pumping.sync.SyncGroup
import app.pumping.sync.installSyncTriggers
import app.pumping.sync.transport.OpaqueRoute
import java.io.Closeable
import java.io.File
import java.util.concurrent.Callable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import us.voidpoint.arqs.e2ee.ApplicationContext
import us.voidpoint.arqs.e2ee.E2ee
import us.voidpoint.arqs.e2ee.E2eeConfig
import us.voidpoint.arqs.e2ee.InspectedArtifact
import us.voidpoint.arqs.e2ee.InspectedInvitation
import us.voidpoint.arqs.e2ee.InspectedResponse
import us.voidpoint.arqs.e2ee.PairingApproval
import us.voidpoint.arqs.e2ee.ReceiveOutcome
import us.voidpoint.arqs.e2ee.RelationshipId
import us.voidpoint.arqs.e2ee.android.AndroidE2ee
import us.voidpoint.arqs.e2ee.android.AndroidE2eeClock
import us.voidpoint.arqs.e2ee.android.AndroidKeystoreKeyProtector
import us.voidpoint.arqs.e2ee.android.BackupExclusion
import us.voidpoint.arqs.e2ee.android.SupportSqliteStores
import us.voidpoint.arqs.e2ee.android.TransactionRunner

/** No connection to the app's production repository, backup flow or user-supplied record data. */
internal class SecurePreview private constructor(
    private val room: PumpDatabase,
    private val e2ee: E2ee,
    private val observe: (ObservationEvent) -> Unit,
) : Closeable {
    private val repository = Repository(room, observe = observe)
    private fun sql(): SupportSQLiteDatabase = room.openHelper.writableDatabase

    fun activeRelationship() = e2ee.relationships()
        .single { it.state == us.voidpoint.arqs.e2ee.store.RelationshipState.ACTIVE }.relationshipId

    fun fingerprint(): String = e2ee.identityId.toHex()
    fun invitation() = e2ee.createInvitation().text()
    fun inspect(text: String) = e2ee.inspect(text)
    fun approve(artifact: InspectedArtifact, comparedFingerprint: String): PairingResult {
        require(artifact.peerIdentityId.toHex() == comparedFingerprint)
        val approval = PairingApproval.of(artifact.peerIdentityId)
        return when (artifact) {
            is InspectedInvitation -> e2ee.acceptInvitation(artifact, approval).let {
                PairingResult(it.relationshipId, it.responseText())
            }
            is InspectedResponse -> e2ee.completePairing(artifact, approval).let {
                PairingResult(it.relationshipId, null)
            }
        }
    }

    suspend fun seed() {
        val now = System.currentTimeMillis()
        repository.saveSession(Session(start = now - 60_000, end = now, activeSeconds = 60, volume = 25_000))
    }

    suspend fun seedFeedingAndStash() {
        val now = System.currentTimeMillis()
        repository.addBag(Allocation(100_000, "Fridge", 4), now)
        val bag = repository.dao.allBags().last()
        repository.saveFeeding(
            Feeding(start = now, total = 30_000),
            listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 40_000)),
        )
    }

    suspend fun counts(): String = "${sessionCount()} pumps · " +
        "${room.feedingDao().allFeedings().size} feeds · ${repository.dao.allBags().size} bags"

    suspend fun groups(): List<SyncGroup> = repository.sync.groups()

    suspend fun outgoing(): List<SyncGroup> {
        val local = repository.sync.localState()
        return groups().filter { it.origin == "${local.replica}/${local.epoch}" }.sortedBy { it.sequence }
    }
    suspend fun sessionCount(): Int = repository.dao.allSessions().size

    suspend fun send(peer: RelationshipId, group: SyncGroup, route: OpaqueRoute) = withContext(Dispatchers.IO) {
        require(group.dataset == DATASET && group.kind != "checkpoint")
        // Only groups in this isolated Room file may leave it.
        require(room.syncDao().group(group.id) == group)
        val peerKey = peer.toHex()
        val envelope = storedEnvelope(peerKey, group.id) ?: run {
            val sealed = e2ee.seal(peer, encodeGroup(group)).envelopeBytes()
            room.runInTransaction(Callable {
                require(queueSize("preview_outbox") < 64 || storedEnvelope(peerKey, group.id) != null)
                sql().execSQL("INSERT OR IGNORE INTO preview_outbox VALUES (?, ?, ?)", arrayOf(peerKey, group.id, sealed))
                requireNotNull(storedEnvelope(peerKey, group.id))
            })
        }
        val response = e2ee.open(route.exchange(envelope)).verifiedMessage ?: error("Unverified application receipt")
        require(response.relationshipId == peer)
        val receipt = decode(response.payload())
        require(receipt.getString("type") == "receipt" && receipt.getString("id") == group.id &&
            receipt.getString("digest") == group.digest)
        val accepted = e2ee.acceptVerified(response) { _, _ ->
            sql().execSQL("DELETE FROM preview_outbox WHERE peer=? AND operation=?", arrayOf(peerKey, group.id))
        }
        require(accepted.outcome == ReceiveOutcome.ACCEPTED || accepted.outcome == ReceiveOutcome.DUPLICATE)
    }

    suspend fun receive(envelope: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        val delivery = accept(envelope)
        apply(delivery.relationship.toHex(), delivery.message, delivery.operation)
        val group = delivery.operation
        e2ee.seal(delivery.relationship, JSONObject().put("type", "receipt").put("id", group.id)
            .put("digest", group.digest).toString().encodeToByteArray()).envelopeBytes()
    }

    internal suspend fun accept(envelope: ByteArray): AcceptedDelivery = withContext(Dispatchers.IO) {
        val opened = e2ee.open(envelope).verifiedMessage ?: error("Unverified preview message")
        val group = decodeGroup(decode(opened.payload()))
        require(group.dataset == DATASET && group.kind != "checkpoint")
        val message = opened.messageId.toHex()
        val peer = opened.relationshipId.toHex()
        val accepted = e2ee.acceptVerified(opened) { _, _ ->
            require(queueSize("preview_inbox") < 64)
            sql().execSQL("INSERT INTO preview_inbox VALUES (?, ?, ?)", arrayOf(peer, message, opened.payload()))
        }
        val result = when (accepted.outcome) {
            ReceiveOutcome.ACCEPTED -> ResultCode.SUCCESS
            ReceiveOutcome.DUPLICATE -> ResultCode.DUPLICATE
            else -> ResultCode.FAILURE
        }
        observe(ObservationEvent(Observation.SECURE_ACCEPTANCE, result))
        require(result != ResultCode.FAILURE)
        AcceptedDelivery(opened.relationshipId, message, group, accepted.outcome)
    }

    suspend fun recoverInbox() = withContext(Dispatchers.IO) {
        val pending = sql().query("SELECT peer,message,payload FROM preview_inbox ORDER BY rowid LIMIT 64").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Triple(cursor.getString(0), cursor.getString(1), cursor.getBlob(2)))
            }
        }
        pending.forEach { (peer, message, bytes) -> apply(peer, message, decodeGroup(decode(bytes))) }
    }

    private fun queueSize(table: String): Int = sql().query("SELECT count(*) FROM $table").use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    private suspend fun apply(peer: String, message: String, group: SyncGroup) {
        val applied = repository.sync.receive(group)
        if (applied.outcome == "applied") {
            withContext(Dispatchers.IO) {
                sql().execSQL("DELETE FROM preview_inbox WHERE peer=? AND message=?", arrayOf(peer, message))
            }
        } else {
            error("Preview operation is awaiting reconciliation")
        }
    }

    private fun storedEnvelope(peer: String, operation: String): ByteArray? =
        sql().query("SELECT wire FROM preview_outbox WHERE peer=? AND operation=?", arrayOf(peer, operation))
            .use { if (it.moveToFirst()) it.getBlob(0) else null }

    override fun close() = room.close()

    companion object {
        private const val DATASET = "0a2b4dd8-770c-4bd8-9c50-f47226761c96"
        private const val PAYLOAD_LIMIT = 128 * 1024
        private val SECURITY_CONFIG = E2eeConfig.builder().maxPayloadBytes(PAYLOAD_LIMIT)
            .maxPendingInvitations(4).maxRelationships(4).maxDeferredEntries(0).build()
        private val PREVIEW_CONTEXT = ApplicationContext.of("dev.killermelon1458.pumping.synthetic-preview")

        suspend fun open(context: Context, slot: String = "device", observe: (ObservationEvent) -> Unit = {}): SecurePreview =
            withContext(Dispatchers.IO) {
                require(slot.matches(Regex("[a-z0-9]{1,16}")))
                val folder = File(context.noBackupFilesDir, "secure-preview").apply { mkdirs() }
                val room = Room.databaseBuilder(context, PumpDatabase::class.java, File(folder, "$slot.db").path)
                    .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                    .addCallback(object : RoomDatabase.Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            installSyncTriggers(db)
                            db.execSQL("CREATE TABLE preview_inbox (peer TEXT NOT NULL, message TEXT NOT NULL, payload BLOB NOT NULL, PRIMARY KEY(peer,message))")
                            db.execSQL("CREATE TABLE preview_outbox (peer TEXT NOT NULL, operation TEXT NOT NULL, wire BLOB NOT NULL, PRIMARY KEY(peer,operation))")
                        }
                    }).build()
                try {
                    val database = room.openHelper.writableDatabase
                    database.execSQL("PRAGMA synchronous=FULL")
                    database.query("PRAGMA synchronous").use { check(it.moveToFirst() && it.getInt(0) == 2) }
                    val store = SupportSqliteStores.create(database, object : TransactionRunner {
                        override fun <T> runInTransaction(body: Callable<T>): T = room.runInTransaction(body)
                    })
                    check(BackupExclusion.check(context, store, R.xml.data_extraction_rules, 0).isExcluded) {
                        "Experimental security database must be excluded from backup and transfer"
                    }
                    val protector = AndroidKeystoreKeyProtector.create(context, namespace = "pumping-preview-$slot")
                    val clock = AndroidE2eeClock.create(context)
                    val engine = when (E2ee.probe(store)) {
                        E2ee.IdentityStatus.ABSENT -> AndroidE2ee.initialize(store, protector, PREVIEW_CONTEXT, SECURITY_CONFIG, clock)
                        E2ee.IdentityStatus.PRESENT -> AndroidE2ee.load(store, protector, SECURITY_CONFIG, clock)
                    }
                    val preview = SecurePreview(room, engine, observe)
                    preview.repository.sync.adoptDataset(DATASET)
                    preview
                } catch (failure: Throwable) {
                    room.close()
                    throw failure
                }
            }

        private fun decode(bytes: ByteArray): JSONObject {
            require(bytes.size in 1..PAYLOAD_LIMIT)
            return JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
        }

        private fun encodeGroup(g: SyncGroup): ByteArray = JSONObject().put("type", "group")
            .put("id", g.id).put("dataset", g.dataset).put("origin", g.origin).put("sequence", g.sequence)
            .put("context", g.context).put("payload", g.payload).put("digest", g.digest)
            .put("kind", g.kind).put("importEvent", g.importEvent ?: JSONObject.NULL)
            .toString().encodeToByteArray().also { require(it.size <= PAYLOAD_LIMIT) }

        private fun decodeGroup(j: JSONObject): SyncGroup {
            require(j.getString("type") == "group")
            return SyncGroup(j.getString("id"), j.getString("dataset"), j.getString("origin"),
                j.getLong("sequence"), j.getString("context"), j.getString("payload"),
                j.getString("digest"), j.getString("kind"), if (j.isNull("importEvent")) null else j.getString("importEvent"))
        }
    }
}

internal data class PairingResult(val relationship: RelationshipId, val response: String?)

internal data class AcceptedDelivery(
    val relationship: RelationshipId,
    val message: String,
    val operation: SyncGroup,
    val outcome: ReceiveOutcome,
)
