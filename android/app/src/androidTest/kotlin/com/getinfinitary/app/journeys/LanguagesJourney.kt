package com.getinfinitary.app.journeys

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.regex.Pattern

/**
 * The `languages` part (scripts/android-test-plan.ts), what the iPhone's `testLanguages` checks: the app speaks a catalog
 * language set as its own, right to left in Arabic, with Japanese for another script; a move card the home saved in
 * English reads its title, opening sentence and both buttons in the app's language, live and, once answered, opened
 * again as a past card; Settings → Appearance names that language and opens the system's language page, by touch and by
 * the keyboard; under a pseudo-language every word on Appearance comes from the catalog and fits the screen; and in
 * Arabic a plan's chart runs right to left.
 *
 * Data: the disposable home's join card and a move card its real projects wrote, the app's own catalog words and
 * Android's own language names. Completion: each language's views pictured with the words the home words for it.
 */
@RunWith(AndroidJUnit4::class)
class LanguagesJourney : TalkJourney() {
    // One test: the join link works once, so every step reads the one home the first step joined.
    @Test fun speaksEachLanguage() {
        // The app's own language is the app's alone, and the runner's uninstall before the next journey clears it.
        launchJoined()
        val moveCard = home("move-card")
        val english = moveCard.getJSONObject("en").getString("title")
        for (tag in listOf("ar", "ja")) speaks(tag, moveCard.getJSONObject(tag), english)
        pseudoLanguage()
        planChartRightToLeft()
        requireEveryFact()
    }

    /** The move card's title as the app may set each name it fills in apart, in its own direction (U+2068 and U+2069). */
    private fun titles(move: JSONObject): Set<String> {
        val title = move.getString("title")
        val names = strings(move.getJSONArray("names"))
        return setOf(title, names.fold(title) { words, name -> words.replace(name, "⁨$name⁩") })
    }

    /** The move card's own scroller, found by the card's id rather than by its title, whose words are what a step checks. */
    private val moveCard = By.res(Pattern.compile("card-card-project-change-project-move-.+"))

    private fun moveCardShown(): Boolean =
        runCatching { device.findObject(moveCard)?.visibleBounds?.let { it.width() > device.displayWidth / 2 } == true }.getOrDefault(false)

    private fun moveCardTitle(): String =
        runCatching { wordsIn(device.findObject(moveCard)?.findObject(By.res("card-title"))) }.getOrDefault("")

    /** Pages the stage's row to the move card; the pager's last arrow steps on and wraps round, in either direction of text. */
    private fun showMoveCard() {
        repeat(12) {
            if (moveCardShown()) return
            val pager = waitFor(By.res("card-pager"), 2_000) ?: return@repeat
            pager.children.filter { it.isClickable }.lastOrNull()?.click()
            device.waitForIdle()
        }
        requireSoon("The move card never came to the stage") { moveCardShown() }
    }

    private fun speaks(tag: String, move: JSONObject, english: String) {
        speak(tag)
        requireVisible(By.res("card-title"), "a card in $tag", 20_000)
        picture("language-$tag-cards")
        val titles = titles(move)
        requireThat(move.getString("title") != english, "The home words the move card's title in $tag")
        showMoveCard()
        fact("The move card's title in $tag") {
            requireSoon("The move card's title read \"${moveCardTitle()}\", not one of $titles") { moveCardTitle() in titles }
        }
        val actions = move.getJSONObject("actions")
        requireThat(actions.length() == 2, "The move card offers Apply move and Not now: $actions")
        for (id in actions.keys()) {
            fact("The move card's $id button in $tag") {
                reveal(By.res("card-action-$id"), "the move card's $id button")
                requireWords(By.res("card-action-$id"), actions.getString(id), "The $id button")
            }
        }
        val asks = move.getString("asks")
        fact("The move card's body in $tag") { requireSoon("No \"$asks\" in the move card's body", 20_000) { allWords().any { it.first.contains(asks) } } }
        picture("language-$tag-move-card")
        if (tag == "ja") {
            val notNow = actions.keys().asSequence().first { it.startsWith("not-now") }
            waitUntilEnabled(By.res("card-action-$notNow"), "Not now")
            tap(By.res("card-action-$notNow"))
            requireSoon("The answered move card stayed") { !moveCardShown() }
            home("move-card-past")
            fact("The past move card keeps its title, buttons and ending in $tag") {
                requireSoon("The past move card never showed") { moveCardShown() }
                requireSoon("The past move card's title read \"${moveCardTitle()}\", not one of $titles") { moveCardTitle() in titles }
                for (id in actions.keys()) {
                    requireWords(By.res("card-action-$id"), actions.getString(id), "The past move card's $id button")
                    requireThat(!control(requireVisible(By.res("card-action-$id"))).isEnabled, "A past card's $id button is pressable")
                }
                val chose = actions.getString(notNow)
                requireSoon("No line names the choice in $tag") { allWords().any { it.first.contains(chose) && it.first != chose } }
                requireAbsent(By.textContains("Not now"), "The past move card's ending reads the saved English")
                requireSoon("No \"$asks\" in the past move card's body", 20_000) { allWords().any { it.first.contains(asks) } }
                picture("language-$tag-move-card-past")
                tap(By.res("card-aside"))
            }
        }
        tab("tasks"); picture("language-$tag-tasks")
        tab("activity"); picture("language-$tag-activity")
        openAppearance()
        if (tag == "ar") {
            fact("Right to left, Back sits at the right") {
                val shown = requireVisible(By.res("settings-back"), "Appearance's Back").visibleBounds
                requireThat(shown.centerX() > device.displayWidth / 2, "Back sits at ${shown.centerX()} of ${device.displayWidth}")
            }
            fact("Arabic's Appearance keeps its page through a change of appearance") {
                appearances("language-ar-appearance", By.res("phone-theme"), "Appearance's Theme")
            }
        }
        val name = Locale.forLanguageTag(tag).let { it.getDisplayName(it) }
        fact("Appearance's Language names $name") {
            revealLanguage()
            requireVisible(By.textContains(name), "the language's own name on Appearance")
        }
        if (tag != "ar") picture("language-$tag-appearance")
    }

