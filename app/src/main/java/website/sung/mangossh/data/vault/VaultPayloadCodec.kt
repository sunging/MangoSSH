package website.sung.mangossh.data.vault

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import website.sung.mangossh.domain.*
import website.sung.mangossh.domain.AuthenticationMethod
import website.sung.mangossh.domain.ConnectionProfile
import website.sung.mangossh.domain.ConnectionProtocol
import website.sung.mangossh.domain.ConnectionRoute

/** Versioned JSON payload kept inside the authenticated encrypted vault. */
internal object VaultPayloadCodec {
    /** JSON coercions must not turn malformed booleans, numbers or collections into defaults. */
    private fun validateTypes(root: JSONObject) {
        val integers = setOf("schemaVersion", "port", "position", "connectionCount", "lastConnectedAtEpochMillis", "createdAtEpochMillis", "trustedAtEpochMillis", "bindPort", "destinationPort", "connectTimeoutSeconds", "keepaliveSeconds", "backgroundMultiplier", "authorizationSeconds")
        val booleans = setOf("legacySshAlgorithms", "agentForwarding", "favorite", "requiresPassphrase", "appendNewline", "startOnConnect", "confirmEachSignature", "requireReauthentication")
        val arrays = setOf("profiles", "keys", "authentications", "passwords", "knownHosts", "snippets", "portForwards")
        fun checkObject(value: JSONObject, top: Boolean) {
            value.keys().forEach { name ->
                val item = value.get(name)
                val nullable = name in setOf("authenticationId", "keyId", "passwordId", "password", "startupSnippetId", "destinationHost", "destinationPort", "webDavConfig", "connectTimeoutSeconds", "keepaliveSeconds", "backgroundMultiplier", "terminalType", "allowedKeyIds", "requireReauthentication", "savedPassphrase")
                if (item == JSONObject.NULL) {
                    require(nullable)
                } else when {
                    name in setOf("overrides", "agentPolicy", "workspace") -> { require(item is JSONObject); checkObject(item, false) }
                    name in setOf("allowedKeyIds", "jumpProfileIds") -> {
                        require(item is JSONArray)
                        repeat(item.length()) { require(item.get(it) is String) }
                    }
                    name in setOf("terminalType", "mode", "name", "sessionId", "moshServerCommand") -> require(item is String)
                    top && name in arrays -> {
                        require(item is JSONArray)
                        repeat(item.length()) { checkObject(item.getJSONObject(it), false) }
                    }
                    top && name == "webDavConfig" -> { require(item is JSONObject); checkObject(item, false) }
                    name in integers -> {
                        require(item is Int || item is Long)
                        if (name in setOf("schemaVersion", "port", "position", "connectionCount", "bindPort", "destinationPort", "connectTimeoutSeconds", "keepaliveSeconds", "backgroundMultiplier", "authorizationSeconds")) require((item as Number).toLong() in Int.MIN_VALUE..Int.MAX_VALUE)
                    }
                    name in booleans -> require(item is Boolean)
                    name in setOf("id", "label", "hostname", "username", "protocol", "route", "authentication", "authenticationId", "keyId", "passwordId", "startupSnippetId", "algorithm", "publicKey", "fingerprint", "privateKeyPem", "keyBlobBase64", "script", "profileId", "type", "bindHost", "destinationHost", "endpoint", "password", "remoteFileName", "savedPassphrase") -> require(item is String)
                }
            }
        }
        checkObject(root, true)
    }

