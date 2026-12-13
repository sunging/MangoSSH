package website.sung.mangossh.data.drafts

import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class RemoteDraftStoreTest {
    private val directory: File = Files.createTempDirectory("drafts").toFile()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val store = RemoteDraftStore(directory) { key }

    @After fun cleanUp() { directory.deleteRecursively() }

    private fun draft(path: String = "/etc/app.conf", text: String = "port = 22\n") =
        RemoteDraft("profile", path, text, ByteArray(32) { 1 }, 1_000)

    @Test fun aSavedDraftRoundTripsAndIsNotStoredInPlainText() {
        store.save(draft())
        val loaded = store.load("profile", "/etc/app.conf")!!
        assertEquals("port = 22\n", loaded.text)
        assertArrayEquals(ByteArray(32) { 1 }, loaded.baseDigest)
        val raw = directory.listFiles()!!.single()
        assertFalse(raw.name.contains("app.conf"))
        assertFalse(String(raw.readBytes(), Charsets.ISO_8859_1).contains("port = 22"))
    }

    @Test fun aDraftMovedOntoAnotherSlotIsRejected() {
        store.save(draft(path = "/a"))
        store.save(draft(path = "/b", text = "other"))
        val (first, second) = directory.listFiles()!!.sortedBy { it.name }
        first.copyTo(second, overwrite = true)
        // Associated data binds each ciphertext to its own file name.
        val inventory = store.inventory()
        assertEquals(1, inventory.entries.size)
        assertEquals(1, inventory.unreadable)
        assertEquals(2, store.count())
    }

    @Test fun deleteAndClearRemoveDrafts() {
        store.save(draft(path = "/a"))
        store.save(draft(path = "/b"))
        store.delete(store.snapshot("profile", "/a")!!.entry)
        assertNull(store.load("profile", "/a"))
        assertEquals(1, store.count())
        store.clear()
        assertEquals(0, store.count())
    }

    @Test fun inventoryIncludesOrphansSortedByEncryptedTimeWithoutExposingNames() {
        val first = RemoteDraft("saved-draft:one", "/original", "edit", ByteArray(32), 2_000, "missing", "Original host")
        val second = RemoteDraft("quick-draft:two", "/unsaved", "another", ByteArray(32), 1_000)
        store.save(first)
        store.save(second)
        val entries = store.inventory().entries
        assertEquals(listOf(first.path, second.path), entries.map { it.path })
        assertEquals("Original host", entries.first().hostLabel)
        assertEquals("missing", entries.first().profileId)
        assertEquals(second.text, store.load(entries.last()).text)
        for (file in directory.listFiles()!!) {
            val disk = String(file.readBytes(), Charsets.ISO_8859_1)
            assertFalse(disk.contains(first.hostLabel!!))
            assertFalse(disk.contains(first.path))
        }
    }

    @Test fun stalePickerDeleteAndEditorCannotConsumeOrReplaceANewerRevision() {
        val original = store.save(draft())
        val replacement = store.save(draft(text = "updated"), original)
        assertThrows(IllegalStateException::class.java) { store.load(original) }
        assertThrows(IllegalStateException::class.java) { store.delete(original) }
        assertThrows(IllegalStateException::class.java) { store.save(draft(), original) }
        assertThrows(IllegalStateException::class.java) { store.delete(replacement) { false } }
        assertEquals("updated", store.load(replacement).text)
        store.delete(replacement)
        assertThrows(Exception::class.java) { store.save(draft(), replacement) }
        assertEquals(0, store.count())
    }

    @Test fun versionOnePayloadsCanBeReadWithoutInventingHostMetadata() {
        val data = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(data).use {
            it.writeInt(1)
            it.writeUTF("old")
            it.writeUTF("/legacy")
            it.writeLong(123L)
            it.writeInt(32)
            it.write(ByteArray(32))
            it.writeInt(4)
            it.write("text".encodeToByteArray())
        }
        val legacy = RemoteDraftCodec.decode(data.toByteArray())
        assertEquals("old", legacy.profileId)
        assertEquals("text", legacy.text)
        assertNull(legacy.originalProfileId)
        assertNull(legacy.hostLabel)
    }

    @Test fun onlyTheNewestDraftsAreKept() {
        repeat(RemoteDraftStore.MAX_DRAFTS + 3) { index -> store.save(draft(path = "/file$index")) }
        assertEquals(RemoteDraftStore.MAX_DRAFTS, store.count())
    }

    @Test fun anUnreadableSlotSurvivesListingAndCannotBeOverwrittenAsAnEmptySlot() {
        store.save(draft())
        directory.listFiles()!!.single().writeBytes(ByteArray(64))
        assertThrows(Exception::class.java) { store.load("profile", "/etc/app.conf") }
        assertThrows(IllegalStateException::class.java) { store.save(draft(text = "new")) }
        assertEquals(1, store.inventory().unreadable)
        assertEquals(1, store.count())
    }

    @Test fun damagedSlotConsentCannotDeleteAReplacementOrBypassKeyAndAccessChecks() {
        val valid = store.save(draft())
        val file = directory.listFiles()!!.single()
        val original = file.readBytes()
        val broken = ByteArray(64)
        file.writeBytes(broken)
        val token = assertThrows(DamagedDraftException::class.java) { store.snapshot(valid.owner, valid.path) }.revision
        assertThrows(IllegalStateException::class.java) { store.deleteDamaged(token) { false } }
        val inaccessible = RemoteDraftStore(directory) { throw java.io.IOException() }
        assertThrows(java.io.IOException::class.java) { inaccessible.deleteDamaged(token) { true } }
        assertArrayEquals(broken, file.readBytes())
        file.writeBytes(ByteArray(3))
        assertThrows(IllegalStateException::class.java) { store.deleteDamaged(token) { true } }
        assertEquals(3L, file.length())
        file.writeBytes(original)
        assertThrows(IllegalStateException::class.java) { store.deleteDamaged(token) { true } }
        assertEquals(draft().text, store.load(valid).text)
    }

    @Test fun temporaryKeyFailureKeepsThePreviousCiphertextAndAllowsRetry() {
        val original = draft()
        val previous = store.save(original)
        val disk = directory.listFiles()!!.single()
        val oldBytes = disk.readBytes()
        var failKey = true
        val retryable = RemoteDraftStore(directory) { if (failKey) throw java.io.IOException() else key }
        assertThrows(java.io.IOException::class.java) { retryable.save(draft(text = "updated"), previous) }
        assertThrows(java.io.IOException::class.java) { retryable.load(original.profileId, original.path) }
        assertEquals(1, retryable.inventory().unreadable)
        assertArrayEquals(oldBytes, disk.readBytes())
        failKey = false
        retryable.save(draft(text = "updated"), previous)
        assertEquals("updated", retryable.load(original.profileId, original.path)?.text)
    }
}
