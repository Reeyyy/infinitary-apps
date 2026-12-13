package com.getinfinitary.app.journeys

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.getinfinitary.app.PhoneLayout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The `cards-notes` part (scripts/android-test-plan.ts), what the iPhone's `testCardNotes` checks: INF-3296, the captain:
 * "something closer to lavish-axi where a small popover shows when i annotate something. i can then either queue it
 * as-is, or add a comment along with it. then i can queue multiple things before a final send", and "when i only
 * annotated a range of text, it should be only the range of text that gets highlighted"; INF-3746's "keeping the focused
 * text input in viewport not scrolled away"; INF-4353, Annotate on a card the pager moved to; and "after the "point at"
 * annotation selects an element, we should deactivate annotation".
 *
 * Data: a first mate card whose body holds two paragraphs and a list, behind a card shown ahead of it. Completion: the
 * pager moves to the notes card, and words long-pressed there open the note editor from the selection's Annotate; Point
 * at, then a tap on the first paragraph, opens the note editor under it inside the card, whose comment stays in view above
 * the keyboard and queues one note, and Point at is off once it picked; words long-pressed in the second paragraph open
 * it again and it queues as-is; on its side the editor's comment stays in view too; the field counts two notes not sent;
 * one send gives the computer one captain line holding a paragraph note with its comment and a text note with its range;
 * and a press on a sent note in the card's thread brings its paragraph into view with nothing reported stale.
 */
@RunWith(AndroidJUnit4::class)
class CardsNotesJourney : Journey() {
    @Test fun notesGoWithAReply() {
        launchFresh()
        join()
        cardTitle("Your phone is reading your Mac")
        val fixture = home("note-card")
        val lead = fixture.getString("lead")
        val title = fixture.getString("title")
        val part = fixture.getString("part")
        val words = fixture.getString("words")

        // INF-4353: the pager moves from the card shown first to the notes card, and Annotate works there before
        // anything else on that card is touched.
        requireVisible(By.res("card-title").text(lead), "$lead, the card shown first", REACH_MS)
        showCard(title)
        annotate(words)
        requireVisible(By.res("note-editor"), "Annotate on a card the pager moved to opens the note editor")
        picture("0-annotate-after-paging")
        tap(By.res("note-cancel"))
        assertTrue("Cancel leaves the note editor up\n${dump()}", waitForGone(By.res("note-editor")))

        CardNodes.reveal(device) { CardNodes.bounds(instrumentation, "point-at") }
        tap(By.res("point-at"))
        if (!CardNodes.waitUntil(WAIT_MS) { device.findObject(By.res("point-at"))?.let { it.isSelected || it.isChecked } == true })
            fail("Point at never turned on\n${dump()}")
        picture("0-point-at-on")
        val paragraph = press(part)
        val editor = requireVisible(By.res("note-editor"), "Point at opens the note editor")
        val comment = requireVisible(By.res("note-comment"), "the note's comment field")
        val excerpt = requireVisible(By.res("note-excerpt"), "the words the note names").text.orEmpty()
        assertTrue("The editor names $excerpt\n${dump()}", excerpt.startsWith("The release window"))
        val card = requireVisible(By.res(CARD_PAGE), "the notes card").visibleBounds
        val frame = editor.visibleBounds
        assertTrue("The editor $frame runs past the card $card", card.left <= frame.left && frame.right <= card.right)
        assertTrue("The editor $frame covers its part $paragraph", frame.top >= paragraph.bottom - 1)
        comment.click()
        commentAboveKeyboard("note comment under its part")
        val said = "Say which check this waits for."
        requireVisible(By.res("note-comment"), "the note's comment field").text = said
        if (!CardNodes.waitUntil(WAIT_MS) { device.findObject(By.res("note-comment"))?.text == said }) fail("The comment never held its words\n${dump()}")
        picture("1-editor-with-a-comment")
        tap(By.res("note-queue"))
        assertTrue("Queue leaves the note editor up\n${dump()}", waitForGone(By.res("note-editor")))
        assertEquals("1 note not sent", requireVisible(By.res("queued-notes-count"), "the queued notes' count").text)
        assertFalse("Point at stayed on after its pick\n${dump()}", requireVisible(By.res("point-at"), "Point at").let { it.isSelected || it.isChecked })
        picture("1a-point-at-off-after-its-pick")

        annotate(words)
        requireVisible(By.res("note-editor"), "Annotate opens the note editor")
        picture("2-editor-on-selected-words")
        tap(By.res("note-queue"))
        assertTrue("Queue leaves the note editor up\n${dump()}", waitForGone(By.res("note-editor")))
        if (!CardNodes.waitUntil(WAIT_MS) { device.findObject(By.res("queued-notes-count"))?.text == "2 notes not sent" })
            fail("The count never read 2 notes not sent\n${dump()}")
        // The list comes into view as each note joins, so both rows are on the screen's tree: a row the card has scrolled
        // away is not.
        if (!CardNodes.waitUntil(WAIT_MS) { CardNodes.read(instrumentation).count { it.id == "queued-note" } == 2 })
            fail("The queued list never showed both notes\n${dump()}")

        // The layout a quarter turn shows, read before the turn: the turned window's height is the upright one's width.
        val density = instrumentation.targetContext.resources.displayMetrics.density
        if (device.displayWidth / density < PhoneLayout.REGULAR_HEIGHT) {
            try {
                device.setOrientationLeft()
                assertTrue("Turned, the app shows the layout read before the turn", device.displayWidth > device.displayHeight)
                // The turn makes the window again, so the notes card is back on the pager before anything on it is read.
                requireVisible(By.res(CARD_PAGE), "the notes card on its side", REACH_MS)
                CardNodes.reveal(device) { CardNodes.bounds(instrumentation, "point-at") }
                tap(By.res("point-at"))
                press(part)
                val turned = requireVisible(By.res("note-editor"), "Point at opens the note editor on its side")
                tap(By.res("note-comment"))
                commentAboveKeyboard("note comment, on its side")
                val side = requireVisible(By.res(CARD_PAGE), "the notes card on its side").visibleBounds
                assertTrue("The editor ${turned.visibleBounds} runs past the card $side on its side", side.contains(turned.visibleBounds))
                requireVisible(By.res("note-excerpt"), "the words the note names, on its side")
                picture("3-note-comment-on-its-side")
                if (CardNodes.keyboard(instrumentation) != null) back()
                tap(By.res("note-cancel"))
                assertTrue("Cancel leaves the note editor up\n${dump()}", waitForGone(By.res("note-editor")))
            } finally {
                device.setOrientationNatural()
                device.unfreezeRotation()
            }
        }

        CardNodes.reveal(device) { CardNodes.bounds(instrumentation, "card-send") }
        tap(By.res("card-send").enabled(true))
        // In the card's thread the sent line names each note. The thread draws what the computer pushed, so once both
        // show the computer's own line is read once: the part with its comment, the words with their range.
        if (!CardNodes.waitUntil(20_000) { device.findObjects(By.res("thread-note")).size == 2 }) fail("The sent line never named both notes\n${dump()}")
        requireAbsent(By.res("queued-notes-count"), "The sent notes still show as not sent")
        picture("4-notes-in-the-thread")
        val lines = home("note-thread", method = "GET").getJSONArray("messages")
        val line = (0 until lines.length()).map { lines.getJSONObject(it) }.lastOrNull { it.optString("who") == "captain" }
        val notes = line?.optJSONArray("notes")
        assertNotNull("The reply carried no notes: $line", notes)
        assertEquals("The reply did not carry both notes: $notes", 2, notes!!.length())
        val all = (0 until notes.length()).map { notes.getJSONObject(it) }
        val whole: JSONObject? = all.firstOrNull { !it.has("span") }
        val ranged: JSONObject? = all.firstOrNull { it.has("span") }
        assertEquals(said, whole?.optString("comment"))
        assertEquals("paragraph", whole?.optString("kind"))
        assertEquals("", ranged?.optString("comment"))
        val excerptWords = ranged?.optString("excerpt").orEmpty()
        assertFalse("The text note names no words", excerptWords.isEmpty())
        assertTrue("The text note's words $excerptWords are not in the paragraph", words.contains(excerptWords))
        tap(By.res("thread-note"))
        requireAbsent(By.res("thread-note-status"), "A sent note reads as stale")
        if (!CardNodes.waitUntil(WAIT_MS) { textBounds(part) != null }) fail("The noted paragraph is not in view\n${dump()}")
        picture("5-note-revealed-on-the-face")
    }

