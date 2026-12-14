package app.zorik.player.testing

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertFalse

/**
 * Fails when a line break in the node's text separates a number from what belongs to it: its unit
 * ("8" | "МБ"), the rest of a digit group ("45" | "000"), the other side of "×", or the second half
 * of a per-second unit ("кбіт/" | "с"). Large font sizes on narrow screens are where this shows.
 */
fun SemanticsNodeInteraction.assertNumbersKeepTheirUnits() {
    val layouts = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    val layout = layouts.single()
    val text = layout.layoutInput.text.text
    for (line in 0 until layout.lineCount - 1) {
        val end = text.substring(layout.getLineStart(line), layout.getLineEnd(line)).trimEnd()
        val next = text.substring(layout.getLineStart(line + 1)).trimStart()
        val afterNumber = end.lastOrNull()?.isDigit() == true &&
            next.firstOrNull()?.let { it.isLetterOrDigit() || it == '×' } == true
        assertFalse(
            "A line break splits \"…${end.takeLast(UNIT_CONTEXT)}\" from \"${next.take(UNIT_CONTEXT)}…\"",
            afterNumber || end.endsWith('/') || end.endsWith('×'),
        )
    }
}

private const val UNIT_CONTEXT = 12
