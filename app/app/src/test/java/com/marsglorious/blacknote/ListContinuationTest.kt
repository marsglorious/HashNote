package com.marsglorious.blacknote

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.marsglorious.blacknote.viewmodel.continueListInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Plain JUnit tests for automatic list continuation on Enter.
 * Tests the extracted pure helper [continueListInput] with no Android runtime.
 *
 *  - Enter on "- item"  → new line starts with "- "
 *  - Enter on "1. item" → new line starts with "2. "
 *  - Enter on "- "      → remove the empty bullet and exit list mode
 *  - Enter on "1. "     → remove the empty item and exit list mode
 *  - Enter on normal prose → null (no transformation)
 */
class ListContinuationTest {

    private fun tfv(text: String, cursor: Int = text.length) =
        TextFieldValue(text, TextRange(cursor))

    /** Simulate pressing Enter at the end of [text]. */
    private fun pressEnterAfter(text: String): TextFieldValue {
        val old = tfv(text)
        val afterEnter = text + "\n"
        val new = tfv(afterEnter, text.length + 1)
        return continueListInput(old, new) ?: new
    }

    // ── Bullet list ───────────────────────────────────────────────────────────

    @Test
    fun bulletList_enterAfterItem_continuesWithNewBullet() {
        val result = pressEnterAfter("- first item")
        assertEquals("- first item\n- ", result.text)
        assertEquals(15, result.selection.start)
    }

    @Test
    fun bulletList_enterOnEmptyItem_exitsList() {
        val result = pressEnterAfter("- first\n- ")
        assertEquals("- first\n", result.text)
        assertEquals(8, result.selection.start)
    }

    @Test
    fun bulletList_enterMidDocument_insertsNextBullet() {
        val text = "- a\n- b"
        val old = tfv(text, 3)
        val afterEnter = "- a\n\n- b"
        val new = tfv(afterEnter, 4)
        val result = continueListInput(old, new) ?: new
        assertEquals("- a\n- \n- b", result.text)
        assertEquals(6, result.selection.start)
    }

    // ── Ordered list ──────────────────────────────────────────────────────────

    @Test
    fun orderedList_enterAfterFirstItem_addsSecondNumber() {
        val result = pressEnterAfter("1. first item")
        assertEquals("1. first item\n2. ", result.text)
        assertEquals(17, result.selection.start)
    }

    @Test
    fun orderedList_enterAfterNinthItem_addsTenthNumber() {
        val result = pressEnterAfter("9. ninth item")
        assertEquals("9. ninth item\n10. ", result.text)
        assertEquals(18, result.selection.start)
    }

    @Test
    fun orderedList_enterOnEmptyItem_exitsList() {
        val result = pressEnterAfter("1. first\n2. ")
        assertEquals("1. first\n", result.text)
        assertEquals(9, result.selection.start)
    }

    // ── Non-list lines ────────────────────────────────────────────────────────

    @Test
    fun plainText_enterDoesNotModify() {
        val old = tfv("just some prose")
        val new = tfv("just some prose\n", 16)
        assertNull(continueListInput(old, new))
    }

    @Test
    fun headingLine_enterDoesNotContinueAsList() {
        val old = tfv("# My heading")
        val new = tfv("# My heading\n", 13)
        assertNull(continueListInput(old, new))
    }

    // ── Selection ─────────────────────────────────────────────────────────────

    @Test
    fun enterWithActiveSelection_doesNotApplyListLogic() {
        val old = TextFieldValue("- item", TextRange(0, 6))
        val new = TextFieldValue("\n", TextRange(1))
        // Net change is not +1 character, so list logic must not trigger.
        assertNull(continueListInput(old, new))
    }
}