    fun encode(snapshot: VaultSnapshot): ByteArray {
        val profiles = JSONArray().apply {
            snapshot.profiles.forEach { profile ->
                put(
                    JSONObject().apply {
                        put("id", profile.id)
                        put("label", profile.label)
                        put("hostname", profile.hostname)
                        put("port", profile.port)
                        put("username", profile.username)
                        put("protocol", profile.protocol.name)
                        profile.moshServerCommand?.let { put("moshServerCommand", it) }
                        put("route", profile.route.name)
                        put("authentication", profile.authentication.name)
                        put("authenticationId", profile.authenticationId ?: JSONObject.NULL)
                        put("startupSnippetId", profile.startupSnippetId ?: JSONObject.NULL)
                        put("agentForwarding", profile.agentForwarding)
                        put("legacySshAlgorithms", profile.legacySshAlgorithms)
                        put("overrides", JSONObject().apply {
                            put("connectTimeoutSeconds", profile.overrides.connectTimeoutSeconds ?: JSONObject.NULL)
                            put("keepaliveSeconds", profile.overrides.keepaliveSeconds ?: JSONObject.NULL)
                            put("backgroundMultiplier", profile.overrides.backgroundMultiplier ?: JSONObject.NULL)
                            put("terminalType", profile.overrides.terminalType?.name ?: JSONObject.NULL)
                        })
                        put("agentPolicy", JSONObject().apply {
                            put("allowedKeyIds", profile.agentPolicy.allowedKeyIds?.let(::JSONArray) ?: JSONObject.NULL)
                            put("confirmEachSignature", profile.agentPolicy.confirmEachSignature)
                            put("authorizationSeconds", profile.agentPolicy.authorizationSeconds)
                        })
                        put("requireReauthentication", profile.requireReauthentication ?: JSONObject.NULL)
                        put("workspace", JSONObject().apply {
                            put("mode", profile.workspace.mode.name)
                            put("name", profile.workspace.name)
                            put("sessionId", profile.workspace.sessionId)
                        })
                        put("jumpProfileIds", JSONArray(profile.jumpProfileIds))
                        put("favorite", profile.favorite)
                        put("position", profile.position)
                        put("lastConnectedAtEpochMillis", profile.lastConnectedAtEpochMillis)
                        put("connectionCount", profile.connectionCount)
                    },
                )
            }
        }
        val keys = JSONArray().apply {
            snapshot.keys.forEach { key ->
                put(
                    JSONObject().apply {
                        put("id", key.id)
                        put("label", key.label)
                        put("algorithm", key.algorithm)
                        put("publicKey", key.publicKey)
                        put("fingerprint", key.fingerprint)
                        put("privateKeyPem", key.privateKeyPem)
                        put("requiresPassphrase", key.requiresPassphrase)
                        put("createdAtEpochMillis", key.createdAtEpochMillis)
                        key.savedPassphrase?.let { put("savedPassphrase", it) }
                    },
                )
            }
        }
        val knownHosts = JSONArray().apply {
            snapshot.knownHosts.forEach { hostKey ->
                put(
                    JSONObject().apply {
                        put("hostname", hostKey.hostname)
                        put("port", hostKey.port)
                        put("algorithm", hostKey.algorithm)
                        put("keyBlobBase64", hostKey.keyBlobBase64)
                        put("fingerprint", hostKey.fingerprint)
                        put("trustedAtEpochMillis", hostKey.trustedAtEpochMillis)
                    },
                )
            }
        }
        val snippets = JSONArray().apply {
            snapshot.snippets.forEach { snippet ->
                put(
                    JSONObject().apply {
                        put("id", snippet.id)
                        put("label", snippet.label)
                        put("script", snippet.script)
                        put("appendNewline", snippet.appendNewline)
                    },
                )
            }
        }
        val portForwards = JSONArray().apply {
            snapshot.portForwards.forEach { forward ->
                put(
                    JSONObject().apply {
                        put("id", forward.id)
                        put("profileId", forward.profileId)
                        put("type", forward.type.name)
                        put("bindHost", forward.bindHost)
                        put("bindPort", forward.bindPort)
                        put("destinationHost", forward.destinationHost ?: JSONObject.NULL)
                        put("destinationPort", forward.destinationPort ?: JSONObject.NULL)
                        put("startOnConnect", forward.startOnConnect)
                    },
                )
            }
        }
        return JSONObject()
            .put("schemaVersion", snapshot.schemaVersion)
            .put("profiles", profiles)
            .put("keys", keys)
            .put("authentications", JSONArray().apply {
                snapshot.authentications.forEach { authentication ->
                    put(JSONObject().apply {
                        put("id", authentication.id)
                        put("label", authentication.label)
                        put("password", authentication.password ?: JSONObject.NULL)
                        put("keyId", authentication.keyId ?: JSONObject.NULL)
                        put("createdAtEpochMillis", authentication.createdAtEpochMillis)
                    })
                }
            })
            .put("knownHosts", knownHosts)
            .put("snippets", snippets)
            .put("portForwards", portForwards)
            .put(
                "webDavConfig",
                snapshot.webDavConfig?.let { config ->
                    JSONObject().apply {
                        put("endpoint", config.endpoint)
                        put("username", config.username)
                        put("password", config.password)
                        put("remoteFileName", config.remoteFileName)
                    }
                } ?: JSONObject.NULL,
            )
            .toString()
            .encodeToByteArray()
    }

