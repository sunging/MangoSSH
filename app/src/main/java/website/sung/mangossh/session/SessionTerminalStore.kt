package website.sung.mangossh.session

import androidx.compose.ui.graphics.Color
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory
import website.sung.mangossh.domain.TerminalAppearance
import website.sung.mangossh.domain.TerminalBehavior

/**
 * Retains terminal emulators while their transports run, including when no
 * terminal composable is currently attached.
 *
 * ConnectBot's emulator is explicitly service-compatible and owns its
 * scrollback internally. Holding it here prevents background output from being
 * dropped when Compose removes a terminal screen from composition.
 */
internal class SessionTerminalStore(
    private val onKeyboardInput: (sessionId: String, bytes: ByteArray) -> Unit,
    private val onResize: (sessionId: String, columns: Int, rows: Int) -> Unit,
    private val appearanceProvider: () -> TerminalAppearance,
    private val behaviorProvider: () -> TerminalBehavior,
) {
    private val emulators = ConcurrentHashMap<String, TerminalEmulator>()
    private val _clipboardCopies = MutableSharedFlow<TerminalClipboardCopy>(extraBufferCapacity = 8)

    /**
     * Whether a terminal UI is on screen. New emulators inherit this so a
     * session started while the app is backgrounded does not run at frame
     * cadence for a screen nobody is looking at.
     */
    private val stateLock = Any()
    @Volatile
    private var displayActive = true
    @Volatile private var visibleSessionId: String? = null

    /** UI-only OSC 52 copy requests; no clipboard content is persisted or logged. */
    val clipboardCopies = _clipboardCopies.asSharedFlow()

    /**
     * Creates the terminal before the transport can start producing output.
     *
     * [behaviorProvider] is read once here: scrollback size, bold-as-bright,
     * and URL auto-detection are emulator construction parameters, so a
     * change to the stored preference only takes effect for sessions created
     * afterward, matching how [appearanceProvider] already behaves at
     * creation time (live sessions instead pick up appearance changes via
     * [applyAppearance]).
     */
    fun create(sessionId: String) {
        val appearance = appearanceProvider()
        val scheme = appearance.colorScheme
        val behavior = behaviorProvider()
        val emulator = TerminalEmulatorFactory.create(
            initialRows = INITIAL_ROWS,
            initialCols = INITIAL_COLUMNS,
            defaultForeground = Color(scheme.defaultForegroundArgb),
            defaultBackground = Color(scheme.defaultBackgroundArgb),
            onKeyboardInput = { bytes -> onKeyboardInput(sessionId, bytes) },
            onResize = { dimensions -> onResize(sessionId, dimensions.columns, dimensions.rows) },
            onClipboardCopy = { selected ->
                _clipboardCopies.tryEmit(TerminalClipboardCopy(sessionId = sessionId, text = selected))
            },
            autoDetectUrls = behavior.autoDetectUrls,
            boldAsBright = behavior.boldAsBright,
            maxScrollbackLines = behavior.scrollbackLines,
        )
        emulator.applyColorScheme(
            ansiColors = scheme.ansiColors.toIntArray(),
            defaultForeground = scheme.defaultForegroundArgb,
            defaultBackground = scheme.defaultBackgroundArgb,
        )
        synchronized(stateLock) {
            check(emulators.putIfAbsent(sessionId, emulator) == null) {
                "A terminal emulator already exists for this session."
            }
            emulator.setDisplayActive(displayActive && visibleSessionId == sessionId)
        }
    }

    /**
     * Propagates the app's foreground state to every retained emulator. While
     * inactive they coalesce snapshot rebuilds instead of running at frame
     * cadence; returning to active forces one repaint per emulator.
     */
    fun setDisplayActive(active: Boolean) {
        synchronized(stateLock) {
            displayActive = active
            emulators.forEach { (id, emulator) -> emulator.setDisplayActive(active && id == visibleSessionId) }
        }
    }

    /** Only the actually visible terminal renders frames; hidden transports still parse output. */
    fun setVisibleSession(sessionId: String?) {
        synchronized(stateLock) {
            visibleSessionId = sessionId
            emulators.forEach { (id, emulator) -> emulator.setDisplayActive(displayActive && id == sessionId) }
        }
    }

    /** Returns the live emulator for a visible session, if it has not ended. */
    fun terminalFor(sessionId: String): TerminalEmulator? = emulators[sessionId]

    /** Updates color rendering for all retained sessions without touching their transports. */
    fun applyAppearance(appearance: TerminalAppearance) {
        val scheme = appearance.colorScheme
        val ansiColors = scheme.ansiColors.toIntArray()
        emulators.values.forEach { emulator ->
            emulator.applyColorScheme(
                ansiColors = ansiColors,
                defaultForeground = scheme.defaultForegroundArgb,
                defaultBackground = scheme.defaultBackgroundArgb,
            )
        }
    }

    /** Writes transport bytes even while the UI is backgrounded. */
    fun append(sessionId: String, bytes: ByteArray) {
        emulators[sessionId]?.writeInput(bytes)
    }

    /**
     * Releases the emulator once a transport has fully ended. Closing it frees
     * the native terminal, which otherwise pins the emulator and its scrollback
     * for the life of the process.
     */
    fun remove(sessionId: String) {
        synchronized(stateLock) { emulators.remove(sessionId) }?.close()
    }

    private companion object {
        const val INITIAL_COLUMNS = 80
        const val INITIAL_ROWS = 24
    }
}
