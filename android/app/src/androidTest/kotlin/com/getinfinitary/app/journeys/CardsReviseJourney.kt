package com.getinfinitary.app.journeys

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * The `cards-revise` part (scripts/android-test-plan.ts), what the iPhone's `testRevisionKeepsTheThreadShowing`
 * checks: a revision that reaches a card while its thread is read leaves the thread where the reader is, with the
 * revision's answer in it and the revised body drawn, and the card read at its thread still offers its minus, which
 * puts the card aside on the computer. Android draws the thread under the card rather than on its back, so "keeps the
 * thread showing" is the thread staying on the screen through the revision, with no scroll of the reader's.
 *
 * Data: a first mate card with two choices and a two-message thread, then the first mate's revision of its body,
 * which carries its answer to the captain's question. Completion: the answer and the revised body reach the phone
 * while the thread stays in view, and the minus there minimizes the card on the computer.
 */
@RunWith(AndroidJUnit4::class)
class CardsReviseJourney : Journey() {
    @Test fun revisionKeepsTheThreadShowing() {
        launchFresh()
        join()
        cardTitle("Your phone is reading your Mac")
        val fixture = home("flip-card")
        val title = fixture.getString("title")
        val mate = fixture.getString("mate")
        cardTitle(title)
        // Android's card head scrolls with the card, so the card is told by its own column, which keeps its name.
        val column = shownColumn()?.resourceName ?: throw AssertionError("The card has no column of its own\n${dump()}")
        seeText(BODY)
        // The reader turns to the thread: the captain's question and the first mate's handoff.
        reveal(By.text(QUESTION), "the captain's question in the thread")
        reveal(By.text(mate), "the first mate's handoff in the thread")
        requireVisible(By.res("card-thread"), "the card's thread")
        picture("1-thread-open-before-revision")

        val revised = home("flip-card-revise")
        val added = revised.getString("added")
        assertNotEquals("The revision kept its offer", fixture.optString("offerId"), revised.optString("offerId"))
        // While the revision arrives, the thread the reader is on stays on the screen, with no scroll of theirs, until
        // its answer or the revised body shows there.
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline && !exists(By.text(ANSWER)) && !exists(By.text(added))) {
            if (!exists(By.text(mate))) throw AssertionError("The revision took the reader away from the thread\n${dump()}")
            SystemClock.sleep(250)
        }
        picture("2-after-revision")
        reveal(By.text(added), "the revised body")
        reveal(By.text(ANSWER), "the revision's answer in the thread")
        picture("3-thread-after-revision")

        // The card read at its thread still offers its minus, which puts it aside on the computer. Android's minus sits in
        // the head, which scrolls with the card, so the card is scrolled back to it once its place is read.
        gap(exists(By.res("card-aside").hasAncestor(By.res(column))), "INF-11812", "The minus is off the screen while the thread shows")
        reveal(By.res("card-aside").hasAncestor(By.res(column)), "the minus on the revised card").click()
        if (!waitForGone(By.res(column))) throw AssertionError("The minus left the card on Home\n${dump()}")
        eventually("The minus did not minimize the card on the computer") {
            val cards = home("card-state", method = "GET").getJSONArray("cards")
            (0 until cards.length()).map { cards.getJSONObject(it) }
                .firstOrNull { it.optString("title") == title }?.optBoolean("minimized") == true
        }
        picture("4-after-minus")
        failOnGaps()
    }

    /**
     * Steps where Android still differs from the iPhone, each owned by an open task: checked where they happen and
     * failed once the journey ends, so every later step still runs and is proved.
     */
    private val gaps = mutableListOf<String>()

    private fun gap(holds: Boolean, owner: String, what: String) {
        if (!holds) gaps += "$what ($owner)\n${dump()}"
    }

    private fun failOnGaps() {
        if (gaps.isNotEmpty()) throw AssertionError(gaps.joinToString("\n\n"))
    }

    /**
     * Finds what matches on the shown card, scrolling the card down and then up until it shows: UiAutomator reads only
     * what is on the screen.
     */
    private fun reveal(selector: BySelector, why: String, timeout: Long = 2_000): UiObject2 {
        waitFor(selector, timeout)?.let { return it }
        for (direction in listOf(Direction.DOWN, Direction.UP)) {
            for (step in 0 until 12) {
                device.findObject(selector)?.let { return it }
                if (!scrollCard(direction)) break
            }
        }
        return requireVisible(selector, why, 2_000)
    }

    /**
     * Drags the shown card one step in `direction`, answering false once nothing on it moved. The drag runs down the
     * card's own margin, beside the body: Chromium sets a range input to wherever a touch lands on it, so a drag through
     * the body would move its slider, and a vertical drag never pages the row.
     */
    private fun scrollCard(direction: Direction): Boolean {
        val column = shownColumn() ?: return false
        val bounds = column.visibleBounds
        val before = shownWords(column)
        val x = bounds.left + dp(6)
        val low = bounds.top + bounds.height() * 3 / 4
        val high = bounds.top + bounds.height() / 4
        if (direction == Direction.DOWN) device.swipe(x, low, x, high, 60) else device.swipe(x, high, x, low, 60)
        device.waitForIdle()
        return shownWords(shownColumn() ?: return false) != before
    }

    /**
     * The shown card's own column: the widest scroll view on the row. It is read by its class, since a column whose
     * content still fits, such as one whose body has not drawn, reads as not scrollable.
     */
    private fun shownColumn(): UiObject2? = runCatching {
        device.findObject(By.res("card-row"))?.findObjects(By.clazz("android.widget.ScrollView"))
            ?.filter { it.resourceName != "card-row" }
            ?.maxByOrNull { it.visibleBounds.width() }
    }.getOrNull()

    private fun shownWords(column: UiObject2): List<String> = runCatching {
        column.findObjects(By.text(Pattern.compile(".+"))).map { "${it.text}@${it.visibleBounds.top}" }
    }.getOrDefault(emptyList())

    private fun dp(value: Int): Int = (value * instrumentation.targetContext.resources.displayMetrics.density).toInt()

    private fun eventually(why: String, timeout: Long = WAIT_MS, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < deadline) {
            if (runCatching(check).getOrDefault(false)) return
            SystemClock.sleep(250)
        }
        throw AssertionError("$why\n${dump()}")
    }

    private companion object {
        const val BODY = "Four builds wait in the Mac mini's test line behind one long check."
        const val QUESTION = "but is the mini indeed running out of ram?"
        const val ANSWER = "No: it has memory to spare. I added that to the card."
    }
}
