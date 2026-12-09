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
import android.widget.HorizontalScrollView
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
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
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

    private lateinit var featureLauncherBar: HorizontalScrollView
    private lateinit var btnOpenSubtitlePage: Button
    private lateinit var btnOpenSyncPage: Button
    private lateinit var btnOpenApiPage: Button
    private lateinit var btnQuickSubtitleOff: Button
    private lateinit var btnCloseLauncher: Button

    private lateinit var pageSubtitle: LinearLayout
    private lateinit var etAnissiaQuery: EditText
    private lateinit var btnSearchSubtitle: Button
    private lateinit var btnBackFromSubtitlePage: Button
    private lateinit var btnPickLocalSubtitle: Button
    private lateinit var btnAnissiaPopup: Button
    private lateinit var btnTranslateKorean: Button
    private lateinit var btnSubtitlePageOff: Button
    private lateinit var progressBox: LinearLayout
    private lateinit var translateProgressBar: ProgressBar
    private lateinit var translateProgressText: TextView
    private lateinit var tvSubtitleStatus: TextView

    private lateinit var pageSync: LinearLayout
    private lateinit var btnResetSync: Button
    private lateinit var btnSyncMinus100: Button
    private lateinit var btnSyncPlus100: Button
    private lateinit var btnSyncMinus1000: Button
    private lateinit var btnSyncPlus1000: Button
    private lateinit var btnResetFontSize: Button
    private lateinit var btnFontSmaller: Button
    private lateinit var btnFontBigger: Button
    private lateinit var btnBackFromSyncPage: Button
    private lateinit var btnResetFontPos: Button
    private lateinit var btnPosUp: Button
    private lateinit var btnPosDown: Button
    private lateinit var tvSyncInfo: TextView

    private lateinit var pageApi: LinearLayout
    private lateinit var etGeminiApiKey: EditText
    private lateinit var btnSaveApiKey: Button
    private lateinit var btnBackFromApiPage: Button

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
        configureSystemBarsKeepHomeBack()
        setContentView(R.layout.activity_main)

        bindViews()
        loadSavedPrefs()
        setupMainWebView()
        setupAnissiaWebView()
        setupControls()
        setupBackHandler()
        applyDisplaySettingsToUi()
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

        featureLauncherBar = findViewById(R.id.featureLauncherBar)
        btnOpenSubtitlePage = findViewById(R.id.btnOpenSubtitlePage)
        btnOpenSyncPage = findViewById(R.id.btnOpenSyncPage)
        btnOpenApiPage = findViewById(R.id.btnOpenApiPage)
        btnQuickSubtitleOff = findViewById(R.id.btnQuickSubtitleOff)
        btnCloseLauncher = findViewById(R.id.btnCloseLauncher)

        pageSubtitle = findViewById(R.id.pageSubtitle)
        etAnissiaQuery = findViewById(R.id.etAnissiaQuery)
        btnSearchSubtitle = findViewById(R.id.btnSearchSubtitle)
        btnBackFromSubtitlePage = findViewById(R.id.btnBackFromSubtitlePage)
        btnPickLocalSubtitle = findViewById(R.id.btnPickLocalSubtitle)
        btnAnissiaPopup = findViewById(R.id.btnAnissiaPopup)
        btnTranslateKorean = findViewById(R.id.btnTranslateKorean)
        btnSubtitlePageOff = findViewById(R.id.btnSubtitlePageOff)
        progressBox = findViewById(R.id.progressBox)
        translateProgressBar = findViewById(R.id.translateProgressBar)
        translateProgressText = findViewById(R.id.translateProgressText)
        tvSubtitleStatus = findViewById(R.id.tvSubtitleStatus)

        pageSync = findViewById(R.id.pageSync)
        btnResetSync = findViewById(R.id.btnResetSync)
        btnSyncMinus100 = findViewById(R.id.btnSyncMinus100)
        btnSyncPlus100 = findViewById(R.id.btnSyncPlus100)
        btnSyncMinus1000 = findViewById(R.id.btnSyncMinus1000)
        btnSyncPlus1000 = findViewById(R.id.btnSyncPlus1000)
        btnResetFontSize = findViewById(R.id.btnResetFontSize)
        btnFontSmaller = findViewById(R.id.btnFontSmaller)
        btnFontBigger = findViewById(R.id.btnFontBigger)
        btnBackFromSyncPage = findViewById(R.id.btnBackFromSyncPage)
        btnResetFontPos = findViewById(R.id.btnResetFontPos)
        btnPosUp = findViewById(R.id.btnPosUp)
        btnPosDown = findViewById(R.id.btnPosDown)
        tvSyncInfo = findViewById(R.id.tvSyncInfo)

        pageApi = findViewById(R.id.pageApi)
        etGeminiApiKey = findViewById(R.id.etGeminiApiKey)
        btnSaveApiKey = findViewById(R.id.btnSaveApiKey)
        btnBackFromApiPage = findViewById(R.id.btnBackFromApiPage)

        anissiaPopupContainer = findViewById(R.id.anissiaPopupContainer)
        tvAnissiaTitle = findViewById(R.id.tvAnissiaTitle)
        anissiaWebView = findViewById(R.id.anissiaWebView)
    }

    private fun hideAllPagesAndLauncher() {
        featureLauncherBar.visibility = View.GONE
        pageSubtitle.visibility = View.GONE
        pageSync.visibility = View.GONE
        pageApi.visibility = View.GONE
        btnExpandPanel.visibility = View.VISIBLE
    }

    private fun openLauncherMenu() {
        hideAllPagesAndLauncher()
        btnExpandPanel.visibility = View.GONE
        featureLauncherBar.visibility = View.VISIBLE
    }

    private fun openFeaturePage(page: String) {
        featureLauncherBar.visibility = View.GONE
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
        root.bringChildToFront(featureLauncherBar)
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

    private fun launchSearchByQuery(openAnissiaWindow: Boolean) {
        val rawQuery = etAnissiaQuery.text.toString().trim()
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_QUERY, rawQuery)
            .apply()

        hideAllPagesAndLauncher()
        tvSubtitleStatus.text = "검색어 변환 중..."
        uiScope.launch {
            val searchTerm = withContext(Dispatchers.IO) {
                when {
                    rawQuery.isBlank() -> ""
                    openAnissiaWindow -> AnissiaClient.resolveQueryForSearchSync(rawQuery)
                    else -> AnissiaClient.resolveEnglishTitleForSiteSync(rawQuery)
                }
            }

            if (rawQuery.isNotBlank()) {
                val modeLabel = if (openAnissiaWindow) "애니시아(한글)" else "사이트(영문)"
                tvSubtitleStatus.text = "$modeLabel 검색: $rawQuery -> $searchTerm"
            }

            val searchUrl = if (openAnissiaWindow) {
                AnissiaClient.buildSearchUrl(searchTerm)
            } else if (searchTerm.isBlank()) {
                TARGET_URL
            } else {
                val encoded = URLEncoder.encode(searchTerm, StandardCharsets.UTF_8.name())
                "${TARGET_URL}?s=$encoded"
            }

            if (openAnissiaWindow) {
                tvAnissiaTitle.text = if (searchTerm.isBlank()) {
                    "애니시아 (뒤로가기로 닫기)"
                } else {
                    "애니시아: $searchTerm (뒤로가기로 닫기)"
                }
                openAnissiaPopup(searchUrl)
            } else {
                mainWebView.loadUrl(searchUrl)
            }
        }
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

        btnSearchSubtitle.setOnClickListener {
            launchSearchByQuery(openAnissiaWindow = false)
        }
        btnAnissiaPopup.setOnClickListener {
            launchSearchByQuery(openAnissiaWindow = true)
        }
        btnPickLocalSubtitle.setOnClickListener {
            pickSubtitleLauncher.launch(arrayOf("*/*"))
        }
        btnTranslateKorean.setOnClickListener {
            startKoreanTranslation()
        }

        btnResetSync.setOnClickListener {
            val deltaToZero = -subtitleEngine.settings.syncOffsetMs
            subtitleEngine.adjustSync(deltaToZero)
            applyDisplaySettingsToUi()
            Toast.makeText(this, "싱크 초기화 (0.0s)", Toast.LENGTH_SHORT).show()
        }
        btnSyncMinus100.setOnClickListener {
            subtitleEngine.adjustSync(-100L)
            applyDisplaySettingsToUi()
        }
        btnSyncPlus100.setOnClickListener {
            subtitleEngine.adjustSync(+100L)
            applyDisplaySettingsToUi()
        }
        btnSyncMinus1000.setOnClickListener {
            subtitleEngine.adjustSync(-1000L)
            applyDisplaySettingsToUi()
        }
        btnSyncPlus1000.setOnClickListener {
            subtitleEngine.adjustSync(+1000L)
            applyDisplaySettingsToUi()
        }

        btnResetFontSize.setOnClickListener {
            val diff = 18f - subtitleEngine.settings.fontSizeSp
            subtitleEngine.adjustFontSize(diff)
            applyDisplaySettingsToUi()
            Toast.makeText(this, "글자크기 초기화 (18sp)", Toast.LENGTH_SHORT).show()
        }
        btnFontSmaller.setOnClickListener {
            subtitleEngine.adjustFontSize(-2f)
            applyDisplaySettingsToUi()
        }
        btnFontBigger.setOnClickListener {
            subtitleEngine.adjustFontSize(+2f)
            applyDisplaySettingsToUi()
        }

        btnResetFontPos.setOnClickListener {
            val diff = 48 - subtitleEngine.settings.bottomMarginDp
            subtitleEngine.adjustBottomMargin(diff)
            applyDisplaySettingsToUi()
            Toast.makeText(this, "글자위치 초기화 (48dp)", Toast.LENGTH_SHORT).show()
        }
        btnPosUp.setOnClickListener {
            subtitleEngine.adjustBottomMargin(+16)
            applyDisplaySettingsToUi()
        }
        btnPosDown.setOnClickListener {
            subtitleEngine.adjustBottomMargin(-16)
            applyDisplaySettingsToUi()
        }

        btnSaveApiKey.setOnClickListener {
            saveApiKey()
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
                applySubtitleTrack(fileName, track.cues, translated = false)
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
        cues: List<SubtitleEngine.Cue>,
        translated: Boolean
    ) {
        currentSubtitleTitle = title
        activeCues = cues
        isTranslatedSubtitle = translated
        subtitleEngine.setEnabled(true)
        val tag = if (translated) "[AI한국어]" else "[원본]"
        tvSubtitleStatus.text = "적용됨 $tag $title (${cues.size}줄)"
        Toast.makeText(this, "자막 적용 완료: $title", Toast.LENGTH_SHORT).show()
        updateSubtitleOverlay()
    }

    private fun startKoreanTranslation() {
        val apiKey = etGeminiApiKey.text.toString().trim()
        if (apiKey.isEmpty()) {
            openFeaturePage("API")
            Toast.makeText(this, "3페이지에서 API 코드를 먼저 입력하세요.", Toast.LENGTH_SHORT).show()
            return
        }
        if (activeCues.isEmpty()) {
            Toast.makeText(this, "먼저 자막을 업로드하거나 불러오세요.", Toast.LENGTH_SHORT).show()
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
                    featureLauncherBar.visibility == View.VISIBLE -> {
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
