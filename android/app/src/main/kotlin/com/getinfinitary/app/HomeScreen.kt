package com.getinfinitary.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.getinfinitary.kit.PhoneCard
import com.getinfinitary.kit.PhoneCardDrafts
import com.getinfinitary.kit.PhoneCardFile
import com.getinfinitary.kit.PhoneCardPlace
import com.getinfinitary.kit.PhoneCardRequest
import com.getinfinitary.kit.PhoneCatchUp
import com.getinfinitary.kit.PhoneChoiceCarry
import com.getinfinitary.kit.PhoneDraftSync
import com.getinfinitary.kit.PhoneError
import com.getinfinitary.kit.PhoneIntent
import com.getinfinitary.kit.PhoneIntentLedger
import com.getinfinitary.kit.PhoneJson
import com.getinfinitary.kit.PhoneMessages
import com.getinfinitary.kit.PhonePictureBudget
import com.getinfinitary.kit.PhoneReach
import com.getinfinitary.kit.PhoneSentFile
import com.getinfinitary.kit.PhoneSentLine
import com.getinfinitary.kit.PhoneSentPictures
import com.getinfinitary.kit.PhoneSecretAsk
import com.getinfinitary.kit.PhoneSecretBring
import com.getinfinitary.kit.PhoneSecrets
import com.getinfinitary.kit.PhoneSession
import com.getinfinitary.kit.PhoneStandby
import com.getinfinitary.kit.secretsHome
import com.getinfinitary.kit.flag
import com.getinfinitary.kit.get
import com.getinfinitary.kit.list
import com.getinfinitary.kit.text
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import com.getinfinitary.app.scene.CharacterReactions
import com.getinfinitary.app.scene.CrewSceneHost
import com.getinfinitary.app.scene.CrewStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.atomic.AtomicReference

/** Home once a computer is joined: the workspace, in the plain look the screen tests draw. */
@Composable
fun HomeScreen(home: PhoneHome, session: PhoneSession) = PhoneWorkspace(home, session, appearance = null)

/**
 * Home's stage: the row of cards the stage's rule keeps, or the crew when it keeps none. `bodies` holds each kept body's height in pixels, which the
 * workspace reads to keep the frost only while every one fits the GPU's largest texture (`PhoneGpu`). `fieldPhotos` holds
 * the photos waiting in each card's field, which the workspace keeps while another tab shows.
 */
@Composable
fun HomeStage(
    session: PhoneSession, stage: List<PhoneCard>, bodies: MutableMap<String, Int>, scene: CrewSceneHost, focus: String?, modifier: Modifier,
    panels: PanelsModel? = null,
    fieldPhotos: CardFieldPhotos = remember { CardFieldPhotos() },
) {
    val view = LocalView.current
    LaunchedEffect(session) {
        session.taps.collect {
            view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }
    // An empty stage is the crew's: the scene draws under the whole window and this frame lines it up (`CrewStage`).
    if (stage.isEmpty()) CrewStage(session, scene, focus, modifier.fillMaxWidth()) else CardRow(session, stage, bodies, fieldPhotos, modifier, panels)
}

/** The stage's rule: cards awaiting their author leave it unless sent back, and cards put aside wait on their task's row. */
fun onStage(cards: List<PhoneCard>): List<PhoneCard> =
    cards.filter { (it.awaiting == null || it.sentBackAt != null) && !it.minimized && !it.isPast }

internal val TOP_BAR = 56.dp

/** Frosted surfaces need Android 12 and window blur on; Battery Saver and the developer option turn it off. */
@Composable
internal fun rememberFrost(): Boolean {
    val context = LocalContext.current
    if (Build.VERSION.SDK_INT < 31) return false
    val windows = context.getSystemService(WindowManager::class.java)
    var on by remember { mutableStateOf(windows.isCrossWindowBlurEnabled) }
    DisposableEffect(windows) {
        val listener = java.util.function.Consumer<Boolean> { on = it }
        windows.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
        onDispose { windows.removeCrossWindowBlurEnabledListener(listener) }
    }
    return on
}

/**
 * The line under the bar: nothing in reach, the catching-up words while what was missed is read, Reaching while the phone
 * reaches, and Out of reach with its dot and since time. A press while out of reach opens Your computer.
 */
@Composable
internal fun ReachLine(session: PhoneSession, reach: PhoneReach, onPress: () -> Unit) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val catchingUp by session.catchingUp.collectAsState()
    val heardAt by session.heardAt.collectAsState()
    val words = when (reach) {
        PhoneReach.InReach, PhoneReach.Removed -> return
        PhoneReach.CatchingUp ->
            if (catchingUp == PhoneCatchUp.Reload) PhoneMessages.`phoneReachReadingAgain`() else PhoneMessages.`phoneReachCatchingUp`()
        PhoneReach.Reaching -> PhoneMessages.`phoneReachReaching`()
        PhoneReach.Lost -> heardAt?.let {
            PhoneMessages.`phoneReachLineSince`(`reach` = PhoneMessages.`phoneReachOutOfReach`(), `time` = since(context, it))
        } ?: PhoneMessages.`phoneReachOutOfReach`()
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 32.dp).clickable(enabled = reach == PhoneReach.Lost, onClick = onPress)
            .padding(horizontal = PhoneTheme.space4).testTag("reach-line"),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).background(if (reach == PhoneReach.Lost) palette.warning else palette.idle, CircleShape))
        Spacer(Modifier.size(PhoneTheme.space2))
        Text(words, style = PhoneFonts.micro, color = palette.secondary)
    }
}

