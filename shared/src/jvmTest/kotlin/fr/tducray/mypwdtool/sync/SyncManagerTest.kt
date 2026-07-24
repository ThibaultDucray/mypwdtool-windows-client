package fr.tducray.mypwdtool.sync

import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.vault.VaultDatabase
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncManagerTest {

    private fun tempDb(): VaultDatabase {
        val file = Files.createTempFile("sync-manager-test", ".sqlite")
        Files.delete(file)
        return VaultDatabase.open(file.toAbsolutePath().toString())
    }

    private fun newManager(db: VaultDatabase, dek: ByteArray, store: SyncStore = SyncStore(db, dek)): SyncManager =
        SyncManager(db, store, dek, platform = "windows", clientVersion = "1.0-test")

    @Test
    fun applyUpsertInsertsNewEntryWithDecryptedFieldsReEncrypted() = runTest {
        tempDb().use { db ->
            val dek = CryptoManager.generateDEK()
            val manager = newManager(db, dek)
            val entryId = UUID.randomUUID()

            val payload = SyncPayload(
                eventId = UUID.randomUUID().toString(),
                senderDeviceId = "other-device",
                senderCounter = 1,
                op = SyncOp.UPSERT.rawValue,
                entryId = entryId.toString(),
                updatedAt = Instant.now().toString(),
                name = "Example",
                username = "alice",
                websites = listOf("https://example.com"),
                password = "s3cret",
                isFavorite = true,
            )

            val applied = manager.applyUpsert(payload)
            assertTrue(applied)

            val stored = db.fetchEntry(entryId)
            assertNotNull(stored)
            assertEquals("Example", stored.name)
            assertEquals("alice", stored.username)
            assertEquals(true, stored.isFavorite)
            assertNotNull(stored.encryptedPassword)

            val vaultId = db.vaultId?.toString() ?: "unknown-vault"
            val aad = CryptoManager.aad(vaultId, entryId.toString(), "password")
            assertEquals("s3cret", CryptoManager.decrypt(stored.encryptedPassword!!, dek, aad))
        }
    }

    @Test
    fun applyUpsertIsLastWriteWinsByUpdatedAt() = runTest {
        tempDb().use { db ->
            val dek = CryptoManager.generateDEK()
            val manager = newManager(db, dek)
            val entryId = UUID.randomUUID()
            val older = Instant.now().minusSeconds(60)
            val newer = Instant.now()

            manager.applyUpsert(
                SyncPayload(
                    eventId = "e1", senderDeviceId = "d", senderCounter = 1, op = SyncOp.UPSERT.rawValue,
                    entryId = entryId.toString(), updatedAt = newer.toString(), name = "New Name",
                )
            )
            // A stale (older) update for the same entry must be ignored.
            manager.applyUpsert(
                SyncPayload(
                    eventId = "e2", senderDeviceId = "d", senderCounter = 2, op = SyncOp.UPSERT.rawValue,
                    entryId = entryId.toString(), updatedAt = older.toString(), name = "Stale Name",
                )
            )

            assertEquals("New Name", db.fetchEntry(entryId)?.name)
        }
    }

    @Test
    fun applyDeleteRemovesEntry() = runTest {
        tempDb().use { db ->
            val dek = CryptoManager.generateDEK()
            val manager = newManager(db, dek)
            val entryId = UUID.randomUUID()
            manager.applyUpsert(
                SyncPayload(
                    eventId = "e1", senderDeviceId = "d", senderCounter = 1, op = SyncOp.UPSERT.rawValue,
                    entryId = entryId.toString(), updatedAt = Instant.now().toString(), name = "To delete",
                )
            )
            assertNotNull(db.fetchEntry(entryId))

            val deleted = manager.applyDelete(
                SyncPayload(
                    eventId = "e2", senderDeviceId = "d", senderCounter = 2, op = SyncOp.DELETE.rawValue,
                    entryId = entryId.toString(),
                )
            )
            assertTrue(deleted)
            assertNull(db.fetchEntry(entryId))
        }
    }

    @Test
    fun applyPayloadDispatchesKeyRotateAndUpdatesSgk() = runTest {
        tempDb().use { db ->
            val dek = CryptoManager.generateDEK()
            val store = SyncStore(db, dek)
            val originalSgk = SyncCrypto.generateSGK()
            store.sgk = originalSgk
            val manager = newManager(db, dek, store)

            val newSgk = SyncCrypto.generateSGK()
            val payload = SyncPayload(
                eventId = "e1", senderDeviceId = "d", senderCounter = 1, op = SyncOp.KEY_ROTATE.rawValue,
                newSgk = fr.tducray.mypwdtool.relay.Base64Url.encode(newSgk),
            )
            val applied = manager.applyPayload(payload)
            assertTrue(applied)
            assertTrue(newSgk.contentEquals(store.sgk))
        }
    }

    @Test
    fun applyPayloadHeartbeatIsNoOp() = runTest {
        tempDb().use { db ->
            val dek = CryptoManager.generateDEK()
            val manager = newManager(db, dek)
            val applied = manager.applyPayload(
                SyncPayload(eventId = "e1", senderDeviceId = "d", senderCounter = 1, op = SyncOp.HEARTBEAT.rawValue)
            )
            assertTrue(applied)
        }
    }

    /** Regression test: `device_revoke` payloads reuse the `inbox_id`/`device_name` fields (the
     * same ones `device_hello` uses) to carry the target's identity — Swift's `SyncPayload` has
     * no separate "target" field. A Kotlin-only `targetInboxId` field previously meant this could
     * never match a real Swift-originated revoke, so self-revocation never actually triggered. */
    @Test
    fun applyDeviceRevokeTargetingSelfWipesVaultAndClearsStore() = runTest {
        tempDb().use { db ->
            val dek = CryptoManager.generateDEK()
            val store = SyncStore(db, dek)
            store.inboxId = "my-inbox"
            store.streamId = "stream-1"
            store.deviceId = "device-1"
            store.sgk = SyncCrypto.generateSGK()
            store.isEnabled = true
            // sendToken deliberately left unset — performSelfRevocation only best-effort
            // deregisters when one is present, so this avoids a real network call in the test.
            val manager = newManager(db, dek, store)

            manager.applyUpsert(
                SyncPayload(
                    eventId = "e0", senderDeviceId = "d", senderCounter = 0, op = SyncOp.UPSERT.rawValue,
                    entryId = UUID.randomUUID().toString(), updatedAt = Instant.now().toString(), name = "Should be wiped",
                )
            )
            assertEquals(1, db.fetchAllEntries().size)

            val applied = manager.applyPayload(
                SyncPayload(
                    eventId = "e1", senderDeviceId = "other-device", senderCounter = 1, op = SyncOp.DEVICE_REVOKE.rawValue,
                    inboxId = "my-inbox", deviceName = "This device",
                )
            )

            assertTrue(applied)
            assertTrue(db.fetchAllEntries().isEmpty())
            assertTrue(store.revokedInboxIds.contains("my-inbox"))
            assertFalse(store.isConfigured)
        }
    }

    @Test
    fun applyDeviceRevokeTargetingAnotherPeerRemovesItWithoutWipingVault() = runTest {
        tempDb().use { db ->
            val dek = CryptoManager.generateDEK()
            val store = SyncStore(db, dek)
            store.inboxId = "my-inbox"
            store.upsertPeer(SyncPeer(inboxId = "peer-to-revoke", deviceName = "Compromised device", addedAt = Instant.now().toString()))
            val manager = newManager(db, dek, store)

            manager.applyUpsert(
                SyncPayload(
                    eventId = "e0", senderDeviceId = "d", senderCounter = 0, op = SyncOp.UPSERT.rawValue,
                    entryId = UUID.randomUUID().toString(), updatedAt = Instant.now().toString(), name = "Kept",
                )
            )

            val applied = manager.applyPayload(
                SyncPayload(
                    eventId = "e1", senderDeviceId = "other-device", senderCounter = 1, op = SyncOp.DEVICE_REVOKE.rawValue,
                    inboxId = "peer-to-revoke", deviceName = "Compromised device",
                )
            )

            assertTrue(applied)
            assertEquals(1, db.fetchAllEntries().size)
            assertTrue(store.peers.none { it.inboxId == "peer-to-revoke" })
            assertTrue(store.revokedInboxIds.contains("peer-to-revoke"))
        }
    }
}
