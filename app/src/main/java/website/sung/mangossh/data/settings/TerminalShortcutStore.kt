package website.sung.mangossh.data.settings

import android.content.Context
import androidx.core.content.edit
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import website.sung.mangossh.domain.HostShortcutPreset
import website.sung.mangossh.domain.TerminalShortcutConfig

/** Stores the global shortcut layout and non-secret, per-host key presets on this device only. */
class TerminalShortcutStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )
    private val _config = MutableStateFlow(readConfig())

    /** Observable shortcut configuration used by settings and all live terminal screens. */
    val config: StateFlow<TerminalShortcutConfig> = _config.asStateFlow()

    /** Atomically validates and persists a complete ordered shortcut configuration. */
    fun save(config: TerminalShortcutConfig) {
        require(config.isValid()) { "Terminal shortcut configuration is invalid." }
        preferences.edit { putString(KEY_CONFIG, TerminalShortcutConfigCodec.encode(config)) }
        _config.value = config
    }

    /** Removes saved customization and restores the bundled default toolbar. */
    fun reset() {
        preferences.edit { remove(KEY_CONFIG) }
        _config.value = TerminalShortcutConfig.defaults()
    }

    private val presetChanges = MutableStateFlow(0L)
    private val presetMutex = Mutex()

    /**
     * Use digests because imported IDs can contain arbitrary text. A null list means that the vault
     * has not opened. Only an authoritative, still-current snapshot may forget an absent host after
     * a backup replacement. A search result or a failed vault read must never clear overrides.
     */
    internal fun presetsFor(
        ids: Flow<List<String>?>,
        canForgetMissing: (List<String>) -> Boolean = { false },
    ): Flow<Map<String, HostShortcutPreset>> =
        combine(ids.distinctUntilChanged(), presetChanges) { profileIds, _ ->
            if (profileIds == null) return@combine emptyMap()
            withContext(Dispatchers.IO) {
                presetMutex.withLock {
                    val values = preferences.all
                    val unused = values.keys.filterTo(mutableSetOf()) { it.startsWith(PRESET_PREFIX) }
                    if (unused.isEmpty()) return@withLock emptyMap()
                    val result = buildMap {
                        for (id in profileIds) {
                            val key = presetKey(id)
                            unused.remove(key)
                            val value = values[key] ?: continue
                            val preset = HostShortcutPreset.entries.firstOrNull { it.name == value } ?: continue
                            if (preset != HostShortcutPreset.GLOBAL) put(id, preset)
                        }
                    }
                    if (unused.isNotEmpty() && canForgetMissing(profileIds)) {
                        preferences.edit { unused.forEach { remove(it) } }
                        presetChanges.update { it + 1 }
                    }
                    result
                }
            }
        }

    /** Read a single host without waiting for a list subscription or pruning any other host. */
    internal suspend fun presetFor(id: String): HostShortcutPreset = withContext(Dispatchers.IO) {
        presetMutex.withLock {
            val value = preferences.all[presetKey(id)]
            HostShortcutPreset.entries.firstOrNull { it.name == value } ?: HostShortcutPreset.GLOBAL
        }
    }

    /** A delayed callback must not resurrect the override of a profile removed while it waited. */
    internal suspend fun setPreset(id: String, preset: HostShortcutPreset, allowed: () -> Boolean = { true }) =
        withContext(Dispatchers.IO) {
            presetMutex.withLock {
                val key = presetKey(id)
                if (!allowed()) return@withLock
                preferences.edit {
                    if (preset == HostShortcutPreset.GLOBAL) remove(key) else putString(key, preset.name)
                }
                presetChanges.update { it + 1 }
            }
        }

    /** Called only after the encrypted vault acknowledges removal of this host. */
    internal suspend fun removeProfile(id: String) = setPreset(id, HostShortcutPreset.GLOBAL)

    private fun presetKey(id: String): String = PRESET_PREFIX + Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(id.encodeToByteArray()))

    private fun readConfig(): TerminalShortcutConfig {
        val encoded = runCatching { preferences.getString(KEY_CONFIG, null) }.getOrNull()
            ?: return TerminalShortcutConfig.defaults()
        return TerminalShortcutConfigCodec.decode(encoded) ?: TerminalShortcutConfig.defaults()
    }

    private companion object {
        const val PREFERENCES_NAME = "mangossh-terminal-shortcuts"
        const val PRESET_PREFIX = "host-preset-"
        const val KEY_CONFIG = "config"
    }
}
