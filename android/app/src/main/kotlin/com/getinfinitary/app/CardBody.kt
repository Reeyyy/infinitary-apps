package com.getinfinitary.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.getinfinitary.kit.PhoneCard
import com.getinfinitary.kit.PhoneCardAssets
import com.getinfinitary.kit.PhoneCardPlace
import com.getinfinitary.kit.PhoneDraftSync
import com.getinfinitary.kit.PhoneJson
import com.getinfinitary.kit.PhoneMessages
import com.getinfinitary.kit.PhoneSession
import com.getinfinitary.kit.bool
import com.getinfinitary.kit.get
import com.getinfinitary.kit.list
import com.getinfinitary.kit.numeric
import com.getinfinitary.kit.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.Base64
import kotlin.math.abs

/**
 * One card's body: the generated card runtime (`CardHost.generated.js`) in a sandboxed Android System WebView, the
 * iPhone's `CardWebView` on Android. The trusted page is the app's own; the card's HTML runs only inside its opaque
 * frame, which can reach neither this host nor the network. The page reaches native code through one message listener
 * that answers only the app's own origin and only its main frame. The card's pictures, fonts, recordings and data files
 * come from `assets`, the card's closed namespace read through the pinned connection, never from an arbitrary URL or path.
 *
 * A script WebView starts in every frame (`FOCUS`), the iPhone's `CardFocus`, tells the trusted page where the frame's
 * focused text box lies, and the page passes it on as `focus`. Unlike the iPhone's, it runs beside the body's own scripts,
 * which could feed it a false place; a false place only moves the card's own scroller.
 *
 * With `covering`, the view is the cover of one of the body's parts, such as the architecture map (the iPhone's Card
 * diagram cover, INF-3881): the same body again, with no choices or draft, its part opened at `covering` and its frame
 * filling the view.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class CardBody(
    context: Context,
    private val card: PhoneCard,
    private val dark: Boolean,
    /** A built-in theme's id, an own theme's tokens, or null for the plain look (`colorTheme` on the card page). */
    private val colorTheme: JsonElement,
    private var fill: JsonElement,
    private val events: Events,
    private val scope: CoroutineScope,
    private val assets: PhoneCardAssets,
    private val covering: PhoneCardPlace? = null,
) : PressWebView(context) {
    /** What the body tells the card around it. */
    interface Events {
        fun drawn(height: Int)
        fun answers(reading: JsonElement)
        fun draft(text: String)
        fun link(uri: Uri)
        fun notice(words: String)
        /** A picture, diagram, recording or proof log the captain pressed, as the page described it. */
        fun present(presentation: JsonElement)
        /** A sound clip the captain pressed Listen on, a minted clip's name this card's body names. */
        fun sound(clip: JsonElement)
        /** In a card, a part pressed to open live in its cover, where it stands; in a cover, where its part stands now. */
        fun expand(place: PhoneCardPlace)
        /**
         * The text box that holds the page's focus while the view holds the window's, in the view's dp from its top left,
         * or null when none does.
         */
        fun focus(box: RectF?) {}
        /** A choice the body's own button made; answers the computer's result, or throws its refusal. */
        suspend fun action(id: String, value: JsonElement): JsonElement
        /** The page is ready to hear how the card's notes stand. */
        fun ready() {}
        /** A part, or words selected in it, the captain picked to note, and where it sits in the body, in dp. */
        fun annotate(note: JsonElement, box: NoteBox) {}
        /** The frame read a pick the captain did not ask for, so how the notes stand is told again. */
        fun annotationIdle() {}
        /** Escape in the body turned Point at off. */
        fun pointExit() {}
    }

    /** Where a picked part or range of words sits in the body view, in dp from its top left. */
    data class NoteBox(val top: Float, val bottom: Float, val left: Float, val right: Float)

    /** Where the body showed a note's part, in dp from its top, or why it could not. */
    sealed interface NoteReveal {
        data class Revealed(val top: Float, val height: Float) : NoteReveal
        data object Missing : NoteReveal
        data object Unavailable : NoteReveal
    }

    private val main = Handler(Looper.getMainLooper())
    private val pages = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context)).build()
    private var closed = false
    /** The asset and data reads in flight, which closing the body stops. */
    private val loading = SupervisorJob()
    private val reads = CoroutineScope(loading + Dispatchers.Main)
    private var mounted = false
    private var ready = false
    /** The card takes notes and shows, so the selection's menu offers Annotate (INF-3296's phone piece). */
    var annotates = false
    /** The selection's menu whose Annotate was pressed, which closes once the frame has read the words it was offered for. */
    private var annotating: ActionMode? = null
    private val reveals = mutableMapOf<Int, CompletableDeferred<NoteReveal>>()
    private var revealSeq = 0
    /** The focused text box the page last told of, whether or not the view holds the window's focus. */
    private var pageBox: RectF? = null

    init {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.domStorageEnabled = false
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.setGeolocationEnabled(false)
        settings.mediaPlaybackRequiresUserGesture = true
        // The page sizes its text from textScale alone; WebView would otherwise multiply it by the font scale again.
        settings.textZoom = 100
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        // The card's own scroller is the only one: the view is always as tall as its body, or a cover's frame fills it.
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        webViewClient = Client()
        check(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) { "This System WebView cannot host a card" }
        WebViewCompat.addWebMessageListener(this, BRIDGE, setOf(ORIGIN)) { _, message, _, isMainFrame, reply ->
            // The opaque frame never reaches native code, even if a WebView gave it the listener.
            if (isMainFrame) receive(message, reply)
        }
        // A WebView from before document-start scripts tells no box, and its card is left where the person scrolled it.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) WebViewCompat.addDocumentStartJavaScript(this, FOCUS, setOf("*"))
        loadDataWithBaseURL("$ORIGIN/card/", PAGE, "text/html", "utf-8", null)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!closed) events.focus(pageBox?.takeIf { gainFocus })
    }

    fun close() {
        closed = true
        annotating = null
        reveals.values.forEach { it.complete(NoteReveal.Unavailable) }
        reveals.clear()
        loading.cancel()
        main.removeCallbacksAndMessages(null)
        stopLoading()
        destroy()
    }

    /** Lets the card's draft go of this body; set by whoever attached it. */
    var detach: (() -> Unit)? = null

    /**
     * Puts another screen's answers in the body: true once the body is ready and took them. Before then the body starts
     * with them, merged by name into the fill it mounts with, and false asks the draft to keep them for the next body too.
     */
    fun fill(answers: JsonElement): Boolean {
        if (closed || card.isPast) return false
        if (!ready) fill = JsonArray(PhoneDraftSync.withDraftAnswers(fill.list, answers.list))
        if (!mounted) return false
        // Before it is ready the page takes the whole fill, the mount's answers with every one that arrived since.
        evaluateJavascript("window.phoneCard?.fill(${PhoneJson.write(if (ready) answers else fill)})", null)
        return ready
    }

    private fun mount() {
        val effects = card.actions.filter { it["effect"] != null && it["effect"] !is JsonNull }.mapNotNull { it["id"].text }.toSet()
        val actions = card.actions.mapNotNull { it["id"].text }.filter { it !in effects }
        val fields = mutableMapOf<String, JsonElement>(
            "body" to JsonPrimitive(card.body),
            "theme" to JsonPrimitive(if (dark) "dark" else "light"),
            "colorTheme" to colorTheme,
            "textScale" to JsonPrimitive(PhoneTextSize.scale(resources.configuration.fontScale)),
            "language" to JsonPrimitive(resources.configuration.locales[0].toLanguageTag()),
            // A cover answers nothing, but its part's own buttons, Fit among them, stay pressable: read-only locks them all.
            "readOnly" to JsonPrimitive(covering == null && card.isPast),
            "fill" to fill,
            "actions" to JsonArray((if (card.isPast || covering != null) emptyList() else actions).map(::JsonPrimitive)),
            "width" to (card.value["width"]?.takeUnless { it is JsonNull } ?: JsonPrimitive("wide")),
            "keys" to JsonArray(emptyList()),
        )
        if (covering == null) {
            val facts = mutableMapOf<String, JsonElement>("actions" to JsonArray(card.actions))
            for (key in listOf("reviewTaskId", "risk")) card.value[key]?.takeUnless { it is JsonNull }?.let { facts[key] = it }
            fields["card"] = JsonObject(facts)
            fields["marks"] = card.value["changes"]["marks"]?.takeUnless { it is JsonNull } ?: JsonArray(emptyList())
        } else fields["expanded"] = covering.json
        evaluateJavascript("window.phoneCard.mount(${PhoneJson.write(JsonObject(fields))})", null)
        mounted = true
    }

    /** Where the part stood when its cover closed, so the card's own part goes there too. */
    fun handBack(place: PhoneCardPlace) {
        if (closed || covering != null || !mounted) return
        evaluateJavascript("window.phoneCard.expanded(${place.index}, ${PhoneJson.write(JsonPrimitive(place.state))})", null)
    }

    /**
     * How the card's notes stand, for the frame to light: Point at, the queued notes and the one being written. The notes
     * go whole to the card's own page, which hands the frame their targets and never a comment; `clear` drops the words
     * selected in the body, as a text note just queued leaves none behind (INF-3746).
     */
    fun annotate(mode: Boolean, queued: List<JsonElement>, current: JsonElement?, clear: Boolean = false) {
        if (closed || covering != null || !ready) return
        val state = mutableMapOf<String, JsonElement>("mode" to JsonPrimitive(mode), "queued" to JsonArray(queued))
        if (current != null) state["current"] = current
        if (clear) state["clear"] = JsonPrimitive(true)
        evaluateJavascript("window.phoneCard.annotate(${PhoneJson.write(JsonObject(state))})", null)
    }

    /** Lights a note's part or words in the body and says where they sit. */
    suspend fun reveal(note: JsonElement): NoteReveal {
        if (closed || covering != null || !ready) return NoteReveal.Unavailable
        val seq = ++revealSeq
        val answer = CompletableDeferred<NoteReveal>()
        reveals[seq] = answer
        // evaluateJavascript cannot wait for a promise, so the page posts the answer back as a message of its own.
        evaluateJavascript(
            "Promise.resolve(window.phoneCard.reveal(${PhoneJson.write(note)})).catch(function(){return 'unavailable'})" +
                ".then(function(r){window.webkit.messageHandlers.cardHost.postMessage({type:'revealed',seq:$seq,result:r})})",
            null,
        )
        return withTimeoutOrNull(REVEAL_MS) { answer.await() }.also { reveals.remove(seq) } ?: NoteReveal.Unavailable
    }

    /**
     * Words selected in a card that takes notes offer Annotate beside Copy in their menu, as on the iPhone. Chromium can
     * build its menu again as the selection changes, so Annotate is offered on each build.
     */
    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =
        super.startActionMode(if (callback != null && covering == null && !card.isPast) Annotating(callback) else callback, type)

    private inner class Annotating(private val inner: ActionMode.Callback) : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = inner.onCreateActionMode(mode, menu).also { if (it) offer(menu) }
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = inner.onPrepareActionMode(mode, menu) or offer(menu)
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            if (item.itemId != ANNOTATE_ITEM) return inner.onActionItemClicked(mode, item)
            // The menu stays until the frame has read the selection: closing it first would clear the words.
            annotating = mode
            evaluateJavascript("window.phoneCard?.annotateSelection()", null)
            main.postDelayed({ if (annotating === mode) { annotating = null; mode.finish() } }, ANNOTATE_WAIT_MS)
            return true
        }
        override fun onDestroyActionMode(mode: ActionMode) {
            if (annotating === mode) annotating = null
            inner.onDestroyActionMode(mode)
        }
        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            if (inner is ActionMode.Callback2) inner.onGetContentRect(mode, view, outRect) else super.onGetContentRect(mode, view, outRect)
        }

        /** Adds Annotate right after Copy, or last where the menu has no Copy; true when it added it. */
        private fun offer(menu: Menu): Boolean {
            if (!annotates || menu.findItem(ANNOTATE_ITEM) != null) return false
            val items = (0 until menu.size()).map(menu::getItem)
            val copy = menu.findItem(android.R.id.copy) ?: items.firstOrNull { it.title?.toString() == context.getString(android.R.string.copy) }
            menu.add(Menu.NONE, ANNOTATE_ITEM, copy?.order ?: (items.maxOfOrNull { it.order } ?: 0), PhoneCardWords.annotate)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            return true
        }
    }

    /** The selection's menu closes once the frame has answered its Annotate. */
    private fun annotated() {
        val mode = annotating ?: return
        annotating = null
        mode.finish()
    }

    private fun receive(message: WebMessageCompat, reply: JavaScriptReplyProxy) {
        if (closed) return
        val asked = runCatching { PhoneJson.parse(message.data ?: return) }.getOrNull() ?: return
        val id = asked["id"].numeric ?: return
        val payload = asked["message"]
        fun answer(value: JsonElement?, error: String? = null) {
            if (closed) return
            val fields = mutableMapOf<String, JsonElement>("id" to JsonPrimitive(id), "ok" to JsonPrimitive(error == null))
            if (error == null) fields["value"] = value ?: JsonPrimitive(true) else fields["error"] = JsonPrimitive(error)
            reply.postMessage(PhoneJson.write(JsonObject(fields)))
        }
        when (payload["type"].text) {
            "hash" -> {
                val scripts = payload["scripts"].list.mapNotNull { it.text }
                if (scripts.sumOf { it.toByteArray(Charsets.UTF_8).size } > 262_144) return answer(null, PhoneMessages.`phoneCardWebTooLarge`())
                val digest = { text: String -> "sha256-" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))) }
                answer(JsonArray(scripts.map { JsonPrimitive(digest(it)) }))
            }
            "answers" -> { payload["reading"]?.let(events::answers); answer(null) }
            "drawn" -> {
                val height = (payload["height"].numeric ?: 48.0).coerceIn(48.0, 100_000.0)
                events.drawn(height.toInt())
                answer(null)
            }
            "link" -> {
                // The page checked the address against the Mac's own rule; this checks the scheme once more before it leaves.
                val uri = payload["href"].text?.let(Uri::parse)
                if (uri == null || uri.scheme?.lowercase() !in setOf("https", "http")) return answer(null, PhoneMessages.`phoneCardWebLinkRefused`())
                events.link(uri); answer(null)
            }
            "draft" -> {
                val text = payload["text"].text
                if (text.isNullOrEmpty()) return answer(null, PhoneMessages.`phoneCardWebCannotDo`())
                events.draft(text); answer(null)
            }
            "action" -> {
                val action = payload["id"].text
                val known = card.actions.any { it["id"].text == action && (it["effect"] == null || it["effect"] is JsonNull) }
                if (card.isPast || covering != null || action == null || !known) return answer(null, PhoneMessages.`phoneCardWebFooterOnly`())
                scope.launch {
                    try { answer(events.action(action, payload["value"] ?: JsonNull)) } catch (error: Exception) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        answer(null, error.message ?: PhoneMessages.`phoneCardWebCannotDo`())
                    }
                }
            }
            "mac-only" -> { events.notice(PhoneMessages.`phoneCardsDoThisOn`(`computer` = PhoneMessages.`phoneJoinYourComputer`())); answer(null) }
            "ready" -> { ready = true; answer(null); events.ready() }
            "image", "demo", "log" -> { payload?.let(events::present); answer(null) }
            "sound" -> {
                // The page checked the clip is one this card's body names; this checks it is a minted clip's name once more.
                val src = payload["src"].text
                if (card.isPast || covering != null || src == null || !SOUND.matches(src)) return answer(null, PhoneMessages.`phoneCardWebCannotDo`())
                payload?.let(events::sound); answer(null)
            }
            "expand" -> {
                // The part's place is its own small JSON: a card opens its cover there, a cover keeps it for its close.
                val place = PhoneCardPlace.of(payload) ?: return answer(null, PhoneMessages.`phoneCardWebCannotDo`())
                events.expand(place); answer(null)
            }
            "data" -> {
                // The page checked the body names the file; `assets` checks it is a minted data file's name once more.
                val name = payload["name"].text ?: return answer(null, PhoneMessages.`phoneCardWebNoDataFile`())
                reads.launch {
                    try { answer(JsonPrimitive(assets.data(name))) } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        answer(null, error.message ?: PhoneMessages.`phoneCardWebDataUnreadable`())
                    }
                }
            }
            "annotate" -> {
                val box = payload["box"]
                val top = box["top"].numeric; val bottom = box["bottom"].numeric
                val left = box["left"].numeric; val right = box["right"].numeric
                annotated()
                if (!annotates || covering != null || payload["note"]["key"].text == null || top == null || bottom == null || left == null || right == null)
                    return answer(null, PhoneMessages.`phoneCardWebCannotDo`())
                events.annotate(payload["note"]!!, NoteBox(top.toFloat(), bottom.toFloat(), left.toFloat(), right.toFloat()))
                answer(null)
            }
            "annotation-idle" -> { annotated(); events.annotationIdle(); answer(null) }
            "point-exit" -> { events.pointExit(); answer(null) }
            "revealed" -> {
                val result = payload["result"]
                val revealed = when {
                    result.text == "missing" -> NoteReveal.Missing
                    result["top"].numeric != null && result["height"].numeric != null ->
                        NoteReveal.Revealed(result["top"].numeric!!.toFloat(), result["height"].numeric!!.toFloat())
                    else -> NoteReveal.Unavailable
                }
                payload["seq"].numeric?.toInt()?.let { reveals.remove(it)?.complete(revealed) }
                answer(null)
            }
            "focus" -> {
                val box = payload["box"].list.map { it.numeric }
                pageBox = if (box.size == 4 && box.all { it != null && it.isFinite() && abs(it) <= 1e6 } && box[2]!! > 0 && box[3]!! > 0) {
                    RectF(box[0]!!.toFloat(), box[1]!!.toFloat(), (box[0]!! + box[2]!!).toFloat(), (box[1]!! + box[3]!!).toFloat())
                } else null
                events.focus(pageBox?.takeIf { isFocused })
                answer(null)
            }
            "pong", "mounted", "questioned" -> answer(null)
            // Live reads on a card arrive with the screens that show them.
            else -> answer(null, PhoneMessages.`phoneCardWebCannotDo`())
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            // The trusted page itself reaches here as the data URL loadDataWithBaseURL makes of it; answering it with
            // the 404 below would leave every body on WebView's error page. Navigations away are refused below.
            if (request.isForMainFrame && url.scheme == "data") return null
            // The design system's fonts from the app's own copy, and the card's pictures, typefaces and recordings from
            // the computer, by their minted names alone (the frame's CSP allows images and fonts from this scheme).
            if (url.scheme == "app-frame" && request.method == "GET") served(url.toString(), assets, loading)?.let { return it }
            if (url.scheme == "https" && url.host == Uri.parse(ORIGIN).host) pages.shouldInterceptRequest(url)?.let { return it }
            // Nothing else loads: no network, no path and no address outside the card's namespace.
            return notFound()
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

        override fun onPageFinished(view: WebView, url: String) { if (!closed) mount() }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            main.post { WebRenderer.gone() }
            return true
        }
    }

    companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"
        private const val ANNOTATE_ITEM = 0x1F4A1
        /** How long the selection's menu waits for the frame to read the words an Annotate was pressed for. */
        private const val ANNOTATE_WAIT_MS = 1_500L
        /** The page's own reveal gives up after 3 seconds; this waits a little longer for its answer to come back. */
        private const val REVEAL_MS = 4_000L
        private val SOUND = Regex("^app-frame://media/[A-Za-z0-9_-]{1,64}-[0-9a-f]{32}\\.(m4a|mp3|wav)$")

        /**
         * An address in `assets`' namespace, on one of `hosts` where they are named, read on the main thread where the
         * session lives while the WebView thread that asked waits for it; cancelling `job` stops the wait. A read waits
         * while the computer is out of reach, as the iPhone's does, so a card drawn before its pictures could be read
         * still shows them once the computer answers. Null for any other address.
         */
        fun served(address: String, assets: PhoneCardAssets, job: Job, hosts: Set<String>? = null): WebResourceResponse? {
            val (host, _) = PhoneCardAssets.served(address) ?: return null
            if ((hosts != null && host !in hosts) || Looper.myLooper() == Looper.getMainLooper()) return null
            val asset = runCatching { runBlocking { withContext(job + Dispatchers.Main) { assets.load(address) } } }.getOrNull() ?: return null
            // WebView writes the type and length from the response itself; naming them here too sends each twice.
            val headers = mapOf("Access-Control-Allow-Origin" to "*", "X-Content-Type-Options" to "nosniff")
            return WebResourceResponse(asset.contentType, null, 200, "OK", headers, ByteArrayInputStream(asset.bytes))
        }

        fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        /** A card's assets as the app reads them: its fonts from the app's own copy, the rest from the computer. */
        fun assets(context: Context, session: PhoneSession) = PhoneCardAssets(
            read = session::readCardFile,
            font = { name -> runCatching { context.assets.open("cards/$name").use { it.readBytes() } }.getOrNull() },
        )

        /** Whether this phone's System WebView can carry the page's messages; one from before 2020 cannot. */
        val supported: Boolean get() = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        private const val BRIDGE = "cardHostAndroid"

        /**
         * The focus script, in every frame WebView loads for the body: the card's frame posts its focused text box, as
         * [left, top, width, height] in its own CSS pixels or [] for none, to the trusted page above it, which adds where
         * the frame sits and passes it to native code. A box is an input that takes typed words, a text area or an editable
         * element, as the iPhone's `CardFocus` counts them; it is told only while the frame's page holds the focus. What it
         * reads is taken as the frame's document starts, before the body's own scripts can replace it.
         */
        private val FOCUS = """
            (function(){if(window===window.top)return;var host=window.parent,doc=document,raf=window.requestAnimationFrame.bind(window);
            var unTyped={button:1,checkbox:1,color:1,file:1,hidden:1,image:1,radio:1,range:1,reset:1,submit:1};
            function typed(e){return !!e&&(e.localName==="textarea"||e.isContentEditable||(e.localName==="input"&&!unTyped[e.type]));}
            var queued=false,last="";
            function measure(){queued=false;var e=doc.hasFocus()?doc.activeElement:null,box=[];
            if(typed(e)){var r=e.getBoundingClientRect();if(r.width>0&&r.height>0){var l=Math.floor(r.left),t=Math.floor(r.top);box=[l,t,Math.ceil(r.right)-l,Math.ceil(r.bottom)-t];}}
            var said=JSON.stringify(box);if(said===last)return;last=said;try{host.postMessage({cardFocus:box},"*");}catch(_){}}
            function queue(){if(!queued){queued=true;raf(measure);}}
            ["focusin","focusout","input"].forEach(function(type){doc.addEventListener(type,queue,true);});
            window.addEventListener("focus",queue);window.addEventListener("blur",queue);
            function watch(){if(doc.documentElement)new ResizeObserver(queue).observe(doc.documentElement);}
            if(doc.documentElement)watch();else doc.addEventListener("DOMContentLoaded",watch);})();
        """.trimIndent()

        /**
         * The trusted page: the same parent the iPhone loads, with the bridge's shim before the runtime. The runtime asks
         * `window.webkit.messageHandlers.cardHost` as on the iPhone, and the shim carries each ask to this host and back.
         */
        private val PAGE = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline' $ORIGIN/assets/cards/; style-src 'unsafe-inline'; frame-src about:; img-src data: app-frame:; font-src app-frame:; base-uri 'none'; form-action 'none'">
            <style>html,body{margin:0;padding:0;background:transparent}iframe{width:100%;border:0}</style>
            <script>(function(){var port=window.$BRIDGE;var asks=new Map();var next=0;
            port.onmessage=function(event){var answer=JSON.parse(event.data);var ask=asks.get(answer.id);if(!ask)return;asks.delete(answer.id);
            if(answer.ok)ask.resolve(answer.value);else ask.reject(new Error(answer.error));};
            window.webkit={messageHandlers:{cardHost:{postMessage:function(message){return new Promise(function(resolve,reject){
            var id=++next;asks.set(id,{resolve:resolve,reject:reject});port.postMessage(JSON.stringify({id:id,message:message}));});}}}};
            window.addEventListener("message",function(event){var frame=document.querySelector("iframe");if(!frame||event.source!==frame.contentWindow)return;
            var box=event.data&&event.data.cardFocus;if(!Array.isArray(box))return;if(box.length===4){var at=frame.getBoundingClientRect();box=[box[0]+at.left,box[1]+at.top,box[2],box[3]];}
            window.webkit.messageHandlers.cardHost.postMessage({type:"focus",box:box}).catch(function(){});});})();</script>
            <script src="$ORIGIN/assets/cards/CardHost.generated.js"></script></head><body></body></html>
        """.trimIndent()
    }
}
