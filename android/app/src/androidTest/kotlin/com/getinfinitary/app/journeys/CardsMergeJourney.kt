package com.getinfinitary.app.journeys

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * The `cards-merge` part (scripts/android-test-plan.ts), what the iPhone's `testMergeCard` checks: a press on a task
 * whose card waits shows that card on Home; a crewmate's revised merge card opens with its summary since the version
 * the captain saw, above the story, shows its task key, its thread and its Merge, keeps typed words through Put aside,
 * which minimizes it on the computer, and sends the words with a choice; putting an answer aside never answers it,
 * while the record's Done and the note's own Done, shown at the tap, do; hiding a question's record never ends it and
 * Decline ends it as answered, shown at the tap; a held card is never a page until it is released, and a reply under it
 * keeps it on the stage; a card read elsewhere leaves this phone's place, and a card read here is marked seen on the
 * computer; the chevrons go round past either end; an ended card's Close takes it off the stack; a closed card gives way
 * to the card after it; and a thread read a dropped connection failed leaves no out-of-reach words once back in reach.
 *
 * Data: the disposable test home's merge card with its revision and thread, two answer notes, a first mate question,
 * a held card with its ready witness, the shared-seen pair, three and four first mate cards, and an ended card.
 * Completion: the computer records each choice, ending and seen mark the phone made, and the phone is back in reach
 * with changes on.
 */
@RunWith(AndroidJUnit4::class)
class CardsMergeJourney : Journey() {
    // One test: the join link works once, so every step reads the one home the first step joined.
    @Test fun mergeCard() {
        launchFresh()
        join()
        cardTitle("Your phone is reading your Mac")
        mergeCardFromItsRow()
        answerPutAsideThenDone()
        questionHiddenThenDeclined()
        onlyAReleasedCardIsAPage()
        seenElsewhereAndHere()
        chevronsGoRound()
        endedCardCloses()
        closedCardGivesWayToTheNext()
        threadReadAcrossDrop()
        failOnGaps()
    }

    private fun mergeCardFromItsRow() {
        val fixture = home("merge-card")
        val title = fixture.getString("title")
        val words = fixture.getString("words")
        val taskId = fixture.getString("taskId")
        tab("tasks")
        val rowTop = requireVisible(By.res("task-$taskId"), "the merge card's task row").visibleBounds.top
        val waitingTop = requireVisible(By.res("group-waiting"), "the waiting group's heading").visibleBounds.top
        assertTrue("Its task waits on you\n${dump()}", waitingTop < rowTop)
        picture("tasks-ready-card")
        tap(By.res("task-$taskId"))
        cardTitle(title)
        requireVisible(By.res("tab-home").checked(true), "Home, where the ready card shows")
        requireAbsent(By.res("task-record-title"), "The row brings its card forward, not its record")
        val page = pageOf(title)
        gap(waitFor(By.text(fixture.getString("key")).hasAncestor(By.res(page)), 2_000) != null, "INF-11812",
            "The card's head shows no task key over the title")
        requireVisible(inCard(page, "card-aside"), "the card's minus")

        // The section's style sets the label in capitals, which the WebView may read out as drawn: match it in any case.
        val seenLabel = By.text(Pattern.compile(Pattern.quote(fixture.getString("sinceSeenLabel")), Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE))
        val summary = By.text(fixture.getString("sinceSeenSummary"))
        val story = By.text(fixture.getString("why"))
        reveal(summary, "the crewmate's summary since the version the captain saw", BODY_MS)
        reveal(story, "the story's Why")
        val labelTop = requireVisible(seenLabel, "the label naming the version the captain saw", 1_000).visibleBounds.top
        val summaryTop = requireVisible(summary, "the summary beside the story's Why", 1_000).visibleBounds.top
        val whyTop = requireVisible(story, "the story's Why beside the summary", 1_000).visibleBounds.top
        assertTrue("The label sits over the summary\n${dump()}", labelTop < summaryTop)
        assertTrue("The summary comes before the story's Why\n${dump()}", summaryTop < whyTop)
        picture("merge-card-since-seen")
        pressable(page, "card-action-merge", "Merge")
        picture("merge-card")

        reveal(inCard(page, "card-thread"), "the card's thread")
        reveal(By.text(CREW_ANSWER).hasAncestor(By.res(page)), "the crewmate's answer on the thread")
        reveal(By.text(SURVEY_LINE).hasAncestor(By.res(page)), "the line another task's crewmate wrote on the thread")
        picture("merge-thread")

        reveal(inCard(page, "card-reply"), "the reply field").text = words
        requireVisible(inCard(page, "card-reply").text(words), "the typed words in the reply")
        putAside(page, title)
        homeUntil("card-state", "Put aside minimizes the card on the computer", method = "GET") {
            it.optJSONObject("mergeCard")?.optBoolean("minimized") == true
        }
        seeText(READING_NOTE_WORDS, BODY_MS)
        home("show-titled", body = title)
        pageTo(title)
        reveal(inCard(page, "card-reply").text(words), "the typed words, kept through Put aside")

        val news = home("merge-news").getString("title")
        pressable(page, "card-action-later", "Not yet").click()
        assertTrue("Not yet left the card on Home\n${dump()}", waitForGone(By.res("card-title").text(title)))
        val past = homeUntil("card-state", "The computer recorded the choice", method = "GET") { !it.isNull("merge") }
            .getJSONObject("merge")
        assertEquals("The words in the reply went with the choice: $past", words,
            written(past.getJSONArray("answers"), fixture.getString("anythingElse")))
        pageTo(news)
        putAside(pageOf(news), news)
    }

