package com.museai.container.ui

import android.content.Context
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.museai.container.DownloadStatus
import com.museai.container.DownloadTracker
import com.museai.container.MuseWebViewManager
import com.museai.container.TrackedDownload
import java.net.URLEncoder

/**
 * Light Browser bawaan aplikasi: browser ringan buatan kita yang
 * ditanam di dalam APK (bukan aplikasi browser lain, tanpa aset
 * pihak lain). Sesinya terpisah dari profil Muse, dan unduhannya
 * memakai jalur unduhan aplikasi yang sudah ada.
 */
@Composable
fun LightBrowserPage(
    webViewFactory: (
        context: Context,
        onProgressChanged: (Int) -> Unit,
        onUrlChanged: (String) -> Unit,
        onRendererGone: () -> Unit
    ) -> WebView,
    pendingUrl: String?,
    pendingUrlEpoch: Int,
    onPendingUrlConsumed: () -> Unit,
    onClearData: () -> Unit,
    modifier: Modifier = Modifier
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var addressText by remember { mutableStateOf("") }
    var currentUrl by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    // Naik saat data dibersihkan / renderer mati: WebView dibuat ulang.
    var browserEpoch by remember { mutableIntStateOf(0) }
    var consumedEpoch by remember { mutableIntStateOf(0) }
    val keyboard = LocalSoftwareKeyboardController.current

    fun refreshNavState(view: WebView?) {
        canGoBack = view?.canGoBack() == true
        canGoForward = view?.canGoForward() == true
    }

    fun goToAddress() {
        val target = normalizeLightBrowserAddress(addressText) ?: return
        keyboard?.hide()
        webView?.loadUrl(target)
    }

    // Unduhan http/https dari profil Muse dibuka di sini.
    LaunchedEffect(pendingUrlEpoch, webView) {
        val url = pendingUrl
        val view = webView
        if (url != null && view != null && pendingUrlEpoch != consumedEpoch) {
            consumedEpoch = pendingUrlEpoch
            addressText = url
            view.loadUrl(url)
            onPendingUrlConsumed()
        }
    }

    BackHandler(enabled = canGoBack) {
        webView?.goBack()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MuseColors.CanvasBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MuseColors.HeaderBg)
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(shape = CircleShape, color = MuseColors.Accent) {
                    Box(
                        modifier = Modifier.size(34.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Language,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Light Browser",
                        style = MaterialTheme.typography.titleMedium,
                        color = MuseColors.HeaderText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Browser ringan bawaan aplikasi, sesi terpisah dari akun Muse",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MuseColors.HeaderSubText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { showClearDialog = true }) {
                    Icon(
                        imageVector = Icons.Rounded.CleaningServices,
                        contentDescription = "Bersihkan data Light Browser",
                        tint = MuseColors.HeaderText
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                IconButton(
                    onClick = { webView?.goBack() },
                    enabled = canGoBack,
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Kembali",
                        tint = if (canGoBack) MuseColors.HeaderText else MuseColors.HeaderSubText
                    )
                }
                IconButton(
                    onClick = { webView?.goForward() },
                    enabled = canGoForward,
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "Maju",
                        tint = if (canGoForward) MuseColors.HeaderText else MuseColors.HeaderSubText
                    )
                }
                IconButton(
                    onClick = { webView?.reload() },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Muat ulang",
                        tint = MuseColors.HeaderText
                    )
                }
                IconButton(
                    onClick = { webView?.loadUrl(MuseWebViewManager.LIGHT_BROWSER_HOME_URL) },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Home,
                        contentDescription = "Beranda",
                        tint = MuseColors.HeaderText
                    )
                }

                OutlinedTextField(
                    value = addressText,
                    onValueChange = { addressText = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            text = "Ketik alamat atau kata kunci",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MuseColors.SurfaceWhite,
                        unfocusedContainerColor = MuseColors.SurfaceWhite,
                        focusedBorderColor = MuseColors.AccentBorder,
                        unfocusedBorderColor = Color.Transparent,
                        focusedTextColor = MuseColors.TextPrimary,
                        unfocusedTextColor = MuseColors.TextPrimary
                    ),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go
                    ),
                    keyboardActions = KeyboardActions(onGo = { goToAddress() })
                )

                IconButton(
                    onClick = { goToAddress() },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "Pergi",
                        tint = MuseColors.HeaderText
                    )
                }
            }
        }

        DownloadsPanel()

        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = MuseColors.Accent,
                trackColor = MuseColors.SurfaceMuted
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .navigationBarsPadding()
                .padding(bottom = 84.dp)
        ) {
            key(browserEpoch) {
                AndroidView(
                    factory = { context ->
                        webViewFactory(
                            context,
                            { newProgress ->
                                progress = newProgress
                                refreshNavState(webView)
                            },
                            { url ->
                                currentUrl = url
                                if (url != "about:blank") {
                                    addressText = url
                                }
                                refreshNavState(webView)
                            },
                            {
                                // Renderer mati: buat ulang WebView-nya.
                                webView = null
                                browserEpoch++
                            }
                        ).also { created ->
                            webView = created
                            currentUrl = created.url ?: ""
                            if (currentUrl.isNotBlank() && currentUrl != "about:blank") {
                                addressText = currentUrl
                            }
                            refreshNavState(created)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Bersihkan data Light Browser?") },
            text = {
                Text(
                    "Cookie, cache, dan riwayat Light Browser bawaan akan dihapus. " +
                        "Sesi akun Muse tidak ikut terhapus."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        onClearData()
                        webView = null
                        addressText = ""
                        currentUrl = ""
                        progress = 0
                        canGoBack = false
                        canGoForward = false
                        browserEpoch++
                    }
                ) {
                    Text("Bersihkan")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Batal")
                }
            }
        )
    }
}

/**
 * Alamat diketik pengguna: URL lengkap dipakai apa adanya, domain
 * tanpa skema diberi https://, sisanya dianggap kata kunci pencarian.
 */
internal fun normalizeLightBrowserAddress(raw: String): String? {
    val input = raw.trim()
    if (input.isEmpty()) return null
    if (input.startsWith("https://", ignoreCase = true) ||
        input.startsWith("http://", ignoreCase = true)
    ) {
        return input
    }
    val looksLikeDomain = !input.contains(' ') &&
        input.contains('.') &&
        !input.startsWith(".") &&
        !input.endsWith(".")
    return if (looksLikeDomain) {
        "https://$input"
    } else {
        "https://duckduckgo.com/?q=" + URLEncoder.encode(input, "UTF-8")
    }
}


@Composable
private fun DownloadsPanel() {
    val downloads by DownloadTracker.downloads.collectAsState()
    if (downloads.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MuseColors.SurfaceWhite)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Unduhan",
                style = MaterialTheme.typography.titleSmall,
                color = MuseColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { DownloadTracker.clearFinished() }) {
                Text("Bersihkan selesai")
            }
        }
        downloads.take(5).forEach { item -> DownloadRow(item) }
    }
}

