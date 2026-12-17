package com.museai.container

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.museai.container.ui.MuseAccount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal data class RoomMember(
    val account: MuseAccount,
    val mention: String,
    val hasSavedCookie: Boolean,
    val isMandor: Boolean = false
)

internal class GroupRoom(
    private val scope: CoroutineScope,
    private val spaceClient: CloudflareSpaceClient,
    private val webBridge: SpaceWebViewBridge? = null,
    context: Context? = null
) {
    private val appContext: Context? = context?.applicationContext
    var config by mutableStateOf(spaceClient.loadConfig())
        private set
    var members by mutableStateOf<List<RoomMember>>(emptyList())
        private set
    var messages by mutableStateOf<List<SpaceMessage>>(emptyList())
        private set
    var draft by mutableStateOf("")
    var selectedIds by mutableStateOf<Set<String>>(emptySet())
    var mandorAccountId by mutableStateOf(spaceClient.loadMandorAccountId())
        private set
    var replyingTo by mutableStateOf<SpaceMessage?>(null)
        private set

    var isTestingConnection by mutableStateOf(false)
        private set
    var connectionStatus by mutableStateOf<String?>(null)
        private set
    var isConnected by mutableStateOf(false)
        private set
    var isLoadingMessages by mutableStateOf(false)
        private set
    var isSending by mutableStateOf(false)
        private set
    var dispatchStatus by mutableStateOf<String?>(null)
        private set
    var activeDispatchAccountIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set

    // Menu Skill Agen: status permintaan "Minta agen isi" per akun dan akun
    // yang sedang diminta, agar kartu profil bisa menampilkan prosesnya.
    var skillRequestStatusByAccount by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var skillRequestingAccountIds by mutableStateOf<Set<String>>(emptySet())
        private set

    private var pollingJob: Job? = null
    // Polling adaptif: cap waktu aktivitas grup terakhir (kirim pesan,
    // buka tab, pesan baru masuk, dispatch jalan).
    @Volatile private var lastGroupActivityAtMs: Long = 0L

    fun markGroupActivity() {
        lastGroupActivityAtMs = System.currentTimeMillis()
    }
    private var sweepJob: Job? = null
    // Mesin poling penyapu: kunci "idPesan:idAkun" yang sudah pernah
    // di-dispatch ulang oleh penyapu, agar pesan yang sama tidak pernah
    // dipanggil dua kali.
    private val sweptDispatchKeys = ConcurrentHashMap.newKeySet<String>()
    private val activeDispatchJobs = CopyOnWriteArrayList<Job>()
    private val accountMutexes = ConcurrentHashMap<String, Mutex>()
    private val activeTurnCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val statusByAccount = ConcurrentHashMap<String, String>()
    private var lastMessageId: Long = 0L
    // Anti-loop rantai antar-agen: id pesan agen yang sudah diproses mention-nya.
    private val dispatchedAgentMessageIds = ConcurrentHashMap.newKeySet<Long>()

    fun isDispatchingAccount(accountId: String): Boolean = accountId in activeDispatchAccountIds

    fun syncAccounts(accounts: List<MuseAccount>, cookieAccountIds: Set<String>) {
        val roster = buildRoomMembers(accounts, cookieAccountIds, mandorAccountId)
        members = roster
        val validIds = roster.map { it.account.id }.toSet()
        selectedIds = selectedIds.intersect(validIds)
        if (mandorAccountId != null && mandorAccountId !in validIds) {
            mandorAccountId = null
            spaceClient.saveMandorAccountId(null)
        }
    }

    /** Tandai satu akun sebagai mandor/koordinator grup; ketuk lagi untuk melepas. */
    fun toggleMandor(member: RoomMember) {
        mandorAccountId = if (mandorAccountId == member.account.id) null else member.account.id
        spaceClient.saveMandorAccountId(mandorAccountId)
        members = members.map { it.copy(isMandor = it.account.id == mandorAccountId) }
    }

    fun mandorMember(): RoomMember? = members.firstOrNull { it.isMandor }

    fun updateConfig(newConfig: SpaceConfig, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        cancelDispatch()
        val saved = spaceClient.saveConfig(newConfig)
        config = saved
        messages = emptyList()
        lastMessageId = 0L
        sweptDispatchKeys.clear()
        errorMessage = null
        if (!saved.isConfigured) {
            isConnected = false
            connectionStatus = "URL Cloudflare Worker belum diisi"
            onResult(false, connectionStatus!!)
            return
        }
        isTestingConnection = true
        connectionStatus = "Menguji koneksi Space..."
        scope.launch {
            val res = spaceClient.testHealth(saved)
            isTestingConnection = false
            res.onSuccess { okMsg ->
                isConnected = true
                connectionStatus = okMsg
                refreshNow()
                onResult(true, okMsg)
            }.onFailure { err ->
                isConnected = false
                val msg = err.localizedMessage ?: "Gagal terhubung ke Cloudflare Space"
                connectionStatus = msg
                onResult(false, msg)
            }
        }
    }

    fun createNewPrivateRoom(onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        val fresh = spaceClient.createFreshPrivateConfig(config.displayName)
        updateConfig(fresh, onResult)
    }

    fun startPolling() {
        if (!config.isConfigured) return
        markGroupActivity()
        if (pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            fetchIncremental(initial = messages.isEmpty())
            while (isActive) {
                // Adaptif: 1 detik saat dispatch aktif / grup baru ramai,
                // 3 detik saat sepi agar HP tidak kerja terus.
                val busy = activeDispatchAccountIds.isNotEmpty() || isSending ||
                    System.currentTimeMillis() - lastGroupActivityAtMs < 15_000L
                delay(if (busy) 1_000L else 3_000L)
                fetchIncremental(initial = false)
            }
        }
        startSweepEngine()
    }

    fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
        sweepJob?.cancel()
        sweepJob = null
    }

    /**
     * Mesin poling penyapu tiap 5 detik: memeriksa pesan terbaru ruangan
     * (dari data polling 1 detik yang sudah ada, tanpa request jaringan
     * baru) dan memanggil ulang agen yang di-tag tetapi belum membalas dan
     * belum pernah di-dispatch penyapu. Berhenti bersih bersama polling.
     */
    private fun startSweepEngine() {
        if (sweepJob?.isActive == true) return
        sweepJob = scope.launch {
            while (isActive) {
                delay(SWEEP_INTERVAL_MS)
                if (!config.isConfigured || webBridge == null) continue
                runCatching { sweepUnansweredMentions() }
            }
        }
    }

    private fun sweepUnansweredMentions() {
        val roster = members
        if (roster.isEmpty()) return
        val now = System.currentTimeMillis()
        val snapshot = messages.toList()
        if (snapshot.isEmpty()) return
        // Rantai antar-agen: hitung pesan agen beruntun sejak pesan pengguna
        // terakhir; pesan pengguna baru mereset hitungan ini.
        var agentChainSinceUser = 0
        for (msg in snapshot) {
            agentChainSinceUser = if (msg.role == "user") 0 else if (msg.role == "agent") agentChainSinceUser + 1 else agentChainSinceUser
        }
        var dispatchedThisSweep = 0
        for (msg in snapshot.asReversed()) {
            if (dispatchedThisSweep >= 6) break
            if (msg.role != "user" && msg.role != "agent") continue
            // Hanya pesan segar: cukup tua agar dispatch normal sempat jalan,
            // cukup muda agar riwayat lama tidak dipanggil ulang.
            val ageMs = now - msg.createdAt
            if (msg.createdAt <= 0L || ageMs < SWEEP_MIN_AGE_MS || ageMs > SWEEP_MAX_AGE_MS) continue
            val typed = ROOM_MENTION.findAll(msg.text)
                .map { it.groupValues[1].lowercase(Locale.ROOT) }
                .toSet()
            val stored = msg.mentions.map { it.lowercase(Locale.ROOT) }.toSet()
            val mentioned = typed + stored
            if (mentioned.isEmpty()) continue
            val senderMember = roster.firstOrNull {
                it.account.label.equals(msg.sender, ignoreCase = true) ||
                    it.mention.equals(msg.sender, ignoreCase = true)
            }
            val targets = roster.filter { member ->
                member.mention.lowercase(Locale.ROOT) in mentioned &&
                    member.account.id != senderMember?.account?.id &&
                    member.hasSavedCookie
            }.take(6)
            for (target in targets) {
                if (dispatchedThisSweep >= 6) break
                val key = "${msg.id}:${target.account.id}"
                if (key in sweptDispatchKeys) continue
                // Sudah ada balasan agen itu sesudah pesan ini? Berarti terjawab.
                val alreadyAnswered = snapshot.any {
                    it.id > msg.id && it.role == "agent" &&
                        it.sender.equals(target.account.label, ignoreCase = true)
                }
                if (alreadyAnswered) {
                    sweptDispatchKeys.add(key)
                    continue
                }
                // Agen sedang menjawab/mengantre lewat dispatch normal: jangan
                // dobel, periksa lagi pada sapuan berikutnya.
                if ((activeTurnCounts[target.account.id]?.get() ?: 0) > 0) continue
                // Hormati batas rantai antar-agen untuk panggilan dari agen.
                if (msg.role == "agent" && agentChainSinceUser >= MAX_AGENT_CHAIN_DEPTH) {
                    sweptDispatchKeys.add(key)
                    continue
                }
                if (!sweptDispatchKeys.add(key)) continue
                dispatchedThisSweep++
                dispatchStatus = "Mesin poling: memanggil ulang @${target.mention}..."
                launchParallelAgentRelay(
                    activeConfig = config,
                    targets = listOf(target),
                    roster = roster,
                    latestUserText = msg.text,
                    replyTo = if (msg.role == "agent") msg else null,
                    afterMessageId = msg.id,
                    chainDepth = if (msg.role == "agent") agentChainSinceUser else 0,
                    callerLabel = if (msg.role == "agent") msg.sender else null
                )
            }
        }
        if (sweptDispatchKeys.size > 600) {
            val cutoff = snapshot.maxOf { it.id } - 300
            sweptDispatchKeys.removeAll { key ->
                (key.substringBefore(':').toLongOrNull() ?: Long.MAX_VALUE) < cutoff
            }
        }
    }

    fun cancelDispatch() {
        activeDispatchJobs.forEach { it.cancel() }
        activeDispatchJobs.clear()
        activeTurnCounts.clear()
        statusByAccount.clear()
        dispatchStatus = null
        activeDispatchAccountIds = emptySet()
    }

    fun refreshNow() {
        if (!config.isConfigured) return
        markGroupActivity()
        scope.launch {
            lastMessageId = 0L
            fetchIncremental(initial = true)
        }
    }

    private suspend fun fetchIncremental(initial: Boolean) {
        if (!config.isConfigured) return
        if (initial) isLoadingMessages = true
        val res = spaceClient.fetchMessages(config, afterId = if (initial) 0L else lastMessageId)
        if (initial) isLoadingMessages = false
        res.onSuccess { fetched ->
            isConnected = true
            if (errorMessage?.contains("memuat", ignoreCase = true) == true) {
                errorMessage = null
            }
            if (initial) {
                messages = fetched
            } else if (fetched.isNotEmpty()) {
                val existingIds = messages.map { it.id }.toHashSet()
                val appended = fetched.filter { it.id !in existingIds }
                if (appended.isNotEmpty()) {
                    messages = (messages + appended).takeLast(200)
                    markGroupActivity()
                }
            }
            lastMessageId = messages.maxOfOrNull { it.id } ?: lastMessageId
        }.onFailure { err ->
            if (initial) {
                isConnected = false
                errorMessage = err.localizedMessage ?: "Gagal memuat pesan Space"
            }
        }
    }

    fun toggleMember(accountId: String) {
        selectedIds = if (accountId in selectedIds) {
            selectedIds - accountId
        } else {
            selectedIds + accountId
        }
    }

    fun insertMention(member: RoomMember) {
        selectedIds = selectedIds + member.account.id
        val current = draft
        draft = if (ACTIVE_MENTION_QUERY.containsMatchIn(current)) {
            ACTIVE_MENTION_QUERY.replace(current) { match ->
                val leadingSpace = match.groupValues[1]
                "$leadingSpace@${member.mention} "
            }
        } else {
            val sep = if (current.isEmpty() || current.endsWith(" ")) "" else " "
            "$current$sep@${member.mention} "
        }
    }

    fun removeSelectedMember(member: RoomMember) {
        selectedIds = selectedIds - member.account.id
        val tokenRegex = Regex("(?i)(?:^|\\s)@${Regex.escape(member.mention)}(?=\\s|$)")
        draft = tokenRegex.replace(draft, " ").replace(Regex("\\s{2,}"), " ").trimStart()
    }

    fun activeMentionQuery(): String? {
        val match = ACTIVE_MENTION_QUERY.find(draft) ?: return null
        return match.groupValues[2]
    }

    fun dismissMentionQuery() {
        draft = ACTIVE_MENTION_QUERY.replace(draft, "").trimEnd()
    }

    fun resolvedSelectedMembers(): List<RoomMember> {
        val typedMentions = ROOM_MENTION.findAll(draft)
            .map { it.groupValues[1].lowercase(Locale.ROOT) }
            .toSet()
        return members.filter { it.account.id in selectedIds || it.mention in typedMentions }
    }

    fun agentPromptFor(member: RoomMember): String =
        spaceClient.buildAgentInstructionPrompt(config, member)

    fun startReplyTo(message: SpaceMessage): RoomMember? {
        replyingTo = message
        val matched = findMemberForMessage(message)
        if (matched != null) {
            selectedIds = selectedIds + matched.account.id
        }
        return matched
    }

    fun tagMemberOnlyFromMessage(message: SpaceMessage): RoomMember? {
        // Swipe right: tag account only without quoting the message
        replyingTo = null
        val matched = findMemberForMessage(message)
        if (matched != null) {
            selectedIds = selectedIds + matched.account.id
            if (!draft.contains("@${matched.mention}", ignoreCase = true)) {
                val sep = if (draft.isEmpty() || draft.endsWith(" ")) "" else " "
                draft = "$draft$sep@${matched.mention} "
            }
            return matched
        }
        if (activeMentionQuery() == null) {
            val sep = if (draft.isEmpty() || draft.endsWith(" ")) "" else " "
            draft = "$draft$sep@"
        }
        return null
    }

    private fun findMemberForMessage(message: SpaceMessage): RoomMember? {
        if (message.role == "agent") {
            return members.firstOrNull {
                it.account.label.equals(message.sender, ignoreCase = true) ||
                    it.mention.equals(message.sender, ignoreCase = true)
            }
        }
        val firstMention = message.mentions.firstOrNull()
        if (!firstMention.isNullOrBlank()) {
            return members.firstOrNull { it.mention.equals(firstMention, ignoreCase = true) }
        }
        return null
    }

    fun deleteMessage(message: SpaceMessage) {
        if (!config.isConfigured) return
        if (replyingTo?.id == message.id) {
            replyingTo = null
        }
        messages = messages.filterNot { it.id == message.id }
        val activeConfig = config
        scope.launch {
            spaceClient.deleteMessage(activeConfig, message.id).onFailure { err ->
                errorMessage = err.localizedMessage ?: "Gagal menghapus pesan"
                refreshNow()
            }
        }
    }

    fun resendMessageToAgents(message: SpaceMessage) {
        if (!config.isConfigured || webBridge == null) return
        val mentionedMembers = if (message.mentions.isNotEmpty()) {
            val lowerSet = message.mentions.map { it.lowercase(Locale.ROOT) }.toSet()
            members.filter { it.mention.lowercase(Locale.ROOT) in lowerSet }
        } else {
            val typed = ROOM_MENTION.findAll(message.text)
                .map { it.groupValues[1].lowercase(Locale.ROOT) }
                .toSet()
            members.filter { it.mention.lowercase(Locale.ROOT) in typed }
        }
        val targets = mentionedMembers.ifEmpty {
            members.filter { it.hasSavedCookie }.take(6).ifEmpty { members.take(1) }
        }
        if (targets.isEmpty()) return
        errorMessage = null
        launchParallelAgentRelay(
            activeConfig = config,
            targets = targets,
            roster = members,
            latestUserText = message.text,
            replyTo = null,
            afterMessageId = message.id
        )
    }

    fun clearReplyTarget() {
        replyingTo = null
    }

    fun clearHistory() {
        if (!config.isConfigured || isSending) return
        cancelDispatch()
        replyingTo = null
        scope.launch {
            spaceClient.clearRoom(config).onSuccess {
                messages = emptyList()
                lastMessageId = 0L
                errorMessage = null
            }.onFailure { err ->
                errorMessage = err.localizedMessage ?: "Gagal membersihkan room"
            }
        }
    }

    fun invalidate(accountId: String) {
        if (accountId in activeDispatchAccountIds) {
            activeDispatchAccountIds = activeDispatchAccountIds - accountId
            if (activeDispatchAccountIds.isEmpty()) cancelDispatch()
        }
        members = members.filterNot { it.account.id == accountId }
        selectedIds = selectedIds - accountId
    }

    fun send(photoDataUri: String? = null, attachment: GroupAttachmentRef? = null): String? {
        if (!config.isConfigured) return "Atur URL Cloudflare Space terlebih dahulu."
        if (isSending) return "Sedang mengirim pesan..."
        markGroupActivity()

        val rawInput = draft.trim()
        if (rawInput.isEmpty() && photoDataUri.isNullOrBlank() && attachment == null) {
            return "Tulis pesan terlebih dahulu."
        }
        if (!photoDataUri.isNullOrBlank() &&
            photoDataUri.length + rawInput.length > 18_500
        ) {
            return "Foto terlalu besar untuk ruang grup. Coba foto lain."
        }

        val explicitRecipients = resolvedSelectedMembers()
        val dispatchTargets = if (explicitRecipients.isNotEmpty()) {
            explicitRecipients
        } else {
            members.filter { it.hasSavedCookie }.take(6).ifEmpty { members.take(1) }
        }

        val replyTarget = replyingTo
        val mentionHandles = explicitRecipients.map { it.mention }
        val mandor = mandorMember()
        val bodyText = buildString {
            if (mandor != null) {
                appendLine("Mandor grup: @${mandor.mention} (${mandor.account.label}) memberi arahan berikut untuk anggota grup.")
            }
            val missingPrefix = explicitRecipients
                .filter { member -> !rawInput.contains("@${member.mention}", ignoreCase = true) }
                .joinToString(" ") { "@${it.mention}" }
            if (missingPrefix.isNotEmpty()) {
                append(missingPrefix)
                append(" ")
            }
            append(
                rawInput.ifEmpty {
                    when {
                        attachment?.isVideo == true -> "Video dari pengguna"
                        attachment != null -> "File dari pengguna: ${attachment.name}"
                        else -> "Foto dari pengguna"
                    }
                }
            )
            if (!photoDataUri.isNullOrBlank()) {
                appendLine()
                appendLine("[Foto grup]")
                append(photoDataUri)
            }
            if (attachment != null) {
                appendLine()
                append(attachment.markerLine())
            }
        }
        val formattedText = if (replyTarget != null) {
            val snippet = stripGroupPhotoData(replyTarget.text)
                .replace('\n', ' ').trim().take(90)
            "↩ ${replyTarget.sender}: \"$snippet\"\n$bodyText"
        } else {
            bodyText
        }

        isSending = true
        errorMessage = null
        draft = ""
        selectedIds = emptySet()
        replyingTo = null

        val activeConfig = config
        val currentRoster = members

        scope.launch {
            val res = spaceClient.postMessage(
                config = activeConfig,
                sender = activeConfig.displayName,
                text = formattedText,
                mentions = mentionHandles,
                role = "user"
            )
            isSending = false
            res.onSuccess { created ->
                if (messages.none { it.id == created.id }) {
                    messages = (messages + created).takeLast(200)
                }
                lastMessageId = maxOf(lastMessageId, created.id)
                isConnected = true

                // Pesan pengguna baru mereset rantai antar-agen.
                if (webBridge != null && dispatchTargets.isNotEmpty()) {
                    launchParallelAgentRelay(
                        activeConfig = activeConfig,
                        targets = dispatchTargets,
                        roster = currentRoster,
                        latestUserText = bodyText,
                        replyTo = replyTarget,
                        afterMessageId = created.id
                    )
                }
            }.onFailure { err ->
                draft = rawInput
                replyingTo = replyTarget
                errorMessage = err.localizedMessage ?: "Gagal mengirim pesan ke Space"
            }
        }
        return null
    }

    /**
     * Dispatch antar-agen: bila balasan agen menyebut @agen lain, agen yang
     * disebut dipanggil otomatis. Pengaman anti-loop: maks
     * [MAX_AGENT_CHAIN_DEPTH] giliran antar-agen beruntun (rantai mulai dari
     * pesan pengguna, jadi pesan pengguna baru otomatis meresetnya), tidak
     * pernah dispatch ke diri sendiri, dan tiap id pesan agen hanya diproses
     * sekali. Antrean mutex per akun dan retry bridge tetap berlaku karena
     * memakai launchParallelAgentRelay yang sama.
     */
    private fun maybeDispatchAgentMentions(
        activeConfig: SpaceConfig,
        roster: List<RoomMember>,
        agentMessage: SpaceMessage,
        chainDepth: Int
    ) {
        if (agentMessage.role != "agent") return
        if (!dispatchedAgentMessageIds.add(agentMessage.id)) return
        if (dispatchedAgentMessageIds.size > 400) {
            dispatchedAgentMessageIds.removeAll { it < agentMessage.id - 200 }
        }
        val typed = ROOM_MENTION.findAll(agentMessage.text)
            .map { it.groupValues[1].lowercase(Locale.ROOT) }
            .toSet()
        val stored = agentMessage.mentions.map { it.lowercase(Locale.ROOT) }.toSet()
        val mentioned = typed + stored
        if (mentioned.isEmpty()) return
        val senderMember = roster.firstOrNull {
            it.account.label.equals(agentMessage.sender, ignoreCase = true) ||
                it.mention.equals(agentMessage.sender, ignoreCase = true)
        }
        val targets = roster.filter { member ->
            member.mention.lowercase(Locale.ROOT) in mentioned &&
                member.account.id != senderMember?.account?.id
        }.take(6)
        if (targets.isEmpty()) return
        if (chainDepth >= MAX_AGENT_CHAIN_DEPTH) {
            dispatchStatus =
                "Rantai antar-agen dihentikan (maks $MAX_AGENT_CHAIN_DEPTH giliran), menunggu pesan pengguna."
            scope.launch {
                spaceClient.postMessage(
                    config = activeConfig,
                    sender = "Grup",
                    text = "Rantai antar-agen dihentikan setelah $MAX_AGENT_CHAIN_DEPTH giliran agar tidak berputar terus. Kirim pesan baru untuk melanjutkan.",
                    mentions = emptyList(),
                    role = "system"
                ).onSuccess { saved ->
                    if (messages.none { it.id == saved.id }) {
                        messages = (messages + saved).takeLast(200)
                    }
                    lastMessageId = maxOf(lastMessageId, saved.id)
                }
            }
            return
        }
        launchParallelAgentRelay(
            activeConfig = activeConfig,
            targets = targets,
            roster = roster,
            latestUserText = agentMessage.text,
            replyTo = agentMessage,
            afterMessageId = agentMessage.id,
            chainDepth = chainDepth + 1,
            callerLabel = agentMessage.sender
        )
    }

    /**
     * Menu Skill Agen: minta satu agen mengisi daftar skill-nya sendiri.
     * Hanya jalan dari ketukan pengguna ("Minta agen isi"). Prompt dikirim
     * lewat jalur dispatch WebView yang sama dengan grup dan antre di mutex
     * akun yang sama, jadi tidak tabrakan dengan giliran grup. Balasan agen
     * diparse dan disimpan otomatis sebagai daftar skill profil itu; balasan
     * tidak diposting ke ruang grup.
     */
    fun requestAgentSkills(accountId: String) {
        val member = members.firstOrNull { it.account.id == accountId }
        if (member == null) {
            setSkillRequestStatus(accountId, "Profil tidak ditemukan. Coba buka ulang Pengaturan.")
            return
        }
        requestAgentSkills(member)
    }

    /** Minta semua agen yang sudah login mengisi daftar skill-nya, paralel. */
    fun requestAllAgentSkills() {
        members.filter { it.hasSavedCookie }
            .take(6)
            .forEach { member -> requestAgentSkills(member) }
        members.filter { !it.hasSavedCookie }.forEach { member ->
            setSkillRequestStatus(
                member.account.id,
                "${member.account.label} belum login, dilewati. Login dulu lewat tab Akun."
            )
        }
    }

    private fun requestAgentSkills(member: RoomMember) {
        val account = member.account
        if (account.id in skillRequestingAccountIds) return
        val bridge = webBridge
        val context = appContext
        if (bridge == null || context == null) {
            setSkillRequestStatus(account.id, "Jalur agen belum siap. Coba lagi sebentar lagi.")
            return
        }
        if (!member.hasSavedCookie) {
            setSkillRequestStatus(
                account.id,
                "${account.label} belum login di muse.ai. Buka tab Akun untuk login dulu."
            )
            return
        }

        skillRequestingAccountIds = skillRequestingAccountIds + account.id
        setSkillRequestStatus(account.id, "Meminta ${account.label} mengisi daftar skill-nya...")
        activeTurnCounts.computeIfAbsent(account.id) { AtomicInteger(0) }.incrementAndGet()
        statusByAccount.putIfAbsent(account.id, "Mengisi daftar skill...")
        publishAggregateStatus()

        val job = scope.launch {
            try {
                val mutex = accountMutexes.computeIfAbsent(account.id) { Mutex() }
                if (mutex.isLocked) {
                    setSkillRequestStatus(
                        account.id,
                        "${account.label} mengantre, menunggu giliran..."
                    )
                }
                val result = mutex.withLock {
                    val dispatched = bridge.dispatchDirectPrompt(
                        account = account,
                        prompt = agentSkillRequestPrompt(account.label),
                        marker = "DAFTAR SKILL AGEN",
                        onProgress = { status ->
                            scope.launch(Dispatchers.Main) {
                                setSkillRequestStatus(account.id, status)
                            }
                        }
                    )
                    // Bila balasan pertama tidak terbaca sebagai daftar,
                    // ambil ulang teks balasan terakhir sekali lagi sebelum
                    // menyerah — teks di DOM bisa baru lengkap sesaat
                    // setelah jendela stabil berakhir. Masih di dalam mutex
                    // akun yang sama agar tidak tabrakan giliran grup.
                    val firstReply = dispatched.getOrNull()
                    if (firstReply != null && parseAgentSkillReply(firstReply).isEmpty()) {
                        val recaptured = bridge.captureLastAssistantReply(account)
                        if (!recaptured.isNullOrBlank() &&
                            parseAgentSkillReply(recaptured).isNotEmpty()
                        ) {
                            Result.success(recaptured)
                        } else if (!recaptured.isNullOrBlank() && recaptured.length > firstReply.length) {
                            Result.success(recaptured)
                        } else {
                            dispatched
                        }
                    } else {
                        dispatched
                    }
                }
                withContext(Dispatchers.Main) {
                    result.onSuccess { reply ->
                        val skills = parseAgentSkillReply(reply)
                        if (skills.isEmpty()) {
                            val snippet = reply.replace(Regex("\\s+"), " ")
                                .trim().take(120)
                            setSkillRequestStatus(
                                account.id,
                                "Balasan ${account.label} tidak terbaca sebagai daftar skill. " +
                                    "Awal balasan tertangkap: \"$snippet\" Coba minta lagi."
                            )
                        } else {
                            saveAgentSkills(context, account.id, skills)
                            setSkillRequestStatus(
                                account.id,
                                "Berhasil: ${skills.size} skill diisi oleh ${account.label} sendiri."
                            )
                        }
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        setSkillRequestStatus(
                            account.id,
                            err.localizedMessage ?: "Gagal meminta ${account.label} mengisi skill."
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                setSkillRequestStatus(account.id, "Permintaan ke ${account.label} dibatalkan.")
                throw cancelled
            } finally {
                withContext(Dispatchers.Main) {
                    skillRequestingAccountIds = skillRequestingAccountIds - account.id
                    val remaining = activeTurnCounts[account.id]?.decrementAndGet() ?: 0
                    if (remaining <= 0) {
                        activeTurnCounts.remove(account.id)
                        statusByAccount.remove(account.id)
                    }
                    publishAggregateStatus()
                }
            }
        }
        activeDispatchJobs.add(job)
        job.invokeOnCompletion { activeDispatchJobs.remove(job) }
    }

    private fun setSkillRequestStatus(accountId: String, status: String) {
        skillRequestStatusByAccount = skillRequestStatusByAccount + (accountId to status)
    }

    private fun publishAggregateStatus() {
        val activeIds = activeTurnCounts.entries
            .filter { it.value.get() > 0 }
            .map { it.key }
            .toSet()
        activeDispatchAccountIds = activeIds
        val activeMembers = members.filter { it.account.id in activeIds }
        dispatchStatus = when (activeMembers.size) {
            0 -> null
            1 -> {
                val only = activeMembers.first()
                statusByAccount[only.account.id] ?: "${only.account.label} sedang menjawab..."
            }
            else -> {
                val names = activeMembers.joinToString(", ") { it.account.label }
                "Berjalan paralel (${activeMembers.size} akun): $names"
            }
        }
    }

    private fun launchParallelAgentRelay(
        activeConfig: SpaceConfig,
        targets: List<RoomMember>,
        roster: List<RoomMember>,
        latestUserText: String,
        replyTo: SpaceMessage?,
        afterMessageId: Long,
        chainDepth: Int = 0,
        callerLabel: String? = null
    ) {
        val bridge = webBridge ?: return
        val job = scope.launch {
            val failures = mutableListOf<String>()
            val readyTargets = mutableListOf<RoomMember>()

            for (member in targets) {
                if (!member.hasSavedCookie) {
                    failures.add("${member.account.label} belum login di muse.ai")
                } else {
                    readyTargets.add(member)
                }
            }

            if (readyTargets.isEmpty()) {
                if (failures.isNotEmpty()) errorMessage = failures.joinToString(" | ")
                return@launch
            }

            val snapshotMessages = messages.toList()
            val baselineIdForTurn = lastMessageId.coerceAtLeast(afterMessageId)
            readyTargets.forEach { member ->
                activeTurnCounts.computeIfAbsent(member.account.id) { AtomicInteger(0) }.incrementAndGet()
                statusByAccount.putIfAbsent(member.account.id, "Bangun...")
            }
            publishAggregateStatus()

            try {
                coroutineScope {
                    readyTargets.map { member ->
                        async(Dispatchers.Default) {
                            val mutex = accountMutexes.computeIfAbsent(member.account.id) { Mutex() }
                            try {
                                if (mutex.isLocked) {
                                    statusByAccount[member.account.id] =
                                        "${member.account.label} mengantre, menunggu giliran..."
                                    scope.launch(Dispatchers.Main) { publishAggregateStatus() }
                                }
                                mutex.withLock {
                                    val turnResult = bridge.dispatchTurn(
                                        member = member,
                                        roomName = activeConfig.normalizedRoom,
                                        allMembers = roster,
                                        // Konteks segar saat giliran tiba (termasuk balasan
                                        // yang masuk selama pesan ini mengantre).
                                        recentMessages = messages.toList().ifEmpty { snapshotMessages },
                                        latestUserText = latestUserText,
                                        mandorMember = roster.firstOrNull { it.isMandor },
                                        callerLabel = callerLabel,
                                        replyTo = replyTo,
                                        onProgress = { status ->
                                            statusByAccount[member.account.id] = status
                                            scope.launch(Dispatchers.Main) { publishAggregateStatus() }
                                        }
                                    )

                                    withContext(Dispatchers.Main) {
                                        turnResult.onSuccess { replyText ->
                                            fetchIncremental(initial = false)
                                            val alreadyPosted = messages.any {
                                                it.id > baselineIdForTurn &&
                                                    it.role == "agent" &&
                                                    it.sender.equals(member.account.label, ignoreCase = true)
                                            }
                                            var postedReply: SpaceMessage? = if (alreadyPosted) {
                                                messages.lastOrNull {
                                                    it.id > baselineIdForTurn &&
                                                        it.role == "agent" &&
                                                        it.sender.equals(member.account.label, ignoreCase = true)
                                                }
                                            } else {
                                                null
                                            }
                                            if (!alreadyPosted) {
                                                spaceClient.postMessage(
                                                    config = activeConfig,
                                                    sender = member.account.label,
                                                    text = replyText,
                                                    mentions = emptyList(),
                                                    role = "agent"
                                                ).onSuccess { savedReply ->
                                                    postedReply = savedReply
                                                    if (messages.none { it.id == savedReply.id }) {
                                                        messages = (messages + savedReply).takeLast(200)
                                                    }
                                                    lastMessageId = maxOf(lastMessageId, savedReply.id)
                                                }.onFailure { err ->
                                                    failures.add("${member.account.label}: ${err.localizedMessage ?: "gagal simpan ke Space"}")
                                                }
                                            }
                                            // Agen menyebut agen lain? Teruskan sebagai
                                            // giliran antar-agen berikutnya (anti-loop di
                                            // maybeDispatchAgentMentions).
                                            postedReply?.let { replyMsg ->
                                                maybeDispatchAgentMentions(
                                                    activeConfig = activeConfig,
                                                    roster = roster,
                                                    agentMessage = replyMsg,
                                                    chainDepth = chainDepth
                                                )
                                            }
                                        }.onFailure { err ->
                                            if (err is CancellationException) throw err
                                            failures.add(err.localizedMessage ?: "${member.account.label} gagal menjawab")
                                        }
                                    }
                                }
                            } finally {
                                withContext(Dispatchers.Main) {
                                    val remaining = activeTurnCounts[member.account.id]?.decrementAndGet() ?: 0
                                    if (remaining <= 0) {
                                        activeTurnCounts.remove(member.account.id)
                                        statusByAccount.remove(member.account.id)
                                    }
                                    publishAggregateStatus()
                                }
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                publishAggregateStatus()
            }

            if (failures.isNotEmpty()) {
                errorMessage = failures.joinToString(" | ")
            }
        }
        activeDispatchJobs.add(job)
        job.invokeOnCompletion { activeDispatchJobs.remove(job) }
    }
}

private const val MAX_AGENT_CHAIN_DEPTH = 4
private const val SWEEP_INTERVAL_MS = 5_000L
private const val SWEEP_MIN_AGE_MS = 20_000L
private const val SWEEP_MAX_AGE_MS = 10 * 60_000L
private val ROOM_MENTION = Regex("(?<![\\p{L}\\p{N}_@])@([a-zA-Z0-9_-]+)")
private val ACTIVE_MENTION_QUERY = Regex("(^|\\s)@([a-zA-Z0-9_-]*)$")

private fun buildRoomMembers(
    accounts: List<MuseAccount>,
    cookieAccountIds: Set<String>,
    mandorAccountId: String? = null
): List<RoomMember> {
    val used = mutableSetOf<String>()
    return accounts.map { account ->
        val base = account.label.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifEmpty { "muse" }
        var mention = base
        var suffix = 2
        while (!used.add(mention)) mention = "$base-${suffix++}"
        RoomMember(
            account = account,
            mention = mention,
            hasSavedCookie = account.id in cookieAccountIds,
            isMandor = account.id == mandorAccountId
        )
    }
}
