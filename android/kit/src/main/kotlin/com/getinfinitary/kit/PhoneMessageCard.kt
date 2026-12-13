package com.getinfinitary.kit

/**
 * The card a message from Home names to the first mate as `visibleCardId`, a hint and never the message's topic, as the
 * iPhone's `PhoneMessageContext.fields` names it (docs/ios.md, "Talk and tasks"): the computer's card shown on Home.
 * A panel's own card is held on this phone alone, so the computer would hear of a card it never had. A past card goes
 * as `pastCardId` on the iPhone, never as the card in view. While a task's record is open, the iPhone points the message
 * at that task instead of the card.
 */
object PhoneMessageCard {
    fun visible(shown: PhoneCard?, recordOpen: Boolean): String? =
        shown?.takeIf { !recordOpen && it.panelEntryId == null && !it.isPast }?.id
}