/**
 * The sample says so on the line under the bar, on every tab, with Leave the sample beside it, so leaving is one press;
 * on a narrow window the button goes under the words.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SampleLine(onLeave: () -> Unit) {
    val palette = LocalPalette.current
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = PhoneTheme.space4).testTag("sample-line"),
        horizontalArrangement = Arrangement.spacedBy(PhoneTheme.space3, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(PhoneMessages.`phoneSampleBand`(), style = PhoneFonts.micro, color = palette.secondary, textAlign = TextAlign.Center)
        Text(
            PhoneMessages.`phoneSampleLeave`(), style = PhoneFonts.micro, color = palette.accent,
            modifier = Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(PhoneTheme.controlRadius))
                .clickable(role = Role.Button, onClick = onLeave).padding(horizontal = PhoneTheme.space2, vertical = PhoneTheme.space3)
                .wrapContentHeight(Alignment.CenterVertically).testTag("leave-sample"),
        )
    }
}

/** The last-heard time, with its day when that was not today. */
internal fun since(context: Context, at: Long): String {
    val time = DateFormat.getTimeFormat(context).format(java.util.Date(at))
    return if (DateUtils.isToday(at)) time else DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH) + " " + time
}

/**
 * Home's row of cards: one card shown, the previous and next cards' edges at its sides, and a pager under it. A card
 * keeps its body only while it is the one shown or, where the phone's memory class allows, one of its neighbours; the
 * pager composes the neighbours whose edges show either way, so the cap is held here, not by the pager.
 */