    fun decode(bytes: ByteArray): VaultSnapshot {
        val root = JSONObject(bytes.decodeToString())
        validateTypes(root)
        val schemaVersion = root.optInt("schemaVersion", 0)
        if (schemaVersion !in 1..VaultSnapshot.CURRENT_SCHEMA_VERSION) throw BackupException(BackupFailure.VERSION)
        val profiles = root.optJSONArray("profiles")?.toProfiles(schemaVersion).orEmpty().let {
            if (schemaVersion < 5) it.assignLegacyDisplayOrder() else it
        }
        val keys = root.optJSONArray("keys")?.toKeys().orEmpty()
        val authentications = root.optJSONArray("authentications")?.let { values ->
            List(values.length()) { index ->
                val value = values.getJSONObject(index)
                StoredAuthentication(value.getString("id"), value.getString("label"), value.optionalString("password"),
                    value.optionalString("keyId"), value.optLong("createdAtEpochMillis", 0L))
            }
        }.orEmpty()
        val knownHosts = root.optJSONArray("knownHosts")?.toKnownHosts().orEmpty()
        val snippets = root.optJSONArray("snippets")?.toSnippets().orEmpty()
        val portForwards = root.optJSONArray("portForwards")?.toPortForwards().orEmpty()
        val webDavConfig = root.optJSONObject("webDavConfig")?.toWebDavConfig()
        return VaultSnapshot(
            schemaVersion = VaultSnapshot.CURRENT_SCHEMA_VERSION,
            profiles = profiles,
            keys = keys,
            authentications = authentications,
            knownHosts = knownHosts,
            snippets = snippets,
            portForwards = portForwards,
            webDavConfig = webDavConfig,
        ).let { if (schemaVersion < 8 || !root.has("authentications")) migrateAuthentications(it, root) else it }
            .also(BackupValidator::validate)
            .let { it.copy(knownHosts = normalizeHostKeyAliases(it.knownHosts)) }
    }

    private fun JSONObject.nullableInt(name: String): Int? = if (isNull(name)) null else getInt(name)
    private fun JSONArray.stringList(): List<String> = List(length()) { getString(it) }

    private fun JSONArray.toProfiles(schemaVersion: Int): List<ConnectionProfile> = buildList {
        repeat(length()) { index ->
            val value = getJSONObject(index)
            add(
                ConnectionProfile(
                    id = value.getString("id"),
                    label = value.getString("label"),
                    hostname = value.getString("hostname"),
                    port = value.getInt("port"),
                    username = value.getString("username"),
                    protocol = value.enumOrDefault("protocol", ConnectionProtocol.SSH),
                    moshServerCommand = value.optionalString("moshServerCommand"),
                    route = value.connectionRoute(schemaVersion),
                    authentication = value.authenticationMethod(schemaVersion),
                    authenticationId = if (schemaVersion >= 8) value.optionalString("authenticationId") else null,
                    startupSnippetId = value.optionalString("startupSnippetId"),
                    agentForwarding = value.optBoolean("agentForwarding", false),
                    legacySshAlgorithms = value.optBoolean("legacySshAlgorithms", false),
                    overrides = value.optJSONObject("overrides")?.let { policy ->
                        HostConnectionOverrides(policy.nullableInt("connectTimeoutSeconds"), policy.nullableInt("keepaliveSeconds"),
                            policy.nullableInt("backgroundMultiplier"), policy.optionalString("terminalType")?.let(SshTerminalType::valueOf))
                    } ?: HostConnectionOverrides(),
                    agentPolicy = value.optJSONObject("agentPolicy")?.let { policy ->
                        HostAgentPolicy(policy.optJSONArray("allowedKeyIds")?.stringList(),
                            policy.optBoolean("confirmEachSignature", false), policy.optInt("authorizationSeconds", 0))
                    } ?: HostAgentPolicy(),
                    requireReauthentication = if (value.isNull("requireReauthentication")) null else value.getBoolean("requireReauthentication"),
                    workspace = value.optJSONObject("workspace")?.let { workspace ->
                        TmuxWorkspace(workspace.enumOrDefault("mode", WorkspaceMode.DISABLED), workspace.optString("name", ""), workspace.optString("sessionId", ""))
                    } ?: TmuxWorkspace(),
                    jumpProfileIds = value.optJSONArray("jumpProfileIds")?.stringList().orEmpty(),
                    favorite = value.optBoolean("favorite", false),
                    position = value.optInt("position", index),
                    lastConnectedAtEpochMillis = value.optLong("lastConnectedAtEpochMillis", 0L),
                    connectionCount = value.optInt("connectionCount", 0),
                ),
            )
        }
    }