    private fun answerPutAsideThenDone() {
        val fixture = home("answer-note-fixture")
        val title = fixture.getString("title")
        val taskId = fixture.getString("taskId")
        val cardId = fixture.getString("id")
        pageTo(title)
        val page = pageOf(title)
        assertEquals("The answer note's one button\n${dump()}", DONE, label(reveal(inCard(page, "note-done"), "the note's Done")))
        reveal(By.text(fixture.getString("answerText")), "the answer's words", BODY_MS)
        putAside(page, title)
        // The card leaves at the tap, before the computer answers, so its task is read once the computer has it aside.
        homeUntil("card-state", "Put aside minimizes the answer on the computer", method = "GET") { minimized(it, cardId) }
        val aside = answerState(taskId)
        assertEquals("Put aside never answers the task: $aside", "active", aside.getString("status"))
        assertTrue("The answer stays open: $aside", aside.getBoolean("cardOpen"))
        assertTrue("Its task still waits on you: $aside", aside.getBoolean("ready"))

        home("show-titled", body = title)
        pageTo(title)
        reveal(inCard(page, "note-done"), "the note's Done, back with its card")
        openRecord(taskId)
        requireVisible(By.res("record-answer-done").enabled(true), "the record's Done")
        closeRecord()
        val hidden = answerState(taskId)
        assertEquals("Hiding the record never answers its task: $hidden", "active", hidden.getString("status"))
        assertTrue("Its task still waits on you: $hidden", hidden.getBoolean("ready"))
        tab("home")
        pageTo(title)
        openRecord(taskId)
        tap(By.res("record-answer-done").enabled(true))
        assertTrue("The record's Done stayed after its press\n${dump()}", waitForGone(By.res("record-answer-done")))
        val completed = answerState(taskId, expected = "done")
        assertEquals("The record's Done answers the task: $completed", "done", completed.getString("status"))
        assertEquals("answered", completed.getString("reason"))
        assertFalse("The answered task waits on no one: $completed", completed.getBoolean("ready"))
        closeRecord()
        tab("home")

        val next = home("answer-note-fixture")
        val nextTitle = next.getString("title")
        val nextTaskId = next.getString("taskId")
        pageTo(nextTitle)
        val nextPage = pageOf(nextTitle)
        assertEquals("The answer note's one button\n${dump()}", DONE, label(reveal(inCard(nextPage, "note-done"), "the note's Done")))
        val dones = device.findObjects(By.clickable(true).hasAncestor(By.res(nextPage))).count { label(it) == DONE }
        assertEquals("The note draws one Done\n${dump()}", 1, dones)
        home("hold-card-action", body = """{"channel":"inf:cards:note-done"}""")
        reveal(inCard(nextPage, "note-done"), "the note's Done").click()
        home("card-action-held")
        assertTrue("Done puts the answer away at the tap\n${dump()}", waitForGone(By.res("card-title").text(nextTitle)))
        val pending = answerState(nextTaskId)
        assertEquals("The answer shown at the tap is not the computer's receipt: $pending", "active", pending.getString("status"))
        assertTrue("Its task still waits on you until the computer answers: $pending", pending.getBoolean("ready"))
        home("release-card-action")
        val answered = answerState(nextTaskId, expected = "done")
        assertEquals("The note's Done answers the task: $answered", "done", answered.getString("status"))
        assertEquals("answered", answered.getString("reason"))
        assertFalse("The answered task waits on no one: $answered", answered.getBoolean("ready"))
    }

