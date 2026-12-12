package com.getinfinitary.app.journeys

import android.os.Build
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * The `rest` part (scripts/android-test-plan.ts), what the iPhone's `testCharacterAndPastChoices` checks: the first mate
 * reads idle until a real held turn makes it work, which survives a relaunch, reads unknown on an older computer that
 * sends no new scene reads, and goes idle once the turn ends; the crew scene draws the fixture's crew, this computer's
 * and another's, as crewmates a person can press, pinch, browse by keyboard and open into the desktop's summary and the
 * task's record, grouped by project from the phone's Appearance; a saved sign-in's choice reaches the computer; a card's
 * changed field comes back after the card goes away, and a body that stops answering lets its choices use the last saved
 * answers; a note's Got it carries the field's words, and a message sent while a past card shows names that card; and a
 * photo the picker previews on a press-and-hold is still chosen with one more tap.
 *
 * Data: the disposable test home's held first mate turn, its scene of real task records with a paired absent computer,
 * its saved sign-in and saved-answer cards, its reference note and a library photo. Completion: the home's record holds
 * the choices, the note's words and the message naming the past card.
 */
@RunWith(AndroidJUnit4::class)
class CharacterAndPastChoicesJourney : TalkJourney() {
    // One test: the join link works once, so every step reads the one home the first step joined.
    @Test fun characterAndPastChoices() {
        launchJoined()
        conversationCharacter()
        reviewedCardChoices()
        pastMessageContext()
        photoReadiness()
        requireEveryFact()
    }

