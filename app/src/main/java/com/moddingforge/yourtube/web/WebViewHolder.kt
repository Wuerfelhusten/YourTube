package com.moddingforge.yourtube.web

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Color
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.moddingforge.yourtube.BuildConfig
import com.moddingforge.yourtube.adblock.EngineState
import com.moddingforge.yourtube.adblock.FilterRepository
import com.moddingforge.yourtube.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json

/** Snapshot of the WebView for the native UI. */
data class WebState(
    val url: String = "",
    val title: String = "",
    /** 0..100, 100 = idle. */
    val progress: Int = 100,
    val canGoBack: Boolean = false,
    val bridgeReady: Boolean = false,
    /** A Google account is signed in to YouTube (based on the session cookies). */
    val signedIn: Boolean = false,
    /** Profile picture of the signed-in channel, from the page; empty if unknown. */
    val avatarUrl: String = "",
    /** Round-trip time of the last ping, -1 if none yet. */
    val bridgePingMs: Long = -1,
    /** Bumped when the WebView had to be recreated (renderer crash). */
    val generation: Int = 0,
)

/**
 * YourTube uses two WebViews, like the official app separates browsing from the player:
 *  - FEED shows everything except the watch page (home, Shorts, subscriptions, search, channels).
 *  - PLAYER shows only /watch pages; it can be minimized to a mini player while the feed stays usable.
 */
/** FILM: hidden desktop page that only supplies the video for films m.youtube refuses (see FilmMode in PlayerLayer). */
enum class Role { FEED, PLAYER, FILM }

/** Now-playing info reported by the player page (30-player.js). */
data class VideoState(
    val videoId: String = "",
    val title: String = "",
    val channel: String = "",
    val playing: Boolean = false,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val qualities: List<String> = emptyList(),
)

/**
 * Owns one long-lived WebView. It is application-scoped so playback survives
 * rotation, PiP and activity recreation. The WebView's context is a MutableContextWrapper
 * that points at the current activity while attached, and at the application otherwise.
 */