    private fun questionHiddenThenDeclined() {
        val fixture = home("question-record-fixture")
        val taskId = fixture.getString("taskId")
        val cardId = fixture.getString("cardId")
        tab("tasks")
        tap(By.res("task-$taskId"))
        requireVisible(By.res("dismiss-question"), "the record's Decline, opened from the first mate question's row")
        closeRecord()
        val hidden = questionState(taskId, cardId)
        assertEquals("Hiding the record never ends its question: $hidden", "open", hidden.getString("status"))
        assertTrue("An open question has no ending: $hidden", hidden.isNull("reason"))
        assertTrue("The question's card stays on the stack: $hidden", hidden.getBoolean("cardOnStack"))
        assertEquals("Hiding the record runs no move: $hidden", 0, hidden.getJSONArray("runs").length())

        tap(By.res("task-$taskId"))
        requireVisible(By.res("dismiss-question").enabled(true), "the record's Decline")
        home("hold-card-action", body = """{"channel":"inf:task:run"}""")
        tap(By.res("dismiss-question"))
        home("card-action-held")
        assertTrue("Decline shows at the tap, before the computer answers\n${dump()}", waitForGone(By.res("dismiss-question")))
        val pending = questionState(taskId, cardId)
        assertEquals("A Decline shown at the tap is not the computer's recorded ending: $pending", "open", pending.getString("status"))
        picture("question-dismiss-at-tap")
        home("release-card-action")
        val ended = questionState(taskId, cardId, expected = "done")
        assertEquals("Decline ends the question: $ended", "done", ended.getString("status"))
        assertEquals("answered", ended.getString("reason"))
        assertFalse("The declined question's card leaves the stack: $ended", ended.getBoolean("cardOnStack"))
        val runs = ended.getJSONArray("runs")
        assertEquals("One move ended the question: $ended", 1, runs.length())
        assertEquals("dismiss-question", runs.getJSONObject(0).getString("move"))
        assertEquals("captain", runs.getJSONObject(0).getJSONObject("actor").getString("kind"))
        closeRecord()
        tab("home")
    }

    private fun onlyAReleasedCardIsAPage() {
        val fixture = home("held-card-fixture")
        val held = fixture.getString("held")
        val ready = fixture.getString("ready")
        pageTo(ready)
        picture("card-readiness-waiting-with-ready-sibling")
        // A stage of one card draws no pager, so a held card that became a page would draw one.
        requireAbsent(By.res("card-pager"), "A held card is not a page")
        requireAbsent(By.res("card-title").text(held), "A held card is not on the stage")
        putAside(pageOf(ready), ready)
        requireVisible(By.res("crew-scene"), "the crew on the empty stage")
        requireAbsent(By.res("card-pager"), "Only the held card remains, so the stage and pager are empty")
        requireAbsent(By.res("card-title"), "Only the held card remains, so the stage and pager are empty")
        picture("card-readiness-waiting")

        home("release-held-card")
        cardTitle(held)
        seeText(HELD_WORDS, BODY_MS)
        requireAbsent(By.res("card-pager"), "The released card is the stage's one page")
        picture("card-readiness-released")
        home("replied-under-card")
        seeText(ANSWERING_WORDS, BODY_MS)
        cardTitle(held)
        requireAbsent(By.res("card-pager"), "A reply leaves its card the stage's one page")
        picture("card-readiness-replied-under")
        home("release-held-card")
        seeText(HELD_WORDS, BODY_MS)
        val page = pageOf(held)
        pressable(page, "card-action-keep", "Keep").click()
        assertTrue("Keep left the card on Home\n${dump()}", waitForGone(By.res("card-title").text(held)))
        homeUntil("readiness-state", "The home accepted the released card's choice", method = "GET") {
            it.optJSONObject("card")?.optJSONObject("ending")?.optString("actionId") == "keep"
        }
        requireAbsent(By.res("change-notice"), "The released card's choice was not refused")
    }

