package website.sung.mangossh.presentation

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Compose measures each button, row gap and outer padding independently, including at fractional densities. */
internal fun Density.expectedShortcutHeightPx(rows: Int): Int {
    val visualHeight = maxOf(40.dp, 24.sp.toDp() + 8.dp)
    val buttonPx = (visualHeight + 8.dp).roundToPx()
    val spacingPx = 2.dp.roundToPx()
    return rows * buttonPx + (rows - 1) * spacingPx + 2 * spacingPx
}
