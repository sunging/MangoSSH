package website.sung.mangossh.data.settings

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Stores device-local screen capture and recents-preview protection preference.
 *
 * Excluded from encrypted backups because window privacy is a per-device security
 * policy rather than portable host or credential data.
 */
class ScreenSecurityStore(context: Context) {
    private val store = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val _blockScreenshots = MutableStateFlow(readBlockScreenshots())

    /** Whether screenshots, screen recording, and recents thumbnails are blocked while unlocked. */
    val blockScreenshots: StateFlow<Boolean> = _blockScreenshots.asStateFlow()

    fun setBlockScreenshots(enabled: Boolean) {
        store.edit { putBoolean(KEY_BLOCK_SCREENSHOTS, enabled) }
        _blockScreenshots.value = enabled
    }

    private fun readBlockScreenshots(): Boolean = runCatching {
        store.getBoolean(KEY_BLOCK_SCREENSHOTS, false)
    }.getOrDefault(false)

    private companion object {
        const val PREFERENCES_NAME = "mangossh-screen-security"
        const val KEY_BLOCK_SCREENSHOTS = "block_screenshots"
    }
}
