package com.getinfinitary.app.journeys

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * The `cards-top-bar` part (scripts/android-test-plan.ts), what the iPhone's `testCardTopBar` checks. INF-6136, the
 * captain: "now the header area is sticky and takes a massive vertical space, leaving not much space for card content,
 * and the bottom action buttons area can't even show. i do appreciate a sticky header but i think it should limit to only
 * the top bar to provide the minimize button row (whose Y offset seems off too, but vertically centered on the same line
 * as the text line)".
 *
 * Data: a crewmate's decision with the tallest head a card draws, a body several screens long with a required question,
 * three choices and a thread, beside a short first mate card (`top-bar-card`). Completion, upright, for both cards, as
 * each first shows and after the thread and a revision, a choice pressed with the question unanswered, a swipe to the
 * neighbour and back, and a turn onto the side and back: only one 48 dp bar stays in place, the minus's centre sits on
 * its line's centre, the title scrolls away with the body, and every choice can be pressed at rest or after one scroll
 * to the body's end. Each step's problems are gathered and reported together, so a failing run names every step that
 * broke.
 */
@RunWith(AndroidJUnit4::class)
class CardsTopBarJourney : CardLayoutJourney() {
    @Test fun cardTopBar() {
        launchFresh()
        join()
        cardTitle(JOIN_NOTE)
        val fixture = home("top-bar-card")
        val title = fixture.getString("title")
        val shortTitle = fixture.getString("shortTitle")
        val problems = mutableListOf<String>()
        showCard(title)
        val tall = listed(title)
        val short = listed(shortTitle)
        waitForBody(tall)
        problems += topBarProblems("1 first shown", tall)
        picture("top-bar-hero")

        // The thread above the card's reply row and choices, the crewmate's revision while it shows, then the card's own
        // words again.
        reveal(tall, By.res("card-thread").hasDescendant(By.text("Would a third boat help instead?")), "the card's thread with the question asked")
        val added = home("top-bar-card-revise").getString("added")
        reveal(tall, By.text(added), "the revision's added words in the body")
        problems += topBarProblems("2 thread, revision and Card", tall)

        // A choice pressed with the required question unanswered keeps the card and says the question waits.
        reveal(tall, By.res("card-action-both"), "the default choice", whole = true).click()
        requireVisible(By.res("change-notice"), "the notice that the required question waits")
        // The card keeps the place the press left it, with its title scrolled out of view, so the row is read by its frame.
        val kept = runCatching { frame(tall)?.visibleBounds?.width() }.getOrNull()?.let { it > device.displayWidth / 2 } == true
        if (!kept || title !in listed()) problems += "3: the default choice was sent with its required question unanswered\n${dump()}"
        problems += topBarProblems("3 choice with the question unanswered", tall)

        // A swipe to the neighbour, whose short card keeps the same bar, and back.
        swipeRow(left = place()?.startsWith("1 ") == true)
        if (!restsOn(shortTitle)) requireVisible(By.res("card-title").text(shortTitle), "the short neighbour alone after a swipe")
        waitForBody(short)
        problems += topBarProblems("4a the short neighbour", short)
        swipeRow(left = place()?.startsWith("1 ") == true)
        if (!restsOn(title)) requireVisible(By.res("card-title").text(title), "the tall card alone after a swipe back")
        waitForBody(tall)
        problems += topBarProblems("4b back from the neighbour", tall)

        // On its side and upright again.
        try {
            device.setOrientationLandscape()
            requireVisible(By.res("card-aside"), "the minus on the card turned on its side")
            picture("top-bar-on-its-side")
            device.setOrientationNatural()
        } finally {
            device.unfreezeRotation()
        }
        val shown = requireVisible(By.res("card-title"), "a card after the turn back upright").text
        val after = listed(shown)
        waitForBody(after)
        problems += topBarProblems("5 turned on its side and back", after)

        requireNoProblems(problems)
    }