@Composable
private fun DownloadRow(item: TrackedDownload) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = item.fileName,
                style = MaterialTheme.typography.bodySmall,
                color = MuseColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = when (item.status) {
                    DownloadStatus.SELESAI -> "Selesai"
                    DownloadStatus.GAGAL -> "Gagal"
                    else -> item.percent?.let { "$it%" } ?: "Mengunduh…"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MuseColors.TextSecondary
            )
        }
        val pct = item.percent
        if (item.status == DownloadStatus.MENGUNDUH ||
            item.status == DownloadStatus.MENUNGGU
        ) {
            if (pct != null) {
                LinearProgressIndicator(
                    progress = { pct / 100f },
                    modifier = Modifier.fillMaxWidth(),
                    color = MuseColors.Accent,
                    trackColor = MuseColors.SurfaceMuted
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = MuseColors.Accent,
                    trackColor = MuseColors.SurfaceMuted
                )
            }
        }
        Text(
            text = buildString {
                append(formatDownloadBytes(item.downloadedBytes))
                if (item.totalBytes > 0) append(" / " + formatDownloadBytes(item.totalBytes))
                item.detail?.let { append(" • $it") }
            },
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = MuseColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatDownloadBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 ->
        String.format("%.1f GB", bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / (1024.0 * 1024))
    bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
