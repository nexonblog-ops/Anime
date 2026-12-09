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
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TARGET_URL = "https://reanime.cz/"
        private const val PREFS_NAME = "reaniapp_prefs"
        private const val KEY_GEMINI_API = "gemini_api_key"
        private const val KEY_LAST_QUERY = "last_anissia_query"
    }

    private val adBlocker = AdBlocker()
    private val subtitleEngine = SubtitleEngine()
    private val geminiTranslator = GeminiTranslator()

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var translationJob: Job? = null

    private lateinit var mainWebView: WebView
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var subtitleOverlayText: TextView
    private lateinit var btnExpandPanel: ImageButton

    private lateinit var featureLauncherCard: LinearLayout
    private lateinit var btnOpenSubtitlePage: Button
    private lateinit var btnOpenSyncPage: Button
    private lateinit var btnOpenApiPage: Button
    private lateinit var btnQuickSubtitleOff: Button
    private lateinit var btnCloseLauncher: Button

    private lateinit var pageSubtitle: LinearLayout
    private lateinit var btnSubtitlePageOff: Button
    private lateinit var btnBackFromSubtitlePage: Button
    private lateinit var etAnissiaQuery: EditText
    private lateinit var btnAnissiaPopup: Button
    private lateinit var btnExtractVideoSubtitle: Button
    private lateinit var btnPickLocalSubtitle: Button
    private lateinit var tvSubtitleStatus: TextView

    private lateinit var pageSync: LinearLayout
    private lateinit var btnBackFromSyncPage: Button
    private lateinit var btnSyncMinus1000: Button
    private lateinit var btnSyncMinus100: Button
    private lateinit var btnSyncPlus100: Button
    private lateinit var btnSyncPlus1000: Button
    private lateinit var btnFontSmaller: Button
    private lateinit var btnFontBigger: Button
    private lateinit var btnPosUp: Button
    private lateinit var btnPosDown: Button
    private lateinit var btnResetDisplay: Button
    private lateinit var tvSyncInfo: TextView

    private lateinit var pageApi: LinearLayout
    private lateinit var btnBackFromApiPage: Button
    private lateinit var etGeminiApiKey: EditText
    private lateinit var btnSaveApiKey: Button
    private lateinit var btnTranslateKorean: Button
    private lateinit var progressBox: LinearLayout
    private lateinit var translateProgressBar: ProgressBar
    private lateinit var translateProgressText: TextView
    private lateinit var tvApiStatus: TextView

    private lateinit var anissiaPopupContainer: LinearLayout
    private lateinit var tvAnissiaTitle: TextView
    private lateinit var anissiaWebView: WebView

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var activeCues: List<SubtitleEngine.Cue> = emptyList()
    private var currentSubtitleTitle: String = ""
    private var isTranslatedSubtitle: Boolean = false
    private var lastKnownPlaybackMs: Long = 0L

    private val tickHandler = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            updateSubtitleOverlay()
            tickHandler.postDelayed(this, 200L)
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
        configureCutoutAndImmersiveMode()
        setContentView(R.layout.activity_main)

        bindViews()
        loadSavedPrefs()
        setupMainWebView()
        setupAnissiaWebView()
        setupControls()
        setupBackHandler()
        applyDisplaySettingsToUi()
        setExpandButtonFullscreenSize(isFullscreen = false)

        tvSubtitleStatus.text = "페이지 접속 중: $TARGET_URL"
        mainWebView.loadUrl(TARGET_URL)
        tickHandler.post(tickRunnable)
    }

    private fun configureCutoutAndImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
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

        featureLauncherCard = findViewById(R.id.featureLauncherCard)
        btnOpenSubtitlePage = findViewById(R.id.btnOpenSubtitlePage)
        btnOpenSyncPage = findViewById(R.id.btnOpenSyncPage)
        btnOpenApiPage = findViewById(R.id.btnOpenApiPage)
        btnQuickSubtitleOff = findViewById(R.id.btnQuickSubtitleOff)
        btnCloseLauncher = findViewById(R.id.btnCloseLauncher)

        pageSubtitle = findViewById(R.id.pageSubtitle)
        btnSubtitlePageOff = findViewById(R.id.btnSubtitlePageOff)
        btnBackFromSubtitlePage = findViewById(R.id.btnBackFromSubtitlePage)
        etAnissiaQuery = findViewById(R.id.etAnissiaQuery)
        btnAnissiaPopup = findViewById(R.id.btnAnissiaPopup)
        btnExtractVideoSubtitle = findViewById(R.id.btnExtractVideoSubtitle)
        btnPickLocalSubtitle = findViewById(R.id.btnPickLocalSubtitle)
        tvSubtitleStatus = findViewById(R.id.tvSubtitleStatus)

        pageSync = findViewById(R.id.pageSync)
        btnBackFromSyncPage = findViewById(R.id.btnBackFromSyncPage)
        btnSyncMinus1000 = findViewById(R.id.btnSyncMinus1000)
        btnSyncMinus100 = findViewById(R.id.btnSyncMinus100)
        btnSyncPlus100 = findViewById(R.id.btnSyncPlus100)
        btnSyncPlus1000 = findViewById(R.id.btnSyncPlus1000)
        btnFontSmaller = findViewById(R.id.btnFontSmaller)
        btnFontBigger = findViewById(R.id.btnFontBigger)
        btnPosUp = findViewById(R.id.btnPosUp)
        btnPosDown = findViewById(R.id.btnPosDown)
        btnResetDisplay = findViewById(R.id.btnResetDisplay)
        tvSyncInfo = findViewById(R.id.tvSyncInfo)

        pageApi = findViewById(R.id.pageApi)
        btnBackFromApiPage = findViewById(R.id.btnBackFromApiPage)
        etGeminiApiKey = findViewById(R.id.etGeminiApiKey)
        btnSaveApiKey = findViewById(R.id.btnSaveApiKey)
        btnTranslateKorean = findViewById(R.id.btnTranslateKorean)
        progressBox = findViewById(R.id.progressBox)
        translateProgressBar = findViewById(R.id.translateProgressBar)
        translateProgressText = findViewById(R.id.translateProgressText)
        tvApiStatus = findViewById(R.id.tvApiStatus)

        anissiaPopupContainer = findViewById(R.id.anissiaPopupContainer)
        tvAnissiaTitle = findViewById(R.id.tvAnissiaTitle)
        anissiaWebView = findViewById(R.id.anissiaWebView)
    }

    private fun hideAllPagesAndLauncher() {
        featureLauncherCard.visibility = View.GONE
        pageSubtitle.visibility = View.GONE
        pageSync.visibility = View.GONE
        pageApi.visibility = View.GONE
        btnExpandPanel.visibility = View.VISIBLE
    }

    private fun openLauncherMenu() {
        hideAllPagesAndLauncher()
        btnExpandPanel.visibility = View.GONE
        featureLauncherCard.visibility = View.VISIBLE
    }

    private fun openFeaturePage(page: String) {
        featureLauncherCard.visibility = View.GONE
        pageSubtitle.visibility = if (page == "SUBTITLE") View.VISIBLE else View.GONE
        pageSync.visibility = if (page == "SYNC") View.VISIBLE else View.GONE
        pageApi.visibility = if (page == "API") View.VISIBLE else View.GONE
        btnExpandPanel.visibility = View.GONE
    }

    private fun loadSavedPrefs() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedKey = prefs.getString(KEY_GEMINI_API, "").orEmpty()
        val savedQuery = prefs.getString(KEY_LAST_QUERY, "").orEmpty()
        etGeminiApiKey.setText(savedKey)
        etAnissiaQuery.setText(savedQuery)
        if (savedKey.isNotBlank()) {
            tvApiStatus.text = "API 키 저장됨 (${savedKey.take(6)}...) | Gemini 3.0 -> 3.1"
        }
    }

    private fun saveApiKey() {
        val key = etGeminiApiKey.text.toString().trim()
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GEMINI_API, key)
            .apply()

        if (key.isEmpty()) {
            tvApiStatus.text = "API 키가 비어 있습니다."
            Toast.makeText(this, "Gemini API 키를 입력해 주세요.", Toast.LENGTH_SHORT).show()
        } else {
            tvApiStatus.text = "API 키 저장 완료 (${key.take(6)}...) | Gemini 3.0 -> 3.1"
            Toast.makeText(this, "Gemini API 키가 저장되었습니다.", Toast.LENGTH_SHORT).show()
        }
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

    private fun setupMainWebView() {
        configureCommonWebSettings(mainWebView, supportMultipleWindows = true)
        mainWebView.setBackgroundColor(Color.WHITE)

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
                if (activeCues.isEmpty()) {
                    tvSubtitleStatus.text = "페이지 로드 완료: ${view?.title ?: url.orEmpty()}"
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    tvSubtitleStatus.text = "접속 오류 (${error?.errorCode}): ${error?.description ?: "네트워크 확인"}"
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
        root.bringChildToFront(featureLauncherCard)
        root.bringChildToFront(pageSubtitle)
        root.bringChildToFront(pageSync)
        root.bringChildToFront(pageApi)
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
        btnExpandPanel.setOnClickListener { openLauncherMenu() }
        btnCloseLauncher.setOnClickListener { hideAllPagesAndLauncher() }

        btnOpenSubtitlePage.setOnClickListener { openFeaturePage("SUBTITLE") }
        btnOpenSyncPage.setOnClickListener { openFeaturePage("SYNC") }
        btnOpenApiPage.setOnClickListener { openFeaturePage("API") }

        btnQuickSubtitleOff.setOnClickListener {
            disableSubtitleOnly()
            hideAllPagesAndLauncher()
        }
        btnSubtitlePageOff.setOnClickListener { disableSubtitleOnly() }

        btnBackFromSubtitlePage.setOnClickListener { openLauncherMenu() }
        btnBackFromSyncPage.setOnClickListener { openLauncherMenu() }
        btnBackFromApiPage.setOnClickListener { openLauncherMenu() }

        btnAnissiaPopup.setOnClickListener {
            val rawQuery = etAnissiaQuery.text.toString().trim()
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_QUERY, rawQuery)
                .apply()

            hideAllPagesAndLauncher()
            tvSubtitleStatus.text = "검색어 확인 중..."
            uiScope.launch {
                val searchTerm = withContext(Dispatchers.IO) {
                    if (rawQuery.isBlank()) "" else AnissiaClient.resolveQueryForSearchSync(rawQuery)
                }
                if (rawQuery.isNotBlank() && !AnissiaClient.hasKorean(rawQuery)) {
                    tvSubtitleStatus.text = "영문 -> 한국어 번역 검색: $rawQuery -> $searchTerm"
                } else if (rawQuery.isNotBlank()) {
                    tvSubtitleStatus.text = "한글 검색: $searchTerm"
                }
                val searchUrl = AnissiaClient.buildSearchUrl(searchTerm)
                tvAnissiaTitle.text = if (searchTerm.isBlank()) {
                    "애니시아 (뒤로가기로 닫기)"
                } else {
                    "애니시아: $searchTerm (뒤로가기로 닫기)"
                }
                openAnissiaPopup(searchUrl)
            }
        }

        btnExtractVideoSubtitle.setOnClickListener {
            extractSubtitleFromCurrentVideo()
        }

        btnPickLocalSubtitle.setOnClickListener {
            pickSubtitleLauncher.launch(arrayOf("*/*"))
        }

        btnTranslateKorean.setOnClickListener {
            startKoreanTranslation()
        }

        btnSyncMinus1000.setOnClickListener {
            subtitleEngine.adjustSync(-1000L)
            applyDisplaySettingsToUi()
        }
        btnSyncMinus100.setOnClickListener {
            subtitleEngine.adjustSync(-100L)
            applyDisplaySettingsToUi()
        }
        btnSyncPlus100.setOnClickListener {
            subtitleEngine.adjustSync(+100L)
            applyDisplaySettingsToUi()
        }
        btnSyncPlus1000.setOnClickListener {
            subtitleEngine.adjustSync(+1000L)
            applyDisplaySettingsToUi()
        }

        btnFontSmaller.setOnClickListener {
            subtitleEngine.adjustFontSize(-2f)
            applyDisplaySettingsToUi()
        }
        btnFontBigger.setOnClickListener {
            subtitleEngine.adjustFontSize(+2f)
            applyDisplaySettingsToUi()
        }
        btnPosUp.setOnClickListener {
            subtitleEngine.adjustBottomMargin(+16)
            applyDisplaySettingsToUi()
        }
        btnPosDown.setOnClickListener {
            subtitleEngine.adjustBottomMargin(-16)
            applyDisplaySettingsToUi()
        }
        btnResetDisplay.setOnClickListener {
            subtitleEngine.resetSyncSizePosition()
            applyDisplaySettingsToUi()
            Toast.makeText(this, "싱크·크기·위치 기본값 초기화 완료", Toast.LENGTH_SHORT).show()
        }

        btnSaveApiKey.setOnClickListener {
            saveApiKey()
        }
    }

    /**
     * 현재 재생 중인 동영상/페이지에서 <track> 또는 자막 텍스트·URL을 긁어와 자막 큐로 변환합니다.
     */
    private fun extractSubtitleFromCurrentVideo() {
        tvSubtitleStatus.text = "동영상 내 자막 추출 중..."
        val targetWebView = findVideoWebView(customView) ?: mainWebView

        val jsExtract = """
            (function() {
                var result = { cues: [], urls: [] };
                var videos = Array.from(document.querySelectorAll('video'));
                videos.forEach(function(v) {
                    if (v.textTracks) {
                        for (var i = 0; i < v.textTracks.length; i++) {
                            var tr = v.textTracks[i];
                            try { tr.mode = 'hidden'; } catch(e) {}
                            if (tr.cues) {
                                for (var j = 0; j < tr.cues.length; j++) {
                                    var c = tr.cues[j];
                                    result.cues.push({
                                        startMs: Math.floor((c.startTime || 0) * 1000),
                                        endMs: Math.floor((c.endTime || 0) * 1000),
                                        text: String(c.text || '')
                                    });
                                }
                            }
                        }
                    }
                    Array.from(v.querySelectorAll('track')).forEach(function(t) {
                        if (t.src) result.urls.push(t.src);
                    });
                });
                Array.from(document.querySelectorAll('track[src]')).forEach(function(t) {
                    if (t.src) result.urls.push(t.src);
                });
                return JSON.stringify(result);
            })();
        """.trimIndent()

        targetWebView.evaluateJavascript(jsExtract) { rawJson ->
            val decoded = parseJsStringResult(rawJson)
            if (decoded.isNullOrBlank()) {
                tvSubtitleStatus.text = "동영상 내 자막 트랙이 없습니다."
                Toast.makeText(this, "추출할 자막 트랙이 없습니다.", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }

            uiScope.launch {
                val extracted = withContext(Dispatchers.IO) {
                    parseExtractedSubtitleJson(decoded)
                }
                if (extracted.isNotEmpty()) {
                    applySubtitleTrack("영상추출자막.srt", extracted, translated = false)
                } else {
                    tvSubtitleStatus.text = "영상 자막 없음 (외부 자막 파일이나 애니시아를 이용하세요)"
                    Toast.makeText(
                        this@MainActivity,
                        "동영상에서 추출된 자막이 없습니다.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun parseJsStringResult(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            val arr = JSONArray("[$raw]")
            arr.optString(0, "")
        }.getOrElse { raw.trim('"') }
    }

    private fun parseExtractedSubtitleJson(jsonStr: String): List<SubtitleEngine.Cue> {
        val root = JSONObject(jsonStr)
        val cuesArr = root.optJSONArray("cues") ?: JSONArray()
        val parsed = ArrayList<SubtitleEngine.Cue>()

        for (i in 0 until cuesArr.length()) {
            val item = cuesArr.optJSONObject(i) ?: continue
            val startMs = item.optLong("startMs", 0L)
            val endMs = item.optLong("endMs", startMs + 2500L)
            val text = item.optString("text", "").trim()
            if (text.isNotEmpty()) {
                parsed.add(
                    SubtitleEngine.Cue(
                        startMs = startMs,
                        endMs = if (endMs > startMs) endMs else startMs + 2500L,
                        text = text
                    )
                )
            }
        }
        if (parsed.isNotEmpty()) {
            return parsed.sortedBy { it.startMs }
        }

        val urlsArr = root.optJSONArray("urls") ?: JSONArray()
        for (i in 0 until urlsArr.length()) {
            val trackUrl = urlsArr.optString(i, "").trim()
            if (trackUrl.isNotEmpty()) {
                val bytes = runCatching { fetchBytesToMemory(trackUrl, null) }.getOrNull() ?: continue
                val track = subtitleEngine.parseBytesInMemory(bytes, trackUrl)
                if (track != null && track.cues.isNotEmpty()) {
                    return track.cues
                }
            }
        }
        return emptyList()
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
        tvSyncInfo.text = "싱크: $sec | 크기: ${s.fontSizeSp.toInt()}sp | 하단여백: ${s.bottomMarginDp}dp"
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
                applySubtitleTrack(name, track.cues, translated = false)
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
        tvSubtitleStatus.text = "자막 메모리 수신 중..."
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
                applySubtitleTrack(fileName, track.cues, translated = false)
                if (closePopupAfterLoad) {
                    closeAnissiaPopup()
                }
            } else {
                tvSubtitleStatus.text = "자막 파싱 실패 (지원 형식: ass/srt/smi/vtt/zip)"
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
        cues: List<SubtitleEngine.Cue>,
        translated: Boolean
    ) {
        currentSubtitleTitle = title
        activeCues = cues
        isTranslatedSubtitle = translated
        subtitleEngine.setEnabled(true)
        val tag = if (translated) "[Gemini AI 한국어]" else "[원본]"
        tvSubtitleStatus.text = "적용됨 $tag $title (${cues.size}줄)"
        Toast.makeText(this, "자막 적용 완료: $title", Toast.LENGTH_SHORT).show()
        updateSubtitleOverlay()
    }

    private fun startKoreanTranslation() {
        val apiKey = etGeminiApiKey.text.toString().trim()
        if (apiKey.isEmpty()) {
            openFeaturePage("API")
            Toast.makeText(this, "Gemini API 키를 먼저 입력하세요.", Toast.LENGTH_SHORT).show()
            return
        }
        if (activeCues.isEmpty()) {
            Toast.makeText(this, "먼저 자막 파일이나 추출 자막을 불러오세요.", Toast.LENGTH_SHORT).show()
            return
        }

        translationJob?.cancel()
        progressBox.visibility = View.VISIBLE
        translateProgressBar.progress = 0
        translateProgressText.text = "0%"
        btnTranslateKorean.isEnabled = false

        val sourceCues = activeCues
        val sourceTitle = currentSubtitleTitle

        translationJob = uiScope.launch {
            try {
                val translatedCues = geminiTranslator.translateCuesToKorean(
                    apiKey = apiKey,
                    cues = sourceCues,
                    batchSize = 20
                ) { percent, statusText ->
                    runOnUiThread {
                        translateProgressBar.progress = percent
                        translateProgressText.text = "$percent%"
                        tvSubtitleStatus.text = statusText
                    }
                }
                applySubtitleTrack(sourceTitle, translatedCues, translated = true)
            } catch (e: Exception) {
                tvSubtitleStatus.text = "번역 오류: ${e.message ?: "실패"}"
                Toast.makeText(
                    this@MainActivity,
                    "번역 실패: ${e.message ?: "오류"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                btnTranslateKorean.isEnabled = true
            }
        }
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
                    pageSubtitle.visibility == View.VISIBLE ||
                        pageSync.visibility == View.VISIBLE ||
                        pageApi.visibility == View.VISIBLE -> {
                        openLauncherMenu()
                    }
                    featureLauncherCard.visibility == View.VISIBLE -> {
                        hideAllPagesAndLauncher()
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
    }

    override fun onPause() {
        tickHandler.removeCallbacks(tickRunnable)
        mainWebView.onPause()
        anissiaWebView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        tickHandler.removeCallbacks(tickRunnable)
        translationJob?.cancel()
        uiScope.cancel()
        mainWebView.destroy()
        anissiaWebView.destroy()
        super.onDestroy()
    }
}