@Composable
private fun CardRow(
    session: PhoneSession, stage: List<PhoneCard>, bodies: MutableMap<String, Int>, fieldPhotos: CardFieldPhotos, modifier: Modifier, panels: PanelsModel?,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val shown by session.shownCard.collectAsState()
    val neighbours = remember {
        // A phone with less memory for the app keeps only the card shown; one with more keeps its neighbours drawn too.
        if (context.getSystemService(ActivityManager::class.java).memoryClass >= 192) 1 else 0
    }
    val pager = rememberPagerState { stage.size }
    val scope = rememberCoroutineScope()
    // A card brought back at the tap joins the stage a moment after it is shown, so its arrival turns the pager too.
    val shownOnStage = shown?.let { s -> stage.any { it.id == s.card } } == true
    LaunchedEffect(shown, shownOnStage) {
        val index = stage.indexOfFirst { it.id == shown?.card }
        if (index < 0) return@LaunchedEffect
        // Another scroll of the row cancels this animation, even before its first frame, as can happen while the window
        // comes back for an alert's tap; the row still ends on the card asked for. The effect's own cancellation rethrows.
        try { pager.animateScrollToPage(index) } catch (interrupted: CancellationException) { ensureActive() }
        if (pager.currentPage != index) pager.scrollToPage(index)
    }
    // Only the shown panel card runs a page; one paged away from is born again from its kept place when it shows again.
    LaunchedEffect(pager.currentPage, stage) { panels?.shownCard = stage.getOrNull(pager.currentPage)?.panelEntryId }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(
            state = pager,
            key = { stage[it].id },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
            pageSpacing = 8.dp,
            beyondViewportPageCount = neighbours,
            flingBehavior = PagerDefaults.flingBehavior(pager),
            modifier = Modifier.weight(1f).widthIn(max = 576.dp).testTag("card-row"),
        ) { index ->
            val card = stage[index]
            key(card.id) {
                // A panel's card is drawn by its panel's card view, and only while it is the card shown.
                if (card.panelEntryId != null && panels != null) PanelCardPage(panels, card.id, shown = pager.currentPage == index)
                else CardPage(session, card, shown = pager.currentPage == index, keepsBody = abs(pager.currentPage - index) <= neighbours, bodies, fieldPhotos)
            }
        }
        if (stage.size > 1) {
            Row(Modifier.height(48.dp).testTag("card-pager"), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage - 1 + stage.size) % stage.size) } }) {
                    Icon(PhoneIcons.chevronLeft, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(18.dp))
                }
                Text(
                    PhoneMessages.`phoneCardsPagerPosition`(`position` = (pager.currentPage + 1).toString(), `total` = stage.size.toString()),
                    style = PhoneFonts.mono, color = palette.secondary,
                )
                IconButton(onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage + 1) % stage.size) } }) {
                    Icon(PhoneIcons.chevronRight, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/**
 * One card: the Mac's raised surface with its head, its body in a sandboxed WebView, its choices, the reply row and the
 * thread. A choice, a reply and putting the card aside show at the tap; a refusal takes them back with the computer's words.
 */
@Composable
private fun CardPage(
    session: PhoneSession, card: PhoneCard, shown: Boolean, keepsBody: Boolean, bodies: MutableMap<String, Int>, fieldPhotos: CardFieldPhotos,
) {
    val palette = LocalPalette.current
    val dark = LocalDark.current
    val colorTheme = LocalColorTheme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drafts: PhoneCardDrafts = session.drafts
    val words by drafts.words.collectAsState()
    val queued by drafts.notes.collectAsState()
    val takesAttachments by session.homeTakesChoiceAttachments.collectAsState()
    val sets by session.homeTakesPictureSets.collectAsState()
    val threads by session.threads.collectAsState()
    var height by remember { mutableIntStateOf(0) }
    var reading by remember { mutableStateOf<JsonElement?>(null) }
    var busy by remember { mutableStateOf(false) }
    // A picture, diagram, recording or proof log the body asked to open.
    var presentation by remember { mutableStateOf<JsonElement?>(null) }
    // A part of the body, such as the map, opened live in its cover where it stood; the body it hands its place back to.
    var expansion by rememberSaveable(stateSaver = CardPlaceSaver) { mutableStateOf<PhoneCardPlace?>(null) }
    val drawnBody = remember { AtomicReference<CardBody?>() }
    val density = LocalDensity.current.density
    // INF-3296's phone piece: Point at, Annotate and the note editor, with the notes the card's draft queues for the reply.
    val queuedNotes = drafts.notes.collectAsState().value[card.id].orEmpty()
    val notes = remember(card.id) { CardNotes(card.id, drafts) { drawnBody.get() } }
    val noteInView = remember { BringIntoViewRequester() }
    var bodyWidth by remember { mutableStateOf(0f) }
    // The body's height reaches Home's frost in the same change that grows the WebView, so no frame draws a body
    // taller than the GPU's largest texture under the frost.
    val bodyDrawn: (Int) -> Unit = { bodies[card.id] = (it * density).toInt(); height = it }
    val drawsBody = keepsBody && CardBody.supported
    DisposableEffect(card.id, drawsBody) {
        if (drawsBody) bodies[card.id] = (height * density).toInt() else bodies.remove(card.id)
        onDispose { bodies.remove(card.id) }
    }
    val bodyRead: (JsonElement) -> Unit = { reading = it }
    // The body is built once for its offer, so its presses read whether the card is at the front now.
    val front by rememberUpdatedState(shown)
    val opens: (JsonElement) -> Unit = { if (front) presentation = it }
    val expands: (PhoneCardPlace) -> Unit = { if (front) expansion = it }
    val reply = words[card.id].orEmpty()
    val refusal by session.changesOff.collectAsState()
    // What waits in the card's field besides its words: photos from the library and the notes queued on its body. A
    // press can run a `choose` kept from an earlier composition, since a skipped `CardChoices` keeps its old callback,
    // so the presses read the field and the carry through State, never as values captured when they were drawn.
    val field by rememberUpdatedState(
        if (card.isPast) CardHeld.empty else CardHeld(fieldPhotos[card.id], queued[card.id].orEmpty()),
    )
    val photos = field.photos
    // The iPhone's carry: whatever button is pressed takes them, or, on a computer without `choice-attachments`, every
    // button waits for them to go as a reply first. A past card's field holds neither.
    val carry by rememberUpdatedState(
        if (card.isPast) PhoneChoiceCarry.None else PhoneChoiceCarry.reading(field.photos.size, field.notes.size, takesAttachments),
    )
    var addingPhotos by remember(card.id) { mutableStateOf(false) }
    var photoProblem by remember(card.id) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(
        // The picker takes no fewer than two; one more than the room left is weighed and refused like any other.
        PhonePictureBudget.selectionLimit(photos.map { it.data.size }, sets)
            ?.let { ActivityResultContracts.PickMultipleVisualMedia(maxOf(2, it)) } ?: ActivityResultContracts.PickMultipleVisualMedia(),
    ) { picked ->
        if (picked.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            addingPhotos = true
            photoProblem = addPickedPhotos(context.contentResolver, picked, { fieldPhotos[card.id] }, { fieldPhotos.add(card.id, it) },
                sets, PhoneMessages.`phoneComposerPhotoFailed`())
            addingPhotos = false
        }
    }
    // Infinitary's own Secrets cards: a use this phone may allow, an ask's masked fields and a bring's tick rows.
    val secrets = LocalSecrets.current
    secrets?.approvals?.collectAsState()?.value
    secrets?.key?.collectAsState()?.value
    val computer = session.mac.collectAsState().value.name
    val ask = remember(card) { if (card.isPast) null else PhoneSecretAsk.of(card) }
    val bring = remember(card) { if (card.isPast) null else PhoneSecretBring.of(card) }
    var secretValues by remember(card.id) { mutableStateOf(emptyMap<String, String>()) }
    // The rows ticked now, kept with the pass they were ticked for: a card raised again carries new passes, so it
    // starts from its own offer.
    var bringTicked by remember(card.id) { mutableStateOf<Pair<String, Set<String>>?>(null) }
    val ticks = bring?.let { b -> bringTicked?.takeIf { it.first == b.pass }?.second ?: b.ticked }.orEmpty()
    // The reply to a crewmate's ask is typed only after Chat, never in a plain field beside the masked one.
    var chatting by remember(card.id) { mutableStateOf(false) }
    val chatFocus = remember { FocusRequester() }
    var problem by remember(card.id) { mutableStateOf<String?>(null) }

    // The card's reply takes notes on its body, by the home's own say.
    val takesNotes = !card.isPast && session.cardNotes && CardBody.supported && (ask == null || chatting)
    SideEffect { notes.takes = takesNotes; notes.shown = shown; notes.changing = busy }
    LaunchedEffect(takesNotes, shown) {
        if (!takesNotes) notes.pick = null
        if (!takesNotes || !shown) notes.pointAt = false
    }
    // INF-4353: a body kept loaded beside the shown card hears how the notes stand once it shows, and on every change since.
    LaunchedEffect(takesNotes, shown, notes.pointAt, notes.pick?.note, queuedNotes) { notes.sync() }
    LaunchedEffect(notes.revealed) {
        val shownNote = notes.revealed ?: return@LaunchedEffect
        noteInView.bringIntoView(Rect(0f, shownNote.top * density, 1f, (shownNote.top + maxOf(1f, shownNote.height)) * density))
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val configuration = LocalConfiguration.current
    val onItsSide = configuration.screenHeightDp < PhoneLayout.REGULAR_HEIGHT && configuration.screenWidthDp > configuration.screenHeightDp

    val inReach = session.reach.collectAsState().value == PhoneReach.InReach
    // Its sound clip stops when the card leaves the front, ends or goes.
    LaunchedEffect(shown, card.isPast) { if (!shown || card.isPast) CardSound.stop(card.id) }
    DisposableEffect(card.id) { onDispose { CardSound.stop(card.id) } }
    // As on the iPhone, a card shown while out of reach reads its thread and is marked seen once the computer is back.
    LaunchedEffect(shown, inReach) {
        if (!shown || !inReach) return@LaunchedEffect
        session.markSeen(card)
        runCatching { session.readThread(card.id) }
    }

    fun submission(): JsonElement = card.submission(reading, fresh = reading != null)

    /** What a press takes from the field: nothing while the computer would refuse it. */
    fun held(): CardHeld = if (carry.holds) CardHeld.empty else field

    /** The field lets go of what a press took, keeping whatever was added meanwhile. */
    fun letGo(held: CardHeld) {
        if (held.isEmpty) return
        fieldPhotos[card.id] = held.photosLeft(fieldPhotos[card.id])
        drafts.note(card.id, held.notesLeft(drafts.notes.value[card.id].orEmpty()))
    }

    /** A refusal puts what the press took back in the field, within the pictures the computer takes. */
    fun putBack(held: CardHeld) {
        if (held.isEmpty) return
        fieldPhotos[card.id] = PhonePictureBudget.kept(held.photosBack(fieldPhotos[card.id]), session.homeTakesPictureSets.value) { it.data.size }
        drafts.note(card.id, held.notesBack(drafts.notes.value[card.id].orEmpty()))
    }

    fun answers(): List<JsonElement> {
        val read = reading?.get("answers").list.filter { it["name"].text != PhoneCardWords.anythingElse }
            .map { if (session.homeReadsSkips || it !is JsonObject) it else JsonObject(it - "skipped") }
        return if (reply.isEmpty()) read else read + PhoneJson.obj(
            "name" to JsonPrimitive(PhoneCardWords.anythingElse), "values" to JsonArray(emptyList()),
            "changed" to JsonPrimitive(true), "written" to JsonPrimitive(reply),
        )
    }

    /** Runs one press of a Secrets card; what the computer refused stays under the choices in its words. */
    fun perform(block: suspend () -> String?) {
        busy = true; problem = null
        session.launch {
            try {
                problem = block()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                problem = error.message ?: PhoneMessages.`phoneJoinUnavailable`()
            } finally { busy = false }
        }
    }

    /** Sends what was typed with the Save button's pass in its own request, never as a card choice. */
    fun keepSecrets(ask: PhoneSecretAsk) {
        CharacterReactions.pressed(card.id)
        val values = secretValues
        perform {
            when (val outcome = ask.keep(values, session.secretsHome)) {
                PhoneSecretAsk.Outcome.Kept -> { secretValues = emptyMap(); null }
                is PhoneSecretAsk.Outcome.Refused -> outcome.words
            }
        }
    }

    /**
     * Sends the pass and the ticked rows in their own request. A bring that gives kept keys to its program goes with this
     * phone's confirmed Allow, read from the computer's answer now; a phone not set up says how and sends nothing.
     */
    fun bringSecrets(bring: PhoneSecretBring) {
        val picked = ticks
        if (picked.isEmpty()) return
        CharacterReactions.pressed(card.id)
        perform {
            var decision: JsonObject? = null
            if (secrets != null) {
                secrets.read()
                val keyed = secrets.keyBring(card.id)
                if (keyed != null) {
                    if (!secrets.allows(keyed)) {
                        return@perform PhoneSecrets.Choice.SetUpFirst.notice(computer, secrets.approvals.value?.approvers)
                            ?: PhoneMessages.`phoneCardsApprovalTurnOn`(`computer` = computer)
                    }
                    decision = secrets.bringDecision(keyed)
                }
            }
            when (val outcome = bring.bring(picked, session.secretsHome, decision)) {
                PhoneSecretBring.Outcome.Brought -> null
                is PhoneSecretBring.Outcome.Refused -> outcome.words
            }
        }
    }

    fun choose(action: JsonElement) {
        val id = action["id"].text ?: return
        if (PhoneSecrets.onComputer(action, card)) { session.say(PhoneMessages.`phoneCardsDoThisOn`(`computer` = computer), card.id); return }
        if (ask != null && PhoneSecretAsk.isKeep(action)) { keepSecrets(ask); return }
        if (bring != null && PhoneSecretBring.isBring(action)) { bringSecrets(bring); return }
        if (action["default"].flag && card.waitsOnAnswers(reading)) {
            session.say(PhoneMessages.`phoneCardsAnswerRequiredFirst`(), card.id); return
        }
        if (carry.holds) return
        busy = true
        val words = reply
        val held = held()
        CharacterReactions.pressed(card.id)
        // The field's photos and queued notes go in the same press, beside its answers (`choice-attachments`).
        val args = listOf(JsonPrimitive(card.id), JsonPrimitive(id), JsonPrimitive("chrome"), held.value(answers()), submission())
        session.launch {
            try {
                if (PhoneCard.isCritique(action)) session.pressInPlace(PhoneCardRequest.`act`, args, card.id, taps = true)
                else session.change(
                    PhoneIntent.Kind.Choose(card.id, card.lifecycleId, card.offerId), PhoneCardRequest.`act`, args,
                    restore = { drafts.type(card.id, words) }, taps = true,
                )
                drafts.type(card.id, "")
                letGo(held)
            } catch (_: Exception) {
            } finally { busy = false }
        }
    }

    /** A live note's one button, Done or Got it: words, photos and notes in the field go with it, as on the iPhone. */
    fun noteDone() {
        if (carry.holds) return
        busy = true
        val words = reply
        val held = held()
        val args = mutableListOf<JsonElement>(JsonPrimitive(card.id), submission())
        if (words.isNotEmpty() || !held.isEmpty) args += held.value(if (words.isEmpty()) emptyList() else listOf(PhoneJson.obj(
            "name" to JsonPrimitive(PhoneCardWords.anythingElse), "values" to JsonArray(emptyList()),
            "changed" to JsonPrimitive(true), "written" to JsonPrimitive(words),
        )))
        CharacterReactions.pressed(card.id)
        session.launch {
            try {
                session.change(PhoneIntent.Kind.Close(card.id, card.lifecycleId, card.offerId), PhoneCardRequest.`noteDone`, args,
                    restore = { drafts.type(card.id, words) }, taps = true)
                drafts.type(card.id, "")
                letGo(held)
            } catch (_: Exception) {
            } finally { busy = false }
        }
    }

    /** Sends the field as one reply: its words, its photos and every queued note, which leave the field at the tap. */
    fun send() {
        val text = reply.trim()
        // A reply takes photos and notes on every computer that takes replies, so it is the way out of a held choice.
        val held = field
        if (!PhoneCard.canSendReply(text, !held.isEmpty) || addingPhotos) return
        val before = PhoneIntentLedger.captainMessages(threads[card.id])
        val payload = JsonObject(buildMap {
            put("text", JsonPrimitive(text)); put("answers", JsonArray(answers())); held.addTo(this)
        })
        drafts.type(card.id, "")
        letGo(held)
        photoProblem = null
        session.launch {
            runCatching {
                session.change(
                    PhoneIntent.Kind.Reply(card.id, held.sending(text), before), PhoneCardRequest.`reply`,
                    listOf(JsonPrimitive(card.id), payload, submission(), JsonPrimitive(false)),
                    restore = { drafts.type(card.id, text); putBack(held) }, taps = true,
                )
            }
        }
    }

    fun putAside() {
        CharacterReactions.pressed(card.id)
        session.launch {
            runCatching {
                session.change(
                    PhoneIntent.Kind.PutAside(card.id, card.lifecycleId, card.offerId), PhoneCardRequest.`minimize`,
                    listOf(JsonPrimitive(card.id), JsonPrimitive(true)),
                )
            }
        }
    }

    /** A press on one of a use card's own choices: decided here, sent as the card's choice, or said where to make it. */
    fun decide(action: JsonElement, choice: PhoneSecrets.Choice) {
        val secrets = secrets ?: return
        val answers = reading?.get("answers").list
        val use = secrets.use(card.id, answers) ?: return
        when {
            choice == PhoneSecrets.Choice.SetUpFirst || choice == PhoneSecrets.Choice.OnComputer ->
                choice.notice(computer, secrets.approvals.value?.approvers)?.let { session.say(it, card.id) }
            choice == PhoneSecrets.Choice.Deny && secrets.shares(card.id) -> choose(action)
            else -> {
                CharacterReactions.pressed(card.id)
                perform {
                    when (val outcome = secrets.decide(choice, use, card.id, action["id"].text, answers)) {
                        PhoneSecrets.Outcome.Accepted -> null
                        PhoneSecrets.Outcome.StillWaiting -> PhoneMessages.`phoneCardsApprovalStillWaiting`()
                        is PhoneSecrets.Outcome.Refused -> outcome.words
                    }
                }
            }
        }
    }

    val shape = RoundedCornerShape(PhoneTheme.cardRadius)
    val shadow = PhoneTheme.cardShadows(dark).firstOrNull()
    Column(
        Modifier.fillMaxSize().padding(vertical = PhoneTheme.space2)
            .shadow(shadow?.blur?.div(2) ?: 8.dp, shape, ambientColor = shadow?.color ?: palette.background, spotColor = shadow?.color ?: palette.background)
            .clip(shape).background(palette.raised).border(1.dp, palette.line, shape)
            .verticalScroll(rememberScrollState()).testTag("card-${card.id}"),
    ) {
        Box(Modifier.fillMaxWidth().height(PhoneTheme.cardEdgeHeight(dark)).background(PhoneTheme.cardEdge(dark)))
        Row(Modifier.fillMaxWidth().padding(start = PhoneTheme.space4, end = PhoneTheme.space2, top = PhoneTheme.space3), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                card.value["taskKey"].text?.let { Text(it, style = PhoneFonts.micro, color = palette.secondary) }
                Text(card.title, style = PhoneFonts.headline, color = palette.text, modifier = Modifier.testTag("card-title"))
                // A crewmate's card from an unsafe data reader: a link or request on it may be a stranger's.
                if (card.value["unsafeData"].flag) {
                    Text(PhoneMessages.`cardReaderUnsafeData`(), style = PhoneFonts.caption, color = palette.secondary,
                        modifier = Modifier.padding(top = PhoneTheme.space2).testTag("card-unsafe-data"))
                }
            }
            // The card's one leave control: it puts the card aside, waiting on its task's row.
            IconButton(onClick = ::putAside, enabled = refusal == null, modifier = Modifier.size(48.dp).testTag("card-aside")
                .semantics { contentDescription = PhoneMessages.`phoneRecordCardAside`() }) {
                Icon(PhoneIcons.minus, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(18.dp))
            }
        }
        val bodyHeight = if (height > 0) height.dp else 48.dp
        // A revision keeps the card's id, and the body is built with the card it mounts and the offer its own choices
        // send. The computer gives a card a new offer whenever anything it shows changes, so a new offer, lifecycle,
        // ending or marks build the body again; the drafts' fill carries the answers already given across.
        // A card past the cap holds its body's last height with no page, so the row keeps its place without a WebView.
        if (!keepsBody) Box(Modifier.fillMaxWidth().height(bodyHeight).testTag("card-body-held"))
        else if (CardBody.supported) Box(Modifier.fillMaxWidth().bringIntoViewRequester(noteInView)) { key(card.offerId, card.lifecycleId, card.body, card.actions, card.isPast, card.value["changes"], dark, colorTheme, WebRenderer.generation) { AndroidView(
            modifier = Modifier.fillMaxWidth().height(bodyHeight).padding(horizontal = PhoneTheme.space4)
                .onSizeChanged { bodyWidth = it.width / density }.testTag("card-body"),
            factory = { viewContext ->
                CardBody(viewContext, card, dark, colorTheme, drafts.fill(card.id), object : CardBody.Events {
                    override fun drawn(height: Int) { bodyDrawn(height) }
                    override fun answers(reading: JsonElement) {
                        bodyRead(reading)
                        if (!card.isPast) reading["answers"]?.let { drafts.read(card.id, it) }
                    }
                    override fun draft(text: String) { drafts.type(card.id, text) }
                    override fun link(uri: android.net.Uri) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) } }
                    override fun notice(words: String) { session.say(words, card.id) }
                    override fun present(presentation: JsonElement) { opens(presentation) }
                    override fun sound(clip: JsonElement) {
                        if (front && !card.isPast) CardSound.play(context, card.id, clip, CardBody.assets(context, session))
                    }
                    override fun expand(place: PhoneCardPlace) { expands(place) }
                    override suspend fun action(id: String, value: JsonElement): JsonElement {
                        CharacterReactions.pressed(card.id)
                        return session.change(
                            PhoneIntent.Kind.Choose(card.id, card.lifecycleId, card.offerId), PhoneCardRequest.`act`,
                            listOf(JsonPrimitive(card.id), JsonPrimitive(id), JsonPrimitive("frame"), value, submission()),
                        )
                    }
                    override fun ready() { notes.sync() }
                    override fun annotate(note: JsonElement, box: CardBody.NoteBox) { notes.annotated(note, box) }
                    override fun annotationIdle() { notes.sync() }
                    override fun pointExit() { notes.pointAt = false }
                }, scope, CardBody.assets(viewContext, session)).also { body ->
                    // Every body of a live card writes its answers to the card's draft and takes another screen's picks.
                    if (!card.isPast) body.detach = drafts.attach(card.id) { body.fill(it) }
                    drawnBody.set(body)
                }
            },
            onRelease = { drawnBody.compareAndSet(it, null); it.detach?.invoke(); it.close() },
        ) }
            // The note editor sits inside the card under the part it notes, as wide as the reply row (INF-3746).
            notes.pick?.let { pick ->
                NoteEditor(
                    pick, compact = onItsSide, enabled = refusal == null && !busy,
                    onComment = { words -> notes.pick?.let { notes.pick = it.copy(comment = words) } },
                    onCancel = { notes.pick = null },
                    onQueue = { andSend -> notes.queue(); if (andSend) send() },
                    modifier = Modifier.padding(start = PhoneTheme.space3, end = PhoneTheme.space3, top = pick.box.bottom.dp + PhoneTheme.space2),
                )
            }
        }
        if (!card.isPast && CardSound.clip?.cardId == card.id) CardSoundStrip()
        // A card's files, open or past, each with Open, from its latest version (INF-9315 part 1).
        PhoneCardFile.list(card.value["files"]).takeIf { it.isNotEmpty() }?.let { CardFileRows(session, card.id, it) }
        val enabled = !busy && refusal == null
        ask?.let { SecretAskFields(it, secretValues, enabled, onValue = { field, value -> secretValues = secretValues + (field to value) }, onKeep = { keepSecrets(it) }) }
        bring?.let { b ->
            BringRows(b, ticks, bringNote(secrets, card, computer), enabled) { row ->
                bringTicked = b.pass to (if (row.id in ticks) ticks - row.id else ticks + row.id)
            }
        }
        val use = if (card.isPast) null else secrets?.use(card.id, reading?.get("answers").list)
        if (use != null && secrets != null) {
            ApprovalFoot(card, use, secrets, computer, enabled, ::decide)
        } else {
            // The line names what goes with a button, so it shows only over a foot that has one.
            if (card.actions.isNotEmpty() || card.value["noteDone"]["label"].text != null) CarriedLine(carry)
            CardChoices(
                card, reading, enabled = enabled && !carry.holds, onChoose = ::choose, onNoteDone = ::noteDone,
                waiting = if (bring != null && ticks.isEmpty()) card.actions.filter(PhoneSecretBring::isBring).mapNotNull { it["id"].text }.toSet() else emptySet(),
                leading = if (ask != null && !chatting) {
                    { PhoneButton(PhoneCardWords.chat, enabled = refusal == null, tag = "card-chat") { chatting = true } }
                } else null,
            )
        }
        problem?.let {
            Text(it, style = PhoneFonts.callout, color = palette.warning,
                modifier = Modifier.padding(horizontal = PhoneTheme.space4, vertical = PhoneTheme.space2).testTag("card-error"))
        }
        if (ask == null || chatting) {
            CardField(
                reply, refusal, photos,
                canSend = PhoneCard.canSendReply(reply.trim(), !field.isEmpty) && !addingPhotos,
                onType = { drafts.type(card.id, it) }, onSend = ::send,
                // A past card's field takes words alone, as the iPhone's does.
                onAddPhotos = if (card.isPast) null else {
                    { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                },
                addsPhotos = !addingPhotos && PhonePictureBudget.hasRoom(photos.map { it.data.size }, sets),
                onRemovePhoto = { photo -> fieldPhotos[card.id] = fieldPhotos[card.id].filter { it.id != photo.id }; photoProblem = null },
                line = if (addingPhotos) PhoneMessages.`phoneComposerAddingPhotos`() else photoProblem,
                lineWarns = !addingPhotos && photoProblem != null,
                focus = chatFocus.takeIf { ask != null },
                above = if (card.isPast || queuedNotes.isEmpty()) null else {
                    {
                        QueuedNotes(queuedNotes, notes.joined, enabled = refusal == null && !busy, failures = notes.failures,
                            onEdit = { note -> scope.launch { notes.edit(note, bodyWidth) } }, onRemove = notes::remove)
                    }
                },
                leading = if (!takesNotes) null else {
                    {
                        PointAtButton(on = notes.pointAt, enabled = refusal == null && !busy && height > 0) {
                            notes.pointAt = !notes.pointAt
                            if (notes.pointAt) keyboard?.hide()
                        }
                    }
                },
            )
            if (ask != null) LaunchedEffect(Unit) { chatFocus.requestFocus() }
        }
        threads[card.id]?.let { Thread(session, it, onNote = if (CardBody.supported) notes::reveal else null) }
        Spacer(Modifier.height(PhoneTheme.space3))
    }
    presentation?.let { CardPresentation(it, session) { presentation = null } }
    expansion?.let { opened ->
        CardDiagramCover(card, opened, session) { place ->
            expansion = null
            place?.let { drawnBody.get()?.handBack(it) }
        }
    }
}

