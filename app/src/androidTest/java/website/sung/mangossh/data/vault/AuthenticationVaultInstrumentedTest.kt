package website.sung.mangossh.data.vault

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import website.sung.mangossh.domain.AuthenticationMethod
import website.sung.mangossh.domain.ConnectionProfile

/** Uses only UUID-scoped cache files and Keystore aliases; the target application's vault is untouched. */
@RunWith(AndroidJUnit4::class)
class AuthenticationVaultInstrumentedTest {
    private fun isolated(block: suspend (VaultRepository, AndroidKeystoreVault) -> Unit) = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "ssh-password-test-${UUID.randomUUID()}").apply { mkdirs() }
        val alias = "ssh-password-test-${UUID.randomUUID()}"
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = directory
            override fun getNoBackupFilesDir(): File = directory
        }
        try {
            val storage = AndroidKeystoreVault(context, alias)
            val repository = VaultRepository(context, storage)
            repository.open()
            block(repository, storage)
        } finally {
            directory.deleteRecursively()
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    @Test fun starringAndEditingPreserveIndependentOrderUsageAndStoredFlags() = isolated { repository, storage ->
        fun profile() = ConnectionProfile(label = UUID.randomUUID().toString(), hostname = UUID.randomUUID().toString() + ".invalid",
            username = UUID.randomUUID().toString())
        val first = profile()
        val second = profile()
        assertTrue(repository.importProfiles(listOf(first, second)).isSuccess)
        assertTrue(repository.recordProfileConnection(second.id, 100).isSuccess)
        val before = storage.read()!!.profiles.last()
        assertTrue(repository.setFavorite(second.id, true).isSuccess)
        assertEquals(before.copy(favorite = true), storage.read()!!.profiles.last())
        val label = UUID.randomUUID().toString()
        assertTrue(repository.upsertProfile(second.copy(label = label)).isSuccess)
        assertEquals(before.copy(favorite = true, label = label), storage.read()!!.profiles.last())
        assertEquals(VaultMutationResult.Invalid, repository.setFavorite(second.id, false) { false })
        assertEquals(VaultMutationResult.Invalid, repository.setFavorite(UUID.randomUUID().toString(), true))
        assertEquals(listOf(first, before.copy(favorite = true, label = label)), storage.read()!!.profiles)
        assertTrue(repository.setFavorite(second.id, false).isSuccess)
        assertEquals(before.copy(label = label), storage.read()!!.profiles.last())
    }

    @Test fun indexedJumpChecksAndRevokedImportLeaveTheCommittedGraphIntact() = isolated { repository, storage ->
        fun profile() = ConnectionProfile(label = UUID.randomUUID().toString(),
            hostname = "${UUID.randomUUID()}.invalid", username = UUID.randomUUID().toString())
        val jump = profile()
        val leaves = List(499) { profile().copy(jumpProfileIds = listOf(jump.id)) }
        assertTrue(repository.importProfiles(leaves + jump).isSuccess)
        val before = repository.backupSnapshot()
        fun expectAffected(expected: List<ConnectionProfile>, result: VaultMutationResult) {
            assertTrue(result is VaultMutationResult.ReferencedBy)
            val ids = (result as VaultMutationResult.ReferencedBy).profileIds
            assertEquals(expected.size, ids.size)
            assertTrue("Affected profiles must retain their order", ids == expected.map { it.id })
        }
        expectAffected(leaves, repository.removeProfile(jump.id))
        // In a cycle the jump itself would now depend on a non-standalone profile.
        expectAffected(leaves + jump, repository.upsertProfile(jump.copy(jumpProfileIds = listOf(leaves.first().id))))
        val extra = profile().copy(jumpProfileIds = listOf(leaves.first().id))
        expectAffected(listOf(extra), repository.importProfiles(listOf(extra)))
        assertEquals(VaultMutationResult.Invalid, repository.importProfiles(listOf(profile().copy(jumpProfileIds = listOf(profile().id)))))
        assertEquals(VaultMutationResult.Invalid, repository.importProfiles(listOf(jump)))
        var checks = 0
        // Withdraw permission after the AtomicFile stream has been synced, before publication.
        assertEquals(VaultMutationResult.Invalid, repository.importProfiles(listOf(profile())) { ++checks < 4 })
        assertEquals(4, checks)
        assertEquals(before, repository.backupSnapshot())
        assertEquals(before.second, storage.read())
        assertTrue(repository.upsertProfile(jump.copy(label = UUID.randomUUID().toString())).isSuccess)
        assertEquals(repository.snapshot.value, storage.read())
    }

    @Test fun passwordChangesAndReferenceRemovalCommitTogether() = isolated { repository, storage ->
        val password = StoredAuthentication(UUID.randomUUID().toString(), "Ephemeral", UUID.randomUUID().toString())
        assertEquals(VaultMutationResult.Success, repository.addAuthentication(password))
        val host = ConnectionProfile(id = UUID.randomUUID().toString(), label = "Example", hostname = "synthetic.invalid",
            username = "test", authentication = AuthenticationMethod.AUTOMATIC, authenticationId = password.id)
        assertEquals(VaultMutationResult.Success, repository.upsertProfile(host))
        assertEquals(VaultMutationResult.Success, repository.editAuthentication(password.id, "Renamed", null, false, null))
        assertEquals(password.password, storage.read()!!.authentications.single().password)
        assertEquals(VaultMutationResult.Success, repository.removeAuthentication(password.id))
        val persisted = storage.read()!!
        assertTrue(persisted.authentications.isEmpty())
        assertNull(persisted.profiles.single().authenticationId)
        assertEquals(AuthenticationMethod.AUTOMATIC, persisted.profiles.single().authentication)
        assertEquals(VaultMutationResult.Invalid, repository.editAuthentication(password.id, "Deleted", null, false, null))
    }

    @Test fun failedSaveAndRevokedAuthorizationLeaveTheCommittedSnapshotIntact() = isolated { repository, storage ->
        val existing = StoredAuthentication(UUID.randomUUID().toString(), "Ephemeral", UUID.randomUUID().toString())
        assertEquals(VaultMutationResult.Success, repository.addAuthentication(existing))
        val host = ConnectionProfile(id = UUID.randomUUID().toString(), label = "Example", hostname = "synthetic.invalid",
            username = "test", authentication = AuthenticationMethod.AUTOMATIC, authenticationId = existing.id)
        assertEquals(VaultMutationResult.Success, repository.upsertProfile(host))
        val before = repository.snapshot.value
        val oversized = StoredAuthentication(UUID.randomUUID().toString(), "Ephemeral", UUID.randomUUID().toString().repeat(160_000))
        assertEquals(VaultMutationResult.StorageFailure, repository.rememberAuthentication(host, host, existing, oversized))
        assertEquals(before, repository.snapshot.value)
        assertEquals(before, storage.read())
        assertEquals(VaultMutationResult.Invalid, repository.removeAuthentication(existing.id) { false })
        assertEquals(VaultMutationResult.Invalid, repository.addAuthentication(existing.copy(id = UUID.randomUUID().toString())) { false })
        assertEquals(VaultMutationResult.Invalid, repository.editAuthentication(existing.id, "Changed", null, false, null) { false })
        val key = website.sung.mangossh.data.keys.SshKeyManager().generateEd25519("Ephemeral")
        assertEquals(VaultMutationResult.StorageFailure, repository.addAuthentication(oversized.copy(keyId = key.id), StagedKeyChange(key)))
        assertEquals(before, repository.snapshot.value)
        assertEquals(before, storage.read())
    }

    @Test fun acceptedPasswordCopyAndHostBindingPersistAtomicallyAndStaleResultsAreRejected() = isolated { repository, storage ->
        val key = website.sung.mangossh.data.keys.SshKeyManager().generateEd25519("Ephemeral")
        val original = StoredAuthentication(UUID.randomUUID().toString(), "Original", keyId = key.id)
        assertTrue(repository.addAuthentication(original, StagedKeyChange(key)).isSuccess)
        val host = ConnectionProfile(id = UUID.randomUUID().toString(), label = "Example", hostname = "synthetic.invalid", username = "test", authenticationId = original.id)
        assertTrue(repository.upsertProfile(host).isSuccess)
        val copy = original.copy(id = UUID.randomUUID().toString(), password = UUID.randomUUID().toString())
        assertTrue(repository.rememberAuthentication(host, host, original, copy, key).isSuccess)
        val persisted = storage.read()!!
        assertEquals(copy.id, persisted.profiles.single().authenticationId)
        assertEquals(listOf(original, copy), persisted.authentications)
        assertEquals(listOf(key), persisted.keys)
        assertEquals(VaultMutationResult.Invalid, repository.rememberAuthentication(host, host, original,
            copy.copy(id = UUID.randomUUID().toString()), key))
        assertEquals(persisted, storage.read())
    }
}