    private fun seenElsewhereAndHere() {
        val fixture = home("shared-seen-fixture")
        val leader = fixture.getString("leader")
        val target = fixture.getString("target")
        pageTo(leader)
        home("shared-seen-mark")
        cardTitle(leader)
        picture("shared-seen-read-elsewhere")
        home("shared-seen-answer")
        pageTo(target)
        val read = home("shared-seen-wait")
        assertTrue("The phone's reading reached the computer: $read", read.getJSONObject("card").getBoolean("currentUpdateSeen"))
        settleOn(target, "2 of 2")
        picture("shared-seen-phone-read")
    }

    private fun chevronsGoRound() {
        val titles = strings(home("pager-ring-fixture").getJSONArray("titles"))
        assertEquals("The ring holds three cards: $titles", 3, titles.size)
        pageTo(titles[0])
        settleOn(titles[0], "1 of 3")
        chevron(next = true)
        settleOn(titles[1], "2 of 3")
        chevron(next = true)
        settleOn(titles[2], "3 of 3")
        picture("pager-ring-last")
        chevron(next = true)
        settleOn(titles[0], "1 of 3")
        chevron(next = false)
        settleOn(titles[2], "3 of 3")
    }

    private fun endedCardCloses() {
        val fixture = home("ended-card-fixture")
        val id = fixture.getString("id")
        val title = fixture.getString("title")
        pageTo(title)
        val page = pageOf(title)
        assertEquals("The ended card's one button\n${dump()}", fixture.getString("close"),
            label(reveal(inCard(page, "note-done"), "the ended card's Close")))
        requireAbsent(inCard(page, "card-action-build"), "An ended card keeps none of its choices")
        picture("ended-card")
        reveal(inCard(page, "note-done"), "the ended card's Close").click()
        assertTrue("Close left the ended card on Home\n${dump()}", waitForGone(By.res("card-title").text(title)))
        homeUntil("ended-card-state", "Close took the ended card off the stack", body = JSONObject().put("id", id).toString()) {
            !it.optBoolean("ended", true) && !it.optBoolean("open", true)
        }
    }

    private fun closedCardGivesWayToTheNext() {
        val titles = strings(home("next-card-fixture").getJSONArray("titles"))
        assertEquals("The fixture raises four cards: $titles", 4, titles.size)
        for (title in titles) {
            pageTo(title)
            home("seen-wait", body = title)
        }
        pageTo(titles[1])
        home("close-titled", body = titles[1])
        assertTrue("The closed card stayed on Home\n${dump()}", waitForGone(By.res("card-title").text(titles[1])))
        settleOn(titles[2], "2 of 3")
        picture("next-after-middle-close")
    }

    private fun threadReadAcrossDrop() {
        val title = requireVisible(By.res("card-title"), "a card on the stage").text.orEmpty()
        val page = pageOf(title)
        toCardEnd()
        requireVisible(inCard(page, "card-reply"), "the reply row at the card's end")
        requireAbsent(By.res("changes-off"), "No out-of-reach words on the card before the connection drops")
        // The shown reach keeps In reach through its grace after the last word heard (PhoneSession.PATIENCE_MS), and
        // only a return from Out of reach reads the shown card's thread again, so each drop lasts until the reach line
        // says Out of reach.
        home("hold-card-action", body = THREAD_HOLD)
        home("offline")
        requireVisible(By.res("reach-line"), "the reach line saying out of reach", OUT_OF_REACH_WAIT_MS)
        home("online")
        backInReach()
        home("card-action-held")
        // The connection ends while that thread read is out, so the phone fails it.
        home("offline")
        home("release-card-action")
        home("hold-card-action", body = THREAD_HOLD)
        requireVisible(By.res("reach-line"), "the reach line saying out of reach", OUT_OF_REACH_WAIT_MS)
        reveal(inCard(page, "changes-off"), "the card's out-of-reach words while the computer is away")
        home("online")
        backInReach()
        home("card-action-held")
        home("release-card-action")
        toCardEnd()
        requireVisible(inCard(page, "card-reply"), "the reply row at the card's end, back in reach")
        assertTrue("The card kept its out-of-reach words once back in reach\n${dump()}", waitForGone(By.res("changes-off")))
        picture("card-thread-read-across-drop")
        requireAbsent(By.res("changes-off"), "A thread read the drop failed leaves no out-of-reach words once in reach")
    }

