package com.getinfinitary.kit

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * INF-3296's phone piece, the iPhone's `PhoneCardNotes`: the notes a card's field holds for its next reply. A note is the
 * Mac's `CardNote` (src/shared/cardNotes.ts), built by the card's own page from the part's identity; native code adds
 * only its comment.
 */
object PhoneCardNotes {
    /** One part, or one range of words in it, is one note, whatever its comment says. */
    fun same(a: JsonElement?, b: JsonElement?): Boolean =
        a["key"] == b["key"] && a["start"] == b["start"] && a["span"].orNone == b["span"].orNone

    /** The queue with this note in it: a note on a target already queued takes that note's place, so a mark keeps its number. */
    fun queuing(note: JsonElement, queue: List<JsonElement>): List<JsonElement> {
        val at = queue.indexOfFirst { same(it, note) }
        return if (at < 0) queue + note else queue.toMutableList().also { it[at] = note }
    }

    fun removing(note: JsonElement, queue: List<JsonElement>): List<JsonElement> = queue.filterNot { same(it, note) }

    /** The note with the comment written for it. */
    fun written(note: JsonElement, comment: String): JsonElement =
        if (note is JsonObject) JsonObject(note + ("comment" to JsonPrimitive(comment))) else note

    /** A key for what a note points at, which a note's state, such as an Edit that could not show its part, is kept by. */
    fun id(note: JsonElement): String =
        "${note["key"].text.orEmpty()}|${note["start"].numeric ?: 0}|${note["span"]["start"].numeric ?: -1}|${note["span"]["end"].numeric ?: -1}"

    private val JsonElement?.orNone: JsonElement? get() = takeUnless { it is JsonNull }
}
