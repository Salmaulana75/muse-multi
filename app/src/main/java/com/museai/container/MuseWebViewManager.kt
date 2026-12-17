package com.museai.container

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.WebResourceError
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.museai.container.ui.MuseAccount
import com.museai.container.ui.MuseUsageQuota
import org.json.JSONObject

class MuseWebViewManager {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cachedWebViews = LinkedHashMap<String, WebView>(4, 0.75f, true)
    private val progressCallbacks = mutableMapOf<String, (Int) -> Unit>()
    private val usageCallbacks = mutableMapOf<String, (MuseUsageQuota, Boolean) -> Unit>()
    private val syncFailedCallbacks = mutableMapOf<String, () -> Unit>()
    private val rendererGoneCallbacks = mutableMapOf<String, () -> Unit>()
    private val identityCallbacks = mutableMapOf<String, (String) -> Unit>()
    private val sessionStatusCallbacks = mutableMapOf<String, (String?, String?, Boolean) -> Unit>()
    private val incomingMessageCallbacks = mutableMapOf<String, (String) -> Unit>()
    private val approvalsCallbacks = mutableMapOf<String, (Int) -> Unit>()
    private val scheduledTasksCallbacks = mutableMapOf<String, (List<String>) -> Unit>()
    // Pemulihan halaman blank/gagal muat: hitung percobaan per akun agar
    // tidak reload tanpa henti, dan catat waktu reload terakhir untuk cooldown.
    private val loadRetryCounts = mutableMapOf<String, Int>()
    private val lastBlankReloadAt = mutableMapOf<String, Long>()
    // Unduhan blob: sesi sekali pakai yang didaftarkan DownloadListener.
    // Bridge hanya menerima chunk untuk id yang terdaftar di sini, jadi
    // JavaScript halaman tidak bisa menulis file ke Download sembarangan.
    private val pendingBlobDownloads = ConcurrentHashMap<String, PendingBlobDownload>()
    private val activeBlobDownloads = ConcurrentHashMap<String, ActiveBlobDownload>()
    // WebView popup (target=_blank / window.open): ditahan di sini agar
    // tidak di-GC sebelum unduhannya sempat terpicu, dibuang saat ditutup.
    private val popupWebViews = mutableSetOf<WebView>()
    @Volatile private var lastAppContext: Context? = null

    // Light Browser bawaan aplikasi: satu WebView dengan profil
    // terpisah dari profil Muse mana pun (cookie/sesi tidak dicampur).
    private var lightBrowserWebView: WebView? = null
    private var lightBrowserProgressCallback: ((Int) -> Unit)? = null
    private var lightBrowserUrlCallback: ((String) -> Unit)? = null
    private var lightBrowserRendererGoneCallback: (() -> Unit)? = null

    /**
     * Dipanggil saat unduhan http/https dari profil Muse harus dibuka
     * di Light Browser bawaan aplikasi (toggle pengaturan aktif).
     * Diisi MainActivity untuk pindah ke tab Light Browser.
     */
    var onOpenInLightBrowser: ((String) -> Unit)? = null

    fun setAccountEventCallbacks(
        accountId: String,
        onIdentityDetected: (String) -> Unit,
        onSessionStatus: (vmState: String?, vmName: String?, expired: Boolean) -> Unit,
        onIncomingMessage: (String) -> Unit,
        onApprovalsUpdated: (Int) -> Unit,
        onScheduledTasksUpdated: (List<String>) -> Unit
    ) {
        identityCallbacks[accountId] = onIdentityDetected
        sessionStatusCallbacks[accountId] = onSessionStatus
        incomingMessageCallbacks[accountId] = onIncomingMessage
        approvalsCallbacks[accountId] = onApprovalsUpdated
        scheduledTasksCallbacks[accountId] = onScheduledTasksUpdated
    }

    fun triggerWebAction(accountId: String, testId: String): Boolean {
        val webView = cachedWebViews[accountId] ?: return false
        val safeId = JSONObject.quote(testId)
        webView.post {
            webView.evaluateJavascript(
                "(function(){var el=document.querySelector('[data-testid='+$safeId+']');if(el){el.click();return true;}return false;})()",
                null
            )
        }
        return true
    }

    val isMultiProfileSupported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    val warmAccountIds: Set<String>
        get() = cachedWebViews.keys.toSet()

    val warmCount: Int
        get() = cachedWebViews.size

    fun accountsWithCookies(accountIds: List<String>): Set<String> {
        if (!isMultiProfileSupported) return emptySet()
        val store = ProfileStore.getInstance()
        return buildSet {
            accountIds.forEach { id ->
                val hasCookie = runCatching {
                    store.getProfile(id)?.cookieManager?.hasCookies() == true
                }.getOrDefault(false)
                if (hasCookie) add(id)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreateWebView(
        context: Context,
        account: MuseAccount,
        onProgressChanged: (Int) -> Unit,
        onUsageCaptured: (MuseUsageQuota, isManual: Boolean) -> Unit,
        onUsageSyncFailed: () -> Unit,
        onRendererGone: () -> Unit,
        onShowFileChooser: (
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: WebChromeClient.FileChooserParams
        ) -> Boolean,
        forBackground: Boolean = false
    ): WebView {
        lastAppContext = context.applicationContext
        progressCallbacks[account.id] = onProgressChanged
        usageCallbacks[account.id] = onUsageCaptured
        syncFailedCallbacks[account.id] = onUsageSyncFailed
        rendererGoneCallbacks[account.id] = onRendererGone

        cachedWebViews[account.id]?.let { existing ->
            if (!forBackground) {
                (existing.parent as? ViewGroup)?.removeView(existing)
                setWebViewFocusability(existing, allowFocus = true)
            } else {
                setWebViewFocusability(existing, allowFocus = false)
            }
            existing.post {
                existing.resumeTimers()
                existing.onResume()
                if (!forBackground) {
                    setAccountBackgroundState(account.id, inBackground = false)
                }
                existing.requestLayout()
                existing.invalidate()
                if (existing.url.isNullOrBlank() || existing.url == "about:blank") {
                    existing.loadUrl(getSavedOrDefaultUrl(context, account))
                } else if (!forBackground) {
                    existing.evaluateJavascript("window.__museSyncUsageNow && window.__museSyncUsageNow(false)", null)
                    // Profil dibuka lagi: pastikan halamannya tidak blank
                    // (renderer mati diam-diam / SPA gagal render saat di latar).
                    scheduleBlankCheck(context, account, existing)
                }
            }
            return existing
        }

        evictOldestWarmIfNeeded(exceptId = account.id)

        if (isMultiProfileSupported) {
            ProfileStore.getInstance().getOrCreateProfile(account.id)
        }

        val webView = WebView(context).apply {
            // Assign isolated profile immediately before touching WebSettings or navigation
            configureIsolatedProfile(this, account.id)

            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(0xFF060A07.toInt())
            // No explicit hardware layer: WebView already renders through the
            // window's hardware acceleration, and forcing LAYER_TYPE_HARDWARE
            // can leave a black/blank surface on some GPUs, especially after
            // the view is reparented between the background host and the
            // foreground. Scrollbar/overscroll stay off for cheaper frames.
            // Profile isolation and cookies are untouched.
            setLayerType(View.LAYER_TYPE_NONE, null)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setWebViewFocusability(this, allowFocus = !forBackground)

            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    val wv = v as? WebView ?: return
                    nudgeWebViewPaint(wv)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    (v as? WebView)?.onPause()
                }
            })

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                // target=_blank / window.open ditangani onCreateWindow agar
                // unduhan dari window baru tetap masuk DownloadListener.
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
            }

            addJavascriptInterface(MuseUsageBridge(context.applicationContext, account.id), "MuseContainerBridge")

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase() ?: return false
                    if (scheme == "https" || scheme == "http") {
                        return false
                    }
                    // Navigasi blob:/data: (anchor tanpa atribut download,
                    // atau unduhan yang tidak memicu DownloadListener):
                    // jangan dilempar ke intent eksternal yang pasti gagal,
                    // tangani sebagai unduhan langsung di aplikasi.
                    if ((scheme == "blob" || scheme == "data") && view != null) {
                        enqueueDownload(
                            context = context,
                            webView = view,
                            profileId = account.id,
                            url = uri.toString(),
                            userAgent = view.settings.userAgentString ?: "",
                            contentDisposition = "",
                            mimeType = "",
                            contentLength = -1L
                        )
                        return true
                    }
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (view != null && url?.startsWith("https://", ignoreCase = true) == true) {
                        // Tahan revokeObjectURL sesaat: halaman sering
                        // mencabut blob URL tepat setelah klik unduh,
                        // sebelum JS unduhan sempat fetch isinya.
                        view.evaluateJavascript(BLOB_URL_KEEPALIVE_JS, null)
                    }
                    if (view != null && url?.contains("muse.ai", ignoreCase = true) == true) {
                        loadRetryCounts.remove(account.id)
                        saveLastMuseUrl(context, account.id, url)
                        view.evaluateJavascript(USAGE_OBSERVER_JS, null)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    // Hanya kegagalan frame utama yang bikin layar blank;
                    // error sub-resource (gambar/script) diabaikan.
                    if (view == null || request?.isForMainFrame != true) return
                    scheduleLoadRetry(context, account, view)
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    // Ambil callback DULU: destroyWebView menghapus semua
                    // callback akun ini, jadi memanggilnya sesudah destroy
                    // selalu null dan layar blank tidak pernah dibuat ulang.
                    val callback = rendererGoneCallbacks[account.id]
                    destroyWebView(account.id, clearCache = false)
                    callback?.invoke()
                    return true
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressCallbacks[account.id]?.invoke(newProgress)
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    if (filePathCallback == null || fileChooserParams == null) {
                        return false
                    }
                    return onShowFileChooser(filePathCallback, fileChooserParams)
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?
                ): Boolean {
                    val parent = view ?: return false
                    val transport = resultMsg?.obj as? WebView.WebViewTransport
                        ?: return false
                    // Window baru (target=_blank): buat WebView anak seprofil
                    // dengan DownloadListener sendiri, jadi unduhan dari
                    // window itu tidak hilang. Halaman biasa diteruskan ke
                    // WebView utama lalu popup ditutup.
                    val popup = createPopupWebView(context, account.id, parent, fromLightBrowser = false)
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    if (window != null) {
                        popupWebViews.remove(window)
                        runCatching { window.destroy() }
                    }
                }
            }

            setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
                enqueueDownload(
                    context = context,
                    webView = this,
                    profileId = account.id,
                    url = url,
                    userAgent = userAgent,
                    contentDisposition = contentDisposition,
                    mimeType = mimetype,
                    contentLength = contentLength
                )
            }
        }

        cachedWebViews[account.id] = webView
        return webView
    }

    private fun configureIsolatedProfile(webView: WebView, profileId: String) {
        if (isMultiProfileSupported) {
            bindIsolatedProfile(webView, profileId)
        } else {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, true)
        }
    }

    internal fun bindIsolatedProfile(webView: WebView, profileId: String) {
        check(isMultiProfileSupported)
        val profile = ProfileStore.getInstance().getOrCreateProfile(profileId)
        WebViewCompat.setProfile(webView, profileId)
        profile.cookieManager.setAcceptCookie(true)
        profile.cookieManager.setAcceptThirdPartyCookies(webView, true)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createPopupWebView(
        context: Context,
        profileId: String,
        parent: WebView,
        fromLightBrowser: Boolean
    ): WebView {
        val popup = WebView(context)
        configureIsolatedProfile(popup, profileId)
        popup.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        popup.addJavascriptInterface(
            MuseUsageBridge(context.applicationContext, profileId),
            "MuseContainerBridge"
        )
        popup.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: return false
                if ((scheme == "blob" || scheme == "data") && view != null) {
                    enqueueDownload(
                        context, view, profileId, uri.toString(),
                        view.settings.userAgentString ?: "", "", "", -1L,
                        sourcePopup = popup,
                        fromLightBrowser = fromLightBrowser
                    )
                    if (scheme != "blob") closePopup(popup)
                    return true
                }
                if (scheme == "https" || scheme == "http") {
                    // Halaman biasa: buka di WebView utama pemilik popup ini.
                    parent.post { parent.loadUrl(uri.toString()) }
                    closePopup(popup)
                    return true
                }
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                closePopup(popup)
                return true
            }
        }
        popup.setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
            // Unduhan blob dari popup: popup JANGAN ditutup sekarang,
            // JS fetch chunk-nya hidup di popup ini. Popup ditutup
            // saat unduhan selesai/gagal/kedaluwarsa.
            enqueueDownload(
                context, popup, profileId, url, userAgent,
                contentDisposition, mimetype, contentLength,
                sourcePopup = popup,
                fromLightBrowser = fromLightBrowser
            )
            if (!url.startsWith("blob:", ignoreCase = true)) {
                closePopup(popup)
            }
        }
        popupWebViews.add(popup)
        // Jaring pengaman: popup yang tidak pernah navigasi/unduh dibuang.
        // Popup yang sedang mengunduh blob TIDAK dibuang di sini;
        // ia ditutup saat unduhannya selesai/gagal/kedaluwarsa.
        mainHandler.postDelayed({
            val busyWithBlob =
                pendingBlobDownloads.values.any { it.sourcePopup === popup } ||
                    activeBlobDownloads.values.any { it.sourcePopup === popup }
            if (!busyWithBlob) closePopup(popup)
        }, 60_000L)
        return popup
    }

    private fun closePopup(popup: WebView) {
        if (popupWebViews.remove(popup)) {
            mainHandler.post { runCatching { popup.destroy() } }
        }
    }

    private fun enqueueDownload(
        context: Context,
        webView: WebView,
        profileId: String,
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String,
        contentLength: Long,
        sourcePopup: WebView? = null,
        fromLightBrowser: Boolean = false
    ) {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        if (scheme == "blob") {
            // Blob hanya hidup di konteks halaman ini, jadi tetap
            // diunduh langsung di aplikasi.
            if (isLightBrowserDownloadEnabled(context) && !fromLightBrowser) {
                Toast.makeText(
                    context,
                    "File blob tetap diunduh langsung di aplikasi",
                    Toast.LENGTH_LONG
                ).show()
            }
            startBlobDownload(
                context, webView, profileId, url, contentDisposition,
                mimeType, contentLength, sourcePopup
            )
            return
        }
        if (scheme == "data") {
            if (isLightBrowserDownloadEnabled(context) && !fromLightBrowser) {
                Toast.makeText(
                    context,
                    "File data tetap diunduh langsung di aplikasi",
                    Toast.LENGTH_LONG
                ).show()
            }
            saveDataUrlDownload(context, url, contentDisposition, mimeType)
            return
        }
        if ((scheme == "https" || scheme == "http") &&
            !fromLightBrowser &&
            isLightBrowserDownloadEnabled(context)
        ) {
            // Buka di Light Browser bawaan aplikasi; unduhannya jalan
            // di sana lewat jalur yang sama (fromLightBrowser = true,
            // jadi tidak berputar). Bila UI belum siap, jatuh ke
            // DownloadManager di bawah.
            val handler = onOpenInLightBrowser
            if (handler != null) {
                handler(url)
                Toast.makeText(
                    context,
                    "Membuka unduhan di Light Browser bawaan",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
        }
        if (scheme != "https" && scheme != "http") {
            Toast.makeText(
                context,
                "Unduhan skema $scheme belum didukung langsung.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        runCatching {
            val fileName = resolveBlobFileName(
                fileNameFromContentDisposition(contentDisposition)
                    ?: URLUtil.guessFileName(url, contentDisposition, mimeType),
                null,
                mimeType
            )
            val cookie = if (isMultiProfileSupported) {
                runCatching { ProfileStore.getInstance().getProfile(profileId) }
                    .getOrNull()
                    ?.cookieManager
                    ?.getCookie(url)
            } else {
                CookieManager.getInstance().getCookie(url)
            }

            val request = DownloadManager.Request(uri).apply {
                setMimeType(mimeType)
                if (!cookie.isNullOrBlank()) {
                    addRequestHeader("Cookie", cookie)
                }
                if (userAgent.isNotBlank()) {
                    addRequestHeader("User-Agent", userAgent)
                }
                setTitle(fileName)
                setDescription("Mengunduh dari Muse AI")
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            }

            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val systemId = manager.enqueue(request)
            val trackId = "http-$systemId"
            DownloadTracker.start(trackId, fileName, contentLength)
            pollSystemDownload(context.applicationContext, manager, systemId, trackId)
            Toast.makeText(context, "Mengunduh $fileName", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "Gagal memulai unduhan", Toast.LENGTH_SHORT).show()
        }
    }

    /** Query progres DownloadManager berkala untuk bar unduhan di aplikasi. */
    private fun pollSystemDownload(
        appContext: Context,
        manager: DownloadManager,
        systemId: Long,
        trackId: String
    ) {
        mainHandler.postDelayed({
            val done = runCatching {
                manager.query(DownloadManager.Query().setFilterById(systemId))?.use { cursor ->
                    if (!cursor.moveToFirst()) {
                        DownloadTracker.fail(trackId, "unduhan tidak ditemukan")
                        return@use true
                    }
                    val status = cursor.getInt(
                        cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                    )
                    val downloaded = cursor.getLong(
                        cursor.getColumnIndexOrThrow(
                            DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR
                        )
                    )
                    val total = cursor.getLong(
                        cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    )
                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            DownloadTracker.progress(trackId, downloaded, total)
                            DownloadTracker.finish(trackId, "folder Download")
                            true
                        }
                        DownloadManager.STATUS_FAILED -> {
                            DownloadTracker.fail(trackId, "gagal di pengelola unduhan")
                            true
                        }
                        else -> {
                            DownloadTracker.progress(trackId, downloaded, total)
                            false
                        }
                    }
                } ?: true
            }.getOrDefault(true)
            if (!done) pollSystemDownload(appContext, manager, systemId, trackId)
        }, 500L)
    }

    /**
     * Unduhan data: URL (anchor download berisi data base64/teks).
     * Ditulis di thread latar ke folder Download yang sama dengan blob.
     */
    private fun saveDataUrlDownload(
        context: Context,
        url: String,
        contentDisposition: String,
        mimeType: String
    ) {
        val appContext = context.applicationContext
        val trackId = "data-" + UUID.randomUUID().toString()
        DownloadTracker.start(
            trackId,
            fileNameFromContentDisposition(contentDisposition) ?: "unduhan"
        )
        Thread {
            runCatching {
                val comma = url.indexOf(',')
                require(comma > 0) { "data URL tidak valid" }
                val header = url.substring(5, comma)
                val payload = url.substring(comma + 1)
                val isBase64 = header.endsWith(";base64", ignoreCase = true)
                val dataMime = header.removeSuffix(";base64")
                    .substringBefore(';').trim()
                    .ifBlank { mimeType.trim() }
                    .ifBlank { "application/octet-stream" }
                val approxBytes = if (isBase64) payload.length.toLong() * 3 / 4
                    else payload.length.toLong()
                require(approxBytes <= MAX_BLOB_DOWNLOAD_BYTES) { "terlalu besar" }
                val bytes = if (isBase64) {
                    Base64.decode(payload, Base64.DEFAULT)
                } else {
                    URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
                }
                require(bytes.size.toLong() <= MAX_BLOB_DOWNLOAD_BYTES) { "terlalu besar" }
                val fileName = resolveBlobFileName(
                    fileNameFromContentDisposition(contentDisposition),
                    null,
                    dataMime
                )
                DownloadTracker.start(trackId, fileName, bytes.size.toLong())
                val destination = openDownloadDestination(appContext, fileName, dataMime)
                try {
                    var written = 0
                    while (written < bytes.size) {
                        val n = minOf(256 * 1024, bytes.size - written)
                        destination.stream.write(bytes, written, n)
                        written += n
                        DownloadTracker.progress(trackId, written.toLong(), bytes.size.toLong())
                    }
                    destination.stream.flush()
                    destination.stream.close()
                    publishDownloadDestination(appContext, destination)
                } catch (e: Exception) {
                    runCatching { destination.stream.close() }
                    if (destination.mediaUri != null) {
                        runCatching {
                            appContext.contentResolver.delete(destination.mediaUri, null, null)
                        }
                    }
                    destination.file?.let { runCatching { it.delete() } }
                    throw e
                }
                DownloadTracker.finish(trackId, destination.label)
                showToast(
                    appContext,
                    "Unduhan selesai: $fileName (${destination.label})",
                    long = true
                )
            }.onFailure { error ->
                DownloadTracker.fail(trackId, error.message)
                val message = if (error.message == "terlalu besar") {
                    "Unduhan terlalu besar (maks 1 GB)."
                } else {
                    "Gagal memulai unduhan"
                }
                showToast(appContext, message, long = true)
            }
        }.start()
    }

    /**
     * Unduhan blob: URL blob hanya hidup di konteks halaman, jadi isinya
     * diambil JavaScript halaman itu sendiri (fetch + slice per chunk),
     * dikirim base64 per potongan ke bridge, lalu ditulis bertahap ke
     * folder Download. File utuh tidak pernah ditahan sebagai satu string
     * base64 di memori.
     */
    private fun startBlobDownload(
        context: Context,
        webView: WebView,
        profileId: String,
        url: String,
        contentDisposition: String,
        mimeType: String,
        contentLength: Long,
        sourcePopup: WebView? = null
    ) {
        if (contentLength > MAX_BLOB_DOWNLOAD_BYTES) {
            Toast.makeText(
                context,
                "Unduhan terlalu besar (maks 1 GB).",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val downloadId = UUID.randomUUID().toString()
        DownloadTracker.start(
            downloadId,
            fileNameFromContentDisposition(contentDisposition)
                ?: URLUtil.guessFileName(url, contentDisposition, mimeType),
            contentLength
        )
        pendingBlobDownloads[downloadId] = PendingBlobDownload(
            accountId = profileId,
            suggestedName = fileNameFromContentDisposition(contentDisposition)
                ?: URLUtil.guessFileName(url, contentDisposition, mimeType),
            mimeType = mimeType,
            expiresAtMs = System.currentTimeMillis() + BLOB_PENDING_TIMEOUT_MS,
            sourcePopup = sourcePopup
        )
        mainHandler.postDelayed({
            // Sesi yang tidak pernah mulai jangan hilang diam-diam:
            // beri tahu pengguna dan tutup popup sumbernya.
            val expired = pendingBlobDownloads.remove(downloadId)
            if (expired != null) {
                DownloadTracker.fail(downloadId, "waktu habis")
                expired.sourcePopup?.let { closePopup(it) }
                showToast(
                    context.applicationContext,
                    "Unduhan gagal dimulai (waktu habis), coba lagi dari halamannya",
                    long = true
                )
            }
        }, BLOB_PENDING_TIMEOUT_MS)
        webView.post {
            // WebView latar/detach bisa ter-pause; bangunkan agar JS
            // fetch chunk blob benar-benar jalan.
            runCatching {
                webView.resumeTimers()
                webView.onResume()
            }
            webView.evaluateJavascript(
                blobDownloadJs(downloadId, url, mimeType),
                null
            )
        }
    }

    private fun blobDownloadJs(downloadId: String, blobUrl: String, fallbackMime: String): String {
        val id = JSONObject.quote(downloadId)
        val url = JSONObject.quote(blobUrl)
        val mime = JSONObject.quote(fallbackMime)
        return """
            (function() {
              var downloadId = $id;
              var blobUrl = $url;
              var fallbackMime = $mime;
              function fail(message) {
                try {
                  window.MuseContainerBridge.onBlobDownloadError(downloadId, String(message || ''));
                } catch (e) {}
              }
              async function run() {
                try {
                  var anchorName = '';
                  var anchors = document.querySelectorAll('a[download]');
                  for (var i = 0; i < anchors.length; i++) {
                    if (anchors[i].href === blobUrl && anchors[i].getAttribute('download')) {
                      anchorName = anchors[i].getAttribute('download');
                      break;
                    }
                  }
                  var response = await fetch(blobUrl);
                  if (!response.ok) throw new Error('blob tidak bisa dibaca');
                  var blob = await response.blob();
                  var accepted = window.MuseContainerBridge.onBlobDownloadStart(
                    downloadId, anchorName, blob.type || fallbackMime, String(blob.size)
                  );
                  if (!accepted) return;
                  var chunkSize = 192 * 1024;
                  for (var offset = 0; offset < blob.size; offset += chunkSize) {
                    var buffer = await blob.slice(offset, offset + chunkSize).arrayBuffer();
                    var bytes = new Uint8Array(buffer);
                    var binary = '';
                    var step = 8 * 1024;
                    for (var j = 0; j < bytes.length; j += step) {
                      binary += String.fromCharCode.apply(null, bytes.subarray(j, j + step));
                    }
                    var ok = window.MuseContainerBridge.onBlobDownloadChunk(downloadId, btoa(binary));
                    if (!ok) return;
                  }
                  window.MuseContainerBridge.onBlobDownloadFinish(downloadId);
                } catch (e) {
                  fail(e && e.message ? e.message : e);
                }
              }
              run();
            })();
        """.trimIndent()
    }

    private fun handleBlobDownloadStart(
        appContext: Context,
        accountId: String,
        downloadId: String,
        anchorName: String,
        mimeType: String,
        sizeBytes: Long
    ): Boolean {
        val pending = pendingBlobDownloads.remove(downloadId) ?: return false
        if (pending.accountId != accountId || System.currentTimeMillis() > pending.expiresAtMs) {
            pending.sourcePopup?.let { closePopup(it) }
            showToast(
                appContext,
                "Unduhan gagal dimulai (sesi kedaluwarsa), coba lagi dari halamannya",
                long = true
            )
            return false
        }
        if (sizeBytes < 0 || sizeBytes > MAX_BLOB_DOWNLOAD_BYTES) {
            pending.sourcePopup?.let { closePopup(it) }
            showToast(
                appContext,
                "Unduhan terlalu besar (maks 1 GB).",
                long = true
            )
            return false
        }
        val effectiveMime = mimeType.trim().ifBlank { pending.mimeType.trim() }
            .ifBlank { "application/octet-stream" }
        val fileName = resolveBlobFileName(pending.suggestedName, anchorName, effectiveMime)
        val destination = runCatching {
            openDownloadDestination(appContext, fileName, effectiveMime)
        }.getOrNull()
        if (destination == null) {
            pending.sourcePopup?.let { closePopup(it) }
            showToast(appContext, "Gagal memulai unduhan $fileName")
            return false
        }
        val session = ActiveBlobDownload(
            accountId = accountId,
            fileName = fileName,
            mimeType = effectiveMime,
            expectedBytes = sizeBytes,
            destination = destination,
            sourcePopup = pending.sourcePopup
        )
        activeBlobDownloads[downloadId] = session
        DownloadTracker.start(downloadId, fileName, sizeBytes)
        mainHandler.postDelayed({
            val stale = activeBlobDownloads.remove(downloadId)
            if (stale != null) {
                DownloadTracker.fail(downloadId, "waktu habis")
                abortBlobDownload(appContext, stale)
                showToast(appContext, "Unduhan ${stale.fileName} gagal (waktu habis)", long = true)
            }
        }, BLOB_ACTIVE_TIMEOUT_MS)
        showToast(appContext, "Mengunduh $fileName")
        return true
    }

    private fun handleBlobDownloadChunk(
        appContext: Context,
        accountId: String,
        downloadId: String,
        base64Chunk: String
    ): Boolean {
        val session = activeBlobDownloads[downloadId] ?: return false
        if (session.accountId != accountId) return false
        if (base64Chunk.length > MAX_BLOB_CHUNK_BASE64_CHARS) {
            failBlobDownload(appContext, downloadId, session, "potongan data terlalu besar")
            return false
        }
        return synchronized(session) {
            val decoded = runCatching { Base64.decode(base64Chunk, Base64.DEFAULT) }.getOrNull()
            if (decoded == null) {
                failBlobDownload(appContext, downloadId, session, "data unduhan rusak")
                return@synchronized false
            }
            if (session.bytesWritten + decoded.size > MAX_BLOB_DOWNLOAD_BYTES ||
                (session.expectedBytes > 0 && session.bytesWritten + decoded.size > session.expectedBytes)
            ) {
                failBlobDownload(appContext, downloadId, session, "ukuran melebihi batas")
                return@synchronized false
            }
            runCatching {
                session.destination.stream.write(decoded)
                session.bytesWritten += decoded.size
                DownloadTracker.progress(
                    downloadId, session.bytesWritten, session.expectedBytes
                )
                true
            }.getOrElse {
                failBlobDownload(appContext, downloadId, session, "gagal menulis file")
                false
            }
        }
    }

    private fun handleBlobDownloadFinish(
        appContext: Context,
        accountId: String,
        downloadId: String
    ) {
        val session = activeBlobDownloads.remove(downloadId) ?: return
        if (session.accountId != accountId) {
            abortBlobDownload(appContext, session)
            return
        }
        synchronized(session) {
            if (session.expectedBytes > 0 && session.bytesWritten != session.expectedBytes) {
                DownloadTracker.fail(downloadId, "tidak lengkap")
                abortBlobDownload(appContext, session)
                showToast(appContext, "Unduhan ${session.fileName} gagal (tidak lengkap)", long = true)
                return
            }
            val published = runCatching {
                session.destination.stream.flush()
                session.destination.stream.close()
                publishDownloadDestination(appContext, session.destination)
                true
            }.getOrDefault(false)
            if (published) {
                DownloadTracker.finish(downloadId, session.destination.label)
                session.sourcePopup?.let { closePopup(it) }
                showToast(
                    appContext,
                    "Unduhan selesai: ${session.fileName} (${session.destination.label})",
                    long = true
                )
            } else {
                DownloadTracker.fail(downloadId, "gagal disimpan")
                abortBlobDownload(appContext, session)
                showToast(appContext, "Unduhan ${session.fileName} gagal disimpan", long = true)
            }
        }
    }

    private fun handleBlobDownloadError(
        appContext: Context,
        accountId: String,
        downloadId: String
    ) {
        val pending = pendingBlobDownloads.remove(downloadId)
        val session = activeBlobDownloads.remove(downloadId)
        if (pending != null && pending.accountId != accountId) {
            pending.sourcePopup?.let { closePopup(it) }
            return
        }
        pending?.sourcePopup?.let { closePopup(it) }
        if (session != null && session.accountId != accountId) {
            abortBlobDownload(appContext, session)
            return
        }
        if (session != null) abortBlobDownload(appContext, session)
        if (pending != null || session != null) {
            DownloadTracker.fail(downloadId)
            showToast(appContext, "Unduhan gagal, coba lagi dari halamannya", long = true)
        }
    }

    private fun failBlobDownload(
        appContext: Context,
        downloadId: String,
        session: ActiveBlobDownload,
        reason: String
    ) {
        activeBlobDownloads.remove(downloadId)
        DownloadTracker.fail(downloadId, reason)
        abortBlobDownload(appContext, session)
        showToast(appContext, "Unduhan ${session.fileName} gagal ($reason)", long = true)
    }

    private fun abortBlobDownload(appContext: Context, session: ActiveBlobDownload) {
        session.sourcePopup?.let { closePopup(it) }
        synchronized(session) {
            runCatching { session.destination.stream.close() }
            val dest = session.destination
            if (dest.mediaUri != null) {
                runCatching { appContext.contentResolver.delete(dest.mediaUri, null, null) }
            }
            if (dest.file != null) {
                runCatching { dest.file.delete() }
            }
        }
    }

    private fun abortBlobDownloadsForAccount(appContext: Context?, accountId: String) {
        val pendingMine = pendingBlobDownloads.entries
            .filter { it.value.accountId == accountId }
        pendingMine.forEach { (id, pending) ->
            pendingBlobDownloads.remove(id)
            pending.sourcePopup?.let { closePopup(it) }
        }
        val mine = activeBlobDownloads.entries.filter { it.value.accountId == accountId }
        mine.forEach { (id, session) ->
            activeBlobDownloads.remove(id)
            if (appContext != null) {
                abortBlobDownload(appContext, session)
            } else {
                synchronized(session) { runCatching { session.destination.stream.close() } }
            }
        }
    }

    private fun openDownloadDestination(
        appContext: Context,
        fileName: String,
        mimeType: String
    ): DownloadDestination {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = appContext.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            )
            if (uri != null) {
                val stream = appContext.contentResolver.openOutputStream(uri, "w")
                if (stream != null) {
                    return DownloadDestination(stream, mediaUri = uri, label = "folder Download")
                }
                runCatching { appContext.contentResolver.delete(uri, null, null) }
            }
        }
        // Android lama / MediaStore gagal: folder Download publik bila bisa
        // ditulis, kalau tidak folder Download khusus aplikasi.
        val publicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val candidates = listOfNotNull(
            publicDir,
            appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            File(appContext.filesDir, Environment.DIRECTORY_DOWNLOADS)
        )
        for (dir in candidates) {
            val file = runCatching {
                if (!dir.exists()) dir.mkdirs()
                uniqueFile(dir, fileName)
            }.getOrNull() ?: continue
            val stream = runCatching { FileOutputStream(file) }.getOrNull() ?: continue
            val label = if (dir == publicDir) "folder Download" else "folder Download aplikasi"
            return DownloadDestination(stream, file = file, label = label)
        }
        throw IllegalStateException("Tidak ada folder unduhan yang bisa ditulis")
    }

    private fun publishDownloadDestination(appContext: Context, destination: DownloadDestination) {
        val uri = destination.mediaUri ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            appContext.contentResolver.update(uri, values, null, null)
        }
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($index)$ext")
            index++
        }
        return candidate
    }

    private fun fileNameFromContentDisposition(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null
        val star = Regex("""filename\*\s*=\s*(?:UTF-8'')?([^;]+)""", RegexOption.IGNORE_CASE)
            .find(contentDisposition)?.groupValues?.getOrNull(1)?.trim()?.trim('"')
        if (!star.isNullOrBlank()) {
            return runCatching { URLDecoder.decode(star, "UTF-8") }.getOrDefault(star)
        }
        return Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
            .find(contentDisposition)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun resolveBlobFileName(
        suggestedName: String?,
        anchorName: String?,
        mimeType: String
    ): String {
        val extension = extensionForMime(mimeType)
        val generic = setOf("downloadfile", "blob", "download", "unnamed", "file")
        val candidates = listOf(anchorName, suggestedName)
        var chosen: String? = null
        for (candidate in candidates) {
            val clean = sanitizeFileName(candidate)
            if (clean.isBlank()) continue
            val base = clean.substringBeforeLast('.', clean).lowercase()
            if (base in generic) continue
            chosen = clean
            break
        }
        var name = chosen ?: "unduhan-${System.currentTimeMillis()}"
        val currentExt = name.substringAfterLast('.', "").lowercase()
        if (extension != null && (currentExt.isBlank() || currentExt == "bin")) {
            name = if (currentExt.isBlank()) "$name.$extension"
            else name.substringBeforeLast('.') + "." + extension
        }
        return name.take(180)
    }

    private fun sanitizeFileName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val leaf = raw.trim().replace('\\', '/').substringAfterLast('/')
        return leaf
            .replace(Regex("[\\u0000-\\u001F\\u007F<>:\"/\\\\|?*]"), "_")
            .trim()
            .trim('.')
    }

    private fun extensionForMime(mimeType: String): String? {
        val mime = mimeType.substringBefore(';').trim().lowercase()
        // Peta eksplisit dulu: MimeTypeMap di sebagian perangkat tidak
        // mengenal video/quicktime, video/x-matroska, dsb., sehingga
        // video blob bisa tersimpan tanpa ekstensi/.bin.
        val known = when (mime) {
            "application/vnd.android.package-archive" -> "apk"
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            "video/x-matroska" -> "mkv"
            "video/x-msvideo" -> "avi"
            "video/3gpp" -> "3gp"
            "audio/mpeg" -> "mp3"
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/ogg" -> "ogg"
            "audio/mp4", "audio/x-m4a" -> "m4a"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            else -> null
        }
        if (known != null) return known
        if (mime.isBlank() || mime == "application/octet-stream") return null
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    }

    private fun showToast(appContext: Context, message: String, long: Boolean = false) {
        mainHandler.post {
            Toast.makeText(
                appContext,
                message,
                if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
            ).show()
        }
    }

    private data class PendingBlobDownload(
        val accountId: String,
        val suggestedName: String?,
        val mimeType: String,
        val expiresAtMs: Long,
        val sourcePopup: WebView? = null
    )

    private class DownloadDestination(
        val stream: OutputStream,
        val mediaUri: Uri? = null,
        val file: File? = null,
        val label: String
    )

    private class ActiveBlobDownload(
        val accountId: String,
        val fileName: String,
        val mimeType: String,
        val expectedBytes: Long,
        val destination: DownloadDestination,
        val sourcePopup: WebView? = null
    ) {
        var bytesWritten: Long = 0L
    }

    /**
     * Light Browser bawaan aplikasi: browser ringan buatan kita di
     * dalam APK (tanpa aset pihak lain), dengan profil WebView
     * terpisah dari semua profil Muse. Unduhannya memakai jalur
     * enqueueDownload yang sama (http/https, blob, data:, batas
     * 1 GB, folder Download, toast) dengan fromLightBrowser = true
     * agar tidak dialihkan lagi ke dirinya sendiri.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreateLightBrowserWebView(
        context: Context,
        onProgressChanged: (Int) -> Unit,
        onUrlChanged: (String) -> Unit,
        onRendererGone: () -> Unit,
        onShowFileChooser: (
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: WebChromeClient.FileChooserParams
        ) -> Boolean
    ): WebView {
        lastAppContext = context.applicationContext
        lightBrowserProgressCallback = onProgressChanged
        lightBrowserUrlCallback = onUrlChanged
        lightBrowserRendererGoneCallback = onRendererGone

        lightBrowserWebView?.let { existing ->
            (existing.parent as? ViewGroup)?.removeView(existing)
            existing.post {
                existing.resumeTimers()
                existing.onResume()
                existing.requestLayout()
                existing.invalidate()
                if (existing.url.isNullOrBlank() || existing.url == "about:blank") {
                    existing.loadUrl(getLightBrowserSavedUrl(context))
                }
            }
            return existing
        }

        if (isMultiProfileSupported) {
            ProfileStore.getInstance().getOrCreateProfile(LIGHT_BROWSER_PROFILE_ID)
        }

        val webView = WebView(context).apply {
            // Profil terpisah dipasang sebelum menyentuh settings/navigasi
            // agar cookie Light Browser tidak campur sesi profil Muse.
            configureIsolatedProfile(this, LIGHT_BROWSER_PROFILE_ID)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setLayerType(View.LAYER_TYPE_NONE, null)
            overScrollMode = View.OVER_SCROLL_NEVER

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                allowFileAccess = false
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
            }

            addJavascriptInterface(
                MuseUsageBridge(context.applicationContext, LIGHT_BROWSER_PROFILE_ID),
                "MuseContainerBridge"
            )

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase() ?: return false
                    if (scheme == "https" || scheme == "http") return false
                    if ((scheme == "blob" || scheme == "data") && view != null) {
                        enqueueDownload(
                            context = context,
                            webView = view,
                            profileId = LIGHT_BROWSER_PROFILE_ID,
                            url = uri.toString(),
                            userAgent = view.settings.userAgentString ?: "",
                            contentDisposition = "",
                            mimeType = "",
                            contentLength = -1L,
                            fromLightBrowser = true
                        )
                        return true
                    }
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (!url.isNullOrBlank()) lightBrowserUrlCallback?.invoke(url)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (view != null && url?.startsWith("https://", ignoreCase = true) == true) {
                        view.evaluateJavascript(BLOB_URL_KEEPALIVE_JS, null)
                    }
                    if (!url.isNullOrBlank() && url != "about:blank") {
                        saveLightBrowserUrl(context, url)
                        lightBrowserUrlCallback?.invoke(url)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        Toast.makeText(
                            context,
                            "Gagal memuat halaman di Light Browser",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    val callback = lightBrowserRendererGoneCallback
                    destroyLightBrowserWebView(clearCache = false)
                    callback?.invoke()
                    return true
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    lightBrowserProgressCallback?.invoke(newProgress)
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    if (filePathCallback == null || fileChooserParams == null) {
                        return false
                    }
                    return onShowFileChooser(filePathCallback, fileChooserParams)
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?
                ): Boolean {
                    val parent = view ?: return false
                    val transport = resultMsg?.obj as? WebView.WebViewTransport
                        ?: return false
                    val popup = createPopupWebView(
                        context, LIGHT_BROWSER_PROFILE_ID, parent,
                        fromLightBrowser = true
                    )
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    if (window != null) {
                        popupWebViews.remove(window)
                        runCatching { window.destroy() }
                    }
                }
            }

            setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
                enqueueDownload(
                    context = context,
                    webView = this,
                    profileId = LIGHT_BROWSER_PROFILE_ID,
                    url = url,
                    userAgent = userAgent,
                    contentDisposition = contentDisposition,
                    mimeType = mimetype,
                    contentLength = contentLength,
                    fromLightBrowser = true
                )
            }
        }

        lightBrowserWebView = webView
        webView.loadUrl(getLightBrowserSavedUrl(context))
        return webView
    }

    private fun getLightBrowserSavedUrl(context: Context): String {
        val saved = context.applicationContext
            .getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)
            .getString(KEY_LIGHT_BROWSER_LAST_URL, null)
            ?.trim()
        return if (!saved.isNullOrBlank() &&
            (saved.startsWith("https://") || saved.startsWith("http://"))
        ) {
            saved
        } else {
            LIGHT_BROWSER_HOME_URL
        }
    }

    private fun saveLightBrowserUrl(context: Context, url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        context.applicationContext
            .getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIGHT_BROWSER_LAST_URL, url)
            .apply()
    }

    private fun destroyLightBrowserWebView(clearCache: Boolean) {
        abortBlobDownloadsForAccount(lastAppContext, LIGHT_BROWSER_PROFILE_ID)
        val webView = lightBrowserWebView ?: return
        lightBrowserWebView = null
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        webView.clearFormData()
        if (clearCache) {
            webView.clearCache(true)
        }
        webView.removeAllViews()
        webView.destroy()
    }

    /**
     * Bersihkan data Light Browser bawaan saja (cookie, storage,
     * cache, riwayat, alamat terakhir). Sesi profil Muse tidak
     * disentuh: profilnya terpisah. Bila perangkat tidak mendukung
     * multi-profile, cookie global TIDAK dihapus (itu akan me-logout
     * profil Muse), hanya cache/riwayat WebView ini yang dibersihkan.
     */
    fun clearLightBrowserData(context: Context) {
        lastAppContext = context.applicationContext
        destroyLightBrowserWebView(clearCache = true)
        context.applicationContext
            .getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_LIGHT_BROWSER_LAST_URL)
            .apply()
        if (isMultiProfileSupported) {
            val profileStore = ProfileStore.getInstance()
            val profile = runCatching {
                profileStore.getProfile(LIGHT_BROWSER_PROFILE_ID)
            }.getOrNull()
            if (profile != null) {
                profile.cookieManager.removeAllCookies(null)
                profile.cookieManager.flush()
                profile.webStorage.deleteAllData()
                runCatching { profileStore.deleteProfile(LIGHT_BROWSER_PROFILE_ID) }
            }
        }
        Toast.makeText(
            context,
            "Data Light Browser dibersihkan",
            Toast.LENGTH_SHORT
        ).show()
    }

    /**
     * Muat ulang WebView profil dari tombol refresh. Mengembalikan false
     * bila WebView-nya sudah tidak ada (mis. renderer mati) agar pemanggil
     * membuat ulang tampilannya. Cookie/sesi tidak disentuh.
     */
    fun refreshAccountWebView(context: Context, account: MuseAccount): Boolean {
        val webView = cachedWebViews[account.id] ?: return false
        loadRetryCounts.remove(account.id)
        webView.post {
            webView.resumeTimers()
            webView.onResume()
            val url = webView.url
            if (url.isNullOrBlank() || url == "about:blank") {
                webView.loadUrl(getSavedOrDefaultUrl(context, account))
            } else {
                webView.reload()
            }
            nudgeWebViewPaint(webView)
        }
        return true
    }

    /** Coba muat lagi halaman yang gagal, maks 3x dengan jeda bertahap. */
    private fun scheduleLoadRetry(context: Context, account: MuseAccount, webView: WebView) {
        val attempt = (loadRetryCounts[account.id] ?: 0) + 1
        if (attempt > MAX_LOAD_RETRIES) return
        loadRetryCounts[account.id] = attempt
        mainHandler.postDelayed({
            // Hanya bila instance yang sama masih terdaftar untuk akun ini.
            if (cachedWebViews[account.id] !== webView) return@postDelayed
            runCatching {
                webView.resumeTimers()
                webView.onResume()
                webView.loadUrl(getSavedOrDefaultUrl(context, account))
            }
        }, LOAD_RETRY_DELAY_MS * attempt)
    }

    /**
     * Setelah profil dibuka lagi, periksa isi DOM-nya. Bila benar-benar
     * kosong (blank hitam padahal URL ada), muat ulang sekali dengan
     * cooldown agar tidak berputar. Halaman yang sedang loading diberi
     * waktu dulu sebelum diperiksa.
     */
    private fun scheduleBlankCheck(context: Context, account: MuseAccount, webView: WebView) {
        mainHandler.postDelayed({
            if (cachedWebViews[account.id] !== webView) return@postDelayed
            if (webView.url.isNullOrBlank() || webView.url == "about:blank") return@postDelayed
            webView.evaluateJavascript(
                "(function(){try{var b=document.body;if(!b)return 0;" +
                    "return (b.children?b.children.length:0)+((b.innerText||'').trim().length>0?1:0);}catch(e){return -1;}})()"
            ) { result ->
                val contentScore = result?.trim()?.toIntOrNull() ?: -1
                if (contentScore != 0) return@evaluateJavascript
                val now = System.currentTimeMillis()
                val last = lastBlankReloadAt[account.id] ?: 0L
                if (now - last < BLANK_RELOAD_COOLDOWN_MS) return@evaluateJavascript
                lastBlankReloadAt[account.id] = now
                runCatching {
                    webView.resumeTimers()
                    webView.onResume()
                    webView.loadUrl(getSavedOrDefaultUrl(context, account))
                }
            }
        }, BLANK_CHECK_DELAY_MS)
    }

    fun pauseOtherWebViews(exceptId: String? = null) {
        cachedWebViews.forEach { (id, webView) ->
            if (id != exceptId) {
                runCatching { webView.onPause() }
            }
        }
    }

    fun pauseAllWebViews(exceptIds: Set<String> = emptySet()) {
        cachedWebViews.forEach { (id, webView) ->
            if (id !in exceptIds) {
                runCatching { webView.onPause() }
            }
        }
    }

    fun nudgeWarmWebViews(accountIds: Set<String>) {
        accountIds.forEach { id ->
            val webView = cachedWebViews[id] ?: return@forEach
            runCatching {
                webView.resumeTimers()
                webView.onResume()
                nudgeWebViewPaint(webView)
                webView.evaluateJavascript("window.dispatchEvent(new Event('focus'));", null)
            }
        }
    }

    fun resumeActiveWebView(accountId: String) {
        val webView = cachedWebViews[accountId] ?: return
        runCatching {
            setWebViewFocusability(webView, allowFocus = true)
            nudgeWebViewPaint(webView)
        }
    }

    /**
     * Paket smooth: hanya akun yang sedang dibuka atau sedang dispatch
     * grup yang full awake; profil hangat lain di-pause (timer/layout
     * berhenti) agar tidak makan GPU/CPU saat scroll chat. Dispatch
     * berikutnya membangunkan lagi lewat prepare + efek state di
     * MainActivity. Badge persetujuan/unread profil yang istirahat bisa
     * terlambat sampai profil itu dibangunkan/dibuka.
     */
    fun applyBackgroundRestState(activeAccountId: String?, awakeAccountIds: Set<String>) {
        cachedWebViews.forEach { (id, webView) ->
            runCatching {
                if (id == activeAccountId || id in awakeAccountIds) {
                    webView.resumeTimers()
                    webView.onResume()
                } else {
                    webView.onPause()
                }
            }
        }
    }

    fun resumeAllWarmWebViews() {
        cachedWebViews.values.forEach { webView ->
            runCatching {
                webView.resumeTimers()
                webView.onResume()
            }
        }
    }

    private fun setWebViewFocusability(webView: WebView, allowFocus: Boolean) {
        if (!allowFocus) {
            webView.clearFocus()
        }
        webView.isFocusable = allowFocus
        webView.isFocusableInTouchMode = allowFocus
        webView.descendantFocusability = if (allowFocus) {
            ViewGroup.FOCUS_BEFORE_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    fun attachToBackgroundHost(accountId: String, host: ViewGroup) {
        val webView = cachedWebViews[accountId] ?: return
        runCatching {
            setWebViewFocusability(webView, allowFocus = false)
            val currentParent = webView.parent as? ViewGroup
            if (currentParent !== host) {
                currentParent?.removeView(webView)
                // Ukuran latar kecil (bukan MATCH_PARENT): compositing GPU
                // jauh lebih ringan saat scroll; composer muse.ai tetap
                // terdeteksi di viewport 320x480dp ini.
                val density = webView.resources.displayMetrics.density
                host.addView(
                    webView,
                    ViewGroup.LayoutParams(
                        (320 * density).toInt(),
                        (480 * density).toInt()
                    )
                )
            }
            webView.visibility = View.VISIBLE
            setAccountBackgroundState(accountId, inBackground = true)
        }
    }

    fun setAccountBackgroundState(accountId: String, inBackground: Boolean) {
        val webView = cachedWebViews[accountId] ?: return
        runCatching {
            webView.evaluateJavascript(
                "window.__museSetBackground && window.__museSetBackground($inBackground);",
                null
            )
        }
    }

    fun syncAccountUsageById(accountId: String): Boolean {
        val webView = cachedWebViews[accountId] ?: return false
        scanUsageNow(webView)
        return true
    }

    private fun nudgeWebViewPaint(webView: WebView) {
        webView.resumeTimers()
        webView.onResume()
        webView.post {
            webView.requestLayout()
            webView.invalidate()
            webView.evaluateJavascript(
                "(function(){try{requestAnimationFrame(function(){if(document.documentElement){document.documentElement.style.opacity='0.999';requestAnimationFrame(function(){document.documentElement.style.opacity='';});}});}catch(e){}})()",
                null
            )
        }
    }

    private fun evictOldestWarmIfNeeded(exceptId: String) {
        while (cachedWebViews.size >= MAX_WARM_WEBVIEWS) {
            val victim = cachedWebViews.keys.firstOrNull { it != exceptId } ?: break
            destroyWebView(victim, clearCache = false)
        }
    }

    fun flushAllCookies() {
        if (isMultiProfileSupported) {
            val store = ProfileStore.getInstance()
            (cachedWebViews.keys + LIGHT_BROWSER_PROFILE_ID).forEach { id ->
                runCatching { store.getProfile(id)?.cookieManager?.flush() }
            }
        } else {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    fun destroyWebView(profileId: String, clearCache: Boolean = true) {
        abortBlobDownloadsForAccount(lastAppContext, profileId)
        loadRetryCounts.remove(profileId)
        progressCallbacks.remove(profileId)
        usageCallbacks.remove(profileId)
        syncFailedCallbacks.remove(profileId)
        rendererGoneCallbacks.remove(profileId)
        val webView = cachedWebViews.remove(profileId) ?: return
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        if (clearCache) {
            webView.clearCache(true)
        }
        webView.removeAllViews()
        webView.destroy()
    }

    fun resetOrDeleteProfile(profileId: String) {
        destroyWebView(profileId, clearCache = true)

        if (isMultiProfileSupported) {
            val profileStore = ProfileStore.getInstance()
            val profile = runCatching { profileStore.getProfile(profileId) }.getOrNull()
            if (profile != null) {
                profile.cookieManager.removeAllCookies(null)
                profile.cookieManager.flush()
                profile.webStorage.deleteAllData()
                runCatching { profileStore.deleteProfile(profileId) }
            }
        } else {
            val cookieManager = CookieManager.getInstance()
            cookieManager.removeAllCookies(null)
            cookieManager.flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    fun destroyAll() {
        val keys = cachedWebViews.keys.toList()
        keys.forEach { destroyWebView(it, clearCache = false) }
        destroyLightBrowserWebView(clearCache = false)
        popupWebViews.toList().forEach { closePopup(it) }
    }

    fun getSavedOrDefaultUrl(context: Context, account: MuseAccount): String =
        resolveInitialUrl(context, account)

    private fun saveLastMuseUrl(context: Context, accountId: String, rawUrl: String?) {
        val url = rawUrl?.trim() ?: return
        if (!url.startsWith("https://") || !url.contains("muse.ai", ignoreCase = true)) return
        val lower = url.lowercase()
        if (lower.contains("/login") || lower.contains("/signin") || lower.contains("/auth") || lower.contains("/oauth") || lower.contains("/logout")) {
            return
        }
        context.applicationContext
            .getSharedPreferences(PREFS_LAST_URLS, Context.MODE_PRIVATE)
            .edit()
            .putString(accountId, url)
            .apply()
    }

    fun clearSavedUrl(context: Context, accountId: String) {
        context.applicationContext
            .getSharedPreferences(PREFS_LAST_URLS, Context.MODE_PRIVATE)
            .edit()
            .remove(accountId)
            .apply()
    }

    fun scanUsageNow(webView: WebView) {
        webView.evaluateJavascript(USAGE_OBSERVER_JS) {
            webView.evaluateJavascript("window.__museSyncUsageNow && window.__museSyncUsageNow(true)", null)
        }
    }

    private inner class MuseUsageBridge(
        private val appContext: Context,
        private val accountId: String
    ) {
        @JavascriptInterface
        fun onUrlChanged(url: String) {
            saveLastMuseUrl(appContext, accountId, url)
        }

        @JavascriptInterface
        fun onBlobDownloadStart(
            downloadId: String,
            anchorName: String,
            mimeType: String,
            // Ukuran dikirim sebagai teks: blob.size JS bisa melewati
            // rentang Int Java dan overflow jadi negatif.
            sizeBytes: String
        ): Boolean = handleBlobDownloadStart(
            appContext, accountId, downloadId, anchorName, mimeType,
            sizeBytes.toLongOrNull() ?: -1L
        )

        @JavascriptInterface
        fun onBlobDownloadChunk(downloadId: String, base64Chunk: String): Boolean =
            handleBlobDownloadChunk(appContext, accountId, downloadId, base64Chunk)

        @JavascriptInterface
        fun onBlobDownloadFinish(downloadId: String) {
            handleBlobDownloadFinish(appContext, accountId, downloadId)
        }

        @JavascriptInterface
        fun onBlobDownloadError(downloadId: String, message: String) {
            handleBlobDownloadError(appContext, accountId, downloadId)
        }
        @JavascriptInterface
        fun onUsageParsed(jsonPayload: String, isManual: Boolean) {
            val parsed = runCatching {
                val obj = JSONObject(jsonPayload)
                MuseUsageQuota(
                    planName = obj.optString("planName", "").trim(),
                    weeklyUsedPercent = if (obj.has("weeklyUsedPercent") && !obj.isNull("weeklyUsedPercent")) {
                        obj.optInt("weeklyUsedPercent").coerceIn(0, 100)
                    } else {
                        null
                    },
                    weeklyResetText = obj.optString("weeklyResetText", "").trim(),
                    additionalUsedPercent = if (obj.has("additionalUsedPercent") && !obj.isNull("additionalUsedPercent")) {
                        obj.optInt("additionalUsedPercent").coerceIn(0, 100)
                    } else {
                        null
                    },
                    additionalLeftText = obj.optString("additionalLeftText", "").trim(),
                    additionalPermanent = obj.optBoolean("additionalPermanent", false),
                    syncedAtEpochMs = System.currentTimeMillis()
                )
            }.getOrNull() ?: return

            if (parsed.weeklyUsedPercent == null && parsed.additionalUsedPercent == null) return

            mainHandler.post {
                usageCallbacks[accountId]?.invoke(parsed, isManual)
            }
        }

        @JavascriptInterface
        fun onSyncFailed() {
            mainHandler.post {
                syncFailedCallbacks[accountId]?.invoke()
            }
        }

        @JavascriptInterface
        fun onIdentityDetected(name: String) {
            val clean = name.trim()
            if (clean.isEmpty()) return
            postToWebView { identityCallbacks[accountId]?.invoke(clean) }
        }

        @JavascriptInterface
        fun onSessionStatus(vmState: String?, vmName: String?, expired: Boolean) {
            val cleanState = vmState?.trim()?.takeIf { it.isNotEmpty() }
            val cleanName = vmName?.trim()?.takeIf { it.isNotEmpty() }
            postToWebView { sessionStatusCallbacks[accountId]?.invoke(cleanState, cleanName, expired) }
        }

        @JavascriptInterface
        fun onIncomingMessage(preview: String) {
            val clean = preview.trim()
            postToWebView { incomingMessageCallbacks[accountId]?.invoke(clean) }
        }

        @JavascriptInterface
        fun onApprovalsUpdated(count: Int) {
            postToWebView { approvalsCallbacks[accountId]?.invoke(count.coerceAtLeast(0)) }
        }

        @JavascriptInterface
        fun onScheduledTasksUpdated(tasksJson: String) {
            val list = runCatching {
                val arr = org.json.JSONArray(tasksJson)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, "").trim()
                        if (item.isNotEmpty()) add(item)
                    }
                }
            }.getOrDefault(emptyList())
            postToWebView { scheduledTasksCallbacks[accountId]?.invoke(list) }
        }

        private fun postToWebView(block: () -> Unit) {
            mainHandler.post(block)
        }
    }

    companion object {
        private const val MAX_WARM_WEBVIEWS = 6
        private const val PREFS_LAST_URLS = "muse_last_urls"
        private const val MAX_LOAD_RETRIES = 3
        private const val LOAD_RETRY_DELAY_MS = 1_500L
        private const val BLANK_CHECK_DELAY_MS = 2_500L
        private const val BLANK_RELOAD_COOLDOWN_MS = 15_000L
        private const val MAX_BLOB_DOWNLOAD_BYTES = 1024L * 1024L * 1024L
        private const val MAX_BLOB_CHUNK_BASE64_CHARS = 1024 * 1024
        private const val BLOB_PENDING_TIMEOUT_MS = 5 * 60 * 1000L
        private const val BLOB_ACTIVE_TIMEOUT_MS = 30 * 60 * 1000L
        private const val PREFS_APP = "muse_app_prefs"
        private const val KEY_LIGHT_BROWSER_DOWNLOAD = "light_browser_download_enabled"
        private const val KEY_LIGHT_BROWSER_LAST_URL = "light_browser_last_url"
        const val LIGHT_BROWSER_PROFILE_ID = "light-browser-built-in"
        const val LIGHT_BROWSER_HOME_URL = "https://duckduckgo.com/"

        /**
         * Default ON: pengguna secara eksplisit meminta unduhan
         * http/https dibuka di Light Browser bawaan aplikasi.
         * Bisa dimatikan di Pengaturan; blob/data tetap selalu
         * diunduh langsung di aplikasi.
         */
        fun isLightBrowserDownloadEnabled(context: Context): Boolean =
            context.applicationContext
                .getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)
                .getBoolean(KEY_LIGHT_BROWSER_DOWNLOAD, true)

        fun setLightBrowserDownloadEnabled(context: Context, enabled: Boolean) {
            context.applicationContext
                .getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_LIGHT_BROWSER_DOWNLOAD, enabled)
                .apply()
        }

        // Tunda pencabutan blob URL 2 menit agar JS unduhan sempat
        // fetch isinya; pencabutan asli tetap dijalankan sesudahnya.
        private val BLOB_URL_KEEPALIVE_JS = """
            (function() {
              if (window.__museBlobKeepaliveInstalled) return;
              window.__museBlobKeepaliveInstalled = true;
              try {
                var originalRevoke = URL.revokeObjectURL.bind(URL);
                URL.revokeObjectURL = function(url) {
                  setTimeout(function() {
                    try { originalRevoke(url); } catch (e) {}
                  }, 120000);
                };
              } catch (e) {}
            })();
        """.trimIndent()

        fun resolveInitialUrl(context: Context, account: MuseAccount): String {
            val saved = context.applicationContext
                .getSharedPreferences(PREFS_LAST_URLS, Context.MODE_PRIVATE)
                .getString(account.id, null)
                ?.trim()
            return if (!saved.isNullOrBlank() && saved.startsWith("https://") && saved.contains("muse.ai", ignoreCase = true)) {
                saved
            } else {
                account.targetUrl
            }
        }
        private val USAGE_OBSERVER_JS = """
            (function() {
              if (!location.hostname || location.hostname.indexOf('muse.ai') === -1) return;

              if (!window.__museVisibilityPatched) {
                window.__museVisibilityPatched = true;
                try {
                  Object.defineProperty(document, 'hidden', { configurable: true, get: function() { return false; } });
                  Object.defineProperty(document, 'visibilityState', { configurable: true, get: function() { return 'visible'; } });
                } catch (e) {}
              }

              if (!window.__museUrlTrackerInstalled) {
                window.__museUrlTrackerInstalled = true;
                var notifyUrl = function() {
                  try {
                    if (window.MuseContainerBridge && window.MuseContainerBridge.onUrlChanged) {
                      window.MuseContainerBridge.onUrlChanged(String(location.href || ''));
                    }
                  } catch (e) {}
                };
                var origPush = history.pushState;
                var origReplace = history.replaceState;
                if (origPush) {
                  history.pushState = function() {
                    var r = origPush.apply(this, arguments);
                    notifyUrl();
                    return r;
                  };
                }
                if (origReplace) {
                  history.replaceState = function() {
                    var r = origReplace.apply(this, arguments);
                    notifyUrl();
                    return r;
                  };
                }
                window.addEventListener('popstate', notifyUrl);
                notifyUrl();
              }

              var FALLBACK_SUB_ACTION_ID = '406cd44441421b58cea8309747129141947de9f499';

              function parseSubscriptionObject(sub) {
                if (!sub || typeof sub !== 'object') return null;
                var usage = sub.usage || {};
                var weeklyPct = typeof usage.percentUsed === 'number' ? Math.round(usage.percentUsed) : null;
                if (weeklyPct === null && typeof sub.usageRowValueLabel === 'string') {
                  var wm = sub.usageRowValueLabel.match(/(\d{1,3})\s*%/);
                  if (wm) weeklyPct = parseInt(wm[1], 10);
                }

                var resetText = '';
                if (typeof sub.statusSubtitle === 'string' && sub.statusSubtitle.trim()) {
                  resetText = sub.statusSubtitle
                    .replace(/^weekly\s+limit\s+resets?(?:\s+on)?\s+/i, '')
                    .replace(/^resets?(?:\s+on)?\s+/i, '')
                    .trim();
                } else if (typeof usage.resetsAt === 'number' && usage.resetsAt > 0) {
                  try {
                    var d = new Date(usage.resetsAt * 1000);
                    resetText = d.toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
                  } catch (e) {}
                }

                var planName = '';
                if (typeof sub.usageRowLabel === 'string' && sub.usageRowLabel.trim()) {
                  planName = sub.usageRowLabel.trim();
                } else if (sub.tier && typeof sub.tier.name === 'string') {
                  planName = sub.tier.name.trim();
                }

                var addPct = null;
                var addLeft = '';
                if (typeof sub.topupRowValueLabel === 'string' && sub.topupRowValueLabel.trim()) {
                  var am = sub.topupRowValueLabel.match(/(\d{1,3})\s*%\s*used(?:\s*\(([^)]+)\))?/i);
                  if (am) {
                    addPct = parseInt(am[1], 10);
                    if (am[2]) addLeft = am[2].trim();
                  } else {
                    addLeft = sub.topupRowValueLabel.trim();
                  }
                }
                if (addPct === null && typeof sub.topupTotal === 'number' && sub.topupTotal > 0 && typeof sub.topupBalance === 'number') {
                  addPct = Math.max(0, Math.min(100, Math.round((1 - (sub.topupBalance / sub.topupTotal)) * 100)));
                }
                var addPermanent = !!(
                  (typeof sub.topupTotal === 'number' && sub.topupTotal > 0) ||
                  (typeof sub.topupBalance === 'number' && sub.topupBalance > 0) ||
                  (typeof sub.topupRowLabel === 'string' && sub.topupRowLabel.trim())
                );

                if (weeklyPct === null && addPct === null) return null;
                return {
                  planName: planName,
                  weeklyUsedPercent: weeklyPct,
                  weeklyResetText: resetText,
                  additionalUsedPercent: addPct,
                  additionalLeftText: addLeft,
                  additionalPermanent: addPermanent
                };
              }

              function parseRscText(text) {
                if (!text || text.indexOf('"subscription"') === -1) return null;
                var lines = text.split(/\r?\n/);
                for (var i = 0; i < lines.length; i++) {
                  var line = lines[i].trim();
                  var colonIdx = line.indexOf(':');
                  var jsonPart = colonIdx > 0 && colonIdx <= 4 ? line.slice(colonIdx + 1) : line;
                  if (jsonPart.charAt(0) !== '{') continue;
                  try {
                    var parsed = JSON.parse(jsonPart);
                    if (parsed && parsed.subscription) {
                      return parseSubscriptionObject(parsed.subscription);
                    }
                  } catch (e) {}
                }
                return null;
              }

              function extractDomUsage() {
                var body = document.body;
                if (!body) return null;
                var rawText = body.innerText || '';
                if (!rawText || (rawText.indexOf('% used') === -1 && rawText.indexOf('Weekly limit') === -1)) {
                  return null;
                }

                var lines = rawText.split(/\r?\n/).map(function(s) { return s.trim(); }).filter(Boolean);
                var usageIdx = -1;
                for (var i = 0; i < lines.length; i++) {
                  if (/^usage$/i.test(lines[i])) {
                    usageIdx = i;
                    break;
                  }
                }

                var slice = usageIdx >= 0 ? lines.slice(usageIdx + 1, usageIdx + 24) : lines;
                var endIdx = slice.length;
                for (var j = 0; j < slice.length; j++) {
                  if (/^(language|appearance|meta account|redeem invite code)$/i.test(slice[j])) {
                    endIdx = j;
                    break;
                  }
                }
                var block = slice.slice(0, endIdx);
                var addIdx = -1;
                for (var k = 0; k < block.length; k++) {
                  if (/additional\s+tokens/i.test(block[k])) {
                    addIdx = k;
                    break;
                  }
                }

                var weeklyLines = addIdx >= 0 ? block.slice(0, addIdx) : block;
                var addLines = addIdx >= 0 ? block.slice(addIdx) : [];

                var weeklyText = weeklyLines.join('\n');
                var addText = addLines.join('\n');

                var weeklyPctMatch = weeklyText.match(/(\d{1,3})\s*%\s*used/i);
                var weeklyResetMatch = weeklyText.match(/weekly\s+limit\s+resets?(?:\s+on)?\s+([^\n]+)/i);
                var planName = '';
                for (var p = 0; p < weeklyLines.length; p++) {
                  var line = weeklyLines[p];
                  if (/%|\bweekly\b|\bupgrade\b|\bnever expires\b/i.test(line)) continue;
                  if (line.length >= 2 && line.length <= 36) {
                    planName = line;
                    break;
                  }
                }

                var addPctMatch = addText.match(/(\d{1,3})\s*%\s*used(?:\s*\(([^)]+)\))?/i);
                var addLeftMatch = addText.match(/\(([^)]*(?:left|tokens)[^)]*)\)/i);
                var addPermanent = /never\s+expires/i.test(addText);

                var weeklyPct = weeklyPctMatch ? parseInt(weeklyPctMatch[1], 10) : null;
                var addPct = addPctMatch ? parseInt(addPctMatch[1], 10) : null;
                if (weeklyPct === null && addPct === null) return null;

                return {
                  planName: planName,
                  weeklyUsedPercent: weeklyPct,
                  weeklyResetText: weeklyResetMatch ? weeklyResetMatch[1].trim() : '',
                  additionalUsedPercent: addPct,
                  additionalLeftText: addPctMatch && addPctMatch[2]
                    ? addPctMatch[2].trim()
                    : (addLeftMatch ? addLeftMatch[1].trim() : ''),
                  additionalPermanent: addPermanent
                };
              }

              function emitQuota(parsed, isManual) {
                if (!parsed) return false;
                var key = JSON.stringify(parsed);
                if (isManual || window.__museLastUsagePayload !== key) {
                  window.__museLastUsagePayload = key;
                  if (window.MuseContainerBridge && window.MuseContainerBridge.onUsageParsed) {
                    window.MuseContainerBridge.onUsageParsed(key, !!isManual);
                  }
                }
                return true;
              }

              async function resolveSubscriptionActionId() {
                if (window.__museSubActionId) return window.__museSubActionId;
                try {
                  var scripts = document.querySelectorAll('script[src*="/_next/static/"]');
                  for (var i = 0; i < scripts.length; i++) {
                    var src = scripts[i].src;
                    if (!src) continue;
                    try {
                      var res = await window.__museRawFetch(src, { cache: 'force-cache' });
                      var txt = await res.text();
                      var m = txt.match(/["']([0-9a-f]{40,42})["'][^;\n]{0,120}"fetchSubscriptionAction"/);
                      if (m && m[1]) {
                        window.__museSubActionId = m[1];
                        return m[1];
                      }
                    } catch (e) {}
                  }
                } catch (e) {}
                return FALLBACK_SUB_ACTION_ID;
              }

              async function fetchQuotaDirect(isManual) {
                if (window.__museQuotaFetching) return false;
                window.__museQuotaFetching = true;
                try {
                  var actionId = await resolveSubscriptionActionId();
                  var endpoints = [location.pathname || '/', '/'];
                  for (var ei = 0; ei < endpoints.length; ei++) {
                    var res = await window.__museRawFetch(endpoints[ei], {
                      method: 'POST',
                      credentials: 'include',
                      headers: {
                        'Accept': 'text/x-component',
                        'Content-Type': 'text/plain;charset=UTF-8',
                        'Next-Action': actionId
                      },
                      body: JSON.stringify([{ includeAgreement: false }])
                    });
                    if (res && res.ok) {
                      var txt = await res.text();
                      var parsed = parseRscText(txt);
                      if (parsed) {
                        return emitQuota(parsed, isManual);
                      }
                    }
                  }
                } catch (e) {
                } finally {
                  window.__museQuotaFetching = false;
                }
                return false;
              }

              window.__museSyncUsageNow = async function(isManual) {
                var ok = await fetchQuotaDirect(isManual);
                if (!ok) {
                  var domParsed = extractDomUsage();
                  ok = emitQuota(domParsed, isManual);
                }
                if (!ok && isManual && window.MuseContainerBridge && window.MuseContainerBridge.onSyncFailed) {
                  window.MuseContainerBridge.onSyncFailed();
                }
                return ok;
              };

              if (!window.__museRawFetch) {
                window.__museRawFetch = window.fetch.bind(window);
                window.fetch = async function() {
                  var args = arguments;
                  var url = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || '';
                  var res = await window.__museRawFetch.apply(window, args);
                  try {
                    if (url && url.indexOf('/api/session') !== -1) {
                      var sClone = res.clone();
                      sClone.json().then(function(sData) {
                        if (window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                          window.MuseContainerBridge.onSessionStatus(
                            sData && (sData.vm_state || sData.status) ? String(sData.vm_state || sData.status) : '',
                            sData && sData.vm_name ? String(sData.vm_name) : '',
                            res.status === 401
                          );
                        }
                      }).catch(function() {
                        if (res.status === 401 && window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                          window.MuseContainerBridge.onSessionStatus('', '', true);
                        }
                      });
                    } else if (res.status === 401 && url && url.indexOf('muse.ai') !== -1) {
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                        window.MuseContainerBridge.onSessionStatus('', '', true);
                      }
                    }
                    if (url && (url === '/' || url.indexOf('muse.ai/') !== -1) && url.indexOf('/api/falco') === -1) {
                      var clone = res.clone();
                      clone.text().then(function(txt) {
                        var subParsed = parseRscText(txt);
                        if (subParsed) {
                          emitQuota(subParsed, false);
                        } else if (/\/api\/hatch\/.*(chat|message|run|agent|stream)/i.test(url)) {
                          if (window.__musePostChatTimer) clearTimeout(window.__musePostChatTimer);
                          window.__musePostChatTimer = setTimeout(function() {
                            window.__museSyncUsageNow(false);
                          }, 2200);
                        }
                      }).catch(function() {});
                    }
                  } catch (e) {}
                  return res;
                };
              }

              if (!window.__museUsageObserverInstalled) {
                window.__museUsageObserverInstalled = true;
                var timer = null;
                var observer = new MutationObserver(function() {
                  if (timer) clearTimeout(timer);
                  timer = setTimeout(function() {
                    var domParsed = extractDomUsage();
                    if (domParsed) emitQuota(domParsed, false);
                  }, 500);
                });
                if (document.body) {
                  observer.observe(document.body, { childList: true, subtree: true, characterData: true });
                }
              }

              if (!window.__museExtendedObserversInstalled) {
                window.__museExtendedObserversInstalled = true;
                window.__musePageSettled = false;
                window.__museInBackground = false;
                window.__museBgBaselineText = '';
                window.__museBgLastEmittedText = '';
                window.__museBgPollTimer = null;
                window.__museLastAssistantCount = 0;
                window.__museLastAssistantText = '';
                window.__musePendingPreview = '';
                window.__museReplyDebounce = null;
                window.__museLastIdentity = '';
                window.__museLastApprovals = -1;
                window.__museLastTasksJson = '';

                function queryAssistantNodes() {
                  var primary = document.querySelectorAll(
                    '[data-message-item][data-message-role="assistant"], ' +
                    '[data-message-author-role="assistant"], ' +
                    '[data-testid*="assistant-message" i], ' +
                    '[aria-label*="Assistant message" i], ' +
                    '[data-role="assistant"]'
                  );
                  if (primary && primary.length > 0) return primary;
                  return document.querySelectorAll('main [class*="prose"], main article');
                }

                function extractCleanText(el) {
                  if (!el) return '';
                  return String(el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
                }

                function getReadableBodyText() {
                  try {
                    var root = document.querySelector('main') || document.body;
                    if (!root) return '';
                    var raw = String(root.innerText || '').replace(/\b\d{1,2}:\d{2}(?::\d{2})?\b/g, '').replace(/\s+/g, ' ').trim();
                    return raw;
                  } catch (e) {
                    return '';
                  }
                }

                function checkBackgroundBodyDelta() {
                  try {
                    if (!window.__museInBackground || !window.__museBgReady) return;
                    var nowText = getReadableBodyText();
                    if (!nowText) return;
                    if (!window.__museBgBaselineText) {
                      window.__museBgBaselineText = nowText;
                      return;
                    }
                    // Only trigger when genuinely new reply text is added (length grows by >= 12 chars)
                    var grew = nowText.length - window.__museBgBaselineText.length >= 12;
                    var tailNow = nowText.slice(-140);
                    if (grew && tailNow !== window.__museBgLastEmittedText) {
                      window.__museBgBaselineText = nowText;
                      window.__museBgLastEmittedText = tailNow;
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onIncomingMessage) {
                        window.MuseContainerBridge.onIncomingMessage(tailNow);
                      }
                    }
                  } catch (e) {}
                }

                window.__museSetBackground = function(inBg) {
                  window.__museInBackground = !!inBg;
                  window.__museBgReady = false;
                  if (window.__museBgPollTimer) {
                    clearInterval(window.__museBgPollTimer);
                    window.__museBgPollTimer = null;
                  }
                  if (window.__museBgArmTimer) {
                    clearTimeout(window.__museBgArmTimer);
                    window.__museBgArmTimer = null;
                  }
                  if (window.__museReplyDebounce) {
                    clearTimeout(window.__museReplyDebounce);
                    window.__museReplyDebounce = null;
                  }
                  if (window.__museInBackground) {
                    // Snapshot baseline immediately and arm after 800ms settle to ignore leaving transitions
                    window.__museBgBaselineText = getReadableBodyText();
                    window.__museBgLastEmittedText = window.__museBgBaselineText.slice(-140);
                    window.__museBgArmTimer = setTimeout(function() {
                      if (!window.__museInBackground) return;
                      window.__museBgReady = true;
                      window.__museBgPollTimer = setInterval(checkBackgroundBodyDelta, 1500);
                    }, 800);
                  } else {
                    window.__museBgBaselineText = '';
                    window.__museBgLastEmittedText = '';
                    var msgs = queryAssistantNodes();
                    window.__museLastAssistantCount = msgs.length;
                    window.__museLastAssistantText = msgs.length > 0 ? extractCleanText(msgs[msgs.length - 1]) : '';
                  }
                };

                function probeSessionOnce() {
                  try {
                    if (window.__museSessionProbed) return;
                    window.__museSessionProbed = true;
                    window.__museRawFetch('/api/session', { credentials: 'include' }).then(function(r) {
                      if (!r.ok) {
                        if (r.status === 401 && window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                          window.MuseContainerBridge.onSessionStatus('', '', true);
                        }
                        return null;
                      }
                      return r.json();
                    }).then(function(sData) {
                      if (sData && window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                        var st = sData.vm_state || sData.status || (sData.vm && sData.vm.state) || '';
                        var nm = sData.vm_name || (sData.vm && sData.vm.name) || '';
                        if (st || nm) {
                          window.MuseContainerBridge.onSessionStatus(String(st), String(nm), false);
                        }
                      }
                    }).catch(function() {});
                  } catch (e) {}
                }

                function detectIdentity() {
                  try {
                    var t = document.title || '';
                    var m = t.match(/Chat\s*[—\-]\s*(.+)$/i);
                    var name = m && m[1] ? m[1].trim() : '';
                    if (!name) {
                      var idEl = document.querySelector('[data-testid="hatch-status-panel-sliding-surface"] [data-testid*="identity"], header [data-testid*="user"]');
                      if (idEl && idEl.textContent) name = idEl.textContent.trim().split('\n')[0].trim();
                    }
                    if (name && name !== window.__museLastIdentity && window.MuseContainerBridge && window.MuseContainerBridge.onIdentityDetected) {
                      window.__museLastIdentity = name;
                      window.MuseContainerBridge.onIdentityDetected(name);
                    }
                  } catch (e) {}
                }

                function detectPanelState() {
                  try {
                    var panel = document.querySelector('[data-testid="hatch-status-panel-sliding-surface"]');
                    if (!panel) return;
                    var text = panel.innerText || '';
                    var apprMatch = text.match(/Approvals?\s*\(?(\d+)\)?/i);
                    var apprCount = apprMatch ? parseInt(apprMatch[1], 10) : 0;
                    if (apprCount !== window.__museLastApprovals && window.MuseContainerBridge && window.MuseContainerBridge.onApprovalsUpdated) {
                      window.__museLastApprovals = apprCount;
                      window.MuseContainerBridge.onApprovalsUpdated(apprCount);
                    }
                    var tasks = [];
                    var headings = panel.querySelectorAll('h3');
                    for (var i = 0; i < headings.length; i++) {
                      var ht = (headings[i].textContent || '').trim();
                      if (/scheduled tasks?/i.test(ht)) {
                        tasks.push(ht);
                        var nextEl = headings[i].nextElementSibling;
                        if (nextEl) {
                          var items = nextEl.querySelectorAll('li, [role="listitem"], p');
                          for (var j = 0; j < items.length && tasks.length < 6; j++) {
                            var it = (items[j].textContent || '').trim();
                            if (it) tasks.push(it);
                          }
                        }
                      }
                    }
                    var tJson = JSON.stringify(tasks);
                    if (tJson !== window.__museLastTasksJson && window.MuseContainerBridge && window.MuseContainerBridge.onScheduledTasksUpdated) {
                      window.__museLastTasksJson = tJson;
                      window.MuseContainerBridge.onScheduledTasksUpdated(tJson);
                    }
                  } catch (e) {}
                }

                function detectIncomingAssistant() {
                  try {
                    if (!window.__museInBackground) return;
                    var msgs = queryAssistantNodes();
                    var count = msgs.length;
                    var last = count > 0 ? msgs[count - 1] : null;
                    var lastText = extractCleanText(last);

                    if (!window.__musePageSettled) {
                      window.__museLastAssistantCount = count;
                      window.__museLastAssistantText = lastText;
                      return;
                    }

                    var countIncreased = count > window.__museLastAssistantCount;
                    var textChangedSignificantly = count > 0 &&
                      lastText.length >= 6 &&
                      lastText !== window.__museLastAssistantText &&
                      (lastText.length - window.__museLastAssistantText.length >= 6 || countIncreased);

                    if (countIncreased || textChangedSignificantly) {
                      window.__museLastAssistantCount = count;
                      window.__musePendingPreview = lastText.slice(0, 140) || 'Pesan baru dari Muse';
                      if (window.__museReplyDebounce) clearTimeout(window.__museReplyDebounce);
                      window.__museReplyDebounce = setTimeout(function() {
                        var latestMsgs = queryAssistantNodes();
                        var latestEl = latestMsgs.length > 0 ? latestMsgs[latestMsgs.length - 1] : null;
                        var finalText = extractCleanText(latestEl) || window.__musePendingPreview;
                        if (finalText && finalText !== window.__museLastAssistantText) {
                          window.__museLastAssistantText = finalText;
                          if (window.MuseContainerBridge && window.MuseContainerBridge.onIncomingMessage) {
                            window.MuseContainerBridge.onIncomingMessage(finalText.slice(0, 140));
                          }
                        }
                      }, 1400);
                    }
                  } catch (e) {}
                }

                if (window.Notification && !window.__museNotifHooked) {
                  window.__museNotifHooked = true;
                  var OrigNotif = window.Notification;
                  window.Notification = function(title, opts) {
                    try {
                      var body = (opts && opts.body) ? String(opts.body) : String(title || '');
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onIncomingMessage) {
                        window.MuseContainerBridge.onIncomingMessage(body.slice(0, 140));
                      }
                    } catch (e) {}
                    return new OrigNotif(title, opts);
                  };
                  window.Notification.permission = OrigNotif.permission;
                  window.Notification.requestPermission = OrigNotif.requestPermission ? OrigNotif.requestPermission.bind(OrigNotif) : undefined;
                }

                setTimeout(function() {
                  window.__musePageSettled = true;
                  detectIdentity();
                  detectPanelState();
                  probeSessionOnce();
                  var msgs = queryAssistantNodes();
                  window.__museLastAssistantCount = msgs.length;
                  window.__museLastAssistantText = msgs.length > 0 ? extractCleanText(msgs[msgs.length - 1]) : '';
                }, 2500);

                var extTimer = null;
                var extObserver = new MutationObserver(function() {
                  if (extTimer) clearTimeout(extTimer);
                  extTimer = setTimeout(function() {
                    detectIdentity();
                    detectPanelState();
                    detectIncomingAssistant();
                    checkBackgroundBodyDelta();
                  }, 600);
                });
                if (document.body) {
                  extObserver.observe(document.body, { childList: true, subtree: true, characterData: true });
                }
              }

              // Auto-sync once shortly after page load without needing to open General
              if (!window.__museInitialSyncScheduled) {
                window.__museInitialSyncScheduled = true;
                setTimeout(function() {
                  window.__museSyncUsageNow(false);
                }, 1400);
              }
            })();
        """.trimIndent()
    }
}
