package website.sung.mangossh.presentation

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import website.sung.mangossh.data.vault.AuthenticationSummary
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.SshConfigImport

/** Verifies mapping and stale-reference checks independently from viewport composition. */
class SshConfigReviewTest {
    private fun name() = UUID.randomUUID().toString()

    @Test fun ambiguousNamesAndRemovedOrIncompatibleTargetsRequireExplicitRemapping() {
        val alias = name()
        val a = ConnectionProfile(label = alias, hostname = "${name()}.invalid", username = name())
        val b = ConnectionProfile(label = name(), hostname = alias, username = name())
        val review = SshConfigReview(SshConfigImport.parse("User ${name()}\nHost ${name()}\nProxyJump $alias"))
        fun index(vararg hosts: ConnectionProfile) = SshReviewIndex(review, hosts.toList(), emptyList())
        assertNull(index(a, b).jump(alias))
        assertFalse(review.ready(index(a, b)))
        review.jumps[alias] = b.id
        assertTrue(review.ready(index(a, b)))
        assertEquals(listOf(b.id), review.profiles(index(a, b)).single().jumpProfileIds)
        assertFalse(review.ready(index(a)))
        assertFalse(review.ready(index(a, b.copy(protocol = ConnectionProtocol.MOSH))))
        assertFalse(review.ready(index(a, b.copy(jumpProfileIds = listOf(a.id)))))
    }

    @Test fun importedAliasesWinAndEveryCredentialIssueAndJumpMustRemainValid() {
        val alias = name()
        val other = name()
        val saved = ConnectionProfile(label = alias, hostname = alias, username = name())
        val review = SshConfigReview(SshConfigImport.parse("User ${name()}\nHost ${name()}\n" +
            "ProxyJump $alias,$other\nIdentitiesOnly yes\nUnsupported value\nHost $alias $other"))
        val key = AuthenticationSummary(name(), name(), keyId = name())
        fun index(vararg auth: AuthenticationSummary) = SshReviewIndex(review, listOf(saved), auth.toList())
        assertEquals(review.rows[1].id, index(key).jump(alias))
        review.rows.first().authenticationId = key.id
        assertFalse(review.ready(index(key)))
        review.acceptedIssues = true
        assertTrue(review.ready(index(key)))
        assertFalse(review.ready(index()))
        assertFalse(review.ready(index(key.copy(keyId = null))))
        review.jumps[other] = review.rows[1].id
        assertFalse(review.ready(index(key)))
        review.jumps[other] = review.rows.first().id
        assertFalse(review.ready(index(key)))
    }
}
