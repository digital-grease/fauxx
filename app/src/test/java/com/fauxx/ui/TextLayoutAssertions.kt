package com.fauxx.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** The text layout of a Text node, as the semantics action reports it. */
fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
    val results = mutableListOf<TextLayoutResult>()
    val action = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
    checkNotNull(action) { "node has no text layout" }
    action(results)
    return results.single()
}

/**
 * Fails if the text is cut short (clipped or ellipsized) or if a line breaks inside a word.
 * A line may end at whitespace, after a hyphen, or after a slash.
 *
 * "Cut short" is checked line by line: every character is on a line, and every line lies inside
 * the Text's own size. ([TextLayoutResult.hasVisualOverflow] is not used: the layout the
 * semantics action returns reports a width overflow for any Text narrower than its constraints.)
 */
fun TextLayoutResult.assertWholeAndBrokenBetweenWords(what: String) {
    val text = layoutInput.text.text
    val detail = "\"$text\" (constraints ${layoutInput.constraints}, size $size, lines $lineCount)"
    assertTrue("$what loses characters: $detail", getLineEnd(lineCount - 1) >= text.length)
    for (line in 0 until lineCount) {
        assertFalse("$what is ellipsized: $detail", isLineEllipsized(line))
        assertTrue(
            "$what line $line runs past the right edge (${getLineRight(line)}): $detail",
            getLineRight(line) <= size.width + 0.5f
        )
        assertTrue(
            "$what line $line runs past the bottom (${getLineBottom(line)}): $detail",
            getLineBottom(line) <= size.height + 0.5f
        )
    }
    for (line in 0 until lineCount - 1) {
        val end = getLineEnd(line)
        if (end <= 0 || end >= text.length) continue
        val before = text[end - 1]
        val after = text[end]
        val atBreak = before.isWhitespace() || after.isWhitespace() || before == '-' || before == '/'
        assertFalse(
            "$what breaks inside a word after \"${text.substring(0, end)}\": \"$text\"",
            !atBreak
        )
    }
}