    /** Long-presses words in the body, so the page selects them, and chooses Annotate from the selection's menu. */
    private fun annotate(words: String) {
        val bounds = CardNodes.reveal(device) { textBounds(words) } ?: run { fail("The card never shows \"$words\"\n${CardNodes.tree(instrumentation)}"); error("unreachable") }
        device.swipe(bounds.centerX(), bounds.centerY(), bounds.centerX(), bounds.centerY(), LONG_PRESS_STEPS)
        repeat(MORE_MENUS) {
            waitFor(By.text("Annotate"), 2_000)?.let { it.click(); return }
            val more = waitFor(By.desc("More options"), 1_000) ?: return@repeat
            more.click()
        }
        fail("The selection offers no Annotate\n${dump()}")
    }

    /** Presses the body's words once the card shows them, and answers where they stood. */
    private fun press(words: String): Rect {
        val bounds = CardNodes.reveal(device) { textBounds(words) } ?: run { fail("The card never shows \"$words\"\n${CardNodes.tree(instrumentation)}"); error("unreachable") }
        device.click(bounds.centerX(), bounds.centerY())
        return bounds
    }

    private fun textBounds(words: String): Rect? =
        CardNodes.topmost(instrumentation).firstOrNull { it.label == words && it.visible && !it.bounds.isEmpty }?.bounds

    /** The note's comment field stays in view above the keyboard once it has focus, as the iPhone's viewport probe reads. */
    private fun commentAboveKeyboard(where: String) {
        if (!CardNodes.waitUntil(WAIT_MS) { CardNodes.keyboard(instrumentation) != null }) fail("No keyboard came for the $where\n${dump()}")
        val fits = {
            val keyboard = CardNodes.keyboard(instrumentation)
            val field = device.findObject(By.res("note-comment"))?.visibleBounds
            keyboard != null && field != null && !field.isEmpty && field.bottom <= keyboard.top
        }
        if (!CardNodes.waitUntil(WAIT_MS, fits)) fail("The $where is not in view above the keyboard\n${dump()}")
    }

    private companion object {
        /** The notes card's page alone: the lead card's page, `card-card-fm-phone-notes-lead`, peeks in at the screen's edge. */
        const val CARD_PAGE = "card-card-fm-phone-notes"
        /** About five milliseconds a step: a press held for a second and a half. */
        const val LONG_PRESS_STEPS = 300
        const val MORE_MENUS = 4
    }
}
