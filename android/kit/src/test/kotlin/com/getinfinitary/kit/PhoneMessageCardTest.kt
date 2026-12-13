package com.getinfinitary.kit

import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * INF-11896: a message sent while a card is on Home names that card as `visibleCardId`, as the iPhone's
 * `testMessageContextFollowsTheShownEntry` reads its `PhoneMessageContext.fields`.
 */
class PhoneMessageCardTest {
    private fun card(id: String, title: String, ending: Map<String, String>? = null) = PhoneCard.read(json(mapOf(
        "id" to id, "title" to title, "author" to "firstmate", "meta" to "firstmate", "body" to "<p>$title?</p>",
        "actions" to listOf(mapOf("id" to "yes", "label" to "Move them", "default" to true)), "ending" to ending,
    )))

    private val hero = card("card-fm-phone-hero", "Move harbour-tides into harbour-charts")

    @Test fun theComputersCardOnHomeIsNamed() {
        assertEquals("card-fm-phone-hero", PhoneMessageCard.visible(hero, recordOpen = false))
    }

    @Test fun noCardOnHomeNamesNone() {
        assertNull(PhoneMessageCard.visible(null, recordOpen = false))
    }

    @Test fun anOpenRecordNamesNoCard() {
        assertNull(PhoneMessageCard.visible(hero, recordOpen = true))
    }

    @Test fun aPanelsOwnCardIsNeverNamed() {
        val panelCard = PhoneCard.panelCard(PhonePanelCardEntry(
            panel = "tide-tables", id = "today", view = "card.html", title = "Today's tides", width = "medium",
            height = "content", data = JsonNull, revision = 1, kept = JsonNull,
        ))
        assertNull(PhoneMessageCard.visible(panelCard, recordOpen = false))
    }

    @Test fun aPastCardIsNotTheCardInView() {
        val answered = card("card-fm-phone-hero", "Move harbour-tides into harbour-charts", mapOf("how" to "chose", "actionId" to "yes"))
        assertNull(PhoneMessageCard.visible(answered, recordOpen = false))
    }
}
