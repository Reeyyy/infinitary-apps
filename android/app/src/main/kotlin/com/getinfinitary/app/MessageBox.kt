package com.getinfinitary.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.getinfinitary.kit.PhoneError
import com.getinfinitary.kit.PhoneIntent
import com.getinfinitary.kit.PhoneLastRound
import com.getinfinitary.kit.PhoneConversation
import com.getinfinitary.kit.PhoneConversationRound
import com.getinfinitary.kit.PhoneLimits
import com.getinfinitary.kit.PhoneMessages
import com.getinfinitary.kit.PhonePictureBudget
import com.getinfinitary.kit.PhoneRequest
import com.getinfinitary.kit.PhoneSession
import com.getinfinitary.kit.TurnMark
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The Mac's reading time for a finished round before the older one dissolves (src/renderer/src/app/lastTurnFade.ts). */
private const val READING_MS = 15_000L

/**
 * The message box, the iPhone's `MessageComposer`: the last two rounds above it, the newer in full and the older at half
 * strength, then the box with Photos and Send. Each round's press opens the Conversation. The box clears at the tap and
 * the message stands as the newest round marked sending; a refusal puts the words and photos back. Ctrl or Meta with
 * Enter sends from a keyboard; dictation is the keyboard's own.
 */
@Composable
fun MessageBox(session: PhoneSession, draft: MessageDraft, focus: String?, haze: HazeState, frosted: Boolean, over: OverScene?, openConversation: () -> Unit) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lastTurn by session.lastTurn.collectAsState()
    val busy by session.firstmateBusy.collectAsState()
    val sets by session.homeTakesPictureSets.collectAsState()
    val changesOff by session.changesOff.collectAsState()
    val canMessage by session.canMessage.collectAsState()
    val messageLine by session.messageLine.collectAsState()
    val intents by session.intents.collectAsState()
    var text by draft.text
    val photos = draft.photos
    var problem by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf<String?>(null) }

    val rounds by session.stripRounds.collectAsState()
    // The sent words stand as the newest round until the computer's own last turn moves past the mark taken at the tap.
    // A message whose answer was lost stands, marked sending, until the snapshot after reconnecting settles it: the
    // session's ledger lets it go, and a message taken back is back in the box (INF-2553).
    var sentFrom by remember { mutableStateOf<TurnMark?>(null) }
    var lost by remember { mutableStateOf(false) }
    LaunchedEffect(lastTurn) { if (sending != null && TurnMark.of(lastTurn) != sentFrom) sending = null }
    LaunchedEffect(intents, lost) { if (lost && intents.none { it.kind is PhoneIntent.Kind.Send }) { lost = false; sending = null } }

    val picker = rememberLauncherForActivityResult(
        // The picker takes no fewer than two; one more than the room left is weighed and refused like any other.
        PhonePictureBudget.selectionLimit(photos.map { it.data.size }, sets)
            ?.let { ActivityResultContracts.PickMultipleVisualMedia(maxOf(2, it)) } ?: ActivityResultContracts.PickMultipleVisualMedia(),
    ) { picked ->
        if (picked.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            loading = true
            problem = addPickedPhotos(context.contentResolver, picked, { photos }, { photos.add(it) }, sets, PhoneMessages.`phoneComposerPhotoFailed`())
            loading = false
        }
    }

    val canChange = changesOff == null
    // A read-only computer that hears messages takes plain words alone, so photos held from before hold Send until they
    // are removed rather than being dropped unsent; one that does not hear messages takes nothing from this box.
    val canSend = canMessage && (canChange || photos.isEmpty()) && (text.isNotBlank() || photos.isNotEmpty()) && !loading && sending == null

    fun send() {
        if (!canSend) return
        if (text.length > PhoneLimits.text) { problem = PhoneMessages.`phoneComposerTooLong`(); return }
        val words = text
        val pictures = photos.toList()
        // Reading only, words alone go, as one plain string, as the iPhone sends them. A project focus goes with the
        // words as a window's focus does on the Mac; All projects says nothing.
        val args: List<JsonElement> = if (!canChange) listOf(JsonPrimitive(words)) else listOf(
            JsonObject(buildMap {
                put("text", JsonPrimitive(words))
                put("images", JsonArray(pictures.map { it.wire }))
                focus?.let { put("focusedProjectId", JsonPrimitive(it)) }
            }),
        )
        val mark = TurnMark.of(lastTurn)
        text = ""; photos.clear(); problem = null
        sending = words.trim().ifEmpty { PhoneMessages.`phoneComposerPictureOnly`() }
        sentFrom = mark
        lost = false
        scope.launch {
            try {
                session.change(PhoneIntent.Kind.Send(words.trim(), mark), PhoneRequest.`converse`, args, restore = {
                    text = if (text.isEmpty()) words else words + "\n" + text
                    val kept = PhonePictureBudget.kept(pictures + photos, sets) { it.data.size }
                    photos.clear(); photos.addAll(kept)
                })
            } catch (error: kotlinx.coroutines.CancellationException) { throw error } catch (error: Exception) {
                // A lost answer leaves the message standing until the session settles it. Any other failure is a
                // refusal: the session already said why in the change notice and the restore above put the message back.
                if (error is PhoneError.Unconfirmed) lost = true else sending = null
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().widthIn(max = 720.dp).padding(horizontal = PhoneTheme.space4).padding(bottom = PhoneTheme.space2),
        verticalArrangement = Arrangement.spacedBy(PhoneTheme.space2),
    ) {
        LastRounds(rounds, sending, busy, openConversation)
        Column(
            Modifier.fillMaxWidth().floating(haze, RoundedCornerShape(24.dp), palette, frosted, over).padding(PhoneTheme.space2)
                .testTag("message-box"),
        ) {
            if (photos.isNotEmpty()) {
                PhotoChips(photos, "photo-chip") { photos.remove(it) }
                Spacer(Modifier.size(PhoneTheme.space2))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (canChange) {
                    IconButton(
                        onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        enabled = !loading && PhonePictureBudget.hasRoom(photos.map { it.data.size }, sets),
                        modifier = Modifier.size(44.dp).testTag("photos-button")
                            .semantics { contentDescription = PhoneMessages.`phoneComposerPhotos`() },
                    ) { Icon(PhoneIcons.image, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(20.dp)) }
                }
                Box(Modifier.weight(1f).padding(horizontal = PhoneTheme.space2), contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) Text(PhoneMessages.`phoneComposerPlaceholder`(), style = PhoneFonts.body, color = palette.muted, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    BasicTextField(
                        value = text, onValueChange = { text = it; problem = null },
                        textStyle = PhoneFonts.body.copy(color = palette.text), cursorBrush = SolidColor(palette.accent),
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp).testTag("message-input").onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.Enter && (event.isCtrlPressed || event.isMetaPressed)) {
                                send(); true
                            } else false
                        },
                    )
                }
                IconButton(
                    onClick = ::send, enabled = canSend,
                    modifier = Modifier.size(40.dp).background(if (canSend) palette.accent else palette.raised, CircleShape)
                        .testTag("send-button").semantics { contentDescription = PhoneMessages.`phoneCommonSend`() },
                ) { Icon(PhoneIcons.send, contentDescription = null, tint = if (canSend) palette.onAccent else palette.muted, modifier = Modifier.size(18.dp)) }
            }
        }
        val line = when {
            loading -> PhoneMessages.`phoneComposerAddingPhotos`()
            problem != null -> problem
            // Reading only, the first mate still hears plain words, and the line says so rather than that changes are off.
            else -> messageLine ?: changesOff
        }
        line?.let { Text(it, style = PhoneFonts.caption, color = if (problem != null) palette.warning else palette.secondary, modifier = Modifier.testTag("message-line")) }
        // The computer's own update, while the versions differ or it moves on (docs/android.md, "Updating the computer").
        if (!session.isSample) HomeUpdateControls(session)
    }
}

