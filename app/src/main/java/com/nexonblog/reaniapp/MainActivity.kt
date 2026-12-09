package com.nexonblog.reaniapp

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TARGET_URL = "https://reanime.cz/"
        private const val PREFS_NAME = "reaniapp_prefs"
        private const val KEY_GEMINI_API = "gemini_api_key"
        private const val KEY_AUTO_HIDE_ENABLED = "auto_hide_enabled"
        private const val KEY_AUTO_HIDE_SEC = "auto_hide_sec"
        private const val DEFAULT_SUBTITLE_BOTTOM_MARGIN_DP = 76
    }

    private val adBlocker = AdBlocker()
    private val subtitleEngine = SubtitleEngine()
    private val geminiTranslator = GeminiTranslator()

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var aiSubtitleJob: Job? = null
    private var webSearchTranslateJob: Job? = null

    private var autoHideEnabled: Boolean = true
    private var autoHideSeconds: Int = 5
    private var hasPositionedForActiveSubtitle: Boolean = false

    private lateinit var mainWebView: WebView
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var subtitleOverlayText: TextView
    private lateinit var btnExpandPanel: ImageButton

    private lateinit var bottomControlPanel: LinearLayout
    private lateinit var btnTab1Subtitle: Button
    private lateinit var btnTab2Sync: Button
    private lateinit var btnTab3Api: Button
    private lateinit var btnClosePanel: Button

    private lateinit var tab1Content: LinearLayout
    private lateinit var btnPickLocalSubtitle: Button
    private lateinit var btnAnissiaPopup: Button
    private lateinit var btnTranslateKorean: Button
    private lateinit var btnSubtitleOff: Button
    private lateinit var progressBox: LinearLayout
    private lateinit var translateProgressBar: ProgressBar
    private lateinit var translateProgressText: TextView
    private lateinit var tvSubtitleStatus: TextView

    private lateinit var tab2Content: View
    private lateinit var tvResetSyncLabel: TextView
    private lateinit var btnSyncMinus100: Button
    private lateinit var btnSyncPlus100: Button
    private lateinit var btnSyncMinus1000: Button
    private lateinit var btnSyncPlus1000: Button
    private lateinit var tvResetFontSizeLabel: TextView
    private lateinit var btnFontSmaller: Button
    private lateinit var btnFontBigger: Button
    private lateinit var tvResetFontPosLabel: TextView
    private lateinit var btnPosUp: Button
    private lateinit var btnPosDown: Button
    private lateinit var tvSyncInfo: TextView

    private lateinit var tab3Content: LinearLayout
    private lateinit var etGeminiApiKey: EditText
    private lateinit var btnSaveApiKey: Button
    private lateinit var btnToggleAutoHide: Button
    private lateinit var btnAutoHideMinus: Button
    private lateinit var tvAutoHideSec: TextView
    private lateinit var btnAutoHidePlus: Button

    private lateinit var anissiaPopupContainer: LinearLayout
    private lateinit var tvAnissiaTitle: TextView
    private lateinit var anissiaWebView: WebView

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var activeCues: List<SubtitleEngine.Cue> = emptyList()
    private var currentSubtitleTitle: String = ""
    private var lastKnownPlaybackMs: Long = 0L

    private val tickHandler = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            updateSubtitleOverlay()
            tickHandler.postDelayed(this, 200L)
        }
    }

    private val autoHideRunnable = Runnable {
        if (autoHideEnabled && bottomControlPanel.visibility == View.VISIBLE) {
            closeBottomPanel()
        }
    }

    private val pickSubtitleLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri ?: return@registerForActivityResult
            loadSubtitleFromUriInMemory(uri)
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSystemBarsKeepHomeBack()
        setContentView(R.layout.activity_main)

        bindViews()
        loadSavedPrefs()
        subtitleEngine.adjustBottomMargin(
            DEFAULT_SUBTITLE_BOTTOM_MARGIN_DP - subtitleEngine.settings.bottomMarginDp
        )
        setupMainWebView()
        setupAnissiaWebView()
        setupControls()
        setupBackHandler()
        applyDisplaySettingsToUi()
        updateAutoHideUi()
        setExpandButtonFullscreenSize(isFullscreen = false)

        tvSubtitleStatus.text = "접속 중: $TARGET_URL"
        mainWebView.loadUrl(TARGET_URL)
        tickHandler.post(tickRunnable)
    }

    private fun configureSystemBarsKeepHomeBack() {
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.show(WindowInsetsCompat.Type.navigationBars())
        controller.hide(WindowInsetsCompat.Type.statusBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun setExpandButtonFullscreenSize(isFullscreen: Boolean) {
        val sizeDp = if (isFullscreen) 42 else 60
        val marginBottomDp = if (isFullscreen) 56 else 80
        val sizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            sizeDp.toFloat(),
            resources.displayMetrics
        ).toInt()
        val marginBottomPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            marginBottomDp.toFloat(),
            resources.displayMetrics
        ).toInt()
        val params = btnExpandPanel.layoutParams as FrameLayout.LayoutParams
        params.width = sizePx
        params.height = sizePx
        params.bottomMargin = marginBottomPx
        btnExpandPanel.layoutParams = params
    }

    private fun bindViews() {
        mainWebView = findViewById(R.id.mainWebView)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        subtitleOverlayText = findViewById(R.id.subtitleOverlayText)
        btnExpandPanel = findViewById(R.id.btnExpandPanel)
        btnExpandPanel.setColorFilter(Color.WHITE)

        bottomControlPanel = findViewById(R.id.bottomControlPanel)
        btnTab1Subtitle = findViewById(R.id.btnTab1Subtitle)
        btnTab2Sync = findViewById(R.id.btnTab2Sync)
        btnTab3Api = findViewById(R.id.btnTab3Api)
        btnClosePanel = findViewById(R.id.btnClosePanel)

        tab1Content = findViewById(R.id.tab1Content)
        btnPickLocalSubtitle = findViewById(R.id.btnPickLocalSubtitle)
        btnAnissiaPopup = findViewById(R.id.btnAnissiaPopup)
        btnTranslateKorean = findViewById(R.id.btnTranslateKorean)
        btnSubtitleOff = findViewById(R.id.btnSubtitleOff)
        progressBox = findViewById(R.id.progressBox)
        translateProgressBar = findViewById(R.id.translateProgressBar)
        translateProgressText = findViewById(R.id.translateProgressText)
        tvSubtitleStatus = findViewById(R.id.tvSubtitleStatus)

        tab2Content = findViewById(R.id.tab2Content)
        tvResetSyncLabel = findViewById(R.id.tvResetSyncLabel)
        btnSyncMinus100 = findViewById(R.id.btnSyncMinus100)
        btnSyncPlus100 = findViewById(R.id.btnSyncPlus100)
        btnSyncMinus1000 = findViewById(R.id.btnSyncMinus1000)
        btnSyncPlus1000 = findViewById(R.id.btnSyncPlus1000)
        tvResetFontSizeLabel = findViewById(R.id.tvResetFontSizeLabel)
        btnFontSmaller = findViewById(R.id.btnFontSmaller)
        btnFontBigger = findViewById(R.id.btnFontBigger)
        tvResetFontPosLabel = findViewById(R.id.tvResetFontPosLabel)
        btnPosUp = findViewById(R.id.btnPosUp)
        btnPosDown = findViewById(R.id.btnPosDown)
        tvSyncInfo = findViewById(R.id.tvSyncInfo)

        tab3Content = findViewById(R.id.tab3Content)
        etGeminiApiKey = findViewById(R.id.etGeminiApiKey)
        btnSaveApiKey = findViewById(R.id.btnSaveApiKey)
        btnToggleAutoHide = findViewById(R.id.btnToggleAutoHide)
        btnAutoHideMinus = findViewById(R.id.btnAutoHideMinus)
        tvAutoHideSec = findViewById(R.id.tvAutoHideSec)
        btnAutoHidePlus = findViewById(R.id.btnAutoHidePlus)

        anissiaPopupContainer = findViewById(R.id.anissiaPopupContainer)
        tvAnissiaTitle = findViewById(R.id.tvAnissiaTitle)
        anissiaWebView = findViewById(R.id.anissiaWebView)
    }

    private fun cancelAutoHideTimer() {
        tickHandler.removeCallbacks(autoHideRunnable)
    }

    private fun resetAutoHideTimer() {
        cancelAutoHideTimer()
        if (autoHideEnabled && bottomControlPanel.visibility == View.VISIBLE) {
            tickHandler.postDelayed(autoHideRunnable, autoHideSeconds * 1000L)
        }
    }

    private fun updateAutoHideUi() {
        btnToggleAutoHide.text = if (autoHideEnabled) "자동꺼짐: ON" else "자동꺼짐: OFF"
        btnToggleAutoHide.setBackgroundColor(
            if (autoHideEnabled) Color.parseColor("#2E7D32") else Color.parseColor("#2A2A36")
        )
        tvAutoHideSec.text = "${autoHideSeconds}초 (3~10s)"
    }

    private fun saveAutoHidePrefs() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_HIDE_ENABLED, autoHideEnabled)
            .putInt(KEY_AUTO_HIDE_SEC, autoHideSeconds)
            .apply()
    }

    private fun closeBottomPanel() {
        cancelAutoHideTimer()
        bottomControlPanel.visibility = View.GONE
        btnExpandPanel.visibility = View.VISIBLE
    }

    private fun openBottomPanel(tabIndex: Int = 1) {
        btnExpandPanel.visibility = View.GONE
        bottomControlPanel.visibility = View.VISIBLE
        selectTab(tabIndex)
        ensureOverlayAboveFullscreen()
        resetAutoHideTimer()
    }

    private fun selectTab(tabIndex: Int) {
        tab1Content.visibility = if (tabIndex == 1) View.VISIBLE else View.GONE
        tab2Content.visibility = if (tabIndex == 2) View.VISIBLE else View.GONE
        tab3Content.visibility = if (tabIndex == 3) View.VISIBLE else View.GONE

        val activeColor = Color.parseColor("#2E7D32")
        val inactiveColor = Color.parseColor("#2A2A36")

        btnTab1Subtitle.setBackgroundColor(if (tabIndex == 1) activeColor else inactiveColor)
        btnTab2Sync.setBackgroundColor(if (tabIndex == 2) activeColor else inactiveColor)
        btnTab3Api.setBackgroundColor(if (tabIndex == 3) activeColor else inactiveColor)
        btnClosePanel.setBackgroundColor(inactiveColor)
        resetAutoHideTimer()
    }

    private fun loadSavedPrefs() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedKey = prefs.getString(KEY_GEMINI_API, "").orEmpty()
        etGeminiApiKey.setText(savedKey)
        autoHideEnabled = prefs.getBoolean(KEY_AUTO_HIDE_ENABLED, true)
        autoHideSeconds = prefs.getInt(KEY_AUTO_HIDE_SEC, 5).coerceIn(3, 10)
    }

    private fun saveApiKey() {
        val key = etGeminiApiKey.text.toString().trim()
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GEMINI_API, key)
            .apply()
        Toast.makeText(
            this,
            if (key.isEmpty()) "API 코드가 비어 있습니다." else "API 코드가 저장되었습니다.",
            Toast.LENGTH_SHORT
        ).show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureCommonWebSettings(webView: WebView, supportMultipleWindows: Boolean) {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(supportMultipleWindows)
            javaScriptCanOpenWindowsAutomatically = supportMultipleWindows
            loadWithOverviewMode = true
            useWideViewPort = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString =
                "Mozilla/5.0 (Linux; Android 15; SM-S938N) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        }
    }

    @SuppressLint("JavascriptInterface")
    private fun setupMainWebView() {
        configureCommonWebSettings(mainWebView, supportMultipleWindows = true)
        mainWebView.setBackgroundColor(Color.WHITE)
        mainWebView.addJavascriptInterface(KoreanWebSearchBridge(), "ReaniBridge")

        mainWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                if (adBlocker.isBlockedUrl(url)) return true
                if (AnissiaClient.isAnissiaUrl(url)) {
                    openAnissiaPopup(url)
                    return true
                }
                if (adBlocker.isPopupRedirect(url, view?.url)) return true
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (request != null && adBlocker.isBlockedRequest(request)) {
                    return WebResourceResponse("text/plain", "utf-8", "".byteInputStream())
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectKoreanSearchWatcher(view)
                if (activeCues.isNotEmpty() && subtitleEngine.settings.enabled) {
                    hideEmbeddedPlayerSubtitles(view)
                }
                if (activeCues.isEmpty()) {
                    tvSubtitleStatus.text = "로드 완료: ${view?.title ?: url.orEmpty()}"
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    tvSubtitleStatus.text = "접속 오류 (${error?.errorCode}): ${error?.description ?: ""}"
                }
            }
        }

        mainWebView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val tempView = WebView(this@MainActivity)
                tempView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        v: WebView?,
                        req: WebResourceRequest?
                    ): Boolean {
                        val target = req?.url?.toString()
                        if (!adBlocker.isPopupRedirect(target, mainWebView.url)) {
                            if (AnissiaClient.isAnissiaUrl(target) && target != null) {
                                openAnissiaPopup(target)
                            } else if (!target.isNullOrBlank() && !adBlocker.isBlockedUrl(target)) {
                                mainWebView.loadUrl(target)
                            }
                        }
                        v?.destroy()
                        return true
                    }
                }
                transport.webView = tempView
                resultMsg.sendToTarget()
                return true
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.removeAllViews()
                fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                fullscreenContainer.visibility = View.VISIBLE
                mainWebView.visibility = View.GONE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                setExpandButtonFullscreenSize(isFullscreen = true)
                if (activeCues.isNotEmpty() && subtitleEngine.settings.enabled) {
                    hideEmbeddedPlayerSubtitles(findVideoWebView(customView) ?: mainWebView)
                }
                ensureOverlayAboveFullscreen()
            }

            override fun onHideCustomView() {
                fullscreenContainer.removeAllViews()
                fullscreenContainer.visibility = View.GONE
                mainWebView.visibility = View.VISIBLE
                customView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                setExpandButtonFullscreenSize(isFullscreen = false)
                ensureOverlayAboveFullscreen()
            }
        }

        mainWebView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (!adBlocker.isBlockedUrl(url) &&
                AnissiaClient.isSubtitleDownloadUrl(url, mimeType, contentDisposition)
            ) {
                downloadAndApplySubtitleInMemory(url, contentDisposition)
            }
        }
    }

    private fun hideEmbeddedPlayerSubtitles(webView: WebView?) {
        webView ?: return
        val js = """
            (function() {
                if (!document.getElementById('__reani_hide_sub_style')) {
                    var style = document.createElement('style');
                    style.id = '__reani_hide_sub_style';
                    style.textContent = `
                        video::cue {
                            color: transparent !important;
                            background: transparent !important;
                            opacity: 0 !important;
                            visibility: hidden !important;
                        }
                        track,
                        [class*="subtitle" i],
                        [class*="caption" i],
                        .vjs-text-track-display,
                        .plyr__captions,
                        .jw-captions,
                        .dplayer-subtitle {
                            display: none !important;
                            opacity: 0 !important;
                            visibility: hidden !important;
                        }
                    `;
                    (document.head || document.documentElement).appendChild(style);
                }
                document.querySelectorAll('track').forEach(function(t) {
                    t.mode = 'disabled';
                    if (t.track) {
                        t.track.mode = 'disabled';
                    }
                });
                document.querySelectorAll('video').forEach(function(v) {
                    if (!v.textTracks) return;
                    for (var i = 0; i < v.textTracks.length; i++) {
                        v.textTracks[i].mode = 'disabled';
                    }
                });
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun positionSubtitleAtVideoCaptionSlot() {
        subtitleEngine.adjustBottomMargin(
            DEFAULT_SUBTITLE_BOTTOM_MARGIN_DP - subtitleEngine.settings.bottomMarginDp
        )
        applyDisplaySettingsToUi()
    }

    private fun injectKoreanSearchWatcher(webView: WebView?) {
        webView ?: return
        val js = """
            (function() {
                if (window.__reaniKoSearchBound) return;
                window.__reaniKoSearchBound = true;
                var debounceTimer = null;
                var lastSent = '';

                function findSearchInput() {
                    var inputs = Array.from(document.querySelectorAll('input'));
                    return inputs.find(function(el) {
                        var ph = (el.getAttribute('placeholder') || '').toLowerCase();
                        var tp = (el.getAttribute('type') || '').toLowerCase();
                        var nm = (el.getAttribute('name') || '').toLowerCase();
                        return tp === 'search' || ph.includes('search') || ph.includes('type to search') || ph.includes('anime') || nm.includes('search');
                    }) || null;
                }

                function hasKorean(str) {
                    return /[\uAC00-\uD7A3]/.test(str || '');
                }

                function hasIncompleteJamo(str) {
                    return /[\u3131-\u318E]/.test(str || '');
                }

                function scheduleTranslate(inp) {
                    if (!inp) return;
                    var val = (inp.value || '').trim();
                    if (debounceTimer) clearTimeout(debounceTimer);
                    if (!hasKorean(val) || hasIncompleteJamo(val) || val.length < 2) return;
                    if (val === lastSent) return;

                    debounceTimer = setTimeout(function() {
                        var latest = (inp.value || '').trim();
                        if (hasKorean(latest) && !hasIncompleteJamo(latest) && latest.length >= 2 && latest !== lastSent) {
                            lastSent = latest;
                            if (window.ReaniBridge && window.ReaniBridge.onKoreanSearchInput) {
                                window.ReaniBridge.onKoreanSearchInput(latest);
                            }
                        }
                    }, 450);
                }

                document.addEventListener('input', function(ev) {
                    var inp = findSearchInput();
                    if (inp && ev.target === inp) scheduleTranslate(inp);
                }, true);

                document.addEventListener('compositionend', function(ev) {
                    var inp = findSearchInput();
                    if (inp && ev.target === inp) scheduleTranslate(inp);
                }, true);

                window.__reaniApplyTranslatedQuery = function(enTitle) {
                    var inp = findSearchInput();
                    if (!inp || !enTitle) return;
                    inp.focus();
                    var prevVal = inp.value;
                    var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
                    if (setter && setter.set) {
                        setter.set.call(inp, enTitle);
                    } else {
                        inp.value = enTitle;
                    }
                    if (inp._valueTracker) {
                        inp._valueTracker.setValue(prevVal);
                    }
                    lastSent = enTitle;
                    inp.dispatchEvent(new Event('input', { bubbles: true }));
                    inp.dispatchEvent(new Event('change', { bubbles: true }));

                    setTimeout(function() {
                        var buttons = Array.from(document.querySelectorAll('button, input[type="submit"]'));
                        var applyBtn = buttons.find(function(b) {
                            var t = (b.innerText || b.value || '').trim().toLowerCase();
                            return t === 'apply' || t === 'search';
                        });
                        if (applyBtn) {
                            applyBtn.click();
                        } else {
                            inp.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                            inp.dispatchEvent(new KeyboardEvent('keypress', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                            inp.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                        }
                    }, 120);
                };
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun applyEnglishSearchOnWebView(koQuery: String, enTitle: String) {
        val escapedEn = JSONArray(listOf(enTitle)).getString(0)
        val js = "if(window.__reaniApplyTranslatedQuery){window.__reaniApplyTranslatedQuery(\"$escapedEn\");}"
        mainWebView.evaluateJavascript(js, null)
        tvSubtitleStatus.text = "한글->영문 검색: $koQuery -> $enTitle"
    }

    private inner class KoreanWebSearchBridge {
        @JavascriptInterface
        fun onKoreanSearchInput(koQuery: String) {
            val trimmed = koQuery.trim()
            if (trimmed.length < 2) return
            webSearchTranslateJob?.cancel()
            webSearchTranslateJob = uiScope.launch {
                val enTitle: String = withContext(Dispatchers.IO) {
                    AnissiaClient.resolveEnglishTitleForSiteSync(trimmed)
                }
                if (enTitle.isNotBlank() && enTitle != trimmed && !AnissiaClient.hasKorean(enTitle)) {
                    applyEnglishSearchOnWebView(trimmed, enTitle)
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupAnissiaWebView() {
        configureCommonWebSettings(anissiaWebView, supportMultipleWindows = true)
        anissiaWebView.setBackgroundColor(Color.WHITE)

        anissiaWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                if (adBlocker.isBlockedUrl(url)) return true
                if (AnissiaClient.isSubtitleDownloadUrl(url, null, null)) {
                    downloadAndApplySubtitleInMemory(url, null, closePopupAfterLoad = true)
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (request != null && adBlocker.isBlockedRequest(request)) {
                    return WebResourceResponse("text/plain", "utf-8", "".byteInputStream())
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val title = view?.title
                if (!title.isNullOrBlank()) {
                    tvAnissiaTitle.text = "$title (뒤로가기로 닫기)"
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    tvAnissiaTitle.text = "애니시아 오류 (${error?.errorCode}) - 뒤로가기로 닫기"
                }
            }
        }

        anissiaWebView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                transport.webView = anissiaWebView
                resultMsg.sendToTarget()
                return true
            }
        }

        anissiaWebView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (AnissiaClient.isSubtitleDownloadUrl(url, mimeType, contentDisposition)) {
                downloadAndApplySubtitleInMemory(url, contentDisposition, closePopupAfterLoad = true)
            }
        }
    }

    private fun ensureOverlayAboveFullscreen() {
        val root = findViewById<FrameLayout>(R.id.rootContainer)
        root.bringChildToFront(subtitleOverlayText)
        root.bringChildToFront(bottomControlPanel)
        root.bringChildToFront(btnExpandPanel)
        root.bringChildToFront(anissiaPopupContainer)
    }

    private fun disableSubtitleOnly() {
        subtitleEngine.setEnabled(false)
        subtitleOverlayText.visibility = View.GONE
        tvSubtitleStatus.text = "자막 상태: 꺼짐 (파일 유지)"
        Toast.makeText(this, "자막 표시를 껐습니다.", Toast.LENGTH_SHORT).show()
    }

    private fun setupControls() {
        btnExpandPanel.setOnClickListener { openBottomPanel(1) }
        btnClosePanel.setOnClickListener { closeBottomPanel() }

        btnTab1Subtitle.setOnClickListener { selectTab(1) }
        btnTab2Sync.setOnClickListener { selectTab(2) }
        btnTab3Api.setOnClickListener { selectTab(3) }

        btnPickLocalSubtitle.setOnClickListener {
            resetAutoHideTimer()
            pickSubtitleLauncher.launch(arrayOf("*/*"))
        }
        btnAnissiaPopup.setOnClickListener {
            closeBottomPanel()
            tvAnissiaTitle.text = "애니시아 (뒤로가기로 닫기)"
            openAnissiaPopup(AnissiaClient.BASE_URL)
        }
        btnTranslateKorean.setOnClickListener {
            resetAutoHideTimer()
            startHiddenSubtitleOrJimakuAiTranslate()
        }
        btnSubtitleOff.setOnClickListener {
            resetAutoHideTimer()
            disableSubtitleOnly()
        }

        tvResetSyncLabel.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustSync(-subtitleEngine.settings.syncOffsetMs)
            applyDisplaySettingsToUi()
            Toast.makeText(this, "싱크 기본값 (+0.0s)", Toast.LENGTH_SHORT).show()
        }
        tvResetFontSizeLabel.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustFontSize(18f - subtitleEngine.settings.fontSizeSp)
            applyDisplaySettingsToUi()
            Toast.makeText(this, "글자크기 기본값 (18sp)", Toast.LENGTH_SHORT).show()
        }
        tvResetFontPosLabel.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustBottomMargin(
                DEFAULT_SUBTITLE_BOTTOM_MARGIN_DP - subtitleEngine.settings.bottomMarginDp
            )
            applyDisplaySettingsToUi()
            Toast.makeText(
                this,
                "글자위치 기본값 (${DEFAULT_SUBTITLE_BOTTOM_MARGIN_DP}dp)",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnSyncMinus100.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustSync(-100L)
            applyDisplaySettingsToUi()
        }
        btnSyncPlus100.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustSync(+100L)
            applyDisplaySettingsToUi()
        }
        btnSyncMinus1000.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustSync(-1000L)
            applyDisplaySettingsToUi()
        }
        btnSyncPlus1000.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustSync(+1000L)
            applyDisplaySettingsToUi()
        }

        btnFontSmaller.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustFontSize(-2f)
            applyDisplaySettingsToUi()
        }
        btnFontBigger.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustFontSize(+2f)
            applyDisplaySettingsToUi()
        }

        btnPosUp.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustBottomMargin(+16)
            applyDisplaySettingsToUi()
        }
        btnPosDown.setOnClickListener {
            resetAutoHideTimer()
            subtitleEngine.adjustBottomMargin(-16)
            applyDisplaySettingsToUi()
        }

        btnSaveApiKey.setOnClickListener {
            resetAutoHideTimer()
            saveApiKey()
        }
        btnToggleAutoHide.setOnClickListener {
            autoHideEnabled = !autoHideEnabled
            saveAutoHidePrefs()
            updateAutoHideUi()
            resetAutoHideTimer()
        }
        btnAutoHideMinus.setOnClickListener {
            if (autoHideSeconds > 3) {
                autoHideSeconds -= 1
                saveAutoHidePrefs()
                updateAutoHideUi()
            }
            resetAutoHideTimer()
        }
        btnAutoHidePlus.setOnClickListener {
            if (autoHideSeconds < 10) {
                autoHideSeconds += 1
                saveAutoHidePrefs()
                updateAutoHideUi()
            }
            resetAutoHideTimer()
        }
    }

    private fun startHiddenSubtitleOrJimakuAiTranslate() {
        val apiKey = etGeminiApiKey.text.toString().trim()
        val rawTitle = mainWebView.title.orEmpty()
            .replace("Re:ANIME", "", ignoreCase = true)
            .replace("Watch", "", ignoreCase = true)
            .replace("Sub", "", ignoreCase = true)
            .replace("Dub", "", ignoreCase = true)
            .replace("|", " ")
            .replace("-", " ")
            .trim()

        btnTranslateKorean.isEnabled = false
        progressBox.visibility = View.VISIBLE
        translateProgressBar.progress = 5
        translateProgressText.text = "5%"
        tvSubtitleStatus.text = "영상 자막 트랙 탐색 중..."

        aiSubtitleJob?.cancel()
        aiSubtitleJob = uiScope.launch {
            try {
                val interceptedTrack = interceptHiddenSubtitleTrack()
                var sourceLabel = "동영상 자막"
                var track: SubtitleEngine.SubtitleTrack? = interceptedTrack

                if (track == null || track.cues.isEmpty()) {
                    if (rawTitle.isBlank()) {
                        tvSubtitleStatus.text = "작품 제목을 확인할 수 없어 Jimaku 검색 불가"
                        return@launch
                    }
                    tvSubtitleStatus.text = "Jimaku 자막 검색 중: $rawTitle"
                    translateProgressBar.progress = 15
                    translateProgressText.text = "15%"

                    val jimakuResult = withContext(Dispatchers.IO) {
                        JimakuClient.fetchSubtitleBytesSync(rawTitle)
                    }
                    if (jimakuResult != null) {
                        sourceLabel = "Jimaku:${jimakuResult.fileName}"
                        track = withContext(Dispatchers.IO) {
                            subtitleEngine.parseBytesInMemory(jimakuResult.bytes, jimakuResult.fileName)
                        }
                    }
                }

                if (track == null || track.cues.isEmpty()) {
                    tvSubtitleStatus.text = "자막을 찾지 못했습니다 (직접 자막업로드 이용 가능)"
                    Toast.makeText(
                        this@MainActivity,
                        "영상 트랙 및 Jimaku에서 자막을 찾지 못했습니다.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                if (apiKey.isEmpty()) {
                    applySubtitleTrack("$sourceLabel (원문)", track.cues)
                    Toast.makeText(
                        this@MainActivity,
                        "3.API 탭에 키를 저장하면 AI 한국어 번역이 실행됩니다.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                tvSubtitleStatus.text = "$sourceLabel -> AI 한국어 번역 중..."
                val translatedCues = geminiTranslator.translateCuesToKorean(
                    apiKey = apiKey,
                    cues = track.cues,
                    batchSize = 20
                ) { percent, statusMsg ->
                    translateProgressBar.progress = percent.coerceIn(0, 100)
                    translateProgressText.text = "${percent.coerceIn(0, 100)}%"
                    tvSubtitleStatus.text = statusMsg
                }

                applySubtitleTrack("$sourceLabel (AI번역)", translatedCues)
            } catch (e: Exception) {
                tvSubtitleStatus.text = "AI 번역 오류: ${e.message ?: "실패"}"
                Toast.makeText(
                    this@MainActivity,
                    "AI 번역 중 오류: ${e.message ?: "실패"}",
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                btnTranslateKorean.isEnabled = true
                progressBox.visibility = View.GONE
            }
        }
    }

    private suspend fun interceptHiddenSubtitleTrack(): SubtitleEngine.SubtitleTrack? {
        val targetWebView = findVideoWebView(customView) ?: mainWebView
        val js = """
            (function() {
                var urls = [];
                var inlineCues = [];
                document.querySelectorAll('track').forEach(function(t) {
                    if (t.src) urls.push(t.src);
                    if (t.track && t.track.cues) {
                        for (var i = 0; i < t.track.cues.length; i++) {
                            var c = t.track.cues[i];
                            inlineCues.push({
                                startMs: Math.floor((c.startTime || 0) * 1000),
                                endMs: Math.floor((c.endTime || 0) * 1000),
                                text: c.text || ''
                            });
                        }
                    }
                });
                performance.getEntriesByType('resource').forEach(function(r) {
                    var n = (r.name || '').toLowerCase();
                    if (n.includes('.vtt') || n.includes('.srt') || n.includes('.ass') || n.includes('subtitle') || n.includes('caption')) {
                        urls.push(r.name);
                    }
                });
                return JSON.stringify({ urls: urls, inlineCues: inlineCues });
            })();
        """.trimIndent()

        val rawJson = evaluateJsSuspend(targetWebView, js) ?: return null
        val cleaned = rawJson.trim().removeSurrounding("\"")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")

        return withContext(Dispatchers.IO) {
            runCatching {
                val root = JSONObject(cleaned)
                val urlsArr = root.optJSONArray("urls")
                if (urlsArr != null) {
                    for (i in 0 until urlsArr.length()) {
                        val candidateUrl = urlsArr.optString(i, "").trim()
                        if (candidateUrl.startsWith("http", true)) {
                            val bytes = fetchBytesToMemory(
                                candidateUrl,
                                CookieManager.getInstance().getCookie(candidateUrl)
                            )
                            val parsed = subtitleEngine.parseBytesInMemory(bytes, candidateUrl)
                            if (parsed != null && parsed.cues.isNotEmpty()) {
                                return@runCatching parsed
                            }
                        }
                    }
                }

                val inlineArr = root.optJSONArray("inlineCues")
                if (inlineArr != null && inlineArr.length() > 0) {
                    val cueList = ArrayList<SubtitleEngine.Cue>(inlineArr.length())
                    for (i in 0 until inlineArr.length()) {
                        val item = inlineArr.optJSONObject(i) ?: continue
                        val start: Long = item.optLong("startMs", 0L)
                        val end: Long = item.optLong("endMs", start + 2000L)
                        val txt: String = item.optString("text", "").trim()
                        if (txt.isNotEmpty()) {
                            cueList.add(
                                SubtitleEngine.Cue(
                                    index = cueList.size + 1,
                                    startMs = start,
                                    endMs = end,
                                    text = txt
                                )
                            )
                        }
                    }
                    if (cueList.isNotEmpty()) {
                        val detectedLang = subtitleEngine.detectLanguage(
                            cueList.joinToString("\n") { it.text }.take(300)
                        )
                        return@runCatching SubtitleEngine.SubtitleTrack(
                            title = "inline_track.vtt",
                            language = detectedLang,
                            cues = cueList
                        )
                    }
                }
                null
            }.getOrNull()
        }
    }

    private suspend fun evaluateJsSuspend(webView: WebView, script: String): String? =
        suspendCancellableCoroutine { cont ->
            webView.post {
                webView.evaluateJavascript(script) { result ->
                    if (cont.isActive) {
                        cont.resume(result)
                    }
                }
            }
        }

    private fun openAnissiaPopup(url: String) {
        anissiaPopupContainer.visibility = View.VISIBLE
        ensureOverlayAboveFullscreen()
        anissiaWebView.loadUrl(url)
    }

    private fun closeAnissiaPopup() {
        anissiaPopupContainer.visibility = View.GONE
        anissiaWebView.loadUrl("about:blank")
    }

    private fun applyDisplaySettingsToUi() {
        val s = subtitleEngine.settings
        subtitleOverlayText.setTextSize(TypedValue.COMPLEX_UNIT_SP, s.fontSizeSp)
        val params = subtitleOverlayText.layoutParams as FrameLayout.LayoutParams
        val marginPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            s.bottomMarginDp.toFloat(),
            resources.displayMetrics
        ).toInt()
        params.bottomMargin = marginPx
        subtitleOverlayText.layoutParams = params

        val sec = String.format(Locale.US, "%+.1fs", s.syncOffsetMs / 1000.0)
        tvSyncInfo.text = "싱크: $sec | 크기: ${s.fontSizeSp.toInt()}sp | 위치: ${s.bottomMarginDp}dp"
    }

    private fun loadSubtitleFromUriInMemory(uri: Uri) {
        uiScope.launch {
            val result = withContext(Dispatchers.IO) {
                val displayName = contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex("_display_name")
                    if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                } ?: uri.lastPathSegment
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                displayName to subtitleEngine.parseBytesInMemory(bytes, displayName)
            }

            val name = result.first ?: "자막"
            val track = result.second
            if (track != null && track.cues.isNotEmpty()) {
                applySubtitleTrack(name, track.cues)
            } else {
                Toast.makeText(this@MainActivity, "자막을 읽을 수 없습니다.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun downloadAndApplySubtitleInMemory(
        url: String,
        contentDisposition: String?,
        closePopupAfterLoad: Boolean = false
    ) {
        tvSubtitleStatus.text = "자막 수신 중..."
        val cookieHeader = CookieManager.getInstance().getCookie(url)
        uiScope.launch {
            val pair = withContext(Dispatchers.IO) {
                val bytes = fetchBytesToMemory(url, cookieHeader)
                val fileName = extractFileName(contentDisposition, url)
                val track = AnissiaClient.parseDownloadedBytes(bytes, fileName, subtitleEngine)
                fileName to track
            }

            val fileName = pair.first
            val track = pair.second
            if (track != null && track.cues.isNotEmpty()) {
                applySubtitleTrack(fileName, track.cues)
                if (closePopupAfterLoad) {
                    closeAnissiaPopup()
                }
            } else {
                tvSubtitleStatus.text = "자막 파싱 실패 (지원: ass/srt/smi/vtt/zip)"
                Toast.makeText(
                    this@MainActivity,
                    "자막을 불러오지 못했습니다.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun fetchBytesToMemory(targetUrl: String, cookieHeader: String?): ByteArray {
        val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 25000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0")
            setRequestProperty("Referer", AnissiaClient.BASE_URL)
            if (!cookieHeader.isNullOrBlank()) {
                setRequestProperty("Cookie", cookieHeader)
            }
        }
        return try {
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var read = input.read(buf)
                while (read != -1) {
                    out.write(buf, 0, read)
                    read = input.read(buf)
                }
                out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun extractFileName(disposition: String?, url: String): String {
        if (!disposition.isNullOrBlank()) {
            val match = Regex("filename\\*?=(?:UTF-8''|\"?)([^\";]+)", RegexOption.IGNORE_CASE)
                .find(disposition)
            if (match != null) {
                return Uri.decode(match.groupValues[1].trim())
            }
        }
        return Uri.parse(url).lastPathSegment ?: "subtitle"
    }

    private fun applySubtitleTrack(
        title: String,
        cues: List<SubtitleEngine.Cue>
    ) {
        currentSubtitleTitle = title
        activeCues = cues
        subtitleEngine.setEnabled(true)
        if (!hasPositionedForActiveSubtitle) {
            positionSubtitleAtVideoCaptionSlot()
            hasPositionedForActiveSubtitle = true
        }
        hideEmbeddedPlayerSubtitles(findVideoWebView(customView) ?: mainWebView)
        tvSubtitleStatus.text = "적용됨 $title (${cues.size}줄)"
        Toast.makeText(this, "자막 적용 완료: $title", Toast.LENGTH_SHORT).show()
        updateSubtitleOverlay()
    }

    private fun updateSubtitleOverlay() {
        if (!subtitleEngine.settings.enabled || activeCues.isEmpty()) {
            subtitleOverlayText.visibility = View.GONE
            return
        }

        val targetWebView = findVideoWebView(customView) ?: mainWebView
        targetWebView.evaluateJavascript(
            "(function(){var v=document.querySelector('video');return v?Math.floor(v.currentTime*1000):-1;})()"
        ) { raw ->
            val parsedMs = raw?.trim()?.toLongOrNull()
            if (parsedMs != null && parsedMs >= 0L) {
                lastKnownPlaybackMs = parsedMs
            } else {
                lastKnownPlaybackMs += 200L
            }

            val line = subtitleEngine.getActiveCueText(activeCues, lastKnownPlaybackMs)
            if (line.isNullOrBlank()) {
                subtitleOverlayText.visibility = View.GONE
            } else {
                subtitleOverlayText.text = line
                subtitleOverlayText.visibility = View.VISIBLE
                ensureOverlayAboveFullscreen()
            }
        }
    }

    private fun findVideoWebView(view: View?): WebView? {
        if (view == null) return null
        if (view is WebView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findVideoWebView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    anissiaPopupContainer.visibility == View.VISIBLE -> {
                        if (anissiaWebView.canGoBack()) {
                            anissiaWebView.goBack()
                        } else {
                            closeAnissiaPopup()
                        }
                    }
                    customView != null -> {
                        mainWebView.webChromeClient?.onHideCustomView()
                    }
                    bottomControlPanel.visibility == View.VISIBLE -> {
                        closeBottomPanel()
                    }
                    mainWebView.canGoBack() -> {
                        mainWebView.goBack()
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        mainWebView.onResume()
        if (anissiaPopupContainer.visibility == View.VISIBLE) {
            anissiaWebView.onResume()
        }
        tickHandler.removeCallbacks(tickRunnable)
        tickHandler.post(tickRunnable)
        resetAutoHideTimer()
    }

    override fun onPause() {
        cancelAutoHideTimer()
        tickHandler.removeCallbacks(tickRunnable)
        mainWebView.onPause()
        anissiaWebView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        cancelAutoHideTimer()
        tickHandler.removeCallbacks(tickRunnable)
        aiSubtitleJob?.cancel()
        webSearchTranslateJob?.cancel()
        uiScope.cancel()
        mainWebView.destroy()
        anissiaWebView.destroy()
        super.onDestroy()
    }
}