    /** Appearance, opened at its top, where Theme and Back are. */
    private fun openAppearance() {
        tap(By.res("settings-button"))
        tap(By.res("settings-appearance"))
        requireVisible(By.res("phone-theme"), "Appearance's Theme")
    }

    /** Appearance's Language sits below its themes, so the sheet scrolls down to it as a person's thumb does. */
    private fun revealLanguage(): UiObject2 = reveal(By.res("settings-language"), "Appearance's Language") { device.findObject(By.res("settings-sheet")) }

    /**
     * Android's pseudo-language en-XA brackets every word it takes from the app's string files, as Apple's surrounding
     * pseudo-language marks them, and lengthens them, as Apple's doubling does.
     */
    private fun pseudoLanguage() {
        speak("en-XA")
        tap(By.res("settings-button"))
        for (row in listOf("settings-computer", "settings-appearance")) {
            fact("$row is a catalog word") {
                val words = wordsIn(requireVisible(By.res(row), row))
                requireThat(words.startsWith("["), "$row reads \"$words\"")
            }
        }
        tap(By.res("settings-appearance"))
        revealLanguage()
        fact("Words on Appearance come from the catalog and fit the screen") {
            // The iPhone reads Appearance's headings and lines; the theme tiles carry the themes' own names, which no
            // language words.
            val tiles = runCatching { device.findObjects(By.res(Pattern.compile("phone-theme-(?!yours$).+"))).map { it.visibleBounds } }
                .getOrDefault(emptyList())
            val shown = device.findObjects(By.res("settings-sheet")).flatMap { it.findObjects(By.textStartsWith("")) }
                .mapNotNull { node -> runCatching { node.text to node.visibleBounds }.getOrNull() }
                .filter { (words, place) -> !words.isNullOrBlank() && tiles.none { it.contains(place) } }
            requireThat(shown.isNotEmpty(), "Appearance shows no words")
            for ((words, place) in shown) {
                requireThat(words.startsWith("["), "Words on Appearance come from the catalog: $words")
                requireThat(place.left >= -1 && place.right <= device.displayWidth + 1, "$words at $place runs past the screen")
            }
        }
        picture("language-pseudo-appearance")
        // The row by keys: Tab moves from Theme towards Language, and Enter on it opens the system's page.
        fun languageFocused() = runCatching { device.findObject(By.res("settings-language"))?.isFocused == true }.getOrDefault(false)
        fun focused(): List<String> {
            val found = mutableListOf<String>()
            eachNode { node ->
                if (node.isFocused) found += "${node.viewIdResourceName} \"${node.text ?: node.contentDescription ?: ""}\" ${node.className}"
                true
            }
            return found
        }
        fact("The keyboard reaches Language and opens the system's language page") {
            requireVisible(By.res("settings-language"))
            // Each theme tile is a stop of its own before Text size and Language.
            val stops = mutableListOf<String>()
            repeat(30) {
                if (!languageFocused()) {
                    device.pressKeyCode(KeyEvent.KEYCODE_TAB)
                    device.waitForIdle()
                    stops += focused().joinToString(" + ").ifEmpty { "nothing" }
                }
            }
            requireThat(languageFocused(), "The keyboard never reached Language; Tab by Tab the focus went ${stops.joinToString(" → ")}")
            device.pressEnter()
            requireThat(device.wait(Until.hasObject(By.pkg("com.android.settings")), 20_000), "Enter on Language opened no system Settings")
        }
        if (!device.hasObject(By.pkg(PACKAGE).depth(0))) bringBack()
        // Appearance stays open over Home, whether or not the system's page opened, and Back leaves it a page at a time.
        repeat(3) { if (exists(By.res("settings-sheet"))) { back(); device.waitForIdle() } }
        reach()
    }

    /** In Arabic a part's title leads its row of the plan's chart from the right, its bar running toward the left. */
    private fun planChartRightToLeft() {
        speak("ar")
        val plan = home("plan-careful-card")
        showCard(plan.getString("title"))
        val part = plan.getString("part")
        requireWordsOnPage(part, "a part's title in the plan's chart", 20_000)
        // The screen's reading names no card-body, so the body is found as the card's WebView.
        val web = cardScroller()?.findObject(By.clazz("android.webkit.WebView"))
        requireThat(web != null, "No plan body on the stage")
        val body = web!!.visibleBounds
        val shown = allWords().first { it.first == part }.second
        fact("Right to left, a part's title sits at the right of its row") {
            requireThat(shown.centerX() > body.centerX(), "The part's title at $shown sits left of the body's middle in $body")
        }
        picture("language-ar-plan-chart")
    }
}