/**
 * The card's foot: its choices, or a live note's one button. The default is drawn muted while the body's reading counts
 * a required question with no answer, the same rule its press checks, as on the iPhone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CardChoices(
    card: PhoneCard,
    reading: JsonElement?,
    enabled: Boolean,
    onChoose: (JsonElement) -> Unit,
    onNoteDone: () -> Unit,
    /** Choices that wait for something on the card first, such as Bring into Secrets for a tick. */
    waiting: Set<String> = emptySet(),
    /** A control at the row's leading end, such as an ask card's Chat. */
    leading: (@Composable () -> Unit)? = null,
) {
    val actions = card.actions
    val noteLabel = card.value["noteDone"]["label"].text.takeIf { actions.isEmpty() && !card.isPast }
    if (actions.isEmpty() && noteLabel == null) return
    val waits = card.waitsOnAnswers(reading)
    // Choices that do not fit one line wrap onto the next, each line at the trailing edge, as the iPhone's row does.
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = PhoneTheme.space3, vertical = PhoneTheme.space2),
        horizontalArrangement = Arrangement.spacedBy(PhoneTheme.space2, Alignment.End),
    ) {
        leading?.invoke()
        noteLabel?.let { label -> PhoneButton(label, primary = true, enabled = enabled, tag = "note-done", onClick = onNoteDone) }
        // The iPhone's footer order (`PhoneSwipeDecision.footerOrder`): quiet choices such as the app's Decline lead, and
        // the default goes last, at the trailing edge.
        for (action in actions.sortedBy { if (it["variant"].text == "ghost") 0 else if (it["default"].flag) 2 else 1 }) {
            val default = action["default"].flag
            PhoneButton(
                action["label"].text ?: PhoneMessages.`phoneCardsChooseFallback`(),
                primary = default, danger = action["danger"].flag, muted = default && waits,
                enabled = enabled && action["id"].text !in waiting, tag = "card-action-${action["id"].text}",
            ) { onChoose(action) }
        }
    }
}

