package website.sung.mangossh.presentation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID
import website.sung.mangossh.data.vault.AuthenticationSummary
import website.sung.mangossh.domain.*

/** One in-memory review survives recycling and rotation. Only generated IDs are used as list keys. */
internal class SshConfigReview(preview: SshConfigPreview) {
    val rows = preview.candidates.map(::SshReviewRow)
    val issues = preview.issues
    val aliases = rows.associate { it.candidate.alias to it.id }
    val jumps = mutableStateMapOf<String, String>()
    var expanded by mutableStateOf(rows.firstOrNull()?.id)
    var pickingJump by mutableStateOf<String?>(null)
    var acceptedIssues by mutableStateOf(false)

    /** Rerun all mapping checks at submission, including for rows that were never on screen. */
    fun ready(index: SshReviewIndex): Boolean = rows.isNotEmpty() && (issues.isEmpty() || acceptedIssues) &&
        rows.all { index.valid(it) }

    /** Construct the complete batch only on submission. Input changes never rebuild 500 profiles. */
    fun profiles(index: SshReviewIndex): List<ConnectionProfile> {
        require(ready(index))
        return rows.map { row ->
            val candidate = row.candidate
            ConnectionProfile(id = row.id, label = candidate.alias, hostname = candidate.hostname,
                port = candidate.port, username = row.username, authenticationId = row.authenticationId,
                agentForwarding = candidate.forwardAgent, overrides = row.overrides,
                jumpProfileIds = candidate.proxyJumps.map { requireNotNull(index.jump(it)) })
        }
    }
}

/** Identity and username edits belong to a row, including when its controls are collapsed. */
internal class SshReviewRow(val candidate: SshConfigCandidate) {
    val id = UUID.randomUUID().toString()
    val overrides = HostConnectionOverrides(candidate.connectTimeoutSeconds, candidate.keepaliveSeconds)
    val needsKey = candidate.identitiesOnly || candidate.identityFiles.isNotEmpty()
    var username by mutableStateOf(candidate.username.orEmpty())
    var authenticationId by mutableStateOf<String?>(null)
}

/** The same endpoint can have multiple accounts. Resolve imported usernames from the live row. */
internal class JumpChoice(
    val id: String,
    val label: String,
    private val endpoint: String,
    private val account: () -> String,
    val imported: Boolean,
) {
    val description: String get() = account().takeIf { it.isNotBlank() }?.let { "$it@$endpoint" } ?: endpoint
}

/**
 * Shared across rows until an external host or credential changes. Implicit saved-host matches
 * must be unique, even if one matches by label and another by hostname. An imported alias takes
 * precedence and a stale explicit mapping never silently falls back to a different host.
 */
internal class SshReviewIndex(
    private val review: SshConfigReview,
    hosts: List<ConnectionProfile>,
    val authentications: List<AuthenticationSummary>,
) {
    private val saved = buildMap<String, String?> {
        for (host in hosts) for (name in setOf(host.label, host.hostname)) {
            put(name, if (containsKey(name)) null else host.id)
        }
    }
    val choices = buildList {
        for (host in hosts) if (host.protocol == ConnectionProtocol.SSH && host.jumpProfileIds.isEmpty()) {
            add(JumpChoice(host.id, host.label, host.endpoint, { host.username }, false))
        }
        for (row in review.rows) if (row.candidate.proxyJumps.isEmpty()) {
            val candidate = row.candidate
            add(JumpChoice(row.id, candidate.alias, "${candidate.hostname}:${candidate.port}", { row.username }, true))
        }
    }
    val choicesById = choices.associateBy { it.id }
    val keyAuthentications = authentications.filter { it.keyId != null }
    val authenticationById = authentications.associateBy { it.id }

    fun jump(raw: String): String? = review.jumps[raw] ?: review.aliases[raw] ?: saved[raw]

    fun valid(row: SshReviewRow): Boolean {
        val candidate = row.candidate
        if (candidate.hostname.isBlank() || row.username.isBlank() || !row.overrides.isValid()) return false
        val authentication = row.authenticationId?.let { authenticationById[it] ?: return false }
        if (row.needsKey && authentication?.keyId == null) return false
        // A target with its own jumps (including this row) is absent from choicesById.
        val jumps = candidate.proxyJumps
        if (jumps.size > 4) return false
        for (i in jumps.indices) {
            val id = jump(jumps[i]) ?: return false
            if (id !in choicesById || (0 until i).any { jump(jumps[it]) == id }) return false
        }
        return true
    }
}