    /** Schemas 1-7 used exclusive methods; schema 8 offers automatic credentials or Tailscale SSH. */
    private fun JSONObject.authenticationMethod(schema: Int): AuthenticationMethod {
        val method = optionalString("authentication") ?: if (schema < 8) "PRIVATE_KEY" else "AUTOMATIC"
        require(method in setOf("AUTOMATIC", "PRIVATE_KEY", "PASSWORD", "KEYBOARD_INTERACTIVE", "TAILSCALE_SSH"))
        return if (method == "TAILSCALE_SSH") AuthenticationMethod.TAILSCALE_SSH else AuthenticationMethod.AUTOMATIC
    }

    /**
     * Stable IDs depend only on credential references, never on secret bytes. Combining both
     * legacy references preserves inactive credentials, while unused keys remain manageable.
     * The structural fallback also preserves locally written, unpublished schema-8 drafts.
     */
    private fun migrateAuthentications(snapshot: VaultSnapshot, root: JSONObject): VaultSnapshot {
        val result = linkedMapOf<Pair<String?, String?>, StoredAuthentication>()
        val legacyPasswords = root.optJSONArray("passwords")
        val passwords = legacyPasswords?.let { values -> List(values.length()) { values.getJSONObject(it) } }.orEmpty()
        require(passwords.map { it.getString("id") }.distinct().size == passwords.size)
        fun entry(keyId: String?, passwordId: String?): StoredAuthentication? {
            if (keyId == null && passwordId == null) return null
            return result.getOrPut(keyId to passwordId) {
                val key = keyId?.let { id -> requireNotNull(snapshot.keys.firstOrNull { it.id == id }) }
                val password = passwordId?.let { id -> requireNotNull(passwords.firstOrNull { it.getString("id") == id }) }
                val stable = "mangossh-auth:${keyId?.length ?: -1}:$keyId:${passwordId?.length ?: -1}:$passwordId"
                StoredAuthentication(UUID.nameUUIDFromBytes(stable.encodeToByteArray()).toString(),
                    key?.label ?: requireNotNull(password).getString("label"), password?.getString("password"), keyId,
                    key?.createdAtEpochMillis ?: password?.optLong("createdAtEpochMillis", 0L) ?: 0L)
            }
        }
        val oldProfiles = root.optJSONArray("profiles")?.let { values ->
            List(values.length()) { values.getJSONObject(it) }.associateBy { it.getString("id") }
        }.orEmpty()
        val profiles = snapshot.profiles.map { profile ->
            val old = oldProfiles.getValue(profile.id)
            profile.copy(authenticationId = entry(old.optionalString("keyId"), old.optionalString("passwordId"))?.id)
        }
        snapshot.keys.filter { key -> result.keys.none { it.first == key.id } }.forEach { entry(it.id, null) }
        passwords.filter { password -> result.keys.none { it.second == password.getString("id") } }.forEach { entry(null, it.getString("id")) }
        return snapshot.copy(profiles = profiles, authentications = result.values.toList())
    }

