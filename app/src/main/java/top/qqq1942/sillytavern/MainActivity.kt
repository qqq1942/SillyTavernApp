package top.qqq1942.sillytavern

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var fabMenu: ImageButton
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorDetailText: TextView

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var lastBackPressTime: Long = 0L
    private var hasMainFrameError: Boolean = false
    private var firstLoadFinished: Boolean = false
    private var activeControlDialog: AlertDialog? = null

    private var topInset: Int = 0
    private var bottomInset: Int = 0

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        if (result.resultCode != RESULT_OK || result.data == null) {
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }

        val data = result.data!!
        val uris = mutableListOf<Uri>()
        val clipData = data.clipData
        if (clipData != null && clipData.itemCount > 0) {
            for (i in 0 until clipData.itemCount) {
                clipData.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        callback.onReceiveValue(if (uris.isNotEmpty()) uris.toTypedArray() else null)
    }

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val req = pendingWebPermissionRequest
        pendingWebPermissionRequest = null
        if (req != null) {
            if (granted) {
                req.grant(req.resources)
            } else {
                req.deny()
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // 授权结果不影响前台服务逻辑，若已开启保活则刷新一次通知
        if (ServerStore.isKeepAliveEnabled(this)) {
            startKeepAliveSafely()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 前台运行时保持屏幕常亮，避免 AI 生成长回复时自动息屏
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // 沉浸式全屏布局（Edge-to-Edge），与暗色主题融合
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        setContentView(R.layout.activity_main)

        rootContainer = findViewById(R.id.rootContainer)
        webContainer = findViewById(R.id.webContainer)
        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        fabMenu = findViewById(R.id.fabMenu)
        loadingOverlay = findViewById(R.id.loadingOverlay)
        errorOverlay = findViewById(R.id.errorOverlay)
        errorDetailText = findViewById(R.id.errorDetailText)

        findViewById<Button>(R.id.btnRetry).setOnClickListener {
            loadActiveServer()
        }
        findViewById<Button>(R.id.btnChangeUrl).setOnClickListener {
            showControlPanel()
        }

        setupWindowInsets()
        setupFloatingButton()
        setupBackNavigation()
        setupWebView()
        initKeepAliveIfNeeded()

        KeepAliveService.onStateChangedListener = { running ->
            mainHandler.post {
                if (!running && ServerStore.isFabHidden(this)) {
                    // 防呆：如果通过通知栏关掉了保活且悬浮球隐藏了，自动恢复悬浮球以免找不到入口
                    ServerStore.setFabHidden(this, false)
                    updateFabVisibility()
                }
            }
        }

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
            firstLoadFinished = true
            loadingOverlay.visibility = View.GONE
        } else {
            loadActiveServer()
        }

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == ACTION_OPEN_CONTROL_PANEL) {
            mainHandler.post {
                showControlPanel()
            }
        }
    }

    private fun initKeepAliveIfNeeded() {
        if (ServerStore.isKeepAliveEnabled(this)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            startKeepAliveSafely()
        }
    }

    private fun startKeepAliveSafely() {
        try {
            KeepAliveService.start(this)
        } catch (_: Exception) {
        }
    }

    private fun setupWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(webContainer) { view, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topInset = systemBars.top
            bottomInset = maxOf(systemBars.bottom, ime.bottom)
            view.setPadding(systemBars.left, systemBars.top, systemBars.right, bottomInset)
            insets
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingButton() {
        updateFabVisibility()
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val edgeMargin = (6 * resources.displayMetrics.density).toInt()

        rootContainer.post {
            val saved = ServerStore.getFabPosition(this)
            if (saved != null && saved.first >= 0f && saved.second >= 0f) {
                val maxX = (rootContainer.width - fabMenu.width - edgeMargin).coerceAtLeast(edgeMargin)
                val maxY = (rootContainer.height - fabMenu.height - bottomInset - edgeMargin)
                    .coerceAtLeast(topInset + edgeMargin)
                fabMenu.x = saved.first.coerceIn(edgeMargin.toFloat(), maxX.toFloat())
                fabMenu.y = saved.second.coerceIn((topInset + edgeMargin).toFloat(), maxY.toFloat())
            }
        }

        var downRawX = 0f
        var downRawY = 0f
        var downViewX = 0f
        var downViewY = 0f
        var isDragging = false

        fabMenu.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downViewX = v.x
                    downViewY = v.y
                    isDragging = false
                    v.animate().alpha(0.95f).setDuration(120).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val maxX = (rootContainer.width - v.width - edgeMargin).coerceAtLeast(edgeMargin)
                        val minY = topInset + edgeMargin
                        val maxY = (rootContainer.height - v.height - bottomInset - edgeMargin)
                            .coerceAtLeast(minY)
                        v.x = (downViewX + dx).coerceIn(edgeMargin.toFloat(), maxX.toFloat())
                        v.y = (downViewY + dy).coerceIn(minY.toFloat(), maxY.toFloat())
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().alpha(0.45f).setDuration(200).start()
                    if (isDragging) {
                        val midX = rootContainer.width / 2f
                        val targetX = if (v.x + v.width / 2f < midX) {
                            edgeMargin.toFloat()
                        } else {
                            (rootContainer.width - v.width - edgeMargin).coerceAtLeast(edgeMargin).toFloat()
                        }
                        v.animate().x(targetX).setDuration(180).start()
                        ServerStore.saveFabPosition(this, targetX, v.y)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        showControlPanel()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun updateFabVisibility() {
        fabMenu.visibility = if (ServerStore.isFabHidden(this)) View.GONE else View.VISIBLE
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (errorOverlay.visibility != View.VISIBLE && webView.canGoBack()) {
                    webView.goBack()
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressTime < 2000L) {
                    finish()
                } else {
                    lastBackPressTime = now
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.press_back_again),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        })
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.setBackgroundColor(ContextCompat.getColor(this, R.color.bg_dark))
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            builtInZoomControls = false
            displayZoomControls = false
            userAgentString = userAgentString.replace("; wv", "")
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: return false

                if (scheme == "about" || scheme == "blob" || scheme == "data" || scheme == "javascript") {
                    return false
                }

                if (scheme == "http" || scheme == "https") {
                    val serverHost = Uri.parse(ServerStore.getActiveServer(this@MainActivity).url)
                        .host?.lowercase()
                    val targetHost = uri.host?.lowercase()
                    if (serverHost != null && serverHost == targetHost) {
                        return false
                    }
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                        true
                    } catch (_: ActivityNotFoundException) {
                        false
                    }
                }

                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: ActivityNotFoundException) {
                    false
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                hasMainFrameError = false
                errorOverlay.visibility = View.GONE
                progressBar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                progressBar.visibility = View.GONE
                CookieManager.getInstance().flush()
                if (!hasMainFrameError) {
                    firstLoadFinished = true
                    loadingOverlay.visibility = View.GONE
                    errorOverlay.visibility = View.GONE
                    injectDownloadHook()
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    hasMainFrameError = true
                    loadingOverlay.visibility = View.GONE
                    progressBar.visibility = View.GONE
                    val currentUrl = ServerStore.getActiveServer(this@MainActivity).url
                    val desc = error?.description?.toString().orEmpty()
                    errorDetailText.text = buildString {
                        append(getString(R.string.error_desc))
                        append("\n当前地址：")
                        append(currentUrl)
                        if (desc.isNotBlank()) {
                            append("\n(")
                            append(desc)
                            append(")")
                        }
                    }
                    errorOverlay.visibility = View.VISIBLE
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                progressBar.progress = newProgress
                if (newProgress >= 95) {
                    progressBar.visibility = View.GONE
                    if (!firstLoadFinished && !hasMainFrameError) {
                        firstLoadFinished = true
                        loadingOverlay.visibility = View.GONE
                    }
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                val allowMultiple =
                    fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                val acceptTypes = fileChooserParams?.acceptTypes.orEmpty()
                    .filter { it.isNotBlank() }

                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
                }

                val onlyImages = acceptTypes.isNotEmpty() && acceptTypes.all { t ->
                    val lower = t.lowercase()
                    lower.startsWith("image/") || lower in setOf(".png", ".jpg", ".jpeg", ".webp", ".gif")
                }

                intent.type = if (onlyImages) "image/*" else "*/*"

                return try {
                    fileChooserLauncher.launch(Intent.createChooser(intent, "选择文件"))
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = null
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                val wantsAudio = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                if (wantsAudio) {
                    val granted = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        request.grant(request.resources)
                    } else {
                        pendingWebPermissionRequest = request
                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                } else {
                    request.deny()
                }
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            handleDownload(url, userAgent, contentDisposition, mimeType)
        }
    }

    private fun showControlPanel() {
        activeControlDialog?.dismiss()

        val panelView = layoutInflater.inflate(R.layout.dialog_control_panel, null)
        val tvVersion = panelView.findViewById<TextView>(R.id.tvVersion)
        val switchKeepAlive = panelView.findViewById<SwitchCompat>(R.id.switchKeepAlive)
        val tvKeepAliveStatus = panelView.findViewById<TextView>(R.id.tvKeepAliveStatus)
        val btnBatteryWhitelist = panelView.findViewById<Button>(R.id.btnBatteryWhitelist)
        val btnAddServer = panelView.findViewById<TextView>(R.id.btnAddServer)
        val serverListContainer = panelView.findViewById<LinearLayout>(R.id.serverListContainer)
        val btnRefreshPage = panelView.findViewById<Button>(R.id.btnRefreshPage)
        val btnClearCache = panelView.findViewById<Button>(R.id.btnClearCache)
        val btnToggleFab = panelView.findViewById<Button>(R.id.btnToggleFab)
        val btnClosePanel = panelView.findViewById<Button>(R.id.btnClosePanel)

        tvVersion.text = "v${BuildConfig.VERSION_NAME}"

        val dialog = AlertDialog.Builder(this)
            .setView(panelView)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        activeControlDialog = dialog

        fun refreshKeepAliveUi() {
            val enabled = ServerStore.isKeepAliveEnabled(this)
            switchKeepAlive.setOnCheckedChangeListener(null)
            switchKeepAlive.isChecked = enabled
            tvKeepAliveStatus.text = if (enabled) {
                "运行中：通知栏常驻保活，切后台/息屏防断连"
            } else {
                "已关闭：仅在前台运行时保持连接"
            }
            switchKeepAlive.setOnCheckedChangeListener { _, isChecked ->
                ServerStore.setKeepAliveEnabled(this, isChecked)
                if (isChecked) {
                    initKeepAliveIfNeeded()
                    showToast(getString(R.string.keep_alive_on_toast))
                } else {
                    KeepAliveService.stop(this)
                    if (ServerStore.isFabHidden(this)) {
                        ServerStore.setFabHidden(this, false)
                        updateFabVisibility()
                    }
                    showToast(getString(R.string.keep_alive_off_toast))
                }
                refreshKeepAliveUi()
                btnToggleFab.text = if (ServerStore.isFabHidden(this)) "显示悬浮球" else "隐藏悬浮球"
            }
        }

        fun refreshBatteryButtonText() {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val ignored = pm.isIgnoringBatteryOptimizations(packageName)
            btnBatteryWhitelist.text = if (ignored) {
                "已加入电池优化白名单（点此查看应用省电设置）"
            } else {
                "一键加入手机电池优化白名单（推荐开启）"
            }
        }

        fun renderServerList() {
            serverListContainer.removeAllViews()
            val servers = ServerStore.getServers(this)
            val active = ServerStore.getActiveServer(this)
            val dp = resources.displayMetrics.density

            for (server in servers) {
                val isCurrent = server.id == active.id
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setBackgroundResource(
                        if (isCurrent) R.drawable.server_item_active_bg else R.drawable.server_item_bg
                    )
                    val padH = (12 * dp).toInt()
                    val padV = (10 * dp).toInt()
                    setPadding(padH, padV, padH, padV)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (8 * dp).toInt()
                    }
                }

                val infoCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                }

                val titleTv = TextView(this).apply {
                    text = if (isCurrent) "● ${server.name}（当前）" else server.name
                    setTextColor(
                        ContextCompat.getColor(
                            this@MainActivity,
                            if (isCurrent) R.color.accent_gold else R.color.text_primary
                        )
                    )
                    textSize = 14f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }

                val urlTv = TextView(this).apply {
                    text = server.url
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                    textSize = 12f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }

                infoCol.addView(titleTv)
                infoCol.addView(urlTv)

                val editBtn = TextView(this).apply {
                    text = "编辑"
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                    textSize = 12f
                    val p = (8 * dp).toInt()
                    setPadding(p, p, p / 2, p)
                    setOnClickListener {
                        showServerEditDialog(server) {
                            renderServerList()
                            loadActiveServer()
                        }
                    }
                }

                row.addView(infoCol)
                row.addView(editBtn)

                row.setOnClickListener {
                    ServerStore.setActiveServerId(this, server.id)
                    dialog.dismiss()
                    loadActiveServer()
                    if (ServerStore.isKeepAliveEnabled(this)) {
                        startKeepAliveSafely()
                    }
                }

                row.setOnLongClickListener {
                    showServerEditDialog(server) {
                        renderServerList()
                        loadActiveServer()
                    }
                    true
                }

                serverListContainer.addView(row)
            }
        }

        refreshKeepAliveUi()
        refreshBatteryButtonText()
        renderServerList()

        btnBatteryWhitelist.setOnClickListener {
            requestBatteryOptimizationWhitelist()
            dialog.dismiss()
        }

        btnAddServer.setOnClickListener {
            showServerEditDialog(null) {
                dialog.dismiss()
                loadActiveServer()
            }
        }

        btnRefreshPage.setOnClickListener {
            dialog.dismiss()
            if (errorOverlay.visibility == View.VISIBLE) {
                loadActiveServer()
            } else {
                webView.reload()
            }
        }

        btnClearCache.setOnClickListener {
            webView.clearCache(true)
            showToast(getString(R.string.cache_cleared_toast))
            dialog.dismiss()
            webView.reload()
        }

        btnToggleFab.text = if (ServerStore.isFabHidden(this)) "显示悬浮球" else "隐藏悬浮球"
        btnToggleFab.setOnClickListener {
            val currentlyHidden = ServerStore.isFabHidden(this)
            if (!currentlyHidden && !ServerStore.isKeepAliveEnabled(this)) {
                showToast("请先开启「后台防断连保活」，以便隐藏悬浮球后仍可从通知栏打开设置")
                return@setOnClickListener
            }
            val nextHidden = !currentlyHidden
            ServerStore.setFabHidden(this, nextHidden)
            updateFabVisibility()
            if (nextHidden) {
                showToast(getString(R.string.fab_hidden_toast))
            }
            dialog.dismiss()
        }

        btnClosePanel.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun showServerEditDialog(
        existing: ServerProfile?,
        onSavedAndSwitched: () -> Unit
    ) {
        val dp = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padH = (20 * dp).toInt()
            val padV = (12 * dp).toInt()
            setPadding(padH, padV, padH, padV)
        }

        val nameInput = EditText(this).apply {
            hint = getString(R.string.dialog_name_hint)
            setText(existing?.name.orEmpty())
            inputType = InputType.TYPE_CLASS_TEXT
        }

        val urlInput = EditText(this).apply {
            hint = getString(R.string.dialog_url_hint)
            setText(existing?.url ?: "https://")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSelection(text.length)
        }

        container.addView(nameInput)
        container.addView(urlInput)

        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "添加服务器地址" else "编辑服务器地址")
            .setView(container)
            .setPositiveButton(R.string.dialog_save) { _, _ ->
                val rawUrl = urlInput.text.toString().trim()
                if (rawUrl.isBlank() || rawUrl == "https://" || rawUrl == "http://") {
                    showToast(getString(R.string.invalid_url))
                    return@setPositiveButton
                }
                val normalized = ServerStore.normalizeUrl(rawUrl)
                val uri = Uri.parse(normalized)
                if (uri.host.isNullOrBlank()) {
                    showToast(getString(R.string.invalid_url))
                    return@setPositiveButton
                }
                ServerStore.addOrUpdateServer(
                    this,
                    id = existing?.id,
                    name = nameInput.text.toString(),
                    url = normalized,
                    activate = true
                )
                if (ServerStore.isKeepAliveEnabled(this)) {
                    startKeepAliveSafely()
                }
                onSavedAndSwitched()
            }
            .setNegativeButton(R.string.dialog_cancel, null)

        if (existing != null) {
            builder.setNeutralButton(R.string.dialog_delete) { _, _ ->
                ServerStore.deleteServer(this, existing.id)
                if (ServerStore.isKeepAliveEnabled(this)) {
                    startKeepAliveSafely()
                }
                onSavedAndSwitched()
            }
        } else {
            builder.setNeutralButton(R.string.dialog_reset) { _, _ ->
                ServerStore.resetDefaultServer(this)
                if (ServerStore.isKeepAliveEnabled(this)) {
                    startKeepAliveSafely()
                }
                onSavedAndSwitched()
            }
        }

        builder.show()
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryOptimizationWhitelist() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            showToast(getString(R.string.battery_already_ignored))
            openAppSettings()
            return
        }
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            openAppSettings()
        }
    }

    private fun openAppSettings() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun loadActiveServer() {
        val active = ServerStore.getActiveServer(this)
        hasMainFrameError = false
        errorOverlay.visibility = View.GONE
        if (!firstLoadFinished) {
            loadingOverlay.visibility = View.VISIBLE
        }
        webView.loadUrl(active.url)
    }

    private fun injectDownloadHook() {
        val script = """
            (function() {
                if (window.__stAndroidDownloadHooked) return;
                window.__stAndroidDownloadHooked = true;
                window.__stDownloadNames = window.__stDownloadNames || new Map();

                function recordAnchor(el) {
                    if (!el || el.tagName !== 'A') return;
                    var href = el.getAttribute('href') || el.href;
                    var name = el.getAttribute('download');
                    if (href && name) {
                        window.__stDownloadNames.set(href, name);
                    }
                }

                var origClick = HTMLAnchorElement.prototype.click;
                HTMLAnchorElement.prototype.click = function() {
                    recordAnchor(this);
                    return origClick.apply(this, arguments);
                };

                document.addEventListener('click', function(e) {
                    var target = e.target;
                    while (target && target !== document) {
                        if (target.tagName === 'A') {
                            recordAnchor(target);
                            break;
                        }
                        target = target.parentNode;
                    }
                }, true);

                window.__stFetchBlobAndSave = function(blobUrl, fallbackName, fallbackMime) {
                    var resolvedName = (window.__stDownloadNames && window.__stDownloadNames.get(blobUrl)) || fallbackName || '';
                    fetch(blobUrl)
                        .then(function(resp) { return resp.blob(); })
                        .then(function(blob) {
                            var reader = new FileReader();
                            reader.onloadend = function() {
                                var mime = blob.type || fallbackMime || 'application/octet-stream';
                                if (window.AndroidBridge && window.AndroidBridge.saveBase64File) {
                                    window.AndroidBridge.saveBase64File(reader.result, resolvedName, mime);
                                }
                            };
                            reader.readAsDataURL(blob);
                        })
                        .catch(function(err) {
                            if (window.AndroidBridge && window.AndroidBridge.notifyDownloadError) {
                                window.AndroidBridge.notifyDownloadError(String(err));
                            }
                        });
                };
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private fun handleDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val guessedName = extractFileName(url, contentDisposition, mimeType)
        when {
            url.startsWith("blob:", ignoreCase = true) -> {
                val safeUrl = JSONObject.quote(url)
                val safeName = JSONObject.quote(guessedName)
                val safeMime = JSONObject.quote(mimeType ?: "application/octet-stream")
                webView.evaluateJavascript(
                    "window.__stFetchBlobAndSave && window.__stFetchBlobAndSave($safeUrl, $safeName, $safeMime);",
                    null
                )
            }
            url.startsWith("data:", ignoreCase = true) -> {
                ioExecutor.execute {
                    saveBase64DataToDownloads(url, guessedName, mimeType)
                }
            }
            url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true) -> {
                downloadWithSystemManager(url, userAgent, guessedName, mimeType)
            }
            else -> {
                showToast(getString(R.string.download_failed, "不支持的下载协议"))
            }
        }
    }

    private fun downloadWithSystemManager(
        url: String,
        userAgent: String?,
        fileName: String,
        mimeType: String?
    ) {
        try {
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setDescription("SillyTavern 导出文件")
                if (!mimeType.isNullOrBlank()) {
                    setMimeType(mimeType)
                }
                val cookies = CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) {
                    addRequestHeader("Cookie", cookies)
                }
                if (!userAgent.isNullOrBlank()) {
                    addRequestHeader("User-Agent", userAgent)
                }
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    "SillyTavern/$fileName"
                )
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            showToast(getString(R.string.download_started, fileName))
        } catch (e: Exception) {
            showToast(getString(R.string.download_failed, e.message ?: "未知错误"))
        }
    }

    private fun saveBase64DataToDownloads(dataUrl: String, rawFileName: String, rawMime: String?) {
        try {
            val commaIndex = dataUrl.indexOf(',')
            if (commaIndex == -1) {
                showToast(getString(R.string.download_failed, "数据格式无效"))
                return
            }
            val header = dataUrl.substring(0, commaIndex)
            val payload = dataUrl.substring(commaIndex + 1)

            val headerMime = header
                .removePrefix("data:")
                .substringBefore(';')
                .takeIf { it.isNotBlank() }
            val mimeType = headerMime ?: rawMime ?: "application/octet-stream"

            val bytes = if (header.contains(";base64", ignoreCase = true)) {
                Base64.decode(payload, Base64.DEFAULT)
            } else {
                URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
            }

            val finalFileName = sanitizeFileName(rawFileName, mimeType)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, finalFileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/SillyTavern")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("无法创建下载文件")
                resolver.openOutputStream(itemUri)?.use { out ->
                    out.write(bytes)
                } ?: throw IllegalStateException("无法写入文件流")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
                showToast(getString(R.string.download_saved, "Download/SillyTavern/$finalFileName"))
            } else {
                val hasWritePermission = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
                val targetDir = if (hasWritePermission) {
                    File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "SillyTavern"
                    )
                } else {
                    File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "SillyTavern")
                }
                if (!targetDir.exists()) targetDir.mkdirs()
                val outFile = File(targetDir, finalFileName)
                FileOutputStream(outFile).use { it.write(bytes) }
                showToast(getString(R.string.download_saved, outFile.absolutePath))
            }
        } catch (e: Exception) {
            showToast(getString(R.string.download_failed, e.message ?: "保存失败"))
        }
    }

    private fun extractFileName(
        url: String,
        contentDisposition: String?,
        mimeType: String?
    ): String {
        if (!contentDisposition.isNullOrBlank()) {
            val utf8Match = Regex("filename\\*=UTF-8''([^;\\s]+)", RegexOption.IGNORE_CASE)
                .find(contentDisposition)
            if (utf8Match != null) {
                val decoded = runCatching { URLDecoder.decode(utf8Match.groupValues[1], "UTF-8") }
                    .getOrNull()
                if (!decoded.isNullOrBlank()) return sanitizeFileName(decoded, mimeType)
            }
            val plainMatch = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
                .find(contentDisposition)
            if (plainMatch != null) {
                val name = plainMatch.groupValues[1].trim()
                if (name.isNotBlank()) return sanitizeFileName(name, mimeType)
            }
        }
        val guessed = URLUtil.guessFileName(url, contentDisposition, mimeType)
        return sanitizeFileName(guessed, mimeType)
    }

    private fun sanitizeFileName(rawName: String?, mimeType: String?): String {
        var name = (rawName ?: "").trim()
            .replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_")
        if (name.isBlank() || name == "downloadfile.bin" || name == "downloadfile") {
            name = "sillytavern_${System.currentTimeMillis()}"
        }
        if (!name.contains('.')) {
            val ext = when {
                mimeType.equals("application/json", ignoreCase = true) -> "json"
                mimeType.equals("image/png", ignoreCase = true) -> "png"
                mimeType.equals("image/webp", ignoreCase = true) -> "webp"
                mimeType.equals("image/jpeg", ignoreCase = true) -> "jpg"
                mimeType.equals("text/plain", ignoreCase = true) -> "txt"
                else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "bin"
            }
            name = "$name.$ext"
        }
        return name
    }

    private fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onStop() {
        super.onStop()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        activeControlDialog?.dismiss()
        KeepAliveService.onStateChangedListener = null
        ioExecutor.shutdown()
        webView.removeJavascriptInterface("AndroidBridge")
        webView.destroy()
        super.onDestroy()
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun saveBase64File(dataUrl: String?, fileName: String?, mimeType: String?) {
            if (dataUrl.isNullOrBlank()) {
                showToast(getString(R.string.download_failed, "空文件内容"))
                return
            }
            ioExecutor.execute {
                saveBase64DataToDownloads(dataUrl, fileName ?: "", mimeType)
            }
        }

        @JavascriptInterface
        fun notifyDownloadError(error: String?) {
            showToast(getString(R.string.download_failed, error ?: "读取导出文件失败"))
        }
    }

    companion object {
        const val ACTION_OPEN_CONTROL_PANEL =
            "top.qqq1942.sillytavern.action.OPEN_CONTROL_PANEL"
    }
}