    /** The accessibility state of the node with this tag, or its description when it says no state. */
    private fun stateOf(tag: String): String? {
        var found: String? = null
        eachNode { node ->
            if (node.viewIdResourceName == tag) {
                val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) node.stateDescription else null
                found = (state ?: node.contentDescription)?.toString()
            }
            found == null
        }
        return found
    }

    private fun requireCharacter(state: String, timeout: Long = WAIT_MS) {
        requireVisible(By.res("phone-character"), "the first mate's character", timeout)
        requireSoon("The first mate reads ${stateOf("phone-character")}, not $state", timeout) { stateOf("phone-character") == state }
    }

    private fun dp(points: Int) = Math.round(points * instrumentation.targetContext.resources.displayMetrics.density)

    /** A real conversation, never focus, task traffic or a made-up listening state, drives the first mate's character. */
    private fun conversationCharacter() {
        val fixture = home("character-fixture")
        fact("The first mate reads idle before a message") { requireCharacter("idle") }
        type(By.res("message-input"), fixture.getString("text"))
        fact("Typing is not evidence of listening") { requireCharacter("idle") }
        requireSoon("Send never lit") { device.findObject(By.res("send-button"))?.isEnabled == true }
        tap(By.res("send-button"))
        fact("A real held turn shows the first mate working") { requireCharacter("working", 20_000) }
        picture("character-working")
        sceneContact()
        val finished = home("character-finished")
        requireThat(!finished.optBoolean("busy", true) && finished.optInt("held", -1) == 0, "The held turn never finished: $finished")
        fact("The finished turn returns the first mate to idle") { requireCharacter("idle", 20_000) }
        picture("character-finished")
        device.pressHome()
        waitForStop()
        home("scene-current-home")
        bringBack()
        reach(30_000)
        fact("Back on a current computer the first mate reads idle") { requireCharacter("idle", 20_000) }
    }

    /**
     * A turn already running survives a relaunch through the first snapshot; an older computer gets no new scene read and
     * the first mate reads unknown there until a real activity event.
     */
    private fun sceneContact() {
        relaunch()
        fact("After a relaunch the running turn still shows the first mate working") { requireCharacter("working", 20_000) }
        picture("native-scene-initial-busy")
        crewScene()
        device.pressHome()
        waitForStop()
        home("scene-older-home")
        bringBack()
        reach(30_000)
        fact("On an older computer the first mate reads Activity unknown") { requireCharacter("Activity unknown") }
        val legacy = home("scene-observations")
        fact("An older computer receives neither new scene read") { requireThat(legacy.optInt("reads", -1) == 0, "The phone sent ${legacy.opt("reads")} scene reads") }
        picture("native-scene-older-home-unknown")
    }

    /**
     * Real task records and a paired, absent computer fill the scene; a person presses, pinches and browses it and opens
     * each crewmate's summary in the desktop's words and its record.
     */
    private fun crewScene() {
        val fixture = home("scene-fixture")
        requireVisible(By.res("crew-scene"), "the crew scene")
        val first = strings(fixture.getJSONArray("ordinary")).first()
        val remote = fixture.getString("remote")
        val summaries = fixture.getJSONObject("summaries")
        var pressable = false
        fact("The fixture's crew, this computer's and the other computer's, reach the scene as crewmates a person can press") {
            for (id in listOf(first, remote, fixture.getString("review"))) requireVisible(By.res("crew-task-$id"), "the crewmate crew-task-$id")
            pressable = true
        }
        picture("native-scene-crew-home")
        fact("Pinching the scene shows more of it, and pinching out stops at the opening size") {
            val full = requireVisible(By.res("phone-character"), "the first mate in the scene").visibleBounds.width()
            requireVisible(By.res("crew-scene"), "the crew scene").pinchClose(0.5f)
            requireSoon("Pinching showed no more of the scene") { device.findObject(By.res("phone-character")).visibleBounds.width() < full - dp(10) }
            picture("native-scene-pinched")
            requireVisible(By.res("crew-scene"), "the crew scene").pinchOpen(1f)
            requireSoon("Pinching out did not stop at the opening size") { abs(device.findObject(By.res("phone-character")).visibleBounds.width() - full) <= 1 }
        }
        fact("Ctrl+Shift+C browses the crew: Right pans, Left returns, Tab selects a crewmate and Space opens its summary") {
            pressCtrl(KeyEvent.KEYCODE_C, shift = true)
            requireSoon("The scene never read Browsing crew: ${stateOf("crew-scene")}") { stateOf("crew-scene") == "Browsing crew" }
            val x = requireVisible(By.res("phone-character"), "the first mate in the scene").visibleBounds.centerX()
            device.pressKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT)
            requireSoon("Right did not pan the scene") { device.findObject(By.res("phone-character")).visibleBounds.centerX() < x - 1 }
            picture("native-scene-keyboard-pan")
            device.pressKeyCode(KeyEvent.KEYCODE_DPAD_LEFT)
            requireSoon("Left did not return to the same place") { abs(device.findObject(By.res("phone-character")).visibleBounds.centerX() - x) <= 1 }
            device.pressKeyCode(KeyEvent.KEYCODE_TAB)
            requireSoon("Tab reached no crewmate") { device.findObjects(By.res(java.util.regex.Pattern.compile("crew-task-.*"))).any { stateOf(it.resourceName)?.startsWith("Selected, ") == true } }
            device.pressKeyCode(KeyEvent.KEYCODE_SPACE)
            requireVisible(By.res("crew-preview"), "the summary Space opens")
            picture("native-scene-keyboard-preview")
            back()
            requireThat(waitForGone(By.res("crew-preview")), "The summary stayed open")
        }
        if (pressable) {
            fact("A crewmate's summary says what the desktop's says") {
                tap(By.res("crew-task-$first"))
                crewSummary(summaries.getJSONObject(first), "native-scene-task-preview")
                back()
                requireThat(waitForGone(By.res("crew-preview")), "The summary stayed open")
            }
            fact("The other computer's crewmate reads Activity unknown, and its summary opens the existing record") {
                val shown = requireVisible(By.res("crew-task-$remote"), "the other computer's crewmate")
                requireThat(stateOf("crew-task-$remote") == "Activity unknown", "The other computer's crewmate reads ${stateOf("crew-task-$remote")}")
                picture("native-scene-remote-formation")
                shown.click()
                crewSummary(summaries.getJSONObject(remote), "native-scene-remote-preview")
                tap(By.res("open-crew-task"))
                requireWords(By.res("task-record-title"), "Read the offshore chart", "The record Open task shows")
                picture("native-scene-existing-task-record")
                back()
            }
            fact("A program's mark opens its counts in the desktop's words") {
                val mark = By.res("crew-task-${fixture.getString("computer")}:${fixture.getString("program")}")
                val target = requireVisible(mark, "the program's mark")
                requireThat(target.visibleBounds.width() >= dp(44) - 1 && target.visibleBounds.height() >= dp(44) - 1, "The mark at ${target.visibleBounds} answers less than 44 dp")
                target.click()
                requireWords(By.res("crew-program-counts"), fixture.getString("programWords"), "The program's counts")
                picture("native-scene-program-preview")
                back()
            }
        }
        crewGrouping()
        home("scene-cleanup")
        if (pressable) fact("A departed task leaves the scene and its touch targets") {
            requireThat(waitForGone(By.res("crew-task-$remote")), "The other computer's departed crewmate stayed in the scene")
        }
    }

    /** The open summary says what the desktop's summary says for the same task, the fixture's `summaries`. */
    private fun crewSummary(want: JSONObject, name: String) {
        requireVisible(By.res("crew-preview"), "$name: the summary")
        requireWords(By.res("crew-summary-task"), want.getString("task"), "$name: the summary's task")
        if (!want.isNull("now")) requireWords(By.res("crew-summary-now"), want.getString("now"), "$name: Now")
        for (field in listOf("status", "project", "plan", "model", "change", "review", "priority")) {
            val words = if (want.isNull(field)) "" else want.optString(field)
            if (words.isNotEmpty()) requireWords(By.res("crew-summary-$field"), words, "$name: $field as the desktop says it")
            else requireAbsent(By.res("crew-summary-$field"), "$name: the desktop shows no $field")
        }
        for (field in listOf("reasoning", "reason")) requireAbsent(By.res("crew-summary-$field"), "$name: the summary shows no $field")
        if (!want.isNull("checks")) {
            val shown = wordsIn(requireVisible(By.res("crew-summary-checks"), "$name: the checks"))
            requireThat(shown.startsWith(want.getString("checks")), "$name: checks read $shown, the desktop reads ${want.getString("checks")}")
        } else requireAbsent(By.res("crew-summary-checks"), "$name: the desktop shows no checks")
        picture(name)
    }

    /**
     * The phone's Appearance turns the computer's Group crew animation by project, and the scene then names each project's
     * group as the computer's does; turned off again, the computer's own ring comes back.
     */
    private fun crewGrouping() {
        fact("The phone's Appearance turns the computer's Group crew animation by project") {
            val start = home("scene-grouping", method = "GET")
            requireThat(start.optString("grouping") == "computer", "The switch starts off: $start")
            val projects = start.getJSONObject("projects")
            tap(By.res("settings-button"))
            tap(By.res("settings-appearance"))
            tap(By.res("phone-crew-grouping"))
            val on = home("scene-grouping", method = "GET")
            requireThat(on.optString("grouping") == "project", "The phone's switch did not turn the computer's setting: $on")
            picture("native-scene-grouping-switch-on")
            back(); back()
            for (project in listOf("harbour-charts", "offshore-survey")) {
                requireWords(By.res("crew-computer-project:${projects.getString(project)}"), project, "The group named for $project")
            }
            picture("native-scene-grouped-two-projects")
            tap(By.res("settings-button"))
            tap(By.res("settings-appearance"))
            tap(By.res("phone-crew-grouping"))
            requireThat(home("scene-grouping", method = "GET").optString("grouping") == "computer", "The phone's switch did not turn the setting back")
            back(); back()
        }
        if (exists(By.res("settings-sheet"))) back()
        if (exists(By.res("settings-sheet"))) back()
    }

    /** A saved sign-in's choice reaches the computer; a body that stops answering submits its last saved answers, saying so. */
    private fun reviewedCardChoices() {
        val fixture = home("review-cards")
        val saved = fixture.getString("saved")
        val fallback = fixture.getString("fallback")
        showCard(saved)
        waitUntilEnabled(By.res("card-action-saved"), "Use my saved sign-in")
        picture("saved-sign-in-choice")
        reveal(By.res("card-action-saved"), "Use my saved sign-in").click()
        requireThat(waitForGone(By.res("card-title").text(saved)), "The saved sign-in's card stayed")
        val accepted = home("card-state", method = "GET")
        requireThat(accepted.optJSONObject("saved")?.optJSONObject("ending")?.optString("actionId") == "saved", "The computer did not hear the saved sign-in's choice: ${accepted.opt("saved")}")
        showCard(fallback)
        waitUntilEnabled(By.res("card-action-keep"), "Keep this note")
        requireWordsOnPage("Keep the evening tide", "the card's own button", 20_000)
        tapWords("Keep the evening tide")
        requireWordsOnPage("Evening tide saved", "the page's answer to its button", 20_000)
        home("show-saved-past")
        var away = false
        fact("The saved sign-in's card opens again as a past card") {
            requireVisible(By.text("Past"), "the past card's mark")
            tap(By.res("card-aside"))
            away = true
        }
        // With no past card to stand in front of it, a relaunch takes the card's page away and back as a person can.
        if (!away) relaunch()
        showCard(fallback)
        fact("The card's changed field comes back with its page") {
            requireSoon("The harbour note did not come back as Evening tide", 20_000) { allWords().any { it.first == "Evening tide" } }
        }
        waitUntilEnabled(By.res("card-action-keep"), "Keep this note")
        requireWordsOnPage("Stop the chart", "the card's button that stops its page", 20_000)
        tapWords("Stop the chart")
        fact("A body that stops answering offers Retry and says its choices use the last saved answers") {
            requireVisible(By.res("retry-card"), "Retry", 20_000)
            requireVisible(By.text("Choices use the last saved answers. Retry to read the card again."), "the saved-answers line")
        }
        picture("saved-answer-recovery")
        reveal(By.res("card-action-keep"), "Keep this note").click()
        requireThat(waitForGone(By.res("card-title").text(fallback)), "The stopped card stayed after its choice")
        val result = home("card-state", method = "GET")
        val answers = result.optJSONObject("fallback")?.optJSONArray("answers")
        fact("The choice carries the last saved answer") {
            requireThat(answers != null && answers.length() > 0 && strings(answers.getJSONObject(0).getJSONArray("values")) == listOf("Evening tide"), "The choice carried $answers")
        }
        val action = objects(result.getJSONArray("calls")).lastOrNull { it.optString("channel") == "inf:cards:act" }
        requireThat(action != null, "No choice reached the computer: ${result.opt("calls")}")
        val submission = action!!.getJSONArray("args").optJSONObject(4)
        fact("The choice says it read the last saved answers, with no fresh reading") {
            requireThat(submission?.optString("reading") == "fallback", "The choice's reading was ${submission?.opt("reading")}")
            requireThat(submission?.optString("questionsGap") == "no-fresh-reading", "The choice's gap was ${submission?.opt("questionsGap")}")
        }
        home("show-fallback-past")
        fact("The stopped card opens again as a past card") {
            requireVisible(By.text("Past"), "the past card's mark")
            picture("saved-answer-choice")
            tap(By.res("card-aside"))
        }
    }

    /** Taps words drawn in the card's page, which the WebView publishes as a node of their own. */
    private fun tapWords(words: String) {
        reveal(By.text(words), "\"$words\" in the card's page").click()
    }

    /** A note's Got it carries the field's words; a message sent while a past card shows names that card and no other. */
    private fun pastMessageContext() {
        val fixture = home("context-fixture")
        showCard(fixture.getString("title"))
        requireWordsOnPage("Read this chart with the next message.", "the note's body", 20_000)
        val words = fixture.getString("noteWords")
        reveal(By.res("card-reply"), "the note's reply")
        type(By.res("card-reply"), words)
        reveal(By.res("note-done"), "the note's Got it").click()
        val read = home("context-read")
        fact("Got it carries the field's words to the note's author") {
            requireThat(read.optJSONArray("captainLines")?.let(::strings) == listOf(words), "The note's author read ${read.opt("captainLines")}")
        }
        home("show-context-past")
        fact("The read note opens again as a past card") { requireVisible(By.text("Past"), "the past card's mark") }
        sendMessage(fixture.getString("text"))
        val sent = home("context-sent")
        val payload = writes(sent).lastOrNull()?.optJSONArray("args")?.optJSONObject(0)
        requireThat(payload != null, "No message reached the computer: ${sent.opt("writes")}")
        fact("The message names the past card it was sent beside") {
            requireThat(payload!!.optString("pastCardId") == fixture.getString("id"), "It named the past card ${payload.opt("pastCardId")}")
        }
        fact("The message names no current card and no task") {
            requireThat(!payload!!.has("visibleCardId") || payload.isNull("visibleCardId"), "It named the card ${payload.opt("visibleCardId")}")
            requireThat(!payload.has("taskId") || payload.isNull("taskId"), "It named the task ${payload.opt("taskId")}")
        }
        picture("message-about-past-card")
        if (exists(By.text("Past"))) tap(By.res("card-aside"))
    }

    /**
     * A press-and-hold on a photo, which the system picker reads as a preview, chooses nothing; once the preview closes,
     * one more tap chooses the photo and the message box shows it.
     */
    private fun photoReadiness() {
        tab("home")
        putPhotoInLibrary()
        val before = count(By.res("photo-chip"))
        tap(By.res("photos-button"))
        requireVisible(PICKED_PHOTO, "a photo in the system's Photo Picker", 20_000).longClick()
        fact("A press-and-hold on a photo previews it and chooses nothing") {
            requireThat(!soon(3_000) { count(By.res("photo-chip")) > before }, "A press-and-hold chose the photo")
            requireAbsent(By.res("photos-button"), "The picker closed on a press-and-hold")
            picture("photo-picker-preview")
        }
        // The preview draws the photo across the screen over the picker's grid, and its own Add or Done leaves without a
        // pick; Back returns to the grid, where a tile is drawn well under half the screen's width.
        fun previewing() = device.findObjects(PICKED_PHOTO).any { it.visibleBounds.width() > device.displayWidth / 2 }
        if (previewing()) device.pressBack()
        requireSoon("The photo's preview never closed") { !previewing() && exists(PICKED_PHOTO) }
        device.findObject(PICKED_PHOTO).click()
        waitFor(PICKER_ADD, 5_000)?.click()
        fact("After the preview one more tap chooses the photo") {
            requireSoon("The photo's chip never showed", 30_000) { count(By.res("photo-chip")) > before }
        }
    }
}
