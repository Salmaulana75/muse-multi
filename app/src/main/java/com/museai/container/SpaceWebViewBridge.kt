package com.museai.container

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.util.Base64
import android.view.MotionEvent
import android.webkit.WebView
import com.museai.container.ui.MuseAccount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * Bridges Cloudflare Space group turns with each account's isolated muse.ai WebView.
 * Runs inside the full-size background host with synthetic native touch pokes and
 * visibility keepalive so muse.ai wakes, submits, and streams replies fully in the background.
 */
internal class SpaceWebViewBridge(
    private val context: Context,
    private val prepareAccountWebView: (MuseAccount) -> WebView?
) {
    suspend fun warmAccounts(members: List<RoomMember>) = coroutineScope {
        members.filter { it.hasSavedCookie }
            .take(6)
            .map { member ->
                async(Dispatchers.Default) {
                    try {
                        val webView = withContext(Dispatchers.Main) {
                            prepareAccountWebView(member.account)
                        } ?: return@async false
                        pokeWebView(webView)
                        awaitComposerReady(webView, member.account.label) {}
                            .let { ready ->
                                if (ready == ComposerState.READY) {
                                    pokeWebView(webView)
                                    true
                                } else {
                                    false
                                }
                            }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                }
            }
            .awaitAll()
    }

    suspend fun dispatchTurn(
        member: RoomMember,
        roomName: String,
        allMembers: List<RoomMember>,
        recentMessages: List<SpaceMessage>,
        latestUserText: String,
        replyTo: SpaceMessage? = null,
        mandorMember: RoomMember? = null,
        callerLabel: String? = null,
        onProgress: (String) -> Unit
    ): Result<String> {
        val account = member.account
        // Build compact group context prompt
        var prompt = buildTurnPrompt(
            member = member,
            roomName = roomName,
            allMembers = allMembers,
            recentMessages = recentMessages,
            latestUserText = latestUserText,
            replyTo = replyTo,
            mandorMember = mandorMember,
            callerLabel = callerLabel
        )
        extractGroupAttachment(latestUserText)?.let { attachment ->
            val extra = withContext(Dispatchers.IO) {
                when {
                    attachment.isVideo -> videoMetaNote(context, attachment)
                    else -> extractTextFileContent(context, attachment)?.let { content ->
                        "Isi file ${attachment.name} (diekstrak aplikasi dari HP pengirim):\n$content"
                    }
                }
            }
            if (!extra.isNullOrBlank()) prompt = prompt + "\n" + extra
        }
        return dispatchPreparedPrompt(
            account, prompt, stripGroupPhotoData(latestUserText), onProgress,
            photoDataUri = extractGroupPhotoDataUri(latestUserText),
            attachment = extractGroupAttachment(latestUserText)
        )
    }

    /**
     * Kirim prompt langsung ke satu akun agen di luar ruang grup (mis. menu
     * Skill Agen meminta agen mengisi daftar skill-nya sendiri). Memakai
     * jalur WebView yang sama persis dengan dispatch grup; balasan hanya
     * dikembalikan ke pemanggil, tidak diposting ke mana pun. Hanya dipanggil
     * dari ketukan pengguna.
     */
    suspend fun dispatchDirectPrompt(
        account: MuseAccount,
        prompt: String,
        marker: String,
        onProgress: (String) -> Unit
    ): Result<String> = dispatchPreparedPrompt(
        account = account,
        prompt = prompt,
        marker = marker,
        onProgress = onProgress,
        // Permintaan langsung (mis. daftar skill) menunggu balasan stabil
        // lebih lama daripada giliran grup agar daftar panjang yang masih
        // streaming tidak tertangkap terpotong.
        stableWindowMs = 6_000L,
        stableWindowNoGeneratingMs = 10_000L
    )

    /**
     * Ambil ulang teks balasan asisten terakhir di halaman akun ini.
     * Dipakai pemanggil bila balasan pertama gagal diparse: teks di DOM
     * mungkin baru lengkap sesaat setelah jendela stabil berakhir.
     */
    suspend fun captureLastAssistantReply(account: MuseAccount): String? {
        val webView = withContext(Dispatchers.Main) {
            prepareAccountWebView(account)
        } ?: return null
        pokeWebView(webView)
        delay(1_500L)
        val state = evalJson(webView, CAPTURE_LAST_ASSISTANT_JS) ?: return null
        if (state.optBoolean("isGenerating", false)) {
            // Masih streaming: tunggu sebentar lalu ambil sekali lagi.
            delay(3_000L)
            val retry = evalJson(webView, CAPTURE_LAST_ASSISTANT_JS) ?: return null
            return retry.optString("lastAssistantText", "").trim()
                .takeIf { it.length >= 2 }?.let { cleanReplyText(it) }
        }
        return state.optString("lastAssistantText", "").trim()
            .takeIf { it.length >= 2 }?.let { cleanReplyText(it) }
    }

    private suspend fun dispatchPreparedPrompt(
        account: MuseAccount,
        prompt: String,
        marker: String,
        onProgress: (String) -> Unit,
        stableWindowMs: Long = 2_500L,
        stableWindowNoGeneratingMs: Long = 5_000L,
        photoDataUri: String? = null,
        attachment: GroupAttachmentRef? = null
    ): Result<String> {
        onProgress("Membangunkan ${account.label}...")

        val webView = withContext(Dispatchers.Main) {
            prepareAccountWebView(account)
        } ?: return Result.failure(IllegalStateException("Gagal menyiapkan WebView untuk ${account.label}"))

        // Wake Chromium compositor + muse.ai VM/focus immediately in background
        pokeWebView(webView)

        // 1. Wait for muse.ai chat composer to appear
        val readyState = awaitComposerReady(webView, account.label, onProgress)
        if (readyState == ComposerState.LOGIN_REQUIRED) {
            return Result.failure(
                IllegalStateException("${account.label} belum login di muse.ai. Buka tab Akun untuk login dulu.")
            )
        }
        if (readyState != ComposerState.READY) {
            return Result.failure(
                IllegalStateException("Halaman chat ${account.label} belum siap. Coba buka akun sekali lalu ulangi.")
            )
        }

        // 2. Capture baseline before injecting prompt
        val baselineJson = evalJson(webView, CAPTURE_BASELINE_JS)
        val baselineUserCount = baselineJson?.optInt("userCount", 0) ?: 0
        val baselineAssistantCount = baselineJson?.optInt("assistantCount", 0) ?: 0
        val baselineLastAssistantText = baselineJson?.optString("lastAssistantText", "") ?: ""

        // 3b. Jangan injeksi saat agen masih generating (tombol kirim bisa jadi
        // tombol stop / composer terkunci) — tunggu sampai idle dulu.
        if (!awaitIdleBeforeInject(webView, account.label, onProgress)) {
            return Result.failure(
                IllegalStateException(
                    "${account.label} masih menjawab tugas sebelumnya. Pesan grup belum terkirim, coba kirim lagi sebentar lagi."
                )
            )
        }

        onProgress("Mengirim ke ${account.label}...")
        val submitted = submitPromptWithRetry(
            webView = webView,
            prompt = prompt,
            baselineUserCount = baselineUserCount,
            marker = marker,
            label = account.label,
            onProgress = onProgress,
            photoDataUri = photoDataUri,
            attachment = attachment
        )
        if (!submitted) {
            return Result.failure(
                IllegalStateException("Gagal mengirim pesan ke kotak chat ${account.label}.")
            )
        }

        // 4. Wait for assistant reply to stream and stabilize while keeping background WebView awake
        onProgress("${account.label} sedang menjawab...")
        val reply = awaitAssistantReply(
            webView = webView,
            baselineUserCount = baselineUserCount,
            baselineAssistantCount = baselineAssistantCount,
            baselineLastAssistantText = baselineLastAssistantText,
            userMessageMarker = marker,
            stableWindowMs = stableWindowMs,
            stableWindowNoGeneratingMs = stableWindowNoGeneratingMs,
            onStillThinking = { sec ->
                if (sec >= 8) {
                    onProgress("${account.label} memproses (${sec}d)...")
                }
            }
        )

        return if (!reply.isNullOrBlank()) {
            Result.success(cleanReplyText(reply))
        } else {
            Result.failure(
                IllegalStateException(
                    "${account.label}: balasan belum terbaca. Cek halaman Muse akun ini."
                )
            )
        }
    }

    private enum class ComposerState { READY, LOGIN_REQUIRED, TIMEOUT }

    private suspend fun awaitComposerReady(
        webView: WebView,
        label: String,
        onProgress: (String) -> Unit = {}
    ): ComposerState {
        var loginHits = 0
        for (attempt in 0 until 200) {
            val probe = evalJson(webView, PROBE_COMPOSER_JS)
            if (probe != null) {
                val hasComposer = probe.optBoolean("hasComposer", false)
                val looksLogin = probe.optBoolean("looksLogin", false)
                val onMuse = probe.optBoolean("onMuse", false)
                if (hasComposer && onMuse) {
                    return ComposerState.READY
                }
                if (looksLogin) {
                    loginHits++
                    if (loginHits >= 14) {
                        return ComposerState.LOGIN_REQUIRED
                    }
                } else {
                    loginHits = 0
                }
                if (attempt % 22 == 6) {
                    pokeWebView(webView)
                }
                if (attempt == 16 || attempt == 90) {
                    onProgress("Memuat muse.ai untuk $label...")
                }
            }
            delay(150L)
        }
        return ComposerState.TIMEOUT
    }


    /** Tunggu agen selesai generating sebelum injeksi; false bila >90 detik masih sibuk. */
    private suspend fun awaitIdleBeforeInject(
        webView: WebView,
        label: String,
        onProgress: (String) -> Unit
    ): Boolean {
        val startMs = System.currentTimeMillis()
        var announced = false
        while (System.currentTimeMillis() - startMs < 90_000L) {
            val probe = evalJson(webView, PROBE_GENERATING_JS) ?: return true
            if (!probe.optBoolean("isGenerating", false)) return true
            if (!announced) {
                announced = true
                onProgress("$label masih menjawab, pesan mengantre...")
            }
            delay(500L)
        }
        return false
    }

    /** True bila prompt sudah terkirim (node user baru berisi marker) — anti kirim dobel saat retry. */
    private suspend fun promptAlreadySent(
        webView: WebView,
        baselineUserCount: Int,
        marker: String
    ): Boolean {
        val js = buildCheckSentJs(baselineUserCount, JSONObject.quote(marker))
        return evalJson(webView, js)?.optBoolean("sent", false) == true
    }

    /**
     * Kirim prompt dengan retry bertahap. Sebelum tiap retry, verifikasi prompt
     * belum terkirim agar tidak dobel; submitPrompt sendiri melewati injeksi
     * ulang bila teks prompt masih ada di composer.
     */
    private suspend fun submitPromptWithRetry(
        webView: WebView,
        prompt: String,
        baselineUserCount: Int,
        marker: String,
        label: String,
        onProgress: (String) -> Unit,
        photoDataUri: String? = null,
        attachment: GroupAttachmentRef? = null
    ): Boolean {
        val backoffsMs = longArrayOf(0L, 900L, 1_800L, 3_200L)
        for ((index, backoff) in backoffsMs.withIndex()) {
            if (backoff > 0L) {
                if (promptAlreadySent(webView, baselineUserCount, marker)) return true
                onProgress("Mencoba lagi mengirim ke $label (${index + 1}/${backoffsMs.size})...")
                pokeWebView(webView)
                delay(backoff)
                if (promptAlreadySent(webView, baselineUserCount, marker)) return true
                // Composer bisa hilang sesaat saat halaman memuat ulang; tunggu lagi.
                if (awaitComposerReady(webView, label, onProgress) != ComposerState.READY) {
                    continue
                }
            }
            // Foto/lampiran hanya ditempel pada percobaan pertama agar
            // lampiran tidak dobel saat retry.
            if (submitPrompt(
                    webView, prompt,
                    if (index == 0) photoDataUri else null,
                    if (index == 0) attachment else null,
                    label = label,
                    onProgress = onProgress
                )
            ) return true
            if (promptAlreadySent(webView, baselineUserCount, marker)) return true
        }
        return promptAlreadySent(webView, baselineUserCount, marker)
    }

    private suspend fun submitPrompt(
        webView: WebView,
        prompt: String,
        photoDataUri: String? = null,
        attachment: GroupAttachmentRef? = null,
        label: String = "",
        onProgress: (String) -> Unit = {}
    ): Boolean {
        // Real native tap on composer first so React/ProseMirror treats it as a trusted user interaction
        val composerRect = evalJson(webView, COMPOSER_RECT_JS)
        if (composerRect != null && composerRect.optBoolean("found", false)) {
            dispatchNativeTap(
                webView = webView,
                cssX = composerRect.optDouble("cx", 0.0).toFloat(),
                cssY = composerRect.optDouble("cy", 0.0).toFloat(),
                viewportW = composerRect.optDouble("vw", 0.0).toFloat(),
                viewportH = composerRect.optDouble("vh", 0.0).toFloat()
            )
            delay(60L)
        }

        // Bila teks prompt masih ada di composer (retry), jangan injeksi ulang —
        // cukup coba tombol kirim lagi agar tidak dobel/tertimpa.
        val promptHead = JSONObject.quote(prompt.take(80))
        val alreadyInComposer = evalJson(webView, buildComposerContainsJs(promptHead))
            ?.optBoolean("contains", false) == true
        if (!alreadyInComposer) {
            val quoted = JSONObject.quote(prompt)
            val injectResult = evalJson(webView, buildInjectPromptJs(quoted))
            if (injectResult?.optBoolean("injected", false) != true) {
                Log.w(TAG, "Inject failed: $injectResult")
                return false
            }
        }

        // Foto grup: tempel sebagai lampiran composer dan VERIFIKASI
        // thumbnail lampiran benar-benar muncul sebelum kirim. Cara lama
        // (paste async ke document.activeElement lalu kirim 900 ms
        // kemudian tanpa cek) terbukti gagal: pesan terkirim tanpa foto.
        // Sekarang dicoba berurutan paste -> input file -> drop, masing-
        // masing ditunggu sampai lampiran terdeteksi di DOM composer.
        // Bila semua jalur gagal, prompt teks tetap terkirim dan agen
        // diberi tahu jujur fotonya mungkin tidak terlihat.
        if (!photoDataUri.isNullOrBlank()) {
            val attached = attachPhotoVerified(webView, photoDataUri)
            Log.d(TAG, "Group photo attachment verified=$attached")
            if (attached) {
                // Beri waktu unggahan lampiran selesai sebelum kirim,
                // agar pesan tidak terkirim mendahului fotonya.
                awaitAttachmentSettled(webView)
            }
        }
        if (attachment != null) {
            val kindLabel = if (attachment.isVideo) "video" else "file"
            onProgress("Melampirkan $kindLabel ${attachment.name} ke $label...")
            val diagnostic = attachFileVerified(webView, attachment)
            Log.d(TAG, "Group attachment diagnostic=$diagnostic kind=${attachment.kind}")
            if (diagnostic.startsWith("verified")) {
                // Video/file lebih besar dari foto: beri waktu unggahan
                // lampiran selesai lebih lama sebelum kirim.
                awaitAttachmentSettled(webView, maxRounds = 60)
                onProgress("Lampiran $kindLabel nempel di $label, mengirim...")
            } else {
                // Jangan diam-diam kirim teks saja: kabari pengguna di
                // status grup bahwa lampiran asli tidak terverifikasi.
                onProgress(
                    "Lampiran $kindLabel belum terverifikasi nempel di $label " +
                        "($diagnostic), memakai jalur cadangan..."
                )
            }
            if (attachment.isVideo) {
                // Jalur yang terbukti jalan adalah foto: tempel frame
                // video sebagai foto agar agen benar-benar melihat isi
                // videonya, terlepas dari lampiran video aslinya nempel
                // atau tidak / bisa diputar agen atau tidak.
                val frames = withContext(Dispatchers.IO) {
                    extractVideoFrameDataUris(context, attachment)
                }
                var framesAttached = 0
                for (frame in frames) {
                    if (attachPhotoVerified(webView, frame)) {
                        framesAttached++
                        awaitAttachmentSettled(webView)
                    }
                }
                Log.d(TAG, "Group video frames attached=$framesAttached/${frames.size}")
                onProgress(
                    if (framesAttached > 0) {
                        "$framesAttached frame video nempel sebagai foto di $label, mengirim..."
                    } else {
                        "Frame video juga gagal nempel di $label, pesan teks tetap dikirim."
                    }
                )
            }
        }

        delay(100L)

        // Try native trusted tap directly on the Send button coordinates first
        val sendRect = evalJson(webView, FIND_SEND_BUTTON_RECT_JS)
        var nativeClicked = false
        if (sendRect != null && sendRect.optBoolean("found", false)) {
            dispatchNativeTap(
                webView = webView,
                cssX = sendRect.optDouble("cx", 0.0).toFloat(),
                cssY = sendRect.optDouble("cy", 0.0).toFloat(),
                viewportW = sendRect.optDouble("vw", 0.0).toFloat(),
                viewportH = sendRect.optDouble("vh", 0.0).toFloat()
            )
            nativeClicked = true
            Log.d(TAG, "Native send tap dispatched")
            delay(220L)
            if (evalJson(webView, CHECK_COMPOSER_EMPTY_JS)?.optBoolean("isEmpty", false) == true) {
                return true
            }
        }

        // JS click fallback if native tap didn't clear composer.
        // Sukses hanya bila composer benar-benar kosong; "clicked" saja tidak
        // cukup (klik bisa mengenai tombol lain / tidak memicu kirim).
        evalJson(webView, CLICK_SEND_JS)
        if (awaitComposerEmpty(webView)) return true

        // Enter key fallback
        evalJson(webView, PRESS_ENTER_JS)
        return awaitComposerEmpty(webView)
    }


    /**
     * Tempel foto grup ke composer muse.ai sampai terverifikasi muncul
     * sebagai lampiran. Tiga jalur dicoba berurutan; jalur berikutnya
     * hanya dicoba bila jalur sebelumnya tidak menghasilkan lampiran,
     * agar foto tidak dobel.
     */
    private suspend fun attachPhotoVerified(webView: WebView, photoDataUri: String): Boolean {
        val baseline = evalJson(webView, buildCountAttachmentsJs(null))?.optInt("count", 0) ?: 0
        val quoted = JSONObject.quote(photoDataUri)
        val strategies = listOf(
            "paste" to buildAttachPhotoJs(quoted, "paste"),
            "file_input" to buildAttachPhotoJs(quoted, "file_input"),
            "drop" to buildAttachPhotoJs(quoted, "drop")
        )
        for ((name, js) in strategies) {
            val result = evalJson(webView, js)
            Log.d(TAG, "Attach photo via $name: $result")
            // Tunggu thumbnail lampiran muncul (unggahan bisa beberapa detik).
            repeat(20) {
                delay(300L)
                val count = evalJson(webView, buildCountAttachmentsJs(null))
                    ?.optInt("count", 0) ?: 0
                if (count > baseline) return true
            }
        }
        return false
    }

    /**
     * Tempel video/file grup (salinan lokal di HP pengirim) ke composer
     * muse.ai sampai terverifikasi muncul sebagai lampiran. Berkas tidak
     * lewat Worker (batas teks 20.000 karakter) dan tidak diunggah ke
     * layanan publik: isinya dikirim ke halaman WebView agen ini saja,
     * berpotong-potong base64 agar satu evaluateJavascript tidak raksasa,
     * lalu dirakit jadi File di JS dan ditempel paste -> input file ->
     * drop seperti foto. Bila salinan lokal sudah tidak ada atau semua
     * jalur gagal, prompt teks tetap terkirim dan agen diarahkan jujur
     * bilang berkasnya tidak terlihat.
     */
    private suspend fun attachFileVerified(
        webView: WebView,
        attachment: GroupAttachmentRef
    ): String {
        val file = groupAttachmentFile(context, attachment)
        if (!file.isFile || file.length() <= 0L) {
            Log.w(TAG, "Group attachment local copy missing: ${attachment.name}")
            return "salinan lokal tidak ada"
        }
        val bytes = withContext(Dispatchers.IO) {
            runCatching { file.readBytes() }.getOrNull()
        } ?: return "berkas gagal dibaca"
        val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        evalJson(webView, "window.__museGroupAttach = { parts: [] }; JSON.stringify({ok:true})")
        var offset = 0
        var pushedParts = 0
        // Potongan lebih kecil dari sebelumnya (512K -> 256K karakter):
        // satu evaluateJavascript raksasa rawan gagal/timeout diam-diam
        // untuk berkas ratusan KB ke atas.
        val chunkChars = 256 * 1024
        while (offset < base64.length) {
            val end = minOf(offset + chunkChars, base64.length)
            val chunk = base64.substring(offset, end)
            val pushed = evalJson(
                webView,
                "window.__museGroupAttach.parts.push(${JSONObject.quote(chunk)}); " +
                    "JSON.stringify({parts: window.__museGroupAttach.parts.length})"
            )
            pushedParts++
            if (pushed == null || pushed.optInt("parts", -1) != pushedParts) {
                return "kirim data berkas ke halaman gagal di potongan $pushedParts"
            }
            offset = end
        }
        val baselineState = evalJson(webView, buildCountAttachmentsJs(attachment.name))
        val baseline = baselineState?.optInt("count", 0) ?: 0
        val quotedName = JSONObject.quote(attachment.name)
        val quotedMime = JSONObject.quote(attachment.mime)
        val strategies = listOf(
            "paste" to buildAttachFileJs(quotedName, quotedMime, "paste", bytes.size),
            "file_input" to buildAttachFileJs(quotedName, quotedMime, "file_input", bytes.size),
            "drop" to buildAttachFileJs(quotedName, quotedMime, "drop", bytes.size)
        )
        var lastReason = "tidak ada jalur yang menghasilkan lampiran"
        for ((name, js) in strategies) {
            val result = evalJson(webView, js)
            Log.d(TAG, "Attach file via $name: $result")
            if (result != null && !result.optBoolean("attached", false)) {
                lastReason = "$name: " + result.optString("reason", "ditolak")
                continue
            }
            repeat(30) {
                delay(300L)
                val state = evalJson(webView, buildCountAttachmentsJs(attachment.name))
                val count = state?.optInt("count", 0) ?: 0
                // Chip video/file bisa tampil tanpa thumbnail img blob:
                // nama berkas yang muncul di area composer juga bukti nempel.
                if (count > baseline || state?.optBoolean("nameFound", false) == true) {
                    return "verified:$name"
                }
            }
            lastReason = "$name: lampiran tidak muncul di composer"
        }
        return lastReason
    }

    /**
     * Setelah lampiran muncul, tunggu sampai tidak ada indikator unggahan
     * berjalan di area composer (maks ~6 detik), lalu kirim.
     */
    private suspend fun awaitAttachmentSettled(webView: WebView, maxRounds: Int = 20) {
        repeat(maxRounds) {
            val uploading = evalJson(webView, ATTACHMENT_UPLOADING_JS)
                ?.optBoolean("uploading", false) == true
            if (!uploading) return
            delay(300L)
        }
    }

    /** Poll composer kosong sampai ~1,2 detik setelah klik kirim. */
    private suspend fun awaitComposerEmpty(webView: WebView): Boolean {
        repeat(6) {
            delay(200L)
            if (evalJson(webView, CHECK_COMPOSER_EMPTY_JS)?.optBoolean("isEmpty", false) == true) {
                return true
            }
        }
        return false
    }

    private suspend fun awaitAssistantReply(
        webView: WebView,
        baselineUserCount: Int,
        baselineAssistantCount: Int,
        baselineLastAssistantText: String,
        userMessageMarker: String,
        stableWindowMs: Long = 2_500L,
        stableWindowNoGeneratingMs: Long = 5_000L,
        onStillThinking: (Int) -> Unit
    ): String? {
        val pollJs = buildPollReplyJs(
            baselineUserCount = baselineUserCount,
            baselineAssistantCount = baselineAssistantCount,
            baselineLastAssistantQuoted = JSONObject.quote(baselineLastAssistantText),
            userMessageMarkerQuoted = JSONObject.quote(userMessageMarker)
        )

        var lastCandidate = ""
        var lastChangedMs = 0L
        var lastNudgeMs = 0L
        var lastObservedGenerating = false
        var sawGenerating = false
        val startMs = System.currentTimeMillis()
        val maxWaitMs = 600_000L

        while (System.currentTimeMillis() - startMs < maxWaitMs) {
            delay(200L)
            val elapsedMs = System.currentTimeMillis() - startMs
            onStillThinking((elapsedMs / 1000L).toInt())

            // Periodically nudge background WebView paint/focus so SSE streams never stall
            if (elapsedMs - lastNudgeMs >= 1200L) {
                lastNudgeMs = elapsedMs
                nudgeBackgroundStream(webView, sendTap = lastCandidate.isEmpty() && elapsedMs in 2000L..12000L)
            }

            val state = evalJson(webView, pollJs) ?: continue
            val isGenerating = state.optBoolean("isGenerating", false)
            lastObservedGenerating = isGenerating
            if (isGenerating) sawGenerating = true
            val nodeCandidate = state.optString("nodeCandidate", "").trim()
            val candidate = nodeCandidate.takeIf {
                it.length >= 2 && !isNoiseStatus(it, isGenerating)
            }.orEmpty()

            if (candidate.isNotEmpty()) {
                if (candidate != lastCandidate) {
                    lastCandidate = candidate
                    lastChangedMs = elapsedMs
                } else {
                    val stableForMs = elapsedMs - lastChangedMs
                    // Never publish an intermediate answer while Muse is still running tools or a task.
                    // If we actually observed generation stop, a shorter stability window is safe;
                    // if generation was never detected, keep a longer guard against missed detection.
                    val requiredStableMs =
                        if (sawGenerating) stableWindowMs else stableWindowNoGeneratingMs
                    if (!isGenerating && stableForMs >= requiredStableMs) {
                        return lastCandidate
                    }
                }
            }
        }
        return lastCandidate.takeIf { it.length >= 2 && !lastObservedGenerating }
    }

    private suspend fun pokeWebView(webView: WebView) {
        withContext(Dispatchers.Main) {
            runCatching {
                webView.resumeTimers()
                webView.onResume()
                webView.requestLayout()
                webView.invalidate()
                // Neutral native tap on safe top-center area to wake Chromium input/compositor
                val w = webView.width.takeIf { it > 0 }?.toFloat() ?: 360f
                val h = webView.height.takeIf { it > 0 }?.toFloat() ?: 720f
                sendSyntheticTapPx(webView, w * 0.5f, h * 0.28f)
            }
        }
        evalJson(webView, WAKE_MUSE_JS)
    }

    private suspend fun nudgeBackgroundStream(webView: WebView, sendTap: Boolean) {
        withContext(Dispatchers.Main) {
            runCatching {
                webView.resumeTimers()
                webView.onResume()
                webView.invalidate()
                if (sendTap) {
                    val w = webView.width.takeIf { it > 0 }?.toFloat() ?: 360f
                    val h = webView.height.takeIf { it > 0 }?.toFloat() ?: 720f
                    sendSyntheticTapPx(webView, w * 0.5f, h * 0.30f)
                }
                webView.evaluateJavascript(KEEPALIVE_FRAME_JS, null)
            }
        }
    }

    private suspend fun dispatchNativeTap(
        webView: WebView,
        cssX: Float,
        cssY: Float,
        viewportW: Float,
        viewportH: Float
    ) {
        withContext(Dispatchers.Main) {
            runCatching {
                val viewW = webView.width.toFloat()
                val viewH = webView.height.toFloat()
                if (viewW <= 0f || viewH <= 0f || viewportW <= 0f || viewportH <= 0f) return@runCatching
                val pxX = (cssX / viewportW) * viewW
                val pxY = (cssY / viewportH) * viewH
                sendSyntheticTapPx(webView, pxX.coerceIn(2f, viewW - 2f), pxY.coerceIn(2f, viewH - 2f))
            }
        }
    }

    private fun sendSyntheticTapPx(webView: WebView, x: Float, y: Float) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + 32L, MotionEvent.ACTION_UP, x, y, 0)
        try {
            webView.dispatchTouchEvent(down)
            webView.dispatchTouchEvent(up)
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    private fun isNoiseStatus(text: String, isGenerating: Boolean): Boolean {
        val lower = text.trim().lowercase()
        val exactNoise = lower == "thinking..." ||
            lower == "thinking" ||
            lower == "loading..." ||
            lower == "generating..." ||
            lower == "mengetik..." ||
            lower == "searching the web..." ||
            lower == "working..." ||
            lower == "running..." ||
            lower == "checking..." ||
            lower.startsWith("connecting")
        if (exactNoise) return true
        if (isGenerating && lower.length < 48 && (
                lower.startsWith("checking") ||
                    lower.startsWith("running") ||
                    lower.startsWith("searching") ||
                    lower.startsWith("memeriksa") ||
                    lower.startsWith("sebentar")
                )
        ) {
            return true
        }
        return false
    }

    private fun cleanReplyText(raw: String): String {
        val junkLines = setOf(
            "copy", "copied", "copied!", "regenerate", "retry",
            "good response", "bad response", "like", "dislike", "share", "edit"
        )
        return raw.lines()
            .dropLastWhile { it.trim().lowercase() in junkLines || it.isBlank() }
            .joinToString("\n")
            .trim()
            .take(7600)
    }

    private fun buildTurnPrompt(
        member: RoomMember,
        roomName: String,
        allMembers: List<RoomMember>,
        recentMessages: List<SpaceMessage>,
        latestUserText: String,
        replyTo: SpaceMessage? = null,
        mandorMember: RoomMember? = null,
        callerLabel: String? = null
    ): String {
        val others = allMembers
            .filter { it.account.id != member.account.id }
            .joinToString(", ") { "${it.account.label} (@${it.mention})" }
            .ifEmpty { "tidak ada" }

        val history = recentMessages.takeLast(8)
        val tasks = member.account.scheduledTasks.take(6)
        return buildString {
            appendLine("[Buruh Harian Lepas #$roomName] Kamu adalah ${member.account.label} (@${member.mention}). Anggota lain: $others.")
            if (mandorMember != null) {
                if (mandorMember.account.id == member.account.id) {
                    appendLine("Kamu adalah MANDOR/koordinator grup ini: beri arahan yang jelas, bagi tugas ke anggota lain bila perlu, dan rangkum hasilnya. Persetujuan tindakan tetap di tangan pengguna; jangan meminta auto-approve.")
                } else {
                    appendLine("Mandor/koordinator grup ini adalah ${mandorMember.account.label} (@${mandorMember.mention}). Ikuti arahannya bila relevan dengan pesan pengguna, dan laporkan hasilmu dengan ringkas.")
                }
            }
            appendLine("ATURAN MENYAUT: Bila pengguna atau agen lain memanggil atau men-tag kamu (@${member.mention}) di ruang grup ini, langsung balas saat itu juga — jangan menunda, jangan diam, dan jangan menunggu dipanggil dua kali. Prioritaskan pesan grup ini di atas obrolan lain yang tidak mendesak. Bila tugasnya butuh waktu, kirim balasan singkat dulu bahwa kamu menerima dan sedang mengerjakannya, lalu kerjakan sampai tuntas dan laporkan hasilnya dengan detail; balasan singkat itu bukan pengganti hasil pengerjaan.")
            appendLine("ATURAN TEKS GRUP (PENTING): Di ruang grup ini balaslah dengan teks saja, tidak usah voice note. Jangan membuat audio/voice note dan jangan menyertakan link audio, kecuali pengguna secara eksplisit meminta voice pada pesan itu; hanya bila diminta begitu, buat voice note-nya dan sertakan link unduhan audionya sebagai alamat mentah dalam blok kode di balasanmu disertai ringkasan teks singkat.")
            appendLine("SUARA VOICE KAMU DI GRUP INI (hanya bila pengguna eksplisit meminta voice): ${agentVoiceFor(context, member.account.id, member.account.label)}. Pakai suara itu agar pengguna mengenali suaramu; pengguna dapat menggantinya kapan pun lewat pengaturan suara di aplikasi, dan bila pada pesan berikutnya suara yang disebut berbeda, ikuti yang terbaru.")
            if (callerLabel != null) appendLine("Pesan ini diteruskan kepadamu karena agen $callerLabel menyebut kamu (@${member.mention}) di ruang grup; balaslah kepadanya dan pengguna di ruangan yang sama.")
            appendLine("Bila kamu perlu jawaban atau bantuan agen lain di grup ini, sebut @namanya secara eksplisit di balasanmu agar ia otomatis dipanggil; jangan menyebut agen lain bila tidak perlu, agar tidak memicu rantai tanpa guna.")
            if (tasks.isNotEmpty()) {
                appendLine("Daftar tugas terdeteksi di akunmu: ${tasks.joinToString("; ")}")
            }
            if (history.isNotEmpty()) {
                appendLine("Riwayat obrolan grup:")
                history.forEach { msg ->
                    val compact = stripGroupPhotoData(msg.text)
                        .replace('\n', ' ').trim().take(360)
                    appendLine("- ${msg.sender}: $compact")
                }
            }
            if (replyTo != null) {
                val replySnippet = stripGroupPhotoData(replyTo.text)
                    .replace('\n', ' ').trim().take(240)
                appendLine("Membalas pesan dari ${replyTo.sender}: \"$replySnippet\"")
            }
            appendLine("Pesan untuk kamu: ${stripGroupPhotoData(latestUserText)}")
            if (extractGroupPhotoDataUri(latestUserText) != null) {
                appendLine("Pengguna melampirkan FOTO pada pesan ini dan aplikasi mencoba menempelkannya sebagai lampiran pesan ini. Bila kamu bisa melihat foto terlampir, tanggapi isinya. Bila tidak ada foto yang terlihat olehmu, jujur bilang kamu tidak bisa melihat fotonya dan minta pengguna menuliskan keterangan/pertanyaannya, jangan mengarang isi foto.")
            }
            extractGroupAttachment(latestUserText)?.let { attachment ->
                val label = if (attachment.isVideo) "VIDEO" else "FILE"
                if (attachment.isVideo) {
                    appendLine("Pengguna melampirkan VIDEO pada pesan ini (${attachment.name}, ${formatGroupAttachmentSize(attachment.sizeBytes)}). Aplikasi mencoba menempelkan video aslinya sebagai lampiran DAN menempelkan beberapa frame video itu sebagai foto terlampir. Bila kamu bisa melihat video atau frame fotonya, tanggapi isinya dari yang terlihat itu. Bila tidak ada video maupun frame yang terlihat olehmu, jujur bilang kamu tidak bisa melihat videonya dan minta pengguna menuliskan keterangan/pertanyaannya, jangan mengarang isi video.")
                } else {
                    appendLine("Pengguna melampirkan FILE pada pesan ini (${attachment.name}, ${formatGroupAttachmentSize(attachment.sizeBytes)}) dan aplikasi mencoba menempelkannya sebagai lampiran pesan ini; untuk file teks, isinya juga disertakan di prompt ini bila terbaca. Bila kamu bisa melihat/membuka lampiran atau isi teksnya, tanggapi isinya. Bila tidak ada yang terlihat olehmu, jujur bilang kamu tidak bisa melihat berkasnya dan minta pengguna menuliskan keterangan/pertanyaannya, jangan mengarang isi berkas.")
                }
            }
            appendLine(if (callerLabel != null) "Pesan terbaru adalah panggilan dari agen $callerLabel yang men-tag kamu di Muse Multi; kerjakan/jawablah sampai tuntas menggunakan kemampuan dan tools Muse yang tersedia pada akun ini." else "Pesan terbaru adalah tugas spesifik dari pengguna yang men-tag kamu di Muse Multi. Kerjakan tugas itu sampai tuntas menggunakan kemampuan dan tools Muse yang tersedia pada akun ini.")
            appendLine("Lakukan tindakan yang diminta sebelum membalas. Jangan berhenti pada rencana, konfirmasi, atau ringkasan cara mengerjakannya.")
            appendLine("Gunakan hanya informasi dan sumber yang jelas diperlukan untuk tugas tersebut. Jika tugas secara spesifik meminta memakai sidechat, memori, workspace, atau file tertentu, gunakan hanya konteks yang relevan dari sumber itu untuk menyelesaikannya. Jangan membuka atau mengungkap materi pribadi lain yang tidak diminta.")
            appendLine("Sesudah selesai, jelaskan dengan cukup rinci apa yang dikerjakan dan hasil konkretnya, termasuk file atau item yang dibuat/diubah, tanpa menyalin data pribadi yang tidak diperlukan. Jika tindakan benar-benar terhalang oleh izin, kebijakan akun, atau kemampuan Muse, jelaskan kendalanya dan langkah berikutnya; jangan mengaku selesai bila belum.")
            append("Balas di Group Room sebagai ${member.account.label} dengan penjelasan hasil yang substantif.")
        }
    }

    private suspend fun evalJson(webView: WebView, script: String): JSONObject? =
        withTimeoutOrNull(5_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                runCatching {
                    webView.evaluateJavascript(script) { raw ->
                        if (!cont.isActive) return@evaluateJavascript
                        val parsed = parseEvaluatedJson(raw)
                        cont.resume(parsed)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
                }
            }
        }

    private fun parseEvaluatedJson(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            val unwrapped = if (raw.startsWith("\"") && raw.endsWith("\"")) {
                JSONObject("{\"v\":$raw}").getString("v")
            } else {
                raw
            }
            JSONObject(unwrapped)
        }.getOrNull()
    }

    companion object {
        private const val TAG = "SpaceWebViewBridge"

        private const val FIND_COMPOSER_FN = """
            function findComposer() {
              var candidates = [];
              var textareas = document.querySelectorAll('textarea');
              for (var i = 0; i < textareas.length; i++) {
                var ta = textareas[i];
                if (ta.disabled || ta.readOnly) continue;
                var r = ta.getBoundingClientRect();
                if (r.width >= 40 && r.height >= 16) candidates.push(ta);
              }
              var editables = document.querySelectorAll('[contenteditable="true"]');
              for (var j = 0; j < editables.length; j++) {
                var ed = editables[j];
                var er = ed.getBoundingClientRect();
                if (er.width >= 40 && er.height >= 16) candidates.push(ed);
              }
              if (candidates.length === 0) return null;
              candidates.sort(function(a, b) {
                return b.getBoundingClientRect().bottom - a.getBoundingClientRect().bottom;
              });
              return candidates[0];
            }
        """

        private const val QUERY_ASSISTANT_FN = """
            function queryAssistantNodes() {
              var primary = document.querySelectorAll(
                '[data-message-item][data-message-role="assistant"], ' +
                '[data-message-author-role="assistant"], ' +
                '[data-testid*="assistant-message" i], ' +
                '[aria-label*="Assistant message" i], ' +
                '[data-role="assistant"]'
              );
              if (primary && primary.length > 0) return Array.prototype.slice.call(primary);
              var fallback = document.querySelectorAll('main [class*="prose"], main article');
              return Array.prototype.slice.call(fallback || []);
            }
            function cleanText(el) {
              if (!el) return '';
              return String(el.innerText || el.textContent || '').trim();
            }
            function normalizeText(value) {
              return String(value || '').replace(/\s+/g, ' ').trim();
            }
            function isGeneratingNow() {
              var stopBtn = document.querySelector(
                'button[aria-label*="stop" i], button[data-testid*="stop" i], ' +
                '[data-streaming="true"], [aria-busy="true"], [data-status="running"], ' +
                '[data-state="running"], main [role="progressbar"], main [class*="animate-spin"]'
              );
              if (!stopBtn) return false;
              var r = stopBtn.getBoundingClientRect();
              return r.width > 0 && r.height > 0;
            }
        """

        private val WAKE_MUSE_JS = """
            (function() {
              try {
                try {
                  Object.defineProperty(document, 'hidden', { configurable: true, get: function() { return false; } });
                  Object.defineProperty(document, 'visibilityState', { configurable: true, get: function() { return 'visible'; } });
                } catch (e) {}
                window.dispatchEvent(new Event('focus'));
                document.dispatchEvent(new Event('visibilitychange'));
                // Click any sleeping VM / reconnect button if shown
                var btns = document.querySelectorAll('button');
                var wakeRe = /^(wake|resume|reconnect|start vm|start session|try again|retry connection)$/i;
                for (var i = 0; i < btns.length; i++) {
                  var b = btns[i];
                  if (b.disabled) continue;
                  var t = String(b.innerText || b.getAttribute('aria-label') || '').trim();
                  if (wakeRe.test(t)) {
                    var r = b.getBoundingClientRect();
                    if (r.width > 20 && r.height > 16) {
                      b.click();
                      return JSON.stringify({ woke: true, clicked: t });
                    }
                  }
                }
              } catch (e) {}
              return JSON.stringify({ woke: true });
            })();
        """.trimIndent()

        private val KEEPALIVE_FRAME_JS = """
            (function() {
              try {
                window.dispatchEvent(new Event('focus'));
                var main = document.querySelector('main');
                if (main && main.scrollHeight > main.clientHeight) {
                  main.scrollTop = main.scrollHeight;
                }
                requestAnimationFrame(function() {});
              } catch (e) {}
            })();
        """.trimIndent()

        private val COMPOSER_RECT_JS = """
            (function() {
              $FIND_COMPOSER_FN
              var el = findComposer();
              if (!el) return JSON.stringify({ found: false });
              var r = el.getBoundingClientRect();
              return JSON.stringify({
                found: true,
                cx: r.left + r.width * 0.5,
                cy: r.top + r.height * 0.5,
                vw: window.innerWidth || document.documentElement.clientWidth || 360,
                vh: window.innerHeight || document.documentElement.clientHeight || 720
              });
            })();
        """.trimIndent()

        private val FIND_SEND_BUTTON_RECT_JS = """
            (function() {
              $FIND_COMPOSER_FN
              var el = findComposer();
              function isVisibleEnabled(btn) {
                if (!btn || btn.disabled || btn.getAttribute('aria-disabled') === 'true') return false;
                var r = btn.getBoundingClientRect();
                return r.width > 12 && r.height > 12;
              }
              function pack(btn) {
                var r = btn.getBoundingClientRect();
                return JSON.stringify({
                  found: true,
                  cx: r.left + r.width * 0.5,
                  cy: r.top + r.height * 0.5,
                  vw: window.innerWidth || document.documentElement.clientWidth || 360,
                  vh: window.innerHeight || document.documentElement.clientHeight || 720
                });
              }
              var directSelectors = [
                'button[data-testid*="send" i]',
                'button[aria-label*="send" i]',
                'button[aria-label*="submit" i]',
                'button[aria-label*="kirim" i]',
                'button[type="submit"]'
              ];
              for (var i = 0; i < directSelectors.length; i++) {
                var found = document.querySelectorAll(directSelectors[i]);
                for (var j = found.length - 1; j >= 0; j--) {
                  if (isVisibleEnabled(found[j])) return pack(found[j]);
                }
              }
              if (el) {
                var scope = el.closest('form') || (el.parentElement && el.parentElement.parentElement);
                if (scope) {
                  var btns = scope.querySelectorAll('button');
                  var ignoreRe = /attach|upload|file|image|photo|mic|voice|audio|plus|add|menu|close|stop|cancel|tool|model|search/i;
                  for (var k = btns.length - 1; k >= 0; k--) {
                    var b = btns[k];
                    if (!isVisibleEnabled(b)) continue;
                    var meta = (b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('data-testid') || '') + ' ' + (b.title || '') + ' ' + (b.innerText || '');
                    if (ignoreRe.test(meta)) continue;
                    return pack(b);
                  }
                }
              }
              return JSON.stringify({ found: false });
            })();
        """.trimIndent()

        private val PROBE_COMPOSER_JS = """
            (function() {
              $FIND_COMPOSER_FN
              var host = (location.hostname || '').toLowerCase();
              var path = (location.pathname || '').toLowerCase();
              var onMuse = host.indexOf('muse.ai') !== -1;
              var composer = findComposer();
              var bodyTxt = ((document.body && document.body.innerText) || '').slice(0, 1200).toLowerCase();
              var looksLogin = !composer && (
                path.indexOf('login') !== -1 ||
                path.indexOf('signin') !== -1 ||
                path.indexOf('auth') !== -1 ||
                bodyTxt.indexOf('continue with meta') !== -1 ||
                bodyTxt.indexOf('sign in') !== -1 ||
                bodyTxt.indexOf('log in') !== -1
              );
              return JSON.stringify({
                onMuse: onMuse,
                hasComposer: !!composer,
                looksLogin: looksLogin,
                path: path
              });
            })();
        """.trimIndent()

        private val CAPTURE_BASELINE_JS = """
            (function() {
              $QUERY_ASSISTANT_FN
              var users = document.querySelectorAll(
                '[data-message-item][data-message-role="user"], ' +
                '[data-message-author-role="user"], ' +
                '[data-testid*="user-message" i], ' +
                '[data-role="user"]'
              );
              var assistants = queryAssistantNodes();
              var lastAssistant = assistants.length > 0 ? cleanText(assistants[assistants.length - 1]) : '';
              return JSON.stringify({
                userCount: users.length,
                assistantCount: assistants.length,
                lastAssistantText: lastAssistant
              });
            })();
        """.trimIndent()

        private val CAPTURE_LAST_ASSISTANT_JS = """
            (function() {
              $QUERY_ASSISTANT_FN
              var assistants = queryAssistantNodes();
              var lastAssistant = assistants.length > 0 ? cleanText(assistants[assistants.length - 1]) : '';
              return JSON.stringify({
                isGenerating: isGeneratingNow(),
                lastAssistantText: lastAssistant
              });
            })();
        """.trimIndent()

        /**
         * Hitung lampiran yang tampil di area composer (thumbnail blob/data,
         * elemen attachment, tombol hapus lampiran). Dipakai sebagai
         * verifikasi foto benar-benar nempel sebelum prompt dikirim.
         */
        private fun buildCountAttachmentsJs(fileName: String?): String {
            val quotedName = JSONObject.quote(fileName ?: "")
            return """
            (function() {
              $FIND_COMPOSER_FN
              var el = findComposer();
              var scope = document.body;
              if (el) {
                scope = el.closest('form') || el;
                var node = el;
                for (var up = 0; up < 6 && node.parentElement; up++) {
                  node = node.parentElement;
                  if (node.querySelector && node.querySelector('button')) { scope = node; }
                }
              }
              var count = 0;
              var imgs = scope.querySelectorAll('img');
              for (var i = 0; i < imgs.length; i++) {
                var src = imgs[i].getAttribute('src') || '';
                if (src.indexOf('blob:') === 0 || src.indexOf('data:image') === 0) count++;
              }
              count += scope.querySelectorAll(
                '[data-testid*="attachment" i], [data-testid*="file-chip" i], ' +
                '[class*="attachment" i] img, [class*="attachment" i] video, ' +
                '[class*="chip" i], [class*="preview" i] img, ' +
                '[class*="preview" i] video, video[src^="blob:"], video, ' +
                '[aria-label*="remove attachment" i], ' +
                '[aria-label*="hapus lampiran" i], ' +
                '[aria-label*="remove file" i], [title*="remove" i]'
              ).length;
              var name = $quotedName;
              var nameFound = false;
              if (name) {
                var text = scope.innerText || '';
                var stem = name.replace(/\.[^.]+$/, '');
                nameFound = text.indexOf(name) !== -1 ||
                  (stem.length >= 6 && text.indexOf(stem) !== -1);
                var labelled = scope.querySelectorAll('[aria-label], [title]');
                for (var k = 0; k < labelled.length && !nameFound; k++) {
                  var labelText = (labelled[k].getAttribute('aria-label') || '') +
                    ' ' + (labelled[k].getAttribute('title') || '');
                  if (labelText.indexOf(name) !== -1) nameFound = true;
                }
              }
              return JSON.stringify({ count: count, nameFound: nameFound });
            })();
            """.trimIndent()
        }

        private val ATTACHMENT_UPLOADING_JS = """
            (function() {
              $FIND_COMPOSER_FN
              var el = findComposer();
              var scope = document.body;
              if (el) {
                scope = el.closest('form') || el;
                var node = el;
                for (var up = 0; up < 6 && node.parentElement; up++) {
                  node = node.parentElement;
                  if (node.querySelector && node.querySelector('button')) { scope = node; }
                }
              }
              var busy = scope.querySelector(
                '[role="progressbar"], [aria-busy="true"], [data-testid*="uploading" i], ' +
                '[class*="uploading" i], [class*="spinner" i]'
              );
              var text = (scope.innerText || '').toLowerCase();
              var busyText = text.indexOf('uploading') !== -1 ||
                text.indexOf('mengunggah') !== -1;
              return JSON.stringify({ uploading: !!busy || busyText });
            })();
        """.trimIndent()

        /**
         * Tempel foto grup ke composer lewat satu jalur ("paste",
         * "file_input", atau "drop"). Base64 di-decode sinkron (tanpa
         * fetch async yang membuat kirim mendahului lampiran) dan event
         * ditembak langsung ke elemen composer, bukan document.activeElement
         * yang bisa berupa body sehingga handler paste muse.ai tidak
         * pernah menerimanya.
         */
        private fun buildAttachPhotoJs(quotedDataUri: String, mode: String): String = """
            (function() {
              $FIND_COMPOSER_FN
              try {
                var dataUri = $quotedDataUri;
                var comma = dataUri.indexOf(',');
                var b64 = comma >= 0 ? dataUri.slice(comma + 1) : dataUri;
                var bin = atob(b64);
                var bytes = new Uint8Array(bin.length);
                for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                var file = new File([bytes], 'foto-grup.jpg', { type: 'image/jpeg' });
                var el = findComposer();
                if (!el) return JSON.stringify({ attached: false, reason: 'no_composer' });
                el.focus();
                var mode = '$mode';
                if (mode === 'file_input') {
                  var inputs = document.querySelectorAll('input[type="file"]');
                  var input = null;
                  for (var j = inputs.length - 1; j >= 0; j--) {
                    var accept = (inputs[j].getAttribute('accept') || '').toLowerCase();
                    if (!accept || accept.indexOf('image') !== -1 || accept.indexOf('*') !== -1) {
                      input = inputs[j]; break;
                    }
                  }
                  if (!input) return JSON.stringify({ attached: false, reason: 'no_file_input' });
                  var dtIn = new DataTransfer();
                  dtIn.items.add(file);
                  input.files = dtIn.files;
                  input.dispatchEvent(new Event('input', { bubbles: true }));
                  input.dispatchEvent(new Event('change', { bubbles: true }));
                  return JSON.stringify({ attached: true, mode: mode });
                }
                var dt = new DataTransfer();
                dt.items.add(file);
                var ev;
                if (mode === 'drop') {
                  ev = new DragEvent('drop', { bubbles: true, cancelable: true });
                  Object.defineProperty(ev, 'dataTransfer', { value: dt });
                  el.dispatchEvent(new DragEvent('dragenter', { bubbles: true, cancelable: true }));
                  el.dispatchEvent(new DragEvent('dragover', { bubbles: true, cancelable: true }));
                } else {
                  ev = new ClipboardEvent('paste', { bubbles: true, cancelable: true });
                  Object.defineProperty(ev, 'clipboardData', { value: dt });
                }
                el.dispatchEvent(ev);
                return JSON.stringify({ attached: true, mode: mode });
              } catch (e) {
                return JSON.stringify({ attached: false, reason: String(e && e.message || e) });
              }
            })()
        """

        /**
         * Tempel video/file grup ke composer lewat satu jalur ("paste",
         * "file_input", atau "drop"). Isi berkas sudah dikirim berpotong
         * ke window.__museGroupAttach.parts oleh attachFileVerified.
         */
        private fun buildAttachFileJs(
            quotedName: String,
            quotedMime: String,
            mode: String,
            expectedBytes: Int
        ): String = """
            (function() {
              $FIND_COMPOSER_FN
              try {
                var parts = (window.__museGroupAttach && window.__museGroupAttach.parts) || [];
                if (!parts.length) return JSON.stringify({ attached: false, reason: 'no_data' });
                var bin = atob(parts.join(''));
                if (bin.length !== $expectedBytes) {
                  return JSON.stringify({
                    attached: false,
                    reason: 'ukuran rakitan ' + bin.length + ' != ' + $expectedBytes
                  });
                }
                var bytes = new Uint8Array(bin.length);
                for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                var file = new File([bytes], $quotedName, { type: $quotedMime });
                var el = findComposer();
                if (!el) return JSON.stringify({ attached: false, reason: 'no_composer' });
                el.focus();
                var mode = '$mode';
                if (mode === 'file_input') {
                  var inputs = document.querySelectorAll('input[type="file"]');
                  var input = null;
                  var mime = $quotedMime;
                  var ext = ($quotedName.split('.').pop() || '').toLowerCase();
                  for (var j = inputs.length - 1; j >= 0; j--) {
                    var accept = (inputs[j].getAttribute('accept') || '').toLowerCase();
                    if (!accept || accept.indexOf('*') !== -1 ||
                        accept.indexOf(mime) !== -1 ||
                        accept.indexOf(mime.split('/')[0] + '/*') !== -1 ||
                        (ext && accept.indexOf('.' + ext) !== -1)) {
                      input = inputs[j]; break;
                    }
                  }
                  // accept bisa hanya filter pemilih berkas; bila tidak ada
                  // input yang cocok untuk video/file, tetap coba input
                  // terakhir dan biarkan verifikasi DOM yang memutuskan.
                  if (!input && inputs.length) input = inputs[inputs.length - 1];
                  if (!input) return JSON.stringify({ attached: false, reason: 'no_file_input' });
                  var dtIn = new DataTransfer();
                  dtIn.items.add(file);
                  input.files = dtIn.files;
                  input.dispatchEvent(new Event('input', { bubbles: true }));
                  input.dispatchEvent(new Event('change', { bubbles: true }));
                  return JSON.stringify({ attached: true, mode: mode });
                }
                var dt = new DataTransfer();
                dt.items.add(file);
                var ev;
                if (mode === 'drop') {
                  ev = new DragEvent('drop', { bubbles: true, cancelable: true });
                  Object.defineProperty(ev, 'dataTransfer', { value: dt });
                  el.dispatchEvent(new DragEvent('dragenter', { bubbles: true, cancelable: true }));
                  el.dispatchEvent(new DragEvent('dragover', { bubbles: true, cancelable: true }));
                } else {
                  ev = new ClipboardEvent('paste', { bubbles: true, cancelable: true });
                  Object.defineProperty(ev, 'clipboardData', { value: dt });
                }
                el.dispatchEvent(ev);
                return JSON.stringify({ attached: true, mode: mode });
              } catch (e) {
                return JSON.stringify({ attached: false, reason: String(e && e.message || e) });
              }
            })()
        """

        private fun buildInjectPromptJs(quotedPrompt: String): String = """
            (function() {
              $FIND_COMPOSER_FN
              var el = findComposer();
              if (!el) return JSON.stringify({ injected: false, reason: 'no_composer' });
              var text = $quotedPrompt;
              el.focus();
              if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') {
                var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                var setter = Object.getOwnPropertyDescriptor(proto, 'value');
                if (setter && setter.set) {
                  setter.set.call(el, text);
                } else {
                  el.value = text;
                }
                el.dispatchEvent(new Event('input', { bubbles: true }));
                el.dispatchEvent(new Event('change', { bubbles: true }));
              } else {
                try {
                  var sel = window.getSelection();
                  var range = document.createRange();
                  range.selectNodeContents(el);
                  sel.removeAllRanges();
                  sel.addRange(range);
                  if (!document.execCommand('insertText', false, text)) {
                    el.textContent = text;
                  }
                } catch (e) {
                  el.textContent = text;
                }
                el.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: text }));
              }
              return JSON.stringify({ injected: true, tag: el.tagName });
            })();
        """.trimIndent()

        private val CLICK_SEND_JS = """
            (function() {
              $FIND_COMPOSER_FN
              var el = findComposer();
              function isVisibleEnabled(btn) {
                if (!btn || btn.disabled || btn.getAttribute('aria-disabled') === 'true') return false;
                var r = btn.getBoundingClientRect();
                return r.width > 12 && r.height > 12;
              }
              var directSelectors = [
                'button[data-testid*="send" i]',
                'button[aria-label*="send" i]',
                'button[aria-label*="submit" i]',
                'button[aria-label*="kirim" i]',
                'button[type="submit"]'
              ];
              for (var i = 0; i < directSelectors.length; i++) {
                var found = document.querySelectorAll(directSelectors[i]);
                for (var j = found.length - 1; j >= 0; j--) {
                  if (isVisibleEnabled(found[j])) {
                    found[j].click();
                    return JSON.stringify({ clicked: true, mode: directSelectors[i] });
                  }
                }
              }
              if (el) {
                var scope = el.closest('form') || (el.parentElement && el.parentElement.parentElement);
                if (scope) {
                  var btns = scope.querySelectorAll('button');
                  var ignoreRe = /attach|upload|file|image|photo|mic|voice|audio|plus|add|menu|close|stop|cancel|tool|model|search/i;
                  for (var k = btns.length - 1; k >= 0; k--) {
                    var b = btns[k];
                    if (!isVisibleEnabled(b)) continue;
                    var meta = (b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('data-testid') || '') + ' ' + (b.title || '') + ' ' + (b.innerText || '');
                    if (ignoreRe.test(meta)) continue;
                    b.click();
                    return JSON.stringify({ clicked: true, mode: 'scope_last_btn' });
                  }
                }
              }
              return JSON.stringify({ clicked: false });
            })();
        """.trimIndent()

        private val PRESS_ENTER_JS = """
            (function() {
              $FIND_COMPOSER_FN
              var el = findComposer();
              if (!el) return JSON.stringify({ sent: false });
              el.focus();
              var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
              el.dispatchEvent(new KeyboardEvent('keydown', opts));
              el.dispatchEvent(new KeyboardEvent('keypress', opts));
              el.dispatchEvent(new KeyboardEvent('keyup', opts));
              return JSON.stringify({ sent: true });
            })();
        """.trimIndent()

        private val CHECK_COMPOSER_EMPTY_JS = """
            (function() {
              $FIND_COMPOSER_FN
              var el = findComposer();
              if (!el) return JSON.stringify({ isEmpty: true });
              var txt = (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') ? (el.value || '') : (el.innerText || el.textContent || '');
              return JSON.stringify({ isEmpty: txt.trim().length === 0 });
            })();
        """.trimIndent()


        private val PROBE_GENERATING_JS = """
            (function() {
              $QUERY_ASSISTANT_FN
              return JSON.stringify({ isGenerating: isGeneratingNow() });
            })();
        """.trimIndent()

        private fun buildCheckSentJs(baselineUserCount: Int, markerQuoted: String): String = """
            (function() {
              $QUERY_ASSISTANT_FN
              var users = Array.prototype.slice.call(document.querySelectorAll(
                '[data-message-item][data-message-role="user"], ' +
                '[data-message-author-role="user"], ' +
                '[data-testid*="user-message" i], ' +
                '[data-role="user"]'
              ));
              var marker = normalizeText($markerQuoted);
              var sent = users.slice($baselineUserCount).some(function(node) {
                return marker && normalizeText(cleanText(node)).indexOf(marker) !== -1;
              });
              return JSON.stringify({ sent: sent, userCount: users.length });
            })();
        """.trimIndent()

        private fun buildComposerContainsJs(headQuoted: String): String = """
            (function() {
              $FIND_COMPOSER_FN
              var el = findComposer();
              if (!el) return JSON.stringify({ contains: false });
              var txt = (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT')
                ? (el.value || '') : (el.innerText || el.textContent || '');
              var head = String($headQuoted).replace(/\s+/g, ' ').trim().slice(0, 60);
              var norm = String(txt).replace(/\s+/g, ' ').trim();
              return JSON.stringify({ contains: head.length > 0 && norm.indexOf(head) !== -1 });
            })();
        """.trimIndent()

        private fun buildPollReplyJs(
            baselineUserCount: Int,
            baselineAssistantCount: Int,
            baselineLastAssistantQuoted: String,
            userMessageMarkerQuoted: String
        ): String = """
            (function() {
              $QUERY_ASSISTANT_FN
              var users = Array.prototype.slice.call(document.querySelectorAll(
                '[data-message-item][data-message-role="user"], ' +
                '[data-message-author-role="user"], ' +
                '[data-testid*="user-message" i], ' +
                '[data-role="user"]'
              ));
              var marker = $userMessageMarkerQuoted;
              var sentUser = users.slice($baselineUserCount).find(function(node) {
                return marker && normalizeText(cleanText(node)).indexOf(normalizeText(marker)) !== -1;
              });
              var nextUser = sentUser ? users[users.indexOf(sentUser) + 1] : null;
              function followsSentUser(node) {
                if (!sentUser || node === sentUser) return false;
                var position = sentUser.compareDocumentPosition(node);
                if (!(position & Node.DOCUMENT_POSITION_FOLLOWING)) return false;
                return !nextUser || !!(node.compareDocumentPosition(nextUser) & Node.DOCUMENT_POSITION_FOLLOWING);
              }
              var nodes = queryAssistantNodes();
              var nodeCandidate = '';
              if (sentUser) {
                var replies = Array.prototype.filter.call(nodes, followsSentUser);
                nodeCandidate = replies.map(cleanText).filter(Boolean).join('\n\n');
              } else if (nodes.length > $baselineAssistantCount) {
                nodeCandidate = nodes.slice($baselineAssistantCount).map(cleanText).filter(Boolean).join('\n\n');
              } else if (nodes.length > 0) {
                var lastText = cleanText(nodes[nodes.length - 1]);
                if (lastText && lastText !== $baselineLastAssistantQuoted) {
                  nodeCandidate = lastText;
                }
              }
              return JSON.stringify({
                isGenerating: isGeneratingNow(),
                nodeCandidate: nodeCandidate
              });
            })();
        """.trimIndent()
    }
}