    /**
     * The shown card's layout after one step: what stays in place, where the minus sits and whether every choice can be
     * pressed; the card is left scrolled back to its top.
     */
    private fun topBarProblems(step: String, card: Listed): List<String> {
        val problems = mutableListOf<String>()
        fun say(words: String) { problems += "$step: $words" }
        settle(card, up = false)
        val frame = frame(card) ?: return listOf("$step: no frame for ${card.title}\n${dump()}")
        val minus = frame.findObject(By.res("card-aside")) ?: return listOf("$step: no minus on ${card.title}\n${dump()}")
        val inside = frame.visibleBounds
        val scroll = scroller(frame).visibleBounds
        val atRest = minus.visibleBounds
        // The bar's line: the kind of card leads it where the card names one, then the task's key, then the title.
        val line = (frame.findObject(By.res("card-kind")) ?: frame.findObject(By.res("card-task-key"))
            ?: card.key?.let { frame.findObject(By.text(it)) } ?: frame.findObject(By.res("card-title")))?.visibleBounds
        val stays = scroll.top - inside.top
        // The bar's own height, with the card's 1 dp top edge drawn above it.
        if (abs(stays - dp(TOUCH_ROW_DP)) > dp(1f) + 1) {
            say("%.1f dp stays in place above the card's scroller, not one %.0f dp bar".format(stays / density, TOUCH_ROW_DP))
        }
        if (line == null) say("no line for the minus to sit on")
        else if (abs(atRest.exactCenterY() - line.exactCenterY()) > dp(1f)) {
            say("the minus's centre is %.1f dp from its line's centre".format((atRest.exactCenterY() - line.exactCenterY()) / density))
        }
        val atRestChoices = card.actions.filter { pressable(card, it) }.toSet()
        if (card.actions.isEmpty()) say("no choice is drawn")
        // A body that runs past the scroller's foot at rest is taller than the room under the bar, so its end hides the title.
        val bodyRunsPast = frame.findObject(body())?.visibleBounds?.let { it.bottom >= scroll.bottom - 1 } == true
        picture("top-bar $step at rest")
        settle(card, up = true)
        picture("top-bar $step at the end")
        val end = frame(card) ?: return problems + "$step: the frame went away at the body's end\n${dump()}"
        val moved = end.findObject(By.res("card-aside"))?.visibleBounds
        if (moved == null) say("the minus scrolled out of view as the body scrolled to its end")
        else if (abs(moved.top - atRest.top) > 1) say("the minus moved %.1f dp as the body scrolled to its end".format((moved.top - atRest.top) / density))
        val titleEnd = end.findObject(By.res("card-title"))?.visibleBounds
        if (bodyRunsPast && titleEnd != null && titleEnd.bottom > scroller(end).visibleBounds.top + 1) {
            say("the title stayed in view with the body scrolled to its end")
        }
        for (choice in card.actions) if (choice !in atRestChoices && !pressable(card, choice)) {
            say("card-action-$choice cannot be pressed at rest or at the body's end")
        }
        settle(card, up = false)
        return problems
    }

    /**
     * Scrolls the card to its end, then back toward its top a little at a time, until `target` shows inside it, whole
     * where `whole`, and answers it. A node the card scrolled past its foot still reads with its place below the card,
     * where a press lands on whatever is drawn there.
     */
    private fun reveal(card: Listed, target: BySelector, why: String, whole: Boolean = false): UiObject2 {
        settle(card, up = true)
        repeat(40) {
            val shown = frame(card, 2_000)
            val area = shown?.let { runCatching { scroller(it).visibleBounds }.getOrNull() }
            if (shown != null && area != null) {
                runCatching { shown.findObject(target)?.takeIf { inside(it.visibleBounds, area, whole) } }.getOrNull()?.let { return it }
                device.swipe(area.centerX(), area.top + area.height() / 3, area.centerX(), area.top + area.height() * 2 / 3, SLOW_STEPS)
                steady(area)
            }
        }
        fail("Never showed inside the card: $why\n${dump()}")
        error("unreachable")
    }

    private companion object {
        /** A slow drag, about 200 ms, that moves the card by the drag's own length with little fling. */
        const val SLOW_STEPS = 40
    }
}