/**
 * The last two rounds, the iPhone's strip (INF-6366): the session's rounds from the conversation page, so a card the
 * captain answered stands as a round beside the messages. A message round is the captain's bubble at the right, up to
 * three quarters of the column, and the first mate's line under it; a card round is one row, the card's mark and title
 * beside Chose “…” or the typed words. After 15 seconds of a complete newest round on screen the older round dissolves
 * and keeps its room, so the box never moves. A press on either opens the Conversation.
 */
@Composable
private fun LastRounds(rounds: List<PhoneConversationRound>, sending: String?, busy: Boolean, open: () -> Unit) {
    val newest = sending?.let { PhoneConversationRound.held(PhoneLastRound(it, null), "sending") } ?: rounds.firstOrNull() ?: return
    val older = if (sending != null) rounds.firstOrNull() else rounds.getOrNull(1)
    // The reading clock waits on the newest round's complete reply, or on nothing for a card round, and restarts when a
    // new round becomes the newest.
    val key = if (sending != null) null else PhoneConversation.fadeKey(newest)
    var faded by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key, busy) {
        if (key != null && !busy) { delay(READING_MS); faded = true }
    }
    val olderAlpha by animateFloatAsState(if (faded) 0f else 0.5f, tween(700), label = "older-round")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(PhoneTheme.space3)) {
        older?.let { Round(it, "last-turn-older", Modifier.alpha(olderAlpha), busy = false, sending = false, open = if (faded) null else open) }
        Round(newest, "last-turn", Modifier, busy = busy && sending == null, sending = sending != null, open = open)
    }
}

/**
 * One round: a message's bubble, or a card round's row, then the first mate's line 4dp under it. The line is 24dp tall;
 * a card round has none unless its words were also a message, and a message with no reply yet keeps the line's room
 * empty while the first mate is idle. The older round's tags carry `older`.
 */
