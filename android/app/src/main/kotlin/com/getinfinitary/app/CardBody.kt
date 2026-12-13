package com.getinfinitary.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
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
import com.getinfinitary.kit.PhoneCardWatchdog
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
        /** A choice the body's own button made; answers the computer's result, or throws its refusal. */
        suspend fun action(id: String, value: JsonElement): JsonElement
        /** The body stopped answering while shown; the card removes it and offers Retry. */
        fun stopped() {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val pages = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context)).build()
    private var closed = false
    /** The asset and data reads in flight, which closing the body stops. */
    private val loading = SupervisorJob()
    private val reads = CoroutineScope(loading + Dispatchers.Main)
    private var mounted = false
    private var ready = false
    private var loaded = false
    private val watch = PhoneCardWatchdog()

    /**
     * The card is the one at the front of Home's row, set by the card around the body. Only a body at the front, loaded and
     * in a window on the screen is counted, so a card paged away from or an app in the background is never stopped.
     */
    var front = false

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
        // The body's own sideways controls are measured inside its frame, which no listener answers, and reach native
        // code through the trusted page; a WebView without document-start scripts claims none, and the row takes every
        // sideways drag as before.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) WebViewCompat.addDocumentStartJavaScript(this, CLAIMS, setOf("*"))
        loadDataWithBaseURL("$ORIGIN/card/", PAGE, "text/html", "utf-8", null)
        main.postDelayed(::look, LOOK_MS)
    }

    /**
     * INF-804's watchdog, as the iPhone's (docs/android.md, "Home"). WebView runs the body's frame on its page's renderer
     * thread, so a body whose script loops stops its page answering too, and the ping's callback never comes.
     */
    private fun look() {
        if (closed) return
        val shown = front && loaded && isShown && windowVisibility == VISIBLE
        when (val look = watch.look(shown)) {
            // A body pressed last holds focus, and Android hands a removed view's focus to the window's first field,
            // which raised the keyboard over the stopped card; cleared in touch mode, focus goes nowhere.
            PhoneCardWatchdog.Look.Stalled -> { clearFocus(); events.stopped(); return }
            is PhoneCardWatchdog.Look.Ping -> evaluateJavascript("window.phoneCard?.ping(${look.seq})") { if (!closed) watch.pageAnswered(look.seq) }
            PhoneCardWatchdog.Look.Wait -> {}
        }
        main.postDelayed(::look, LOOK_MS)
    }

    /**
     * Where the body's own sideways controls sit, in this view's pixels, as its frame last reported them: sliders,
     * canvases, draggable elements, elements whose `touch-action` keeps sideways panning or whose cursor grabs, and
     * sideways scrollers, as the iPhone's `CardClaims` reads them (INF-3110).
     */
    private var claimed: List<RectF> = emptyList()
    /** Where a touch that landed on one of them went down, until its drag shows which way it goes. */
    private var claimedDown: Pair<Float, Float>? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /**
     * A drag that starts on one of the body's own sideways controls and goes sideways stays the body's, so the control
     * moves and Home's row never pages; one that goes up or down is left to the card's scroller. Compose hands a move
     * no one has claimed to this view before the row and the card's scroller read it, and each of them takes the drag
     * once it travels the touch slop along its own axis. So the direction is read a pixel short of that slop, and a
     * sideways one asks the parent not to intercept, which Compose holds until the finger lifts.
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> claimedDown = (event.x to event.y).takeIf { claimed.any { box -> box.contains(event.x, event.y) } }
            MotionEvent.ACTION_MOVE -> claimedDown?.let { (x, y) ->
                val across = abs(event.x - x)
                val along = abs(event.y - y)
                if (maxOf(across, along) >= slop - 1) {
                    if (across >= along) parent?.requestDisallowInterceptTouchEvent(true)
                    claimedDown = null
                }
            }
            else -> claimedDown = null
        }
        return super.onTouchEvent(event)
    }

    fun close() {
        closed = true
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
            "ready" -> { ready = true; watch.bodyReady(); answer(null) }
            "claims" -> {
                // Rectangles alone, which the body's own scripts could post too; that gives a body nothing a canvas over
                // its whole page does not.
                claimed = payload["boxes"].list.take(MAX_CLAIMS).mapNotNull { box ->
                    val (x, y, width, height) = box.list.mapNotNull { it.numeric }.takeIf { it.size == 4 } ?: return@mapNotNull null
                    RectF(x.toFloat(), y.toFloat(), (x + width).toFloat(), (y + height).toFloat())
                }
                answer(null)
            }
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
            "pong" -> { payload["seq"].numeric?.let { watch.bodyAnswered(it.toInt()) }; answer(null) }
            "mounted" -> { watch.pageMounted(); answer(null) }
            "questioned", "annotation-idle", "point-exit" -> answer(null)
            // Live reads and notes on a card arrive with the screens that show them.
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

        override fun onPageFinished(view: WebView, url: String) {
            if (closed) return
            loaded = true
            mount()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            main.post { WebRenderer.gone() }
            return true
        }
    }

    companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"
        /** The iPhone's interval between looks, so a body that stops answering is removed six to eight seconds later. */
        private const val LOOK_MS = 2_000L
        private val SOUND = Regex("^app-frame://media/[A-Za-z0-9_-]{1,64}-[0-9a-f]{32}\\.(m4a|mp3|wav)$")
        /** The most of its own controls a body claims, which bounds each message the trusted page forwards. */
        private const val MAX_CLAIMS = 256

        /**
         * Measures the body's own sideways controls in its frame, the iPhone's `CardClaims` (PhoneCardRow.swift) with the
         * same rules, and posts their rectangles, in the frame's CSS pixels, to the trusted page whenever they change.
         * Android has no content world of its own for it, so it runs beside the body's scripts, which can change only
         * what it reports. A frame nested inside the body reports nothing, since its rectangles are not the page's.
         */
        private val CLAIMS = """
            (() => {
              if (window === window.top || window.parent !== window.top) return;
              const pans = (value) => value !== "auto" && value !== "manipulation" && !value.includes("pan-x");
              const grabs = new Set(["grab", "grabbing", "move", "ew-resize", "col-resize", "e-resize", "w-resize"]);
              let queued = false, last = "", sized = false;
              const measure = () => {
                queued = false;
                if (!sized && document.documentElement) { sized = true; new ResizeObserver(queue).observe(document.documentElement); }
                const claims = [];
                for (const element of document.querySelectorAll("body *")) {
                  const style = getComputedStyle(element);
                  const scrolls = (style.overflowX === "auto" || style.overflowX === "scroll") && element.scrollWidth > element.clientWidth + 1;
                  const own = element.localName === "canvas" || (element.localName === "input" && element.type === "range")
                    || element.getAttribute("draggable") === "true" || pans(style.touchAction) || grabs.has(style.cursor) || scrolls;
                  if (!own) continue;
                  const box = element.getBoundingClientRect();
                  if (box.width > 0 && box.height > 0) claims.push([box.left, box.top, box.width, box.height].map(Math.round));
                }
                const said = JSON.stringify(claims);
                if (said === last) return;
                last = said;
                parent.postMessage({ cardClaims: claims }, "*");
              };
              const queue = () => { if (!queued) { queued = true; requestAnimationFrame(measure); } };
              new MutationObserver(queue).observe(document, { subtree: true, childList: true, attributes: true, characterData: true });
              addEventListener("load", queue);
              queue();
            })();
        """.trimIndent()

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
         * The trusted page: the same parent the iPhone loads, with the bridge's shim before the runtime. The runtime asks
         * `window.webkit.messageHandlers.cardHost` as on the iPhone, and the shim carries each ask to this host and back.
         * It also carries the claims the card's own frame posts (`CLAIMS`), moved from the frame's CSS pixels to this
         * view's pixels by where the frame sits on the page.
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
            addEventListener("message",function(event){var boxes=event.data&&event.data.cardClaims;if(!Array.isArray(boxes)||boxes.length>$MAX_CLAIMS)return;
            var frames=document.getElementsByTagName("iframe"),at=null;for(var i=0;i<frames.length;i++)if(frames[i].contentWindow===event.source)at=frames[i].getBoundingClientRect();
            if(!at)return;var ratio=window.devicePixelRatio||1,out=[];for(var j=0;j<boxes.length;j++){var box=boxes[j];
            if(!Array.isArray(box)||box.length!==4||!box.every(Number.isFinite))return;out.push([(at.left+box[0])*ratio,(at.top+box[1])*ratio,box[2]*ratio,box[3]*ratio]);}
            window.webkit.messageHandlers.cardHost.postMessage({type:"claims",boxes:out}).catch(function(){});});})();</script>
            <script src="$ORIGIN/assets/cards/CardHost.generated.js"></script></head><body></body></html>
        """.trimIndent()
    }
}
