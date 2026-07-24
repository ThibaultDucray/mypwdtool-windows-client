package fr.tducray.mypwdtool.sync

import fr.tducray.mypwdtool.crypto.CryptoManager
import fr.tducray.mypwdtool.vault.VaultDatabase
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncStoreTest {

    private fun tempDb(): VaultDatabase {
        val file = Files.createTempFile("sync-store-test", ".sqlite")
        Files.delete(file)
        return VaultDatabase.open(file.toAbsolutePath().toString())
    }

    @Test
    fun secretsAreEncryptedAtRestAndRoundTrip() {
        tempDb().use { db ->
            val vaultId = UUID.randomUUID()
            val salt = CryptoManager.generateSalt()
            val kek = CryptoManager.deriveKey("hunter2", salt, 400_000)
            val dek = CryptoManager.generateDEK()
            db.saveV1Keys(vaultId, salt, 400_000, CryptoManager.wrapDEK(dek, kek))

            val store = SyncStore(db, dek)
            assertNull(store.sendToken)
            assertFalse(store.isConfigured)

            store.sendToken = "send-token-123"
            store.recvToken = "recv-token-456"
            store.sgk = SyncCrypto.generateSGK()
            store.streamId = "stream-1"
            store.deviceId = "device-1"
            store.inboxId = "inbox-1"
            store.isEnabled = true

            assertEquals("send-token-123", store.sendToken)
            assertEquals("recv-token-456", store.recvToken)
            assertTrue(store.isConfigured)

            // The raw stored value must not be the plaintext token — it's encrypted at rest.
            val rawStored = db.getSetting("sync_send_token")
            assertTrue(rawStored != null && !rawStored.contains("send-token-123"))
        }
    }

    @Test
    fun peersAndAppliedEventsRoundTrip() {
        tempDb().use { db ->
            val dek = CryptoManager.generateDEK()
            val store = SyncStore(db, dek)

            assertTrue(store.peers.isEmpty())
            store.upsertPeer(SyncPeer(inboxId = "a", deviceName = "Alice's Mac", addedAt = "2026-01-01T00:00:00Z"))
            store.upsertPeer(SyncPeer(inboxId = "b", deviceName = "Bob's PC", addedAt = "2026-01-01T00:00:00Z"))
            assertEquals(2, store.peers.size)

            store.removePeer("a")
            assertEquals(listOf("b"), store.peers.map { it.inboxId })

            assertFalse(store.hasApplied("evt-1"))
            store.markApplied("evt-1")
            assertTrue(store.hasApplied("evt-1"))
        }
    }

    @Test
    fun clearAllResetsConfigurationButKeepsTombstones() {
        tempDb().use { db ->
            val dek = CryptoManager.generateDEK()
            val store = SyncStore(db, dek)
            store.sendToken = "t"
            store.recvToken = "r"
            store.sgk = SyncCrypto.generateSGK()
            store.streamId = "s"
            store.deviceId = "d"
            store.inboxId = "i"
            store.isEnabled = true
            store.markRevoked("revoked-inbox")

            store.clearAll()

            assertFalse(store.isEnabled)
            assertFalse(store.isConfigured)
            assertNull(store.sendToken)
            assertNull(store.sgk)
            assertTrue(store.revokedInboxIds.contains("revoked-inbox"))
        }
    }
}
