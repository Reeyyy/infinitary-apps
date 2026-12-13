package com.getinfinitary.app

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextDecoration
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
import com.getinfinitary.kit.PhoneTakeBack
import com.getinfinitary.kit.TurnMark
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.lang.ref.Reference

/** The Mac's reading time for a finished round before the older one dissolves (src/renderer/src/app/lastTurnFade.ts). */
private const val READING_MS = 15_000L

/**
 * The message box, the iPhone's `MessageComposer`: the last two rounds above it, the newer in full and the older at half
 * strength, then the box with Photos and Send. Each round's press opens the Conversation. The box clears at the tap and
 * the message stands as the newest round marked sending; a refusal puts the words and photos back. Ctrl or Meta with
 * Enter sends from a keyboard; dictation is the keyboard's own. A copied picture pastes in as one more photo. For a
 * minute after the computer names the newest message, a revert icon beside it takes it back, and a long press on it
 * (or the context-menu key) offers Revert and Edit, whose send replaces it (docs/android.md, "The message box and the
 * Conversation").
 */
@OptIn(ExperimentalFoundationApi::class)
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
    val takesBack by session.homeTakesBack.collectAsState()
    val field = draft.text
    val text = field.text.toString()
    var replacing by draft.replacing
    val photos = draft.photos
    var problem by remember { mutableStateOf<String?>(null) }
    // Photos still being read, from the picker and pastes alike: Send waits for every one of them.
    var adding by remember { mutableIntStateOf(0) }
    val loading = adding > 0
    var sending by remember { mutableStateOf<String?>(null) }

    val turn = remember(lastTurn) { lastTurn?.let { runCatching { PhoneLastTurn.read(it) }.getOrNull() } }
    // The sent words stand as the newest round until the computer's own last turn moves past the mark taken at the tap.
    // A message whose answer was lost stands, marked sending, until the snapshot after reconnecting settles it: the
    // session's ledger lets it go, and a message taken back is back in the box (INF-2553).
    var sentFrom by remember { mutableStateOf<TurnMark?>(null) }
    var lost by remember { mutableStateOf(false) }
    LaunchedEffect(lastTurn) { if (sending != null && TurnMark.of(lastTurn) != sentFrom) sending = null }
    LaunchedEffect(intents, lost) { if (lost && intents.none { it.kind is PhoneIntent.Kind.Send }) { lost = false; sending = null } }

    /**
     * Reads the photos into the box. A picture a keyboard hands over can be read only until the InputContentInfo inside
     * `grant` is collected, so the read holds `grant` until it ends.
     */
    fun addPhotos(picked: List<Uri>, grant: Any? = null) {
        scope.launch {
            adding++
            try {
                problem = addPickedPhotos(context.contentResolver, picked, { photos }, { photos.add(it) }, sets, PhoneMessages.`phoneComposerPhotoFailed`())
            } finally {
                adding--
                Reference.reachabilityFence(grant)
            }
        }
    }

    val picker = rememberLauncherForActivityResult(
        // The picker takes no fewer than two; one more than the room left is weighed and refused like any other.
        PhonePictureBudget.selectionLimit(photos.map { it.data.size }, sets)
            ?.let { ActivityResultContracts.PickMultipleVisualMedia(maxOf(2, it)) } ?: ActivityResultContracts.PickMultipleVisualMedia(),
    ) { picked ->
        if (picked.isNotEmpty()) addPhotos(picked)
    }

    /**
     * What the box's field is handed by Paste, from its menu or Ctrl+V, by a drop or by the keyboard: each item of a clip
     * that names a picture and holds no words joins the photos as the Photos button's do, weighed by the same budget, and
     * the rest pastes as words, as the iPhone's box takes a paste.
     */
    fun takePictures(content: TransferableContent): TransferableContent? {
        if (!content.hasMediaType(MediaType.Image)) return content
        val pictures = mutableListOf<Uri>()
        val rest = content.consume { item -> item.text == null && item.uri?.also(pictures::add) != null }
        if (pictures.isNotEmpty()) addPhotos(pictures, grant = content)
        return rest
    }

    val canChange = changesOff == null
    // The revert icon and Edit stand beside the newest message the computer named, not one still sending, for the minute
    // it may be taken back. The clock is read on every draw, as on the iPhone, since the strip can be hidden while the
    // minute ends; the tick only draws again when it does.
    val canTakeBack = takesBack && canChange
    val newest = if (sending == null) turn?.round else null
    var tick by remember { mutableIntStateOf(0) }
    val revertible = if (canTakeBack && newest != null) tick.let { PhoneTakeBack.revertible(newest, System.currentTimeMillis()) } else null
    LaunchedEffect(newest?.askId, newest?.sentAt, newest?.takenBack, canTakeBack) {
        val left = newest?.takeIf { canTakeBack }?.let { PhoneTakeBack.remainingMs(it, System.currentTimeMillis()) } ?: return@LaunchedEffect
        delay(left)
        tick++
    }
    // The message the Edit draft still replaces, past the minute too.
    val replaces = if (canTakeBack) PhoneTakeBack.replaces(replacing, turn?.round) else null
    // Words changed in the box end the problem shown, and an emptied box replaces nothing: the next words are a new
    // message, as on the Mac. The words held when the box comes back on screen are not a change.
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.drop(1).collect { words ->
            problem = null
            if (words.isEmpty() && photos.isEmpty()) replacing = null
        }
    }
    val input = remember { FocusRequester() }
    var edits by remember { mutableIntStateOf(0) }
    LaunchedEffect(edits) {
        if (edits == 0) return@LaunchedEffect
        // The menu is a window of its own: the box takes focus once it has closed.
        withFrameNanos { }
        input.requestFocus()
    }

    /**
     * Edit on the newest message: its words come back to the box, in front of anything typed, marked as replacing it,
     * with the cursor at their end.
     */
    fun edit(round: PhoneLastRound, ask: String) {
        val shown = round.words ?: round.you
        field.setTextAndPlaceCursorAtEnd(if (field.text.isEmpty()) shown else shown + "\n" + field.text)
        replacing = ask
        problem = null
        edits++
    }

    // A read-only computer that hears messages takes plain words alone, so photos held from before hold Send until they
    // are removed rather than being dropped unsent; one that does not hear messages takes nothing from this box.
    val canSend = canMessage && (canChange || photos.isEmpty()) && (text.isNotBlank() || photos.isNotEmpty()) && !loading && sending == null

    fun send() {
        if (!canSend) return
        if (text.length > PhoneLimits.text) { problem = PhoneMessages.`phoneComposerTooLong`(); return }
        val words = text
        val pictures = photos.toList()
        val replaced = replaces
        // Reading only, words alone go, as one plain string, as the iPhone sends them. A project focus goes with the
        // words as a window's focus does on the Mac; All projects says nothing.
        val args: List<JsonElement> = if (!canChange) listOf(JsonPrimitive(words)) else listOf(
            JsonObject(buildMap {
                put("text", JsonPrimitive(words))
                put("images", JsonArray(pictures.map { it.wire }))
                focus?.let { put("focusedProjectId", JsonPrimitive(it)) }
                replaced?.let { put("replaces", JsonPrimitive(it)) }
            }),
        )
        val mark = TurnMark.of(lastTurn)
        field.clearText(); photos.clear(); problem = null; replacing = null
        sending = words.trim().ifEmpty { PhoneMessages.`phoneComposerPictureOnly`() }
        sentFrom = mark
        lost = false
        scope.launch {
            try {
                val intent = PhoneIntent.Kind.Send(words.trim(), mark)
                val restore: () -> Unit = {
                    field.setTextAndPlaceCursorAtEnd(if (field.text.isEmpty()) words else words + "\n" + field.text)
                    val kept = PhonePictureBudget.kept(pictures + photos, sets) { it.data.size }
                    photos.clear(); photos.addAll(kept)
                }
                if (replaced != null) session.replace(replaced, intent, args, restore)
                else session.change(intent, PhoneRequest.`converse`, args, restore = restore)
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
        LastRounds(turn, sending, busy, openConversation, revertible, revert = { ask -> session.launch { takeBack(ask) } }, edit = ::edit)
        // The Mac's mark on a recalled draft: an Edit put the newest message's words back, and the next send replaces it;
        // the cross drops the mark and keeps the words, so the next send goes as a new message.
        if (replaces != null) {
            Row(Modifier.fillMaxWidth().padding(start = PhoneTheme.space3), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(PhoneIcons.pencil, contentDescription = null, tint = palette.muted, modifier = Modifier.size(14.dp))
                Text(PhoneMessages.`composerReplacesLast`(), style = PhoneFonts.caption, color = palette.secondary,
                    modifier = Modifier.weight(1f).testTag("replacing-mark"))
                Box(
                    Modifier.size(44.dp, 32.dp).clickable(role = Role.Button) { replacing = null }
                        .semantics { contentDescription = PhoneMessages.`phoneComposerSendAsNew`() }.testTag("replacing-drop"),
                    contentAlignment = Alignment.Center,
                ) { Icon(PhoneIcons.close, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(14.dp)) }
            }
        }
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
                        state = field,
                        textStyle = PhoneFonts.body.copy(color = palette.text), cursorBrush = SolidColor(palette.accent),
                        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                        // A computer that lets the phone only read takes words alone, so there a copied picture offers no Paste.
                        modifier = (if (canChange) Modifier.contentReceiver { takePictures(it) } else Modifier)
                            .fillMaxWidth().heightIn(min = 32.dp).focusRequester(input).testTag("message-input").onPreviewKeyEvent { event ->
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
 * The last two rounds: the captain's bubble at the right, up to three quarters of the column, and the first mate's line
 * under it. After 15 seconds of a finished newest round on screen the older round dissolves and keeps its room, so the
 * box never moves. A press on either opens the Conversation. `revertible` names the newest message while it may be
 * taken back: the revert icon stands beside it then, and a long press on it offers Revert and Edit.
 */
@Composable
private fun LastRounds(
    turn: PhoneLastTurn?,
    sending: String?,
    busy: Boolean,
    open: () -> Unit,
    revertible: String?,
    revert: (String) -> Unit,
    edit: (PhoneLastRound, String) -> Unit,
) {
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
        val moves = revertible?.takeIf { sending == null && it == newest.askId }
            ?.let { ask -> TakeBackMoves(revert = { revert(ask) }, edit = { edit(newest, ask) }) }
        Round(newest, "last-turn", Modifier, working = busy && sending == null && newest.reply == null, sending = sending != null, open = open, moves = moves)
    }
}

/** What the newest message offers while it may be taken back: the revert icon's and the long press's Revert, and Edit. */
private class TakeBackMoves(val revert: () -> Unit, val edit: () -> Unit)

@Composable
private fun Round(
    round: PhoneLastRound,
    tag: String,
    modifier: Modifier,
    working: Boolean,
    sending: Boolean,
    open: (() -> Unit)?,
    moves: TakeBackMoves? = null,
) {
    val palette = LocalPalette.current
    var menu by remember { mutableStateOf(false) }
    val press = if (open != null) Modifier.clickable(onClick = open) else Modifier
    // The context-menu key, and Shift+F10, open the newest message's Revert and Edit from a keyboard.
    val keys = if (moves == null) Modifier else Modifier.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && (event.key == Key.Menu || (event.key == Key.F10 && event.isShiftPressed))) {
            menu = true; true
        } else false
    }
    Column(modifier.fillMaxWidth().then(press).then(keys).testTag(tag), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            // The bubble hugs its words up to three quarters of the column, at its right edge, with the revert icon or
            // the Reverted mark before it.
            Box(Modifier.fillMaxWidth(0.75f), contentAlignment = Alignment.CenterEnd) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    // A revert icon, never a button reading Take back, as on the iPhone; its label names it.
                    moves?.let {
                        Box(
                            Modifier.size(44.dp, 32.dp).clickable(role = Role.Button, onClick = it.revert)
                                .semantics { contentDescription = PhoneMessages.`shellLastTurnRevert`() }.testTag("$tag-revert"),
                            contentAlignment = Alignment.Center,
                        ) { Icon(PhoneIcons.undo, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(16.dp)) }
                    }
                    val struck = round.takenBack == true
                    if (struck) Text(PhoneMessages.`shellLastTurnReverted`(), style = PhoneFonts.caption, color = palette.muted,
                        maxLines = 1, softWrap = false, modifier = Modifier.testTag("$tag-reverted"))
                    Box(Modifier.weight(1f, fill = false)) {
                        Bubble(round, tag, struck, open, moves?.let { { menu = true } })
                        moves?.let { TakeBackMenu(menu, { menu = false }, it) }
                    }
                }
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
 * The captain's words in their solid bubble. A message taken back reads as on the Mac: its words struck in the muted
 * colour, its bubble faint. While the message may be taken back, a long press on it opens `menu`; a tap still opens the
 * Conversation.
 */
@Composable
private fun Bubble(round: PhoneLastRound, tag: String, struck: Boolean, open: (() -> Unit)?, menu: (() -> Unit)?) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(16.dp)
    val tap by rememberUpdatedState(open)
    val hold by rememberUpdatedState(menu)
    val gestures = if (menu == null) Modifier else Modifier
        .pointerInput(Unit) { detectTapGestures(onTap = { tap?.invoke() }, onLongPress = { hold?.invoke() }) }
        .semantics { onLongClick { hold?.invoke(); true } }
    Text(
        round.words ?: round.you,
        style = PhoneFonts.subheadline.copy(textDecoration = if (struck) TextDecoration.LineThrough else null),
        color = if (struck) palette.muted else palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.background(if (struck) palette.background else palette.raised, shape)
            .then(if (struck) Modifier.background(palette.text.copy(alpha = 0.04f), shape) else Modifier)
            .then(gestures).padding(horizontal = PhoneTheme.space3, vertical = 6.dp).testTag("$tag-you"),
    )
}

/** The long press's menu on the newest message: Revert, then Edit, as the iPhone's. */
@Composable
private fun TakeBackMenu(open: Boolean, close: () -> Unit, moves: TakeBackMoves) {
    val palette = LocalPalette.current
    // A menu is a window of its own, so it says again that its tags are its views' names.
    DropdownMenu(open, onDismissRequest = close, containerColor = palette.panel, modifier = Modifier.semantics { testTagsAsResourceId = true }) {
        DropdownMenuItem(
            text = { Text(PhoneMessages.`shellLastTurnRevert`(), style = PhoneFonts.body, color = palette.text) },
            leadingIcon = { Icon(PhoneIcons.undo, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(18.dp)) },
            onClick = { close(); moves.revert() },
            modifier = Modifier.testTag("last-turn-menu-revert"),
        )
        DropdownMenuItem(
            text = { Text(PhoneMessages.`phoneComposerEditLast`(), style = PhoneFonts.body, color = palette.text) },
            leadingIcon = { Icon(PhoneIcons.pencil, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(18.dp)) },
            onClick = { close(); moves.edit() },
            modifier = Modifier.testTag("last-turn-menu-edit"),
        )
    }
}

/**
 * The message box's words and photos, kept by the workspace so a draft stays while Tasks or Activity is shown, and
 * across the activity being made again for a turn on its side, a new appearance or a new language. The words, and the
 * message they replace, go in the activity's saved state; a photo can pass the size Android lets that state hold, so the
 * photos are retained in memory instead and go with the process.
 */
class MessageDraft(val text: TextFieldState, val replacing: MutableState<String?>, val photos: SnapshotStateList<PhonePhoto>)

@Composable
fun rememberMessageDraft(): MessageDraft {
    val text = rememberTextFieldState()
    // The message an Edit put back in the box, which the next send replaces.
    val replacing = rememberSaveable { mutableStateOf<String?>(null) }
    val photos = retain { mutableStateListOf<PhonePhoto>() }
    return remember(text, replacing, photos) { MessageDraft(text, replacing, photos) }
}