    /**
     * Vault schema 4 and earlier had no persisted manual order; the host list was always shown
     * sorted by favorite-first then label. Assigning [ConnectionProfile.position] from that same
     * order keeps a just-upgraded manual list looking exactly as it did before the upgrade.
     */
    private fun List<ConnectionProfile>.assignLegacyDisplayOrder(): List<ConnectionProfile> =
        sortedWith(compareByDescending<ConnectionProfile> { it.favorite }.thenBy { it.label.lowercase() })
            .mapIndexed { index, profile -> profile.copy(position = index) }

    private fun JSONArray.toKeys(): List<StoredSshKey> = buildList {
        repeat(length()) { index ->
            val value = getJSONObject(index)
            add(
                StoredSshKey(
                    id = value.getString("id"),
                    label = value.getString("label"),
                    algorithm = value.getString("algorithm"),
                    publicKey = value.getString("publicKey"),
                    fingerprint = value.getString("fingerprint"),
                    privateKeyPem = value.optString("privateKeyPem"),
                    requiresPassphrase = value.optBoolean("requiresPassphrase", false),
                    createdAtEpochMillis = value.optLong("createdAtEpochMillis", 0L),
                    savedPassphrase = if (value.isNull("savedPassphrase")) null else value.getString("savedPassphrase"),
                ),
            )
        }
    }

    private fun JSONArray.toKnownHosts(): List<TrustedHostKey> = buildList {
        repeat(length()) { index ->
            val value = getJSONObject(index)
            add(
                TrustedHostKey(
                    hostname = value.getString("hostname"),
                    port = value.getInt("port"),
                    algorithm = value.getString("algorithm"),
                    keyBlobBase64 = value.getString("keyBlobBase64"),
                    fingerprint = value.getString("fingerprint"),
                    trustedAtEpochMillis = value.optLong("trustedAtEpochMillis", 0L),
                ),
            )
        }
    }

    private fun JSONArray.toSnippets(): List<CommandSnippet> = buildList {
        repeat(length()) { index ->
            val value = getJSONObject(index)
            add(
                CommandSnippet(
                    id = value.getString("id"),
                    label = value.getString("label"),
                    script = value.getString("script"),
                    appendNewline = value.optBoolean("appendNewline", true),
                ),
            )
        }
    }

    private fun JSONArray.toPortForwards(): List<PortForwardRule> = buildList {
        repeat(length()) { index ->
            val value = getJSONObject(index)
            add(
                PortForwardRule(
                    id = value.getString("id"),
                    profileId = value.getString("profileId"),
                    type = value.enumOrDefault("type", PortForwardType.LOCAL),
                    bindHost = value.optString("bindHost", "127.0.0.1"),
                    bindPort = value.getInt("bindPort"),
                    destinationHost = value.optionalString("destinationHost"),
                    destinationPort = if (value.isNull("destinationPort")) null else value.getInt("destinationPort"),
                    startOnConnect = value.optBoolean("startOnConnect", false),
                ),
            )
        }
    }

    private fun JSONObject.toWebDavConfig(): WebDavConfig = WebDavConfig(
        endpoint = getString("endpoint"),
        username = getString("username"),
        password = getString("password"),
        remoteFileName = optString("remoteFileName", "mangossh-vault.mssh"),
    )

    private fun JSONObject.optionalString(name: String): String? =
        if (isNull(name)) null else getString(name)

    private inline fun <reified T : Enum<T>> JSONObject.enumOrDefault(name: String, fallback: T): T =
        if (!has(name)) fallback else enumValueOf<T>(getString(name))

    /**
     * Missing route fields are accepted only for legacy payloads and mean
     * direct routing. An explicit unknown value is always rejected so TSNET can
     * never silently become a public-network connection.
     */
    private fun JSONObject.connectionRoute(schemaVersion: Int): ConnectionRoute {
        if (!has("route") || isNull("route")) {
            require(schemaVersion < 4) { "Vault schema 4 profile is missing its route" }
            return ConnectionRoute.DIRECT
        }
        val serialized = getString("route")
        return ConnectionRoute.entries.firstOrNull { it.name == serialized }
            ?: throw IllegalArgumentException("Unsupported connection route")
    }
}
