package com.getinfinitary.app

import org.junit.Test

/**
 * The card back's thread keeps the reader's place: INF-3124, the captain: "interacting with a thread on a card: currently,
 * it auto scroll down to the latest message update at the bottom. That disrupts my flow", with direction B, the rule
 * docs/card-threads.md, "Keeping your place", gives the Mac and the phones.
 *
 * A bounded check: every sequence of up to [DEPTH] events a thread meets (lines from others arriving one, two or one
 * taller than the view at a time, the reader's own reply, the reader scrolling to the start, the middle or the foot, the
 * jump down while it shows, and the room the thread has changing) runs through [ThreadPlace] with a stand-in for the scroll
 * that clamps the view as Compose's does. The scroller may read its own moves as one jump or as a scroll under way, so
 * every sequence runs both ways. After each event the rule's facts are checked against what the reader would see.
 */
class ThreadPlaceTest {
    @Test fun aThreadKeepsTheReadersPlace() {
        for (seesOwnScrolls in listOf(false, true)) {
            fun walk(events: List<Event>) {
                Scroll(seesOwnScrolls).run(events)
                if (events.size < DEPTH) for (next in Event.entries) walk(events + next)
            }
            walk(emptyList())
        }
    }

    private enum class Event { One, Two, Tall, Own, Start, Middle, Foot, Jump, Room }

    /** A thread of lines in a scrolled view: its tops, its foot and the room it has, in the scroller's pixels. */
    private class Scroll(private val seesOwnScrolls: Boolean) {
        private val place = ThreadPlace(SLACK)
        private val heights = MutableList(OPENING) { SHORT }
        private val own = MutableList(OPENING) { it == 1 }
        private var room = ROOMS[0]
        private var value = 0
        private var scrolling = false
        private var last: Triple<Int, Int, Boolean>? = null
        private var moves = 0
        /** What the rule says the jump names and goes to: the lines from others that came while the reader read above. */
        private var counted = 0
        private var firstCounted: Int? = null
        private val trail = mutableListOf<Event>()

        private val max get() = maxOf(0, PAD * 2 + heights.sum() + GAP * (heights.size - 1) - room)
        private fun top(index: Int) = PAD + heights.take(index).sum() + GAP * index
        private val shown get() = !place.follows

        fun run(events: List<Event>) {
            place.took(heights.size) { own[it] }
            read()
            fact("The thread opens at its foot", max, value)
            for (event in events) {
                trail += event
                if (event == Event.Jump && !shown) return
                step(event)
            }
        }

        private fun step(event: Event) {
            val before = value
            val wasShown = shown
            val count = heights.size
            when (event) {
                Event.One -> arrive(listOf(SHORT), mine = false)
                Event.Two -> arrive(listOf(SHORT, SHORT), mine = false)
                Event.Tall -> arrive(listOf(TALL), mine = false)
                Event.Own -> arrive(listOf(SHORT), mine = true)
                Event.Start -> drag(0)
                Event.Middle -> drag(max / 2)
                Event.Foot -> drag(max)
                Event.Jump -> {
                    val expected = firstCounted?.let { minOf(top(it), max) } ?: max
                    counted = 0; firstCounted = null
                    val to = ThreadPlace.target(place.jump(), max, ::top) ?: error("A line the jump names is laid out")
                    scrollTo(to, scrolling = true)
                    fact("The jump goes to the first new line, or to the foot when none came", expected, value)
                }
                Event.Room -> {
                    room = ROOMS.first { it != room }
                    value = value.coerceAtMost(max)
                    read()
                    if (wasShown) fact("A change of room leaves a reader above the foot where they were", minOf(before, max), value)
                    else fact("A change of room keeps a following thread at its foot", max, value)
                }
            }
            when (event) {
                Event.One, Event.Two, Event.Tall -> if (wasShown) {
                    counted += heights.size - count
                    if (firstCounted == null) firstCounted = count
                    fact("New lines leave a reader above the foot where they were", before, value)
                } else fact("New lines at the foot bring the first of them to the top, or the foot when they fit", minOf(top(count), max), value)
                Event.Own -> fact("The reader's own reply goes to the foot", max, value)
                Event.Start, Event.Middle, Event.Foot -> fact("The reader's own scroll stays where they left it",
                    when (event) { Event.Start -> 0; Event.Middle -> max / 2; else -> max }, value)
                else -> Unit
            }
            if (!shown) { counted = 0; firstCounted = null }
            fact("The jump shows exactly while the view is above the foot", max - value > SLACK, shown)
            fact("The jump counts the lines from others that came while the reader read above", if (shown) counted else 0, place.unreadCount)
        }

        private fun arrive(lines: List<Int>, mine: Boolean) {
            heights += lines
            own += lines.map { mine }
            place.took(heights.size) { own[it] }
            read()
        }

        /** The reader's finger: the scroll starts, moves the view and comes to rest. */
        private fun drag(to: Int) {
            scrolling = true
            read()
            scrollTo(to.coerceIn(0, max), scrolling = true)
        }

        private fun scrollTo(to: Int, scrolling: Boolean) {
            this.scrolling = scrolling
            read()
            value = to
            read()
            this.scrolling = false
            read()
        }

        /** One reading of the scroll, as the scroller takes one whenever the view's top, its reach or its motion changes. */
        private fun read() {
            val reading = Triple(value, max, scrolling)
            if (reading == last) return
            last = reading
            val move = place.read(value, max - value, scrolling) ?: return
            val to = ThreadPlace.target(move, max, ::top) ?: return
            if (to == value) return
            if (++moves > MOST_MOVES) throw AssertionError("The thread kept moving itself after ${trail.joinToString()}")
            if (seesOwnScrolls) scrollTo(to, scrolling = true)
            else { value = to; read() }
        }

        private fun fact(name: String, expected: Any, actual: Any) {
            if (expected != actual) {
                throw AssertionError("$name after ${trail.joinToString().ifEmpty { "opening" }} (own scrolls read as moving: $seesOwnScrolls): expected $expected, got $actual")
            }
        }
    }

    private companion object {
        const val DEPTH = 6
        /** The scroller's slack, PhoneTheme.space5 at one pixel a dp. */
        const val SLACK = 24
        const val PAD = 12
        const val GAP = 8
        const val SHORT = 44
        /** Taller than every room the thread is given. */
        const val TALL = 360
        /** The thread a card back opens on: longer than its room, with one reply of the reader's among the author's lines. */
        const val OPENING = 8
        val ROOMS = listOf(300, 180)
        const val MOST_MOVES = 64
    }
}
