package website.sung.mangossh.session

import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.data.vault.PortForwardType
import website.sung.mangossh.data.vault.VaultSnapshot
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.session.ssh.SshFailure

/** The automatic-start preference does not change the endpoints of an existing listener. */
internal fun PortForwardRule.sameListenerAs(other: PortForwardRule): Boolean =
    this == other || copy(startOnConnect = other.startOnConnect) == other

/** A profile ID alone cannot establish that an authenticated carrier reaches the requested server. */
internal fun ConnectionProfile.sameForwardTargetAs(other: ConnectionProfile): Boolean =
    id == other.id && hostname == other.hostname && port == other.port && username == other.username &&
        route == other.route && jumpProfileIds == other.jumpProfileIds

/** Mirrors the ordered SSH route established from the original vault revision at dial time. */
internal fun ConnectionProfile.sessionRoute(hosts: List<ConnectionProfile>): SessionRoute {
    val jumps = jumpProfileIds.mapNotNull { id -> hosts.firstOrNull { it.id == id } }
    return SessionRoute(jumps.firstOrNull()?.route ?: route, jumps.map { SessionJump(it.id, it.endpoint, it.username) })
}

/** Labels are cosmetic. Only the endpoint, account and network path affect an existing connection. */
internal fun TerminalSessionState.matchesForwardHost(profile: ConnectionProfile, savedRoute: SessionRoute): Boolean =
    profileId == profile.id && endpoint == profile.endpoint && (username == null || username == profile.username) &&
        (route == null || route == savedRoute)

/** A server may still be processing the cancellation until its SSH transport closes. */
internal fun PortForwardRuntimeState.awaitingRemoteStop(session: TerminalSessionState?): Boolean =
    phase == PortForwardRuntimePhase.STOPPED && stopOutcome == PortForwardStopOutcome.UNCONFIRMED &&
        session != null && session.id == sessionId && session.phase == TerminalSessionPhase.OPEN

/** Reads the saved rule and its host from one revision, including after an authentication wait. */
internal fun VaultSnapshot.forwardProfile(rule: PortForwardRule, automatic: Boolean): ConnectionProfile? {
    val saved = portForwards.firstOrNull { it.id == rule.id } ?: return null
    if (!saved.sameListenerAs(rule) || (automatic && !saved.startOnConnect)) return null
    return profiles.firstOrNull { it.id == rule.profileId }
}

/** A later retry cannot transfer an earlier start's authorization to a different server. */
internal fun PortForwardRecovery.Intent.currentProfile(snapshot: VaultSnapshot): ConnectionProfile? =
    snapshot.forwardProfile(rule, requiresAutoStart)?.takeIf {
        (profile == null || profile.sameForwardTargetAs(it)) &&
            (route == null || route == it.sessionRoute(snapshot.profiles))
    }

/**
 * Saving an edit leaves a live tunnel and its TCP clients on their original target.
 * Deleting either owner stops it. Pending starts and retries must always match the saved rule.
 */
internal fun PortForwardRecovery.Intent.canKeep(snapshot: VaultSnapshot): Boolean {
    if (!listening || lost.isCompleted) return currentProfile(snapshot) != null
    return snapshot.portForwards.any { it.id == rule.id } && snapshot.profiles.any { it.id == rule.profileId }
}

/** Distinguish a deletion from a changed target when an in-flight start ceases to match. */
internal fun PortForwardRecovery.Intent.obsoleteReason(snapshot: VaultSnapshot): PortForwardExitReason =
    if (snapshot.portForwards.none { it.id == rule.id } || snapshot.profiles.none { it.id == rule.profileId })
        PortForwardExitReason.OWNER_REMOVED else PortForwardExitReason.CONFIGURATION_CHANGED

/** Retry lost transports only. A declined prompt, invalid binding, or policy rejection is terminal. */
internal fun canRetryForward(error: Throwable): Boolean = when (error) {
    is SshFailure -> when (error.category) {
        SshFailure.Category.CONNECT, SshFailure.Category.CLOSED, SshFailure.Category.KEEPALIVE -> true
        else -> false
    }
    is java.net.BindException -> false
    is java.io.IOException -> true
    else -> false
}

/** A late approval may never transfer to a new listener, even on the same surviving carrier. */
internal fun PortForwardRuntimeState.ownsListener(expected: PortForwardRuntimeState): Boolean =
    phase == PortForwardRuntimePhase.ACTIVE && expected.phase == PortForwardRuntimePhase.ACTIVE &&
        listenerGeneration > 0 && listenerGeneration == expected.listenerGeneration &&
        runtimeId == expected.runtimeId && sessionId == expected.sessionId && rule == expected.rule

/** Only local and SOCKS listeners yield a phone address. Wildcards need a usable loopback endpoint. */
internal fun PortForwardRuntimeState.localClientAddress(): String? {
    if (phase != PortForwardRuntimePhase.ACTIVE || rule.type == PortForwardType.REMOTE) return null
    val address = boundAddress ?: return null
    val port = address.substringAfterLast(':')
    return when (address.substringBeforeLast(':')) {
        "0.0.0.0" -> "127.0.0.1:$port"
        "[::]", "[0:0:0:0:0:0:0:0]" -> "[::1]:$port"
        else -> address
    }
}

/** A failed stop must remain visible even when the rule has already been deleted. */
internal val PortForwardRuntimeState.needsCleanup: Boolean
    get() = stopOutcome == PortForwardStopOutcome.UNCONFIRMED || stopOutcome == PortForwardStopOutcome.FAILED

/**
 * A saved edit never relabels the live listener. A previous listener awaiting shutdown
 * has its own identity and cannot expose edit or start actions for the replacement rule.
 */
internal class PortForwardConfiguration(
    val saved: PortForwardRule?,
    val runtime: PortForwardRuntimeState?,
    val session: TerminalSessionState?,
) {
    val key = saved?.id ?: requireNotNull(runtime).runtimeId
    val running = runtime?.takeIf { it.phase.isRunning }
    val listener = running ?: runtime?.takeIf { it.needsCleanup }
    val displayed = listener?.rule ?: requireNotNull(saved)

    fun differsFromSaved(profile: ConnectionProfile?, route: SessionRoute?): Boolean =
        saved != null && listener != null && (!displayed.sameListenerAs(saved) ||
            (session != null && profile != null && route != null && !session.matchesForwardHost(profile, route)))
}

/** Keep unsaved live listeners and uncertain shutdowns visible until their actual carrier retires. */
internal fun forwardConfigurations(
    saved: List<PortForwardRule>,
    states: List<PortForwardRuntimeState>,
    sessions: List<TerminalSessionState>,
): List<PortForwardConfiguration> {
    val sessionsById = sessions.associateBy { it.id }
    val remaining = states.associateByTo(linkedMapOf()) { it.runtimeId }
    fun row(rule: PortForwardRule?, state: PortForwardRuntimeState?): PortForwardConfiguration {
        val session = state?.let { sessionsById[it.sessionId] }
        val visible = state?.takeIf { it.phase.isRunning || it.phase == PortForwardRuntimePhase.FAILED || it.awaitingRemoteStop(session) }
        return PortForwardConfiguration(rule, visible, session)
    }
    return buildList {
        saved.forEach { add(row(it, remaining.remove(it.id))) }
        remaining.values.forEach { state ->
            if (state.phase.isRunning || state.stopOutcome == PortForwardStopOutcome.FAILED ||
                state.awaitingRemoteStop(sessionsById[state.sessionId])) add(row(null, state))
        }
    }
}