    /**
     * The id-named column of the shown card, `card-<id>`, read from the title it holds. The neighbours' edges sit beside
     * the shown card, so its controls are looked for inside this column, which keeps its name while it scrolls.
     */
    private fun pageOf(title: String): String {
        var node: UiObject2? = requireVisible(By.res("card-title").text(title), "the card titled $title").parent
        repeat(MOST_LEVELS) {
            val name = node?.resourceName
            if (name != null && name.startsWith("card-") && name != "card-row") return name
            node = node?.parent
        }
        throw AssertionError("The card titled $title sits in no card's column\n${dump()}")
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
     * The card titled so, reached through the pager's chevrons. The pager is read afresh for each press: cards arriving
     * from the computer redraw it between a read and a press, which the harness's showCard does not survive.
     */
    private fun pageTo(title: String) {
        val shown = By.res("card-title").text(title)
        repeat(MOST_PRESSES) {
            if (device.wait(Until.hasObject(shown), 1_500)) return
            runCatching { device.findObject(By.res("card-pager"))?.children?.lastOrNull { it.isClickable }?.click() }
            device.waitForIdle()
        }
        if (!device.hasObject(shown)) throw AssertionError("The card titled $title never came to the stage\n${dump()}")
    }

    private fun inCard(page: String, tag: String): BySelector = By.res(tag).hasAncestor(By.res(page))

    /**
     * Finds what matches, scrolling the shown card down and then up until it shows: UiAutomator reads only what is on
     * the screen. The swipe runs down the card's own edge, outside the body's WebView, whose range input moves to
     * wherever a touch lands, and a scroll counts only when the words on the card moved.
     */
    private fun reveal(selector: BySelector, why: String, timeout: Long = 2_000): UiObject2 {
        waitFor(selector, timeout)?.let { return it }
        for (direction in listOf(Direction.DOWN, Direction.UP)) {
            for (step in 0 until MOST_SCROLLS) {
                device.findObject(selector)?.let { return it }
                if (!scrollCard(direction)) break
            }
        }
        return requireVisible(selector, why, 2_000)
    }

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
        column.findObjects(By.text(ANY_WORDS)).map { "${it.text}@${it.visibleBounds.top}" }
    }.getOrDefault(emptyList())

    /** The card scrolled to its end, so the reply row and the words under it are on the screen when they are drawn. */
    private fun toCardEnd() {
        repeat(MOST_SCROLLS) { if (!scrollCard(Direction.DOWN)) return }
    }

    private fun dp(value: Int): Int = (value * instrumentation.targetContext.resources.displayMetrics.density).toInt()

    /** The control on the shown card once it can be pressed: a choice waits while the card is busy or changes are off. */
    private fun pressable(page: String, tag: String, what: String): UiObject2 {
        reveal(inCard(page, tag), what)
        return eventually("$what never became pressable") { device.findObject(inCard(page, tag).enabled(true)) }
    }

    private fun putAside(page: String, title: String) {
        reveal(inCard(page, "card-aside"), "the minus on $title").click()
        assertTrue("The minus left $title on Home\n${dump()}", waitForGone(By.res("card-title").text(title)))
    }

    /** A control's words: Compose reports a button's words on the text drawn inside it, not on the button. */
    private fun label(control: UiObject2): String? =
        control.text?.takeIf { it.isNotEmpty() } ?: control.findObject(By.text(ANY_WORDS))?.text

    /** The record from the task's row, through the long press's Open record, as the row's press shows its card. */
    private fun openRecord(taskId: String) {
        tab("tasks")
        requireVisible(By.res("task-$taskId"), "the task's row").longClick()
        tap(By.text(OPEN_RECORD))
        requireVisible(By.res("task-record-title"), "the task's record")
    }

    private fun closeRecord() {
        tap(By.res("record-back"))
        assertTrue("The record stayed open\n${dump()}", waitForGone(By.res("task-record-title")))
    }

    private fun answerState(taskId: String, expected: String? = null): JSONObject =
        home("answer-note-state", body = JSONObject().put("taskId", taskId).apply { if (expected != null) put("expectedStatus", expected) }.toString())

