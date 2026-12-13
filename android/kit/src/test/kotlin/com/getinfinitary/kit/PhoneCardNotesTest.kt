package com.getinfinitary.kit

import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * INF-3296, the captain: "then i can queue multiple things before a final send", with the Mac's rule for a note written
 * again (`queueNote` in src/renderer/src/cards/annotationBridge.ts): it "keeps its place in the queue, so a mark keeps its
 * number". The rule, checked for every queue of up to five distinct targets: queuing a note leaves exactly one note on its
 * target, the one just written; it keeps the place an earlier note on that target held, or joins at the end; every other
 * note stays as it was, in its order. Removing a note drops only the note on its target.
 *
 * Data: the notes the card runtime builds for the `note-card` journey's body (tests/helpers/phoneHome.ts), each part
 * keyed by its markup and offset as `cardNavigationParts` reads them: two whole paragraphs, two ranges of words in the
 * second paragraph, and a list item. The ranges share their paragraph's key and offset, so only the range tells them apart.
 */
class PhoneCardNotesTest {
    private val first = "The release window moves to Thursday, after the long check finishes."
    private val second = "Four builds wait in the test line behind one long check."

    /** Each target with a label the check compares by, apart from the JSON `PhoneCardNotes.same` reads. */
    private val targets: List<Pair<String, (String) -> JsonElement>> = listOf(
        "first paragraph" to { comment -> note(0, "<p>$first</p>", "paragraph", first, comment) },
        "second paragraph" to { comment -> note(75, "<p>$second</p>", "paragraph", second, comment) },
        "test line" to { comment -> note(75, "<p>$second</p>", "text", "test line", comment, span = 20 to 29) },
        "long check" to { comment -> note(75, "<p>$second</p>", "text", "long check", comment, span = 45 to 55) },
        "list item" to { comment -> note(142, "<li>The notes for the release are ready.</li>", "list item", "The notes for the release are ready.", comment) },
    )
    private val comments = listOf("", "Say which check this waits for.")

    private fun note(start: Int, key: String, kind: String, excerpt: String, comment: String, span: Pair<Int, Int>? = null): JsonElement =
        json(buildMap {
            put("start", start); put("key", key); put("kind", kind); put("excerpt", excerpt); put("comment", comment); put("line", 1)
            if (span != null) put("span", mapOf("start" to span.first, "end" to span.second))
        })

    /** Every queue of distinct targets up to five long, each queued note with a comment of its own. */
    private fun queues(): List<List<Pair<String, JsonElement>>> {
        val all = mutableListOf<List<Pair<String, JsonElement>>>()
        fun grow(queue: List<Pair<String, JsonElement>>) {
            all += queue
            for ((label, make) in targets) if (queue.none { it.first == label }) grow(queue + (label to make("Queued before, at ${queue.size}.")))
        }
        grow(emptyList())
        return all
    }

    @Test fun aNoteWrittenAgainKeepsItsPlaceAndANewOneJoinsAtTheEnd() {
        var cases = 0
        for (queue in queues()) for ((label, make) in targets) for (comment in comments) {
            val written = make(comment)
            val after = PhoneCardNotes.queuing(written, queue.map { it.second })
            val held = queue.indexOfFirst { it.first == label }
            val others = queue.filter { it.first != label }.map { it.second }
            val case = "queuing $label (\"$comment\") onto ${queue.map { it.first }}"
            assertEquals("$case: one note on its target, the one written", listOf(written), after.filter { it == written || hasTarget(it, label, queue) })
            assertEquals("$case: its place", if (held >= 0) held else queue.size, after.indexOf(written))
            assertEquals("$case: the other notes", others, after.filter { it != written })
            cases++
        }
        assertEquals(326 * targets.size * comments.size, cases)
    }

    @Test fun removingANoteDropsOnlyTheNoteOnItsTarget() {
        for (queue in queues()) for ((label, make) in targets) {
            val after = PhoneCardNotes.removing(make("A comment the removal ignores."), queue.map { it.second })
            assertEquals("removing $label from ${queue.map { it.first }}", queue.filter { it.first != label }.map { it.second }, after)
        }
    }

    /** Whether a note in the result is the one the queue held on this target. */
    private fun hasTarget(note: JsonElement, label: String, queue: List<Pair<String, JsonElement>>): Boolean =
        queue.any { it.first == label && it.second == note }
}