class WebViewHolder(
    private val app: Application,
    private val json: Json,
    private val filters: FilterRepository,
    scope: CoroutineScope,
    val role: Role,
    private val settings: SettingsRepository,
) {
    private val contextWrapper = MutableContextWrapper(app)
    private var webView: WebView? = null

    private val _state = MutableStateFlow(WebState())
    val state: StateFlow<WebState> = _state.asStateFlow()

    private val _video = MutableStateFlow(VideoState())
    val video: StateFlow<VideoState> = _video.asStateFlow()

    /** Set by [PlayerController]: where watch links / non-watch links have to go. */
    var onOpenVideo: (String) -> Unit = {}
    var onOpenInFeed: (String) -> Unit = {}
    var onFullscreen: (Boolean) -> Unit = {}
    var onOpenSettings: () -> Unit = {}
    /** Page reported its YouTube session (active channel). */
    var onSession: (BridgeMessage.Session) -> Unit = {}

    /** Player: "Skip <category>" button wanted (SponsorBlock "button" mode), null = hidden. */
    private val _sponsorPrompt = MutableStateFlow<BridgeMessage.SponsorPrompt?>(null)
    val sponsorPrompt: StateFlow<BridgeMessage.SponsorPrompt?> = _sponsorPrompt.asStateFlow()

    /** Player: YouTube's controls are showing (segments are then drawn on its seekbar instead of the native strip). */
    private val _controlsVisible = MutableStateFlow(false)
    val controlsVisible: StateFlow<Boolean> = _controlsVisible.asStateFlow()

    /** Player: the video area in the page (CSS px = dp), null until the page reported it. */
    private val _playerBox = MutableStateFlow<BridgeMessage.PlayerBox?>(null)
    val playerBox: StateFlow<BridgeMessage.PlayerBox?> = _playerBox.asStateFlow()

    /** Player: one of YouTube's menus / sheets is open. */
    private val _menuOpen = MutableStateFlow(false)
    val menuOpen: StateFlow<Boolean> = _menuOpen.asStateFlow()

    // --- film mode (player only) ------------------------------------------------------------
    // m.youtube refuses free films ("not available in your mobile browser"). The player page then
    // stays as it is (title, description, recommendations) and a hidden desktop page ([film],
    // Role.FILM) supplies just the video, laid over the player area. Commands and the playback
    // state are passed through, so everything else (media session, mini player, tools) only ever
    // sees this holder.

    /** The desktop page for films; set by AppContainer on the player holder. */
    var film: WebViewHolder? = null
        set(value) {
            field = value
            value?.onFilmVideoState = { s -> if (_filmVideoId.value != null) mergeFilmState(s) }
        }

    private val _filmVideoId = MutableStateFlow<String?>(null)
    /** Video id currently played through [film]; null = normal playback. */
    val filmVideoId: StateFlow<String?> = _filmVideoId.asStateFlow()

    /** Film holder only: playback state for the player holder. */
    internal var onFilmVideoState: (VideoState) -> Unit = {}

    /** Last state the m.youtube page itself reported (title/channel stay from there). */
    private var pageVideo = VideoState()

    private fun startFilm(videoId: String) {
        val f = film ?: return
        if (_filmVideoId.value == videoId) return
        Log.i(TAG, "film mode for $videoId (m.youtube refuses it)")
        _filmVideoId.value = videoId
        bridge.send(BridgeCommand.FilmMode(true))
        f.keepRunningInBackground = keepRunningInBackground
        f.pipActive = pipActive
        sticky.values.forEach { f.sendSticky(it) }
        f.load("https://www.youtube.com/watch?v=$videoId")
    }

    private fun stopFilm() {
        if (_filmVideoId.value == null) return
        Log.i(TAG, "film mode off")
        _filmVideoId.value = null
        bridge.send(BridgeCommand.FilmMode(false))
        film?.clear()
    }

    private fun mergeFilmState(s: VideoState) {
        _video.value = s.copy(
            videoId = pageVideo.videoId.ifEmpty { s.videoId },
            title = pageVideo.title.ifEmpty { s.title },
            channel = pageVideo.channel.ifEmpty { s.channel },
        )
    }

    /** Commands meant for the video: go to the film page while one is shown. */
    private fun isVideoCommand(c: BridgeCommand) =
        c is BridgeCommand.PlayerControl || c is BridgeCommand.PlayerTool || c is BridgeCommand.PlayerPrefs

    fun sponsorLabel(category: String): String {
        val id = SPONSOR_LABELS[category] ?: return category
        return app.getString(id)
    }

    /** Native share sheet with a clean link (youtu.be for videos, no tracking parameters). */
    fun share(url: String?, title: String?) {
        val link = UrlRouter.shareUrl(url?.takeIf { it.isNotBlank() } ?: _state.value.url)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, link)
            .apply { if (!title.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, title.removeSuffix(" - YouTube")) }
        val chooser = Intent.createChooser(send, null)
            // Don't offer "share to YourTube" while sharing from YourTube.
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(app, "com.moddingforge.yourtube.ui.MainActivity")))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        Log.i(TAG, "[$role] share $link")
        runCatching { contextWrapper.startActivity(chooser) }.onFailure { Log.w(TAG, "share failed", it) }
    }

    val bridge = Bridge(json, ::onBridgeMessage)
    val injector = ScriptInjector(app.assets, json, InjectConfig(version = BuildConfig.VERSION_CODE, debug = BuildConfig.DEBUG, role = role.name.lowercase()))
    val adblock = AdblockIntegration(filters, json, enabled = { settings.current.adblockEnabled })
    private val dataRules = DataRulesScript(json)

    /** Video ids reported by the page (for DeArrow); set by DeArrowService. */
    var onVideoIds: (List<String>) -> Unit = {}

    /** Feed filter / DeArrow settings changed: new rules apply from the next page load on. */
    fun refreshDataRules(reload: Boolean) {
        val wv = webView ?: return
        dataRules.apply(wv, FilterRules.from(settings.current))
        if (reload && wv.url != null && wv.url != "about:blank") wv.reload()
    }

    /** Ad blocker switched on/off: (un)register Brave's page scripts and reload so it applies. */
    fun refreshAdblock() {
        val wv = webView ?: return
        val engine = filters.engine
        if (settings.current.adblockEnabled && engine != null) adblock.install(wv, engine) else adblock.uninstall()
        if (wv.url != null && wv.url != "about:blank") wv.reload()
    }

    /** User CSS (hide comments, custom CSS from settings); re-applied on every page. */
    var userCss: String = ""
        set(value) {
            field = value
            bridge.send(BridgeCommand.UserCss(value))
        }

    /** Player: the activity is in picture-in-picture; keeps Chromium from suspending the video. */
    var pipActive = false
        set(value) { field = value; film?.pipActive = value }

    private var pingSentAt = 0L

    /** First URL to load, held back until the adblock engine is ready (or failed / timed out). */
    private var pendingInitialUrl: String? = null
    private var adblockSettled = false

    init {
        scope.launch(Dispatchers.Main.immediate) {
            // Give the engine a moment so the very first page already gets Brave's scriptlets.
            withTimeoutOrNull(ENGINE_WAIT_MS) { filters.state.first { it !is EngineState.Loading } }
            filters.state.collect { st ->
                adblockSettled = true
                if (st is EngineState.Ready) webView?.let { adblock.install(it, st.engine) }
                flushPending()
            }
        }
    }

    /** Returns the WebView, re-parented for [activity]. Creates it on first use. */
    fun attach(activity: Activity): WebView {
        contextWrapper.baseContext = activity
        val wv = webView ?: create().also { webView = it }
        (wv.parent as? ViewGroup)?.removeView(wv)
        flushPending()
        return wv
    }

    fun detach(activity: Activity) {
        webView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        if (contextWrapper.baseContext === activity) contextWrapper.baseContext = app
    }

    /** Start page from YourTube Settings. */
    fun startUrl(): String = when (settings.current.startPage) {
        "subscriptions" -> Tab.SUBSCRIPTIONS.url
        "library" -> Tab.YOU.url
        "history" -> "https://m.youtube.com/feed/history"
        else -> UrlRouter.HOME
    }

    fun loadIfEmpty(url: String = startUrl()) {
        val wv = webView ?: return
        if (wv.url == null && pendingInitialUrl == null) load(url)
    }

    /** Loads [url]; held back until the WebView exists and the adblock engine has settled. */
    fun load(url: String) {
        val wv = webView
        if (wv == null || !adblockSettled) {
            pendingInitialUrl = url
            _state.update { it.copy(url = url, progress = 5) }
        } else {
            wv.loadUrl(url)
        }
    }

    private fun flushPending() {
        val wv = webView ?: return
        if (!adblockSettled) return
        pendingInitialUrl?.let { url ->
            pendingInitialUrl = null
            wv.loadUrl(url)
        }
    }

    /**
     * Bottom tab pressed. Same tab again: scroll to top, or reload if already at the top
     * (like the official app). Otherwise navigate in-page via m.youtube's pivot bar.
     */
    fun selectTab(tab: Tab) {
        val wv = webView ?: return
        val current = Page.of(_state.value.url)
        when {
            current == tab.page && wv.scrollY > 0 -> bridge.send(BridgeCommand.ScrollTop)
            current == tab.page -> wv.reload()
            _state.value.bridgeReady && UrlRouter.isYouTube(android.net.Uri.parse(_state.value.url).host.orEmpty()) ->
                bridge.send(BridgeCommand.NavTab(tab.pivotIndex, tab.url))
            else -> load(tab.url)
        }
    }

    fun reload() {
        webView?.reload()
    }

    fun send(command: BridgeCommand) {
        if (suspended && isVideoCommand(command)) wake() // play from the notification / headset
        val f = film
        if (f != null && _filmVideoId.value != null && isVideoCommand(command)) f.send(command) else bridge.send(command)
    }

    /** Comment to show once [videoId] has loaded (lc= links: m.youtube drops the parameter itself). */
    private var pendingComment: BridgeCommand.OpenComment? = null

    fun openCommentAfterLoad(videoId: String, commentId: String) {
        pendingComment = BridgeCommand.OpenComment(videoId, commentId)
    }

    /** Commands that must survive page (re)loads: kept per type and re-sent when a page is ready. */
    private val sticky = LinkedHashMap<Class<*>, BridgeCommand>()

    fun sendSticky(command: BridgeCommand) {
        sticky[command.javaClass] = command
        bridge.send(command)
        if (_filmVideoId.value != null) film?.sendSticky(command)
    }

    /** Player: fullscreen layout wanted; re-applied whenever a new page becomes ready. */
    var fullscreenMode = false
        set(value) {
            field = value
            bridge.send(BridgeCommand.PlayerFullscreen(value))
        }

    /** Player: mini layout wanted; re-applied whenever a new page becomes ready. */
    var miniMode = false
        set(value) {
            field = value
            bridge.send(BridgeCommand.PlayerMini(value))
        }

    /** Player only: stop playback and free the page (mini player closed). */
    fun clear() {
        stopFilm()
        bridge.send(BridgeCommand.PlayerControl("pause"))
        webView?.loadUrl("about:blank")
        webView?.clearHistory()
        _video.value = VideoState()
    }

    /**
     * Role routing for a navigation to [url]. Returns true if it was handed to the other
     * WebView (the caller must then cancel it here).
     */
    internal fun routeAway(url: String): Boolean {
        val page = Page.of(url)
        val host = android.net.Uri.parse(url).host.orEmpty().lowercase()
        val youTubeContent = UrlRouter.isYouTube(host) && host != "consent.youtube.com" && host != "accounts.youtube.com"
        return when (role) {
            Role.FEED -> if (page == Page.WATCH) { onOpenVideo(url); true } else false
            Role.PLAYER -> if (youTubeContent && page != Page.WATCH) { onOpenInFeed(url); true } else false
            Role.FILM -> false
        }
    }

    /**
     * SPA navigations (pushState) don't pass shouldOverrideUrlLoading. If the page navigated
     * to something that belongs to the other WebView anyway, undo it here and hand it over.
     */
    private fun enforceRole(url: String) {
        if (url.startsWith("about:")) return
        if (routeAway(url)) {
            val wv = webView ?: return
            if (wv.canGoBack()) wv.goBack() else if (role == Role.FEED) wv.loadUrl(UrlRouter.HOME) else clear()
        }
    }

    fun search(query: String) {
        load("https://m.youtube.com/results?search_query=" + android.net.Uri.encode(query.trim()))
    }

    /** Debug builds: evaluate JS in the page and log the (JSON) result in chunks under TT.Eval. */
    fun debugEval(js: String) {
        if (!BuildConfig.DEBUG) return
        webView?.evaluateJavascript(js) { result ->
            result.orEmpty().chunked(3000).forEachIndexed { i, part -> Log.i("TT.Eval", "[$i] $part") }
        }
    }

    /** @return true if the WebView navigated back. */
    fun goBack(): Boolean {
        val wv = webView ?: return false
        if (!wv.canGoBack()) return false
        wv.goBack()
        return true
    }

    fun onStart() {
        stopped = false
        suspendHandler.removeCallbacks(suspendCheck)
        suspended = false
        webView?.onResume()
        if (role == Role.PLAYER) sendSticky(BridgeCommand.PlayerBackground(false))
        film?.onStart()
        refreshSignIn()
    }

    /** Opens Google's sign-in page for YouTube; Google redirects back to m.youtube.com afterwards. */
    fun signIn() {
        load(UrlRouter.SIGN_IN)
    }

    /** Removes all cookies and web storage (= signs out) and reloads the start page. */
    fun signOut() {
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            refreshSignIn()
            load(UrlRouter.HOME)
        }
    }

    /** Re-reads the YouTube session cookies. Cheap; called after every page load / navigation. */
    fun refreshSignIn() {
        val signedIn = Account.isSignedIn(CookieManager.getInstance())
        if (signedIn != _state.value.signedIn) {
            Log.i(TAG, if (signedIn) "signed in" else "signed out")
            _state.update { it.copy(signedIn = signedIn) }
            // Persist the fresh session immediately instead of waiting for onStop.
            CookieManager.getInstance().flush()
        }
    }

    /** Player: keep running while the app is in the background (background playback / PiP). */
    var keepRunningInBackground = false
        set(value) { field = value; film?.keepRunningInBackground = value }

    fun onStop() {
        stopped = true
        if (role == Role.PLAYER) sendSticky(BridgeCommand.PlayerBackground(true))
        if (!keepRunningInBackground && !pipActive) webView?.onPause()
        else if (role == Role.PLAYER) suspendHandler.postDelayed(suspendCheck, SUSPEND_AFTER_MS)
        film?.onStop()
        CookieManager.getInstance().flush()
    }

    // --- battery: a paused video must not keep the page running in the background -----------------
    private var stopped = false
    private var suspended = false
    private val suspendHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val suspendCheck = object : Runnable {
        override fun run() {
            if (!stopped || suspended) return
            // During a call Chromium pauses the video and resumes it afterwards; a suspended page couldn't.
            val inCall = app.getSystemService(android.media.AudioManager::class.java)?.mode != android.media.AudioManager.MODE_NORMAL
            if (_video.value.playing || inCall) {
                suspendHandler.postDelayed(this, SUSPEND_AFTER_MS)
                return
            }
            Log.i(TAG, "[$role] paused in the background - suspending the page")
            suspended = true
            webView?.onPause()
            film?.webView?.onPause()
        }
    }

    private fun wake() {
        Log.i(TAG, "[$role] waking the page")
        suspended = false
        webView?.onResume()
        film?.webView?.onResume()
        suspendHandler.postDelayed(suspendCheck, SUSPEND_AFTER_MS)
    }

    /** Requests made by YouTube's service worker bypass WebViewClient; route them through the engine too. */
    private fun hookServiceWorker() {
        // The service worker client is process-wide; one hook covers both WebViews.
        if (serviceWorkerHooked || !WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)) return
        ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(object : ServiceWorkerClientCompat() {
            override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? = adblock.intercept(request)
        })
        serviceWorkerHooked = true
    }

    private fun create(): WebView {
        hookServiceWorker()
        val context: Context = contextWrapper
        return AppWebView(context).apply wv@{
            keepVisible = { keepRunningInBackground || pipActive }
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.TRANSPARENT)
            configureSettings(settings)
            // The desktop page comes up zoomed in ~5 % (video cut at the edges): pin it to 100 %.
            if (role == Role.FILM) setInitialScale((resources.displayMetrics.density * 100).toInt())

            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(this@wv, true)
            }

            webViewClient = AppWebViewClient(this@WebViewHolder)
            webChromeClient = AppChromeClient(this@WebViewHolder)

            dataRules.apply(this, FilterRules.from(this@WebViewHolder.settings.current))
            injector.install(this)
            bridge.install(this)
            // Order matters: the core bundle first, then Brave's per-host scripts.
            filters.engine?.let { adblock.install(this, it) }
        }
    }

    // REQUESTED_WITH_HEADER_ALLOW_LIST is deprecated but still the only way to drop the header (needed for M2 login).
    @Suppress("DEPRECATION")
    private fun configureSettings(s: WebSettings) {
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportMultipleWindows(false)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.userAgentString = if (role == Role.FILM) UserAgent.desktop(app) else UserAgent.build(app)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            // YouTube has its own dark theme; it follows prefers-color-scheme (driven by the app theme).
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, false)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            // Don't send X-Requested-With: <package> - Google uses it to detect embedded WebViews.
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, emptySet())
        }
    }

    // --- callbacks from clients -------------------------------------------------------------

    internal fun onPageStarted(view: WebView, url: String) {
        adblock.pageUrl = url
        bridge.reset()
        _state.update { it.copy(url = url, bridgeReady = false) }
        injector.injectFallback(view)
    }

    internal fun onPageFinished(url: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, "page finished: $url")
        refreshSignIn()
    }

    internal fun onHistoryChanged(view: WebView, url: String) {
        _state.update { it.copy(url = url, canGoBack = view.canGoBack()) }
        enforceRole(url)
    }

    internal fun onProgress(progress: Int) {
        _state.update { it.copy(progress = progress) }
    }

    internal fun onTitle(title: String) {
        _state.update { it.copy(title = title) }
    }

    /** Renderer died (OOM or crash). Drop the WebView and let the UI create a fresh one. */
    internal fun onRenderProcessGone(view: WebView) {
        Log.e(TAG, "WebView renderer gone - recreating")
        val lastUrl = view.url
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
        if (webView === view) webView = null
        bridge.reset()
        adblock.reset()
        dataRules.reset()
        _state.update { WebState(url = lastUrl.orEmpty(), generation = it.generation + 1) }
        pendingUrl = lastUrl
    }

    private var pendingUrl: String? = null

    /** URL to restore after a renderer crash, consumed once. */
    fun consumePendingUrl(): String = (pendingUrl ?: UrlRouter.HOME).also { pendingUrl = null }

    private fun onBridgeMessage(msg: BridgeMessage) {
        when (msg) {
            is BridgeMessage.Session -> onSession(msg)
            is BridgeMessage.Avatar -> _state.update { it.copy(avatarUrl = msg.url) }
            is BridgeMessage.Ready -> {
                Log.i(Bridge.TAG, "ready v${msg.version} @ ${msg.url}")
                _state.update { it.copy(bridgeReady = true) }
                pingSentAt = System.currentTimeMillis()
                bridge.send(BridgeCommand.Ping(pingSentAt))
                if (userCss.isNotEmpty()) bridge.send(BridgeCommand.UserCss(userCss))
                sticky.values.forEach(bridge::send)
                if (role == Role.PLAYER) {
                    bridge.send(BridgeCommand.PlayerMini(miniMode))
                    if (_filmVideoId.value != null) bridge.send(BridgeCommand.FilmMode(true))
                    if (fullscreenMode) bridge.send(BridgeCommand.PlayerFullscreen(true))
                }
            }
            is BridgeMessage.Pong -> {
                val rtt = System.currentTimeMillis() - msg.nonce
                Log.i(Bridge.TAG, "pong after ${rtt}ms")
                _state.update { it.copy(bridgePingMs = rtt) }
            }
            is BridgeMessage.CosmeticClassIds -> {
                val selectors = adblock.classIdSelectors(msg.host, msg.classes, msg.ids)
                if (selectors.isNotEmpty()) {
                    if (BuildConfig.DEBUG) Log.d(TAG, "generic hide: ${selectors.size} selectors for ${msg.classes.size} classes/${msg.ids.size} ids")
                    bridge.send(BridgeCommand.CosmeticHide(selectors))
                }
            }
            BridgeMessage.AdSkipped -> {
                val n = adblock.skippedAds.incrementAndGet()
                Log.w(TAG, "[$role] fallback skipped a video ad (#$n) on ${_state.value.url}")
            }
            is BridgeMessage.Navigation -> {
                adblock.pageUrl = msg.url
                Log.i(Bridge.TAG, "[$role] navigation ${msg.url} | ${msg.title}")
                _state.update { it.copy(url = msg.url, title = msg.title, canGoBack = webView?.canGoBack() ?: false) }
                refreshSignIn()
                _filmVideoId.value?.let { id -> if (!msg.url.contains("v=$id")) stopFilm() }
                enforceRole(msg.url)
                pendingComment?.takeIf { msg.url.contains("v=${it.videoId}") }?.let { send(it); pendingComment = null }
            }
            is BridgeMessage.Fullscreen -> onFullscreen(msg.on)
            is BridgeMessage.Share -> share(msg.url, msg.title)
            is BridgeMessage.VideoIds -> onVideoIds(msg.ids)
            is BridgeMessage.SponsorSkipped -> {
                Log.i(TAG, "SponsorBlock skipped ${msg.category} (${msg.seconds.toInt()} s)")
                _sponsorPrompt.value = null
                if (settings.current.sponsorToast) {
                    android.widget.Toast.makeText(app, app.getString(com.moddingforge.yourtube.R.string.sponsor_skipped, sponsorLabel(msg.category)), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            is BridgeMessage.SponsorPrompt -> _sponsorPrompt.value = msg.takeIf { it.category.isNotEmpty() }
            is BridgeMessage.PlayerControls -> _controlsVisible.value = msg.visible
            is BridgeMessage.PlayerBox -> _playerBox.value = msg
            is BridgeMessage.PlayerMenu -> {
                Log.d(Bridge.TAG, "player menu open=${msg.open}")
                _menuOpen.value = msg.open
            }
            BridgeMessage.OpenSettings -> onOpenSettings()
            is BridgeMessage.OpenVideo -> onOpenVideo(msg.url)
            is BridgeMessage.OpenInFeed -> onOpenInFeed(msg.url)
            is BridgeMessage.VideoStateMsg -> {
                val s = VideoState(
                    videoId = msg.videoId, title = msg.title, channel = msg.channel,
                    playing = msg.playing, position = msg.position, duration = msg.duration, qualities = msg.qualities,
                )
                when {
                    role == Role.FILM -> { _video.value = s; onFilmVideoState(s) }
                    _filmVideoId.value != null -> {
                        // The page itself has no video now; keep its title/channel, playback from the film.
                        if (s.videoId != _filmVideoId.value && s.videoId.isNotEmpty()) stopFilm()
                        pageVideo = s
                        if (_filmVideoId.value == null) _video.value = s else film?.video?.value?.let(::mergeFilmState)
                    }
                    else -> { pageVideo = s; _video.value = s }
                }
            }
            is BridgeMessage.FilmNeeded -> if (role == Role.PLAYER && msg.videoId.isNotEmpty()) startFilm(msg.videoId)
            is BridgeMessage.Log -> Log.println(
                when (msg.level) { "error" -> Log.ERROR; "warn" -> Log.WARN; "debug" -> Log.DEBUG; else -> Log.INFO },
                "TT.JS", msg.message,
            )
        }
    }

    companion object {
        private const val TAG = "TT.WebView"
        private const val ENGINE_WAIT_MS = 3_000L
        /** Grace time for a paused video in the background before its page is suspended. */
        private const val SUSPEND_AFTER_MS = 60_000L
        private var serviceWorkerHooked = false

        /** SponsorBlock categories -> localized labels (also used by the settings screen). */
        val SPONSOR_LABELS = mapOf(
            "sponsor" to com.moddingforge.yourtube.R.string.sb_sponsor,
            "selfpromo" to com.moddingforge.yourtube.R.string.sb_selfpromo,
            "interaction" to com.moddingforge.yourtube.R.string.sb_interaction,
            "intro" to com.moddingforge.yourtube.R.string.sb_intro,
            "outro" to com.moddingforge.yourtube.R.string.sb_outro,
            "preview" to com.moddingforge.yourtube.R.string.sb_preview,
            "music_offtopic" to com.moddingforge.yourtube.R.string.sb_music_offtopic,
            "filler" to com.moddingforge.yourtube.R.string.sb_filler,
        )
    }
}

/** Sign-in state derived from Google's session cookies on youtube.com. */
object Account {
    private const val COOKIE_URL = "https://www.youtube.com"
    // SAPISID / __Secure-3PAPISID only exist for a signed-in Google session.
    private val sessionCookie = Regex("""(^|;\s*)(SAPISID|__Secure-3PAPISID)=""")

    fun isSignedIn(cookies: CookieManager): Boolean =
        cookies.getCookie(COOKIE_URL)?.let { sessionCookie.containsMatchIn(it) } ?: false
}

/** Default WebView UA without the "; wv" and "Version/4.0" markers, so it looks like Chrome Mobile. */
object UserAgent {
    /** Desktop Chrome: www.youtube.com serves films (Widevine) that it refuses to mobile browsers. */
    fun desktop(context: Context): String {
        val chrome = Regex("""Chrome/(\d+)""").find(WebSettings.getDefaultUserAgent(context))?.groupValues?.get(1) ?: "131"
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome.0.0.0 Safari/537.36"
    }

    private val versionToken = Regex("""Version/\d+(\.\d+)*\s""")

    fun build(context: Context): String =
        WebSettings.getDefaultUserAgent(context)
            .replace("; wv)", ")")
            .replace(versionToken, "")
}