    private fun questionState(taskId: String, cardId: String, expected: String? = null): JSONObject =
        home("question-record-state", body = JSONObject().put("taskId", taskId).put("cardId", cardId)
            .apply { if (expected != null) put("expectedStatus", expected) }.toString())

    private fun minimized(state: JSONObject, cardId: String): Boolean {
        val cards = state.getJSONArray("cards")
        return (0 until cards.length()).map { cards.getJSONObject(it) }.any { it.optString("id") == cardId && it.optBoolean("minimized") }
    }

    private fun written(answers: JSONArray, name: String): String? {
        for (index in 0 until answers.length()) {
            val answer = answers.getJSONObject(index)
            if (answer.optString("name") == name) return answer.optString("written")
        }
        return null
    }

    private fun strings(values: JSONArray): List<String> = (0 until values.length()).map { values.getString(it) }

    /** The computer is in reach once the reach line goes: it shows while out of reach, reaching or catching up. */
    private fun backInReach() {
        assertTrue("The computer never came back in reach\n${dump()}", waitForGone(By.res("reach-line"), BACK_IN_REACH_MS))
    }

    /** The pager's "N of M", read fresh. */
    private fun place(): String? =
        runCatching { device.findObject(By.res("card-pager"))?.findObject(By.text(Pattern.compile("\\d+ of \\d+")))?.text }.getOrNull()

    private fun settleOn(title: String, at: String) {
        eventually("The row never settled on $title at $at") { device.hasObject(By.res("card-title").text(title)) && place() == at }
    }

    private fun chevron(next: Boolean) {
        val chevrons = requireVisible(By.res("card-pager"), "the pager").children.filter { it.isClickable }
        assertEquals("The pager has its two chevrons\n${dump()}", 2, chevrons.size)
        (if (next) chevrons.last() else chevrons.first()).click()
    }

    /** Asks the home until its answer passes `check`, failing with the last answer. */
    private fun homeUntil(command: String, why: String, method: String = "POST", body: String? = null, check: (JSONObject) -> Boolean): JSONObject {
        val deadline = SystemClock.uptimeMillis() + WAIT_MS
        var said = home(command, method, body)
        while (!check(said)) {
            if (SystemClock.uptimeMillis() > deadline) throw AssertionError("$why: $said")
            SystemClock.sleep(250)
            said = home(command, method, body)
        }
        return said
    }

    /** Polls until `check` gives a value that is true or not null, failing with the screen's contents. */
    private fun <T : Any> eventually(why: String, timeout: Long = WAIT_MS, check: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < deadline) {
            val value = runCatching(check).getOrNull()
            if (value != null && value != false) return value
            SystemClock.sleep(250)
        }
        throw AssertionError("$why\n${dump()}")
    }

    private companion object {
        /** The merge card's thread lines (tests/helpers/phoneHome.ts, "merge-card"). */
        const val CREW_ANSWER = "Yes: the chart keeps it clear at every tide."
        const val SURVEY_LINE = "The survey boat checked the evening tide marks; they match the chart."
        /** The join note's body (tests/helpers/phoneHome.ts). */
        const val READING_NOTE_WORDS = "This card belongs to the disposable test home."
        /** The held card's body, and its body while its author answers (tests/helpers/phoneHome.ts, "held-card-fixture"). */
        const val HELD_WORDS = "The harbour survey is ready for your choice."
        const val ANSWERING_WORDS = "The surveyor is answering your harbour question."
        /** English words from strings.xml: `phoneRowMoveOpenRecord` and an answer note's `noteDone` label. */
        const val OPEN_RECORD = "Open record"
        const val DONE = "Done"
        const val THREAD_HOLD = """{"channel":"inf:cards:thread"}"""
        /** A card's body loads its WebView page first, as the iPhone's 20-second wait allows. */
        const val BODY_MS = 20_000L
        const val OUT_OF_REACH_WAIT_MS = 40_000L
        /** The redial's longest wait, 14 seconds, its 10-second dial and the catch-up after it. */
        const val BACK_IN_REACH_MS = 40_000L
        const val MOST_SCROLLS = 12
        const val MOST_LEVELS = 4
        const val MOST_PRESSES = 16
        val ANY_WORDS: Pattern = Pattern.compile(".+", Pattern.DOTALL)
    }
}
