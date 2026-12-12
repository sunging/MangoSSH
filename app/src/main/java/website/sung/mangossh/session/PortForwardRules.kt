package website.sung.mangossh.session

import website.sung.mangossh.data.vault.PortForwardRule
import website.sung.mangossh.data.vault.VaultSnapshot
import website.sung.mangossh.domain.ConnectionProfile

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
