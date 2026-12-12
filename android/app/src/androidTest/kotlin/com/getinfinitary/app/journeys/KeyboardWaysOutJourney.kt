package com.getinfinitary.app.journeys

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * The `keyboard-ways-out` part (scripts/android-test-plan.ts), what the iPhone's `testKeyboardWaysOut` checks for INF-3106,
 * the report: "replying to a card/thread, the keyboard could not be closed", and the captain's Approve and build of
 * direction B: a keyboard-down button inside the field beside the send arrow, a pull down anywhere on the card, its head
 * included, and a tap on the card's head.
 *
 * Data: the first mate card with two choices and a two-message thread (`flip-card`), with the first mate's reading note
 * beside it. Completion: while the keyboard is up for the card's reply or the message box, the button shows before send
 * on send's center line, at one line and two; each way out closes the keyboard and the typed words stay; the button is
 * gone once the keyboard is down, and the pager and message box are back (INF-3468). Android draws a card's thread under
 * its reply on the card's face (docs/android.md, "Home"), so the reply the iPhone reads on the thread's side is the
 * face's reply here.
 */
@RunWith(AndroidJUnit4::class)
class KeyboardWaysOutJourney : KeyboardJourney() {
    @Test fun closesTheKeyboardEachWay() {
        launchFresh()
        join()
        val title = home("flip-card").getString("title")
        cardTitle(title)
        withANeighbour(title)
        waitForShownBodyRevealed()
        requireAbsent(By.res("hide-keyboard"), "The keyboard-down button shows with the keyboard down")

        revealForProbe("card-reply")
        focus("card-reply")
        typeInto("card-reply", "Hold the four builds")
        hideButtonBesideSend("face, one line", "card-send")
        picture("1-face-reply-one-line")
        typeInto("card-reply", "\nuntil the check ends")
        hideButtonBesideSend("face, two lines", "card-send")
        picture("2-face-reply-two-lines")
        wayOut("face, the keyboard-down button", "card-reply", "Hold the four builds") { pressHide() }
        if (!waitForGone(By.res("hide-keyboard"), 5_000)) failed("KEYBOARD BUTTON the keyboard-down button stays with the keyboard down")
        focus("card-reply")
        wayOut("face, a pull down from the head", "card-reply", "Hold the four builds", onHead = true) { at ->
            drag(at.first, at.second, at.first, at.second + dp(160), millis = 400, holdMillis = 100, pressMillis = 100)
        }
        focus("card-reply")
        wayOut("face, a tap on the head", "card-reply", "Hold the four builds", onHead = true) { at -> device.click(at.first, at.second) }

        focus("message-input")
        typeInto("message-input", "Check the north buoy")
        hideButtonBesideSend("message box", "send-button")
        picture("4-message-box")
        wayOut("message box, the keyboard-down button", "message-input", "Check the north buoy") { pressHide() }
        finishKeyboardChecks()
    }

    /** The button shows before send, inside the field, on send's own center line. */
    private fun hideButtonBesideSend(situation: String, send: String) {
        val look = waitForLookOrNull { it.part("hide-keyboard")?.shown?.isEmpty == false && it.part(send) != null }
        val hide = look?.part("hide-keyboard")
        val sent = look?.part(send)
        if (look == null || hide == null || sent == null) {
            failed("KEYBOARD BUTTON $situation: no keyboard-down button before send")
            return
        }
        val line = "KEYBOARD BUTTON $situation: hide ${hide.shown} send ${sent.shown}"
        note(line)
        if (abs(hide.shown.centerY() - sent.shown.centerY()) > dp(1) || hide.shown.right > sent.shown.left + dp(1)) failed(line)
    }

    private fun pressHide(): Boolean {
        val hide = look()?.part("hide-keyboard")?.shown?.takeIf { !it.isEmpty } ?: return false
        device.click(hide.centerX(), hide.centerY())
        return true
    }

    /**
     * Takes one way out while the keyboard is up and records whether it closed the keyboard, kept the words and brought the
     * pager and the message box back. A way out `onHead` gets the point a thumb presses on the card's head: the part of
     * the head still showing, near its foot, as the iPhone's `shownPart(of:)` presses.
     */
    private fun wayOut(situation: String, tag: String, keeps: String, onHead: Boolean = false, close: (Pair<Int, Int>) -> Unit) {
        val look = waitForLook("$situation: the keyboard is up before the way out") { it.keyTop != null }
        val head = look.part("card-title")?.shown?.takeIf { !it.isEmpty && it.bottom > look.barFoot }
        if (onHead && head == null) {
            failed("KEYBOARD WAY OUT $situation: no part of the card's head showed to press")
            dismissKeyboard()
            return
        }
        close(head?.let { it.centerX() to it.bottom - minOf((it.bottom - maxOf(it.top, look.barFoot)) / 2, dp(8)) } ?: (0 to 0))
        val closed = waitForLookOrNull(5_000) { it.keyTop == null } != null
        val after = look() ?: look
        val kept = after.part(tag)?.text?.contains(keeps) == true
        // INF-3468, the captain: the pager and the message box "come back when the keyboard gets collapsed".
        val back = waitForLookOrNull(5_000) { it.part("message-box")?.shown?.isEmpty == false && it.part("card-pager")?.shown?.isEmpty == false } != null
        val line = "KEYBOARD WAY OUT $situation: keyboard " + (if (closed) "closed" else "stayed up") + (if (kept) "" else ", words lost") +
            (if (back) "" else ", the pager or message box did not come back")
        note(line)
        if (!closed || !kept || !back) failed(line)
        // The next way out starts from the keyboard down, as the iPhone's does once each way closed it.
        if (!closed) dismissKeyboard()
    }
}
