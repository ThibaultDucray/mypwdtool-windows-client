package fr.tducray.mypwdtool.vault

import fr.tducray.mypwdtool.crypto.CryptoManager
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultDatabaseTest {

    private fun tempDbPath(): String {
        val file = Files.createTempFile("vault-test", ".sqlite")
        Files.delete(file)
        return file.toAbsolutePath().toString()
    }

    @Test
    fun schemaCreatesWithoutError() {
        VaultDatabase.open(tempDbPath()).use { db ->
            assertNull(db.vaultId)
            assertTrue(!db.isV1Schema)
            assertTrue(!db.hasWrappedDEK)
        }
    }

    @Test
    fun settingsRoundTrip() {
        VaultDatabase.open(tempDbPath()).use { db ->
            assertNull(db.getSetting("foo"))
            db.setSetting("foo", "bar")
            assertEquals("bar", db.getSetting("foo"))
            db.setSetting("foo", "baz")
            assertEquals("baz", db.getSetting("foo"))
        }
    }

    @Test
    fun vaultSetupAndKeyRewrap() {
        VaultDatabase.open(tempDbPath()).use { db ->
            val vaultId = UUID.randomUUID()
            val salt = CryptoManager.generateSalt()
            val kek = CryptoManager.deriveKey("hunter2", salt, 400_000)
            val dek = CryptoManager.generateDEK()
            val wrapped = CryptoManager.wrapDEK(dek, kek)

            db.saveV1Keys(vaultId, salt, 400_000, wrapped)

            assertEquals(vaultId, db.vaultId)
            assertTrue(db.isV1Schema)
            assertTrue(db.hasWrappedDEK)

            val params = db.getKDFParams()
            assertNotNull(params)
            assertEquals(400_000, params.iterations)
            assertTrue(salt.contentEquals(params.salt))

            val storedWrapped = db.getWrappedDEK()
            assertNotNull(storedWrapped)
            val unwrapped = CryptoManager.unwrapDEK(storedWrapped, kek)
            assertTrue(dek.contentEquals(unwrapped))

            // rewrap under a new KEK (password change)
            val newSalt = CryptoManager.generateSalt()
            val newKek = CryptoManager.deriveKey("newpass", newSalt, 600_000)
            val newWrapped = CryptoManager.wrapDEK(dek, newKek)
            db.rewrapDEK(vaultId, newSalt, 600_000, newWrapped)

            val newParams = db.getKDFParams()
            assertNotNull(newParams)
            assertEquals(600_000, newParams.iterations)
            val reUnwrapped = CryptoManager.unwrapDEK(db.getWrappedDEK()!!, newKek)
            assertTrue(dek.contentEquals(reUnwrapped))
        }
    }

    @Test
    fun entryFullRoundTripWithEncryption() {
        VaultDatabase.open(tempDbPath()).use { db ->
            val vaultId = UUID.randomUUID()
            val salt = CryptoManager.generateSalt()
            val kek = CryptoManager.deriveKey("hunter2", salt, 400_000)
            val dek = CryptoManager.generateDEK()
            val wrapped = CryptoManager.wrapDEK(dek, kek)
            db.saveV1Keys(vaultId, salt, 400_000, wrapped)

            val entryId = UUID.randomUUID()
            val plainPassword = "correct horse battery staple"
            val aad = CryptoManager.aad(vaultId.toString(), entryId.toString(), "password")
            val encryptedPassword = CryptoManager.encrypt(plainPassword, dek, aad)

            val entry = Entry(
                id = entryId,
                name = "Example",
                username = "alice",
                websites = listOf("https://example.com", "  ", "https://example.org"),
                encryptedPassword = encryptedPassword,
                entryType = EntryType.LOGIN,
                isFavorite = true,
            )
            db.insertEntry(entry)

            val fetched = db.fetchAllEntries()
            assertEquals(1, fetched.size)
            val row = fetched.first()
            assertEquals(entry.id, row.id)
            assertEquals("Example", row.name)
            assertEquals("alice", row.username)
            assertEquals(listOf("https://example.com", "https://example.org"), row.websites)
            assertEquals(true, row.isFavorite)
            assertEquals(EntryType.LOGIN, row.entryType)

            val decrypted = CryptoManager.decrypt(row.encryptedPassword!!, dek, aad)
            assertEquals(plainPassword, decrypted)

            // update
            val updated = row.copy(name = "Example Updated", isFavorite = false)
            db.updateEntry(updated)
            val afterUpdate = db.fetchAllEntries().first()
            assertEquals("Example Updated", afterUpdate.name)
            assertEquals(false, afterUpdate.isFavorite)

            // delete
            db.deleteEntry(entry.id)
            assertTrue(db.fetchAllEntries().isEmpty())
        }
    }

    @Test
    fun entryWithNoWebsitesStoresNullNotEmptyArray() {
        VaultDatabase.open(tempDbPath()).use { db ->
            val entry = Entry(name = "No site", websites = emptyList())
            db.insertEntry(entry)
            val fetched = db.fetchAllEntries().first()
            assertEquals(emptyList(), fetched.websites)
        }
    }

    @Test
    fun securityEventLogRoundTrip() {
        VaultDatabase.open(tempDbPath()).use { db ->
            db.logSecurityEvent(eventType = "vault_unlocked", deviceName = "Test Device")
            db.logSecurityEvent(eventType = "entry_created", deviceName = "Test Device")
            val events = db.fetchSecurityEvents()
            assertEquals(2, events.size)
            assertEquals("entry_created", events.first().eventType) // most recent first
        }
    }

    @Test
    fun faviconRoundTrip() {
        VaultDatabase.open(tempDbPath()).use { db ->
            assertNull(db.getFavicon("example.com"))
            val data = byteArrayOf(1, 2, 3, 4)
            db.setFavicon("example.com", data)
            assertTrue(data.contentEquals(db.getFavicon("example.com")))
        }
    }
}
