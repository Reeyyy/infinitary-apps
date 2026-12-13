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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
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
import androidx.compose.ui.unit.dp
import com.getinfinitary.kit.PhoneError
import com.getinfinitary.kit.PhoneIntent
import com.getinfinitary.kit.PhoneLastRound
import com.getinfinitary.kit.PhoneLastTurn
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
 * Enter sends from a keyboard; dictation is the keyboard's own. While the box holds the software keyboard, the
 * keyboard-down button sits just before send, on send's center line.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    var focused by remember { mutableStateOf(false) }
    val hides = focused && WindowInsets.isImeVisible

    val turn = remember(lastTurn) { lastTurn?.let { runCatching { PhoneLastTurn.read(it) }.getOrNull() } }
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
        LastRounds(turn, sending, busy, openConversation)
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
                        modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp).testTag("message-input").onFocusChanged { focused = it.isFocused }
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown && event.key == Key.Enter && (event.isCtrlPressed || event.isMetaPressed)) {
                                    send(); true
                                } else false
                            },
                    )
                }
                // Send's circle is drawn 48 dp wide, Material's minimum touch size, 4 dp past each side of its 40 dp box, so 12 dp
                // of room beside this circle leaves 8 dp between the two circles.
                if (hides) HideKeyboardButton(circle = 40.dp, width = 40.dp + PhoneTheme.space3 * 2, height = 40.dp)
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
 * The last two rounds: the captain's bubble at the right, up to three quarters of the column, and the first mate's line
 * under it. After 15 seconds of a finished newest round on screen the older round dissolves and keeps its room, so the
 * box never moves. A press on either opens the Conversation.
 */
@Composable
private fun LastRounds(turn: PhoneLastTurn?, sending: String?, busy: Boolean, open: () -> Unit) {
    val newest: PhoneLastRound? = when {
        sending != null -> PhoneLastRound(sending, null)
        else -> turn?.round
    }
    val older: PhoneLastRound? = if (sending != null) turn?.round else turn?.previous
    newest ?: return
    val finished = sending == null && !busy && newest.reply?.eligibility == "completed"
    var faded by remember(newest.you, newest.reply?.text) { mutableStateOf(false) }
    LaunchedEffect(newest.you, newest.reply?.text, finished) {
        if (finished) { delay(READING_MS); faded = true }
    }
    val olderAlpha by animateFloatAsState(if (faded) 0f else 0.5f, tween(700), label = "older-round")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(PhoneTheme.space3)) {
        older?.let { Round(it, "last-turn-older", Modifier.alpha(olderAlpha), working = false, sending = false, open = if (faded) null else open) }
        Round(newest, "last-turn", Modifier, working = busy && sending == null && newest.reply == null, sending = sending != null, open = open)
    }
}

@Composable
private fun Round(round: PhoneLastRound, tag: String, modifier: Modifier, working: Boolean, sending: Boolean, open: (() -> Unit)?) {
    val palette = LocalPalette.current
    val press = if (open != null) Modifier.clickable(onClick = open) else Modifier
    Column(modifier.fillMaxWidth().then(press).testTag(tag), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            // The bubble hugs its words up to three quarters of the column, at its right edge.
            Box(Modifier.fillMaxWidth(0.75f), contentAlignment = Alignment.CenterEnd) {
                Text(
                    round.words ?: round.you, style = PhoneFonts.subheadline,
                    color = if (round.takenBack == true) palette.muted else palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.background(palette.raised, RoundedCornerShape(16.dp))
                        .padding(horizontal = PhoneTheme.space3, vertical = 6.dp).testTag("$tag-you"),
                )
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(if (working) palette.hot else palette.accent, CircleShape))
            Spacer(Modifier.size(PhoneTheme.space2))
            val reply = round.reply
            Text(
                when {
                    reply != null -> reply.shown
                    sending -> PhoneMessages.`phoneCommonSendingEllipsis`()
                    else -> PhoneMessages.`phoneComposerWorking`()
                },
                style = PhoneFonts.subheadline,
                color = when { reply?.problem == true -> palette.danger; reply != null -> palette.secondary; else -> palette.muted },
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag(if (sending) "last-turn-sending" else "$tag-reply"),
            )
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
