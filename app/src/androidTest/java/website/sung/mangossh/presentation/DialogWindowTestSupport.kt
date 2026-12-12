package website.sung.mangossh.presentation

import android.graphics.Rect
import android.os.SystemClock
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Compose can already be idle while the window manager is handing focus to a dialog
 * or resizing its content for the IME. Wait for a stable, unobscured anchor before
 * scrolling or tapping. Physical keyboards need not raise a software keyboard.
 */
internal fun ComposeTestRule.awaitDialogWindow(anchor: SemanticsNodeInteraction, imeVisible: Boolean? = null) {
    var lastFrame: Rect? = null
    var lastBottom = Float.NaN
    var stableSince = 0L
    waitUntil(15_000) {
        val node = anchor.fetchSemanticsNode()
        val ready = runOnUiThread {
            val view = (node.root as ViewRootForTest).view
            val insets = ViewCompat.getRootWindowInsets(view)
            val frame = Rect().also(view::getWindowVisibleDisplayFrame)
            val bottom = node.positionOnScreen.y + node.size.height
            val clear = view.hasWindowFocus() && node.layoutInfo.isAttached && node.layoutInfo.isPlaced &&
                node.size.height > 0 && bottom <= frame.bottom && bottom == lastBottom && frame == lastFrame &&
                (imeVisible == null || insets?.isVisible(WindowInsetsCompat.Type.ime()) == imeVisible)
            lastFrame = frame
            lastBottom = bottom
            clear
        }
        val now = SystemClock.uptimeMillis()
        if (!ready) stableSince = 0L else if (stableSince == 0L) stableSince = now
        ready && now - stableSince >= 350L
    }
}