/**
 * The card's thread: the person's words at the trailing side, marked Sending until the computer's thread carries them, and
 * the notes a reply carried, each of which shows its part in the body when pressed (`onNote`).
 */
@Composable
private fun Thread(session: PhoneSession, thread: JsonElement, onNote: (suspend (JsonElement) -> CardBody.NoteReveal)?) {
    val palette = LocalPalette.current
    val messages = thread["messages"].list
    if (messages.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = PhoneTheme.space4, vertical = PhoneTheme.space2).testTag("card-thread")) {
        Text(PhoneMessages.`cardThreadLabel`(), style = PhoneFonts.micro, color = palette.secondary)
        for (message in messages) {
            val mine = message["who"].text == "captain"
            if (message["text"].text == null) continue
            // A captain's line shows their own words, with what they sent drawn apart (`sent-pictures`, `sent-files`).
            val sent = if (mine) PhoneSentPictures.of(message["sent"]) else null
            val files = if (mine) PhoneSentFile.list(message["files"]) else emptyList()
            val text = PhoneSentLine.words(message)
            val noted = message["notes"].list
            Column(Modifier.fillMaxWidth().padding(top = PhoneTheme.space2), horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (text.isNotEmpty() || (noted.isEmpty() && sent == null && files.isEmpty())) Text(
                    text, style = PhoneFonts.callout, color = palette.text,
                    modifier = Modifier.widthIn(max = 420.dp)
                        .background(if (mine) palette.accentDim else palette.panel, RoundedCornerShape(PhoneTheme.controlRadius))
                        .padding(horizontal = PhoneTheme.space3, vertical = PhoneTheme.space2),
                )
                if (noted.isNotEmpty()) Box(Modifier.widthIn(max = 420.dp)) { ThreadNotes(noted, onNote) }
                SentRows(session, sent, files)
                if (message["sending"].flag) Text(PhoneMessages.`phoneCommonSending`(), style = PhoneFonts.micro, color = palette.muted)
            }
        }
    }
}