@Composable
private fun Round(round: PhoneConversationRound, tag: String, modifier: Modifier, busy: Boolean, sending: Boolean, open: (() -> Unit)?) {
    val palette = LocalPalette.current
    val press = if (open != null) Modifier.clickable(onClick = open) else Modifier
    val card = round.card
    // The mark turns ember while the first mate works on the newest round: beside its line for a message, in the logo
    // column for a card round, which has no line.
    val working = busy && round.sentAsMessage
    Column(modifier.fillMaxWidth().then(press).testTag(tag), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (card != null) {
            CardRound(round, card, tag, working = busy && !round.sentAsMessage)
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                // The bubble hugs its words up to three quarters of the column, at its right edge.
                Box(Modifier.fillMaxWidth(0.75f), contentAlignment = Alignment.CenterEnd) { Bubble(round, tag) }
            }
        }
        val reply = round.reply
        if (round.sentAsMessage && (reply != null || working || (sending && card == null))) {
            Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(if (working) palette.hot else palette.accent, CircleShape))
                Spacer(Modifier.size(PhoneTheme.space2))
                Text(
                    when {
                        reply != null -> reply.shown
                        sending -> PhoneMessages.`phoneCommonSendingEllipsis`()
                        else -> PhoneMessages.`phoneComposerWorking`()
                    },
                    style = PhoneFonts.subheadline,
                    color = when { reply?.problem == true -> palette.danger; reply != null -> palette.secondary; else -> palette.muted },
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(if (sending && reply == null) "last-turn-sending" else "$tag-reply"),
                )
            }
        } else if (card == null) {
            Spacer(Modifier.fillMaxWidth().height(24.dp))
        }
    }
}

/** The captain's words in the filled bubble: typed words, or Chose “…” for a press of a card's button. */
@Composable
private fun Bubble(round: PhoneConversationRound, tag: String) {
    val palette = LocalPalette.current
    Text(
        if (round.kind == PhoneConversationRound.Kind.choice) PhoneMessages.`shellConversationChose`(`label` = round.cue) else round.cue,
        style = PhoneFonts.subheadline,
        color = if (round.takenBack) palette.muted else palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.background(palette.raised, RoundedCornerShape(16.dp))
            .padding(horizontal = PhoneTheme.space3, vertical = 6.dp).testTag("$tag-you"),
    )
}

/**
 * A card round's one row, drawn as the iPhone's `cardRow`: the card mark and title beside the bubble at the row's end.
 * The row's first 24dp are the first mate's logo column, so the card mark never stands where the mark does; while the
 * newest card round is worked on, the ember mark stands there with no words, and leaving moves nothing.
 */
@Composable
private fun CardRound(round: PhoneConversationRound, card: PhoneConversationRound.Card, tag: String, working: Boolean) {
    val palette = LocalPalette.current
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        CardRoundRow(Modifier.fillMaxWidth()) {
            Row(Modifier.heightIn(min = 28.dp).testTag("$tag-card"), verticalAlignment = Alignment.CenterVertically) {
                Icon(PhoneIcons.card, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(14.dp))
                Spacer(Modifier.size(6.dp))
                Text(card.title, style = PhoneFonts.subheadline, color = palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Bubble(round, tag)
        }
        if (working) {
            val words = PhoneMessages.`phoneComposerWorking`()
            Box(Modifier.size(10.dp).background(palette.hot, CircleShape).testTag("$tag-card-working").semantics { contentDescription = words })
        }
    }
}

/** The iPhone's `CardRoundRow` (INF-8555's plan): logo column, then the name and the answer at the end, 8dp apart. */
private val CARD_LOGO_COLUMN = 24.dp
private val CARD_GAP = 8.dp
/** The answer keeps up to this share of the row; the name takes the room left. */
private const val CARD_ANSWER_SHARE = 0.55f

/**
 * Lays out a card round's name and bubble at the row's end, clear of the logo column: the bubble first, up to its share
 * of the row, then the name in what is left after the logo column and the gap. Each cuts its own words. Placed relative,
 * so a right-to-left language draws the row mirrored.
 */
@Composable
private fun CardRoundRow(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val width = constraints.maxWidth
        val bubble = measurables[1].measure(Constraints(maxWidth = (width * CARD_ANSWER_SHARE).toInt()))
        val room = (width - CARD_LOGO_COLUMN.roundToPx() - CARD_GAP.roundToPx() - bubble.width).coerceAtLeast(0)
        val name = measurables[0].measure(Constraints(maxWidth = room))
        val height = maxOf(name.height, bubble.height)
        layout(width, height) {
            bubble.placeRelative(width - bubble.width, (height - bubble.height) / 2)
            name.placeRelative(width - bubble.width - CARD_GAP.roundToPx() - name.width, (height - name.height) / 2)
        }
    }
}

/**
 * The message box's words and photos, kept by the workspace so a draft stays while Tasks or Activity is shown; the
 * words also stay across the activity being recreated.
 */
class MessageDraft(val text: MutableState<String>) {
    val photos = mutableStateListOf<PhonePhoto>()
}

@Composable
fun rememberMessageDraft(): MessageDraft {
    val text = rememberSaveable { mutableStateOf("") }
    return remember(text) { MessageDraft(text) }
}