/**
 * Your computer: the computer shown, its reach and the address reached, and Leave, or Forget while it is out of reach;
 * the other kept computers, and Add another computer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComputerSheet(home: PhoneHome, session: PhoneSession, frosted: Boolean, onClose: () -> Unit) {
    PhoneSheet(frosted, onClose, onEnter = if (session.isSample) home::leaveSample else null) {
        // Tailscale in this app and Take over can together run past a short phone's screen, so the sheet scrolls.
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PhoneTheme.space4)
                .padding(bottom = PhoneTheme.space5),
        ) {
            Text(PhoneMessages.`phoneComputerTitle`(), style = PhoneFonts.headline, color = LocalPalette.current.text)
            Spacer(Modifier.height(PhoneTheme.space3))
            ComputerPanel(home, session, onClose)
        }
    }
}

/**
 * The sample is not kept, so its page lists only itself, with Leave the sample as its one control. The control takes
 * focus as the page opens, so from a keyboard Enter or Space leaves at once.
 */
@Composable
private fun SamplePanel(home: PhoneHome) {
    val palette = LocalPalette.current
    val leave = remember { FocusRequester() }
    // Asked once the sheet's window is focused, since a focus asked before then is lost.
    val window = LocalWindowInfo.current
    LaunchedEffect(window.isWindowFocused) { if (window.isWindowFocused) runCatching { leave.requestFocus() } }
    Row(
        Modifier.fillMaxWidth().background(palette.raised, RoundedCornerShape(PhoneTheme.cardRadius)).border(1.dp, palette.line, RoundedCornerShape(PhoneTheme.cardRadius))
            .padding(PhoneTheme.space3).testTag("computer-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PhoneIcons.computer, contentDescription = null, tint = palette.text, modifier = Modifier.size(22.dp))
        Spacer(Modifier.size(PhoneTheme.space3))
        Column(Modifier.weight(1f)) {
            Text(PhoneMessages.`phoneSampleComputer`(), style = PhoneFonts.headline, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("home-name"))
            Text(PhoneMessages.`phoneSampleReach`(), style = PhoneFonts.micro, color = palette.secondary)
        }
        Box(Modifier.focusRequester(leave)) {
            PhoneButton(PhoneMessages.`phoneSampleLeave`(), tag = "computer-leave-sample", onClick = home::leaveSample)
        }
    }
}

/**
 * Your computer's one list, which Settings shows too: the computer shown with its reach and address and Leave, or Forget
 * while it is out of reach, behind one question; the other kept computers, each with whether it answered the phone's
 * last look; and Add another computer last. A press on another computer shows it: the phone never switches by itself.
 * A choice there closes the sheet before it acts (`onClose`), so the computer shown next opens with no sheet over it.
 */
@Composable
internal fun ComputerPanel(home: PhoneHome, session: PhoneSession, onClose: () -> Unit) {
    if (session.isSample) { SamplePanel(home); return }
    val palette = LocalPalette.current
    val mac by session.mac.collectAsState()
    val reach by session.reach.collectAsState()
    val overTailscale by session.overTailscale.collectAsState()
    val kept by home.kept.collectAsState()
    val answering by home.answering.collectAsState()
    val lost by session.homeLost.collectAsState()
    var asking by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf<String?>(null) }
    val inReach = reach == PhoneReach.InReach
    LaunchedEffect(Unit) { home.lookAtOthers() }
    // With other computers kept the page opens with the first of them focused, so a keyboard's arrows and Enter reach the
    // list at once; asked once the sheet's window is focused, since a focus asked before then is lost.
    val first = remember { FocusRequester() }
    val window = LocalWindowInfo.current
    val others = kept.others.filter { it.pin != mac.pin }
    LaunchedEffect(window.isWindowFocused, others.isNotEmpty()) {
        if (window.isWindowFocused && others.isNotEmpty()) runCatching { first.requestFocus() }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(PhoneTheme.space2)) {
            Row(
                Modifier.fillMaxWidth().background(palette.raised, RoundedCornerShape(PhoneTheme.cardRadius)).border(1.dp, palette.line, RoundedCornerShape(PhoneTheme.cardRadius))
                    .padding(PhoneTheme.space3).testTag("computer-row"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(PhoneIcons.computer, contentDescription = null, tint = palette.text, modifier = Modifier.size(22.dp))
                Spacer(Modifier.size(PhoneTheme.space3))
                Column(Modifier.weight(1f)) {
                    Text(mac.name, style = PhoneFonts.headline, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("home-name"))
                    Text(PhoneMessages.`phoneComputerCurrentConnection`(), style = PhoneFonts.caption, color = palette.secondary)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).background(if (inReach) palette.ok else palette.warning, CircleShape))
                        Spacer(Modifier.size(6.dp))
                        Text(
                            reachWords(reach, overTailscale),
                            style = PhoneFonts.micro, color = palette.text,
                        )
                        Spacer(Modifier.size(PhoneTheme.space2))
                        Text(mac.addresses.firstOrNull().orEmpty(), style = PhoneFonts.micro, color = palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                PhoneButton(
                    if (inReach) PhoneMessages.`phoneComputerLeaveShort`() else PhoneMessages.`phoneComputerForgetShort`(),
                    tag = "computer-leave",
                ) { asking = true }
            }
            refused?.let { Text(it, style = PhoneFonts.callout, color = palette.warning) }
            others.forEachIndexed { index, other ->
                val words = when (answering[other.pin]) {
                    true -> PhoneMessages.`phoneComputerAnswers`()
                    false -> PhoneMessages.`phoneComputerNotAnswering`()
                    null -> PhoneMessages.`phoneComputerLooking`()
                }
                KeptRow(
                    PhoneIcons.computer, other.name, words, "kept-computer", answers = answering[other.pin] == true,
                    hint = PhoneMessages.`phoneComputerShowHint`(),
                    // A key opening the page, such as Ctrl+I, leaves the phone in touch mode, where a clickable row cannot
                    // take focus, so the first row may take it anyway and Enter shows its computer.
                    modifier = if (index == 0) Modifier.focusRequester(first).focusProperties { canFocus = true } else Modifier,
                ) { onClose(); home.show(other.pin) }
            }
            KeptRow(PhoneIcons.plus, PhoneMessages.`phoneComputerAddTitle`(), PhoneMessages.`phoneComputerAddLine`(), "add-computer") {
                onClose(); home.addAnother()
            }
            TailscaleSection(home)
            // While the home is out of reach, a computer that keeps a copy can take over. It stays through a reopen's
            // Reaching, as the screen lock's question makes, so a takeover under way keeps its row.
            val standbys = PhoneStandby.of(mac)
            if (lost && standbys.isNotEmpty()) {
                Spacer(Modifier.height(PhoneTheme.space3))
                TakeOverSection(home, mac.name, standbys)
            }
    }
    if (asking) {
        AlertDialog(
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            onDismissRequest = { asking = false },
            containerColor = palette.panel,
            title = {
                Text(
                    if (inReach) PhoneMessages.`phoneComputerLeaveAsk`(`computer` = mac.name) else PhoneMessages.`phoneComputerForgetAsk`(),
                    style = PhoneFonts.headline, color = palette.text,
                )
            },
            text = {
                Text(
                    if (inReach) PhoneMessages.`phoneComputerLeaveWarning`() else PhoneMessages.`phoneComputerForgetWarning`(),
                    style = PhoneFonts.callout, color = palette.secondary,
                )
            },
            dismissButton = { PhoneButton(PhoneMessages.`phoneComputerKeep`()) { asking = false } },
            confirmButton = {
                PhoneButton(
                    if (inReach) PhoneMessages.`phoneComputerLeaveConfirm`() else PhoneMessages.`phoneComputerForgetConfirm`(),
                    danger = true, tag = "computer-leave-confirm",
                ) {
                    asking = false
                    // The panel belongs to one computer's workspace, kept by its pin, so a switch closes this question.
                    if (inReach) home.leave(session) { refused = it } else home.forget(mac.pin)
                }
            },
        )
    }
}

/**
 * A row of Your computer's list under the computer shown: another kept computer, with a dot while it answers, or Add
 * another computer. Enter or Space presses it, and the arrows move among the rows.
 */
@Composable
private fun KeptRow(
    icon: ImageVector, title: String, line: String, tag: String, answers: Boolean = false, hint: String? = null,
    modifier: Modifier = Modifier, onPress: () -> Unit,
) {
    val palette = LocalPalette.current
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(PhoneTheme.cardRadius))
            .background(palette.raised).border(1.dp, palette.line, RoundedCornerShape(PhoneTheme.cardRadius))
            .clickable(role = Role.Button, onClickLabel = hint, onClick = onPress)
            .padding(PhoneTheme.space3).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = palette.accent, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.size(PhoneTheme.space3))
        Column(Modifier.weight(1f)) {
            Text(title, style = PhoneFonts.body, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (answers) {
                    Box(Modifier.size(7.dp).background(palette.ok, CircleShape))
                    Spacer(Modifier.size(6.dp))
                }
                Text(line, style = PhoneFonts.caption, color = palette.secondary)
            }
        }
        Icon(PhoneIcons.chevronRight, contentDescription = null, tint = palette.muted, modifier = Modifier.size(20.dp))
    }
}
