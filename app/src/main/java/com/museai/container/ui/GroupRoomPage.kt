package com.museai.container.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.content.Intent
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.museai.container.AGENT_VOICE_OPTIONS
import com.museai.container.GroupRoom
import com.museai.container.GroupAttachmentRef
import com.museai.container.copyGroupAttachment
import com.museai.container.deleteGroupAttachment
import com.museai.container.extractGroupAttachment
import com.museai.container.extractGroupPhotoDataUri
import com.museai.container.formatGroupAttachmentSize
import com.museai.container.groupAttachmentFile
import com.museai.container.stripGroupAttachmentMarker
import com.museai.container.stripGroupPhotoData
import com.museai.container.agentVoiceFor
import com.museai.container.saveAgentVoice
import com.museai.container.RoomMember
import com.museai.container.SpaceConfig
import com.museai.container.SpaceMessage
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun GroupRoomPage(
    room: GroupRoom,
    accounts: List<MuseAccount>,
    activeAccountId: String?,
    warmAccountIds: Set<String>,
    onOpenAccount: (MuseAccount) -> Unit,
    onWakeAccount: (MuseAccount) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var localError by remember { mutableStateOf<String?>(null) }
    var showSpaceConfig by remember { mutableStateOf(false) }
    var showFontSettings by remember { mutableStateOf(false) }
    var showVoiceSettings by remember { mutableStateOf(false) }
    var agentVoices by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var chatFontSettings by remember { mutableStateOf(loadChatFontSettings(context)) }
    var draftFieldValue by remember { mutableStateOf(TextFieldValue(room.draft)) }
    val listState = rememberLazyListState()
    val composerFocusRequester = remember { FocusRequester() }
    // Lampiran grup terpilih, menunggu ketukan kirim bersama keterangan
    // di composer. Satu tombol lampiran untuk foto, video, dan file:
    // foto dikompres jadi data URI kecil, video/file disalin ke
    // penyimpanan internal aplikasi (berkas asli tidak lewat Worker).
    var pendingPhotoDataUri by remember { mutableStateOf<String?>(null) }
    var pendingAttachment by remember { mutableStateOf<GroupAttachmentRef?>(null) }
    var pendingVideoThumb by remember { mutableStateOf<Bitmap?>(null) }
    var isPreparingPhoto by remember { mutableStateOf(false) }
    val photoScope = rememberCoroutineScope()
    val attachmentPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        isPreparingPhoto = true
        photoScope.launch {
            val mime = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.getType(uri) }.getOrNull()
            }
            if (mime != null && mime.startsWith("image/")) {
                val prepared = withContext(Dispatchers.IO) {
                    prepareGroupPhotoDataUri(context, uri)
                }
                isPreparingPhoto = false
                if (prepared != null) {
                    pendingAttachment?.let { deleteGroupAttachment(context, it) }
                    pendingAttachment = null
                    pendingVideoThumb = null
                    pendingPhotoDataUri = prepared
                    localError = null
                } else {
                    localError = "Foto gagal dibaca/dikompres. Coba foto lain."
                }
            } else {
                var copyError: String? = null
                val copied = withContext(Dispatchers.IO) {
                    copyGroupAttachment(context, uri) { copyError = it }
                }
                val thumb = if (copied?.isVideo == true) {
                    withContext(Dispatchers.IO) {
                        videoThumbnailBitmap(groupAttachmentFile(context, copied).absolutePath)
                    }
                } else {
                    null
                }
                isPreparingPhoto = false
                if (copied != null) {
                    pendingAttachment?.let { deleteGroupAttachment(context, it) }
                    pendingPhotoDataUri = null
                    pendingAttachment = copied
                    pendingVideoThumb = thumb
                    localError = null
                } else {
                    localError = copyError ?: "Berkas gagal dibaca. Coba berkas lain."
                }
            }
        }
    }

    LaunchedEffect(room.draft) {
        if (draftFieldValue.text != room.draft) {
            draftFieldValue = TextFieldValue(
                text = room.draft,
                selection = TextRange(room.draft.length)
            )
        }
    }

    val mentionQuery = room.activeMentionQuery()
    val mentionSuggestions = remember(room.members, mentionQuery) {
        if (mentionQuery == null) {
            emptyList()
        } else {
            val q = mentionQuery.trim().lowercase()
            room.members.filter { member ->
                q.isEmpty() ||
                    member.account.label.lowercase().contains(q) ||
                    member.mention.contains(q)
            }
        }
    }
    val selectedMembers = room.resolvedSelectedMembers()

    DisposableEffect(room.config.normalizedBaseUrl, room.config.normalizedRoom, room.config.token) {
        if (room.config.isConfigured) {
            room.startPolling()
        }
        onDispose {
            room.stopPolling()
        }
    }

    LaunchedEffect(room.messages.size) {
        if (room.messages.isNotEmpty()) {
            listState.animateScrollToItem(room.messages.lastIndex)
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding()
            .padding(bottom = 78.dp)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MuseColors.HeaderBg)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Buruh Harian Lepas",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MuseColors.HeaderText
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = if (room.config.isConfigured && room.isConnected) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                        contentDescription = null,
                        tint = if (room.config.isConfigured && room.isConnected) MuseColors.StatusLive else MuseColors.TextMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = when {
                            !room.config.isConfigured -> "Cloudflare Space belum diatur"
                            room.isConnected -> "Room #${room.config.normalizedRoom} • Live"
                            else -> "Room #${room.config.normalizedRoom} • Menghubungkan..."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (room.isConnected) MuseColors.HeaderSubText else MuseColors.HeaderSubText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(
                    onClick = { showFontSettings = true },
                    shape = CircleShape,
                    color = MuseColors.SurfaceWhite,
                    border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                ) {
                    Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = "Aa",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontFamily = chatFontSettings.fontFamily
                            ),
                            color = MuseColors.TextPrimary
                        )
                    }
                }

                Surface(
                    onClick = { showVoiceSettings = true },
                    shape = CircleShape,
                    color = MuseColors.SurfaceWhite,
                    border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                ) {
                    Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "Pengaturan suara agen grup",
                            tint = MuseColors.TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Surface(
                    onClick = { showSpaceConfig = true },
                    shape = CircleShape,
                    color = MuseColors.SurfaceWhite,
                    border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                ) {
                    Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = "Pengaturan Cloudflare Space",
                            tint = MuseColors.TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                if (room.config.isConfigured) {
                    Surface(
                        onClick = { room.refreshNow() },
                        shape = CircleShape,
                        color = MuseColors.SurfaceWhite,
                        border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                    ) {
                        Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Muat ulang Space",
                                tint = MuseColors.TextPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                if (room.messages.isNotEmpty()) {
                    Surface(
                        onClick = { room.clearHistory() },
                        shape = CircleShape,
                        color = MuseColors.SurfaceWhite,
                        border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                    ) {
                        Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = "Bersihkan pesan room",
                                tint = MuseColors.StatusDanger,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        MandorSelector(room = room)

        // Main content: Setup card OR Live Space messages
        if (!room.config.isConfigured) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
            ) {
                EditorialCard(
                    shape = RoundedCornerShape(24.dp),
                    containerColor = MuseColors.SurfaceWhite,
                    borderColor = MuseColors.BorderSubtle,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Hubungkan Cloudflare Space",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MuseColors.TextPrimary
                        )
                        Text(
                            text = "Semua akun Muse bisa saling baca dan balas di 1 ruang grup bersama melalui Cloudflare Worker gratis (tanpa membebani RAM HP).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MuseColors.TextSecondary
                        )
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MuseColors.SurfaceSoft,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Langkah cepat:",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MuseColors.TextPrimary
                                )
                                Text(
                                    text = "1. Deploy folder cloudflare-space/ ke Cloudflare Workers (gratis).\n2. Masukkan URL Worker di pengaturan di bawah.\n3. Tekan tombol Undang untuk menyalin instruksi ke tiap akun Muse.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MuseColors.TextSecondary
                                )
                            }
                        }

                        Button(
                            onClick = { showSpaceConfig = true },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MuseColors.Accent,
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text("Isi Pengaturan Cloudflare", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(MuseColors.CanvasBg),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (room.isLoadingMessages && room.messages.isEmpty()) {
                    item(key = "loading_space") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.5.dp,
                                color = MuseColors.Accent
                            )
                        }
                    }
                } else if (room.messages.isEmpty()) {
                    item(key = "empty_space") {
                        EditorialCard(
                            shape = RoundedCornerShape(22.dp),
                            containerColor = MuseColors.SurfaceWhite,
                            borderColor = MuseColors.BorderSubtle,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Ruang Buruh Harian Lepas #${room.config.normalizedRoom} siap",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MuseColors.TextPrimary
                                )
                                Text(
                                    text = "Ketik @ di bawah untuk memilih satu atau beberapa akun Muse, lalu kirim pesan. Balasan masuk otomatis ke ruang ini.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MuseColors.TextSecondary
                                )
                                if (room.members.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        room.members.forEach { member ->
                                            Surface(
                                                onClick = {
                                                    if (member.hasSavedCookie) {
                                                        room.insertMention(member)
                                                    } else {
                                                        onOpenAccount(member.account)
                                                    }
                                                },
                                                shape = CircleShape,
                                                color = if (member.hasSavedCookie) MuseColors.AccentSoft else MuseColors.SurfaceSoft,
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (member.hasSavedCookie) MuseColors.AccentBorder else MuseColors.BorderSubtle
                                                )
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(start = 5.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    AccountAvatar(
                                                        account = member.account,
                                                        size = 22.dp,
                                                        showLiveDot = member.hasSavedCookie
                                                    )
                                                    Text(
                                                        text = if (member.hasSavedCookie) "@${member.mention}" else "${member.account.label} (Login)",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = if (member.hasSavedCookie) MuseColors.AccentText else MuseColors.TextSecondary,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    items(
                        room.messages,
                        key = { it.id },
                        contentType = { "space_message" }
                    ) { msg ->
                        SwipeableReplyMessageItem(
                            modifier = Modifier.animateItem(),
                            message = msg,
                            members = room.members,
                            fontSettings = chatFontSettings,
                            onSwipeReply = { swipedMsg ->
                                val matchedMember = room.startReplyTo(swipedMsg)
                                if (matchedMember != null) {
                                    onWakeAccount(matchedMember.account)
                                }
                                runCatching { composerFocusRequester.requestFocus() }
                                localError = null
                            },
                            onSwipeTagOnly = { swipedMsg ->
                                val matchedMember = room.tagMemberOnlyFromMessage(swipedMsg)
                                if (matchedMember != null) {
                                    onWakeAccount(matchedMember.account)
                                }
                                runCatching { composerFocusRequester.requestFocus() }
                                localError = null
                            },
                            onDeleteMessage = { targetMsg ->
                                room.deleteMessage(targetMsg)
                            },
                            onResendMessage = { targetMsg ->
                                room.resendMessageToAgents(targetMsg)
                            }
                        )
                    }
                }
            }
        }

        // @ Mention Autocomplete Popup (triggers automatically when typing "@")
        if (mentionSuggestions.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MuseColors.SurfaceWhite,
                border = BorderStroke(1.dp, MuseColors.AccentBorder),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .heightIn(max = 210.dp)
            ) {
                LazyColumn(contentPadding = PaddingValues(vertical = 6.dp)) {
                    items(mentionSuggestions, key = { "suggest_${it.account.id}" }) { member ->
                        val isWarm = member.account.id in warmAccountIds
                        val isSelected = member.account.id in room.selectedIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    room.insertMention(member)
                                    onWakeAccount(member.account)
                                    localError = null
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            AccountAvatar(account = member.account, size = 34.dp, showLiveDot = isWarm)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = member.account.label,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MuseColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "@${member.mention}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                    color = MuseColors.TextSecondary
                                )
                            }
                            if (isSelected) {
                                Surface(shape = CircleShape, color = MuseColors.AccentSoft) {
                                    Text(
                                        text = "Dipilih",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MuseColors.AccentText,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Bottom composer bar
        Surface(
            color = MuseColors.SurfaceWhite,
            border = BorderStroke(1.dp, MuseColors.BorderSubtle),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Swipe-to-reply active banner
                val replyTarget = room.replyingTo
                if (replyTarget != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MuseColors.SurfaceSoft,
                        border = BorderStroke(1.dp, MuseColors.AccentBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(30.dp)
                                    .clip(CircleShape)
                                    .background(MuseColors.Accent)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Text(
                                    text = "Membalas ${replyTarget.sender}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MuseColors.AccentText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = stripGroupPhotoData(replyTarget.text)
                                        .replace('\n', ' ').trim(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MuseColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                onClick = { room.clearReplyTarget() },
                                shape = CircleShape,
                                color = Color.Transparent
                            ) {
                                Box(
                                    modifier = Modifier.size(28.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Batalkan balasan",
                                        tint = MuseColors.TextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Selected Muse account chips (clearly show selected account names)
                if (selectedMembers.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Ke:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MuseColors.TextMuted
                        )
                        selectedMembers.forEach { member ->
                            SelectedRecipientChip(
                                member = member,
                                onRemove = { room.removeSelectedMember(member) }
                            )
                        }
                    }
                }

                val activeStatus = room.dispatchStatus
                if (!activeStatus.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MuseColors.AccentSoft,
                        border = BorderStroke(1.dp, MuseColors.AccentBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MuseColors.Accent
                            )
                            Text(
                                text = activeStatus,
                                style = MaterialTheme.typography.labelMedium,
                                color = MuseColors.AccentText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "Batal",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MuseColors.StatusDanger,
                                modifier = Modifier
                                    .clickable { room.cancelDispatch() }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                val shownError = localError ?: room.errorMessage
                if (!shownError.isNullOrBlank()) {
                    Text(
                        text = shownError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MuseColors.StatusDanger
                    )
                }

                val pendingPhoto = pendingPhotoDataUri
                val pendingFile = pendingAttachment
                if (pendingPhoto != null || pendingFile != null || isPreparingPhoto) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (pendingPhoto != null) {
                            val previewBitmap = remember(pendingPhoto) {
                                decodeGroupPhotoBitmap(pendingPhoto)
                            }
                            if (previewBitmap != null) {
                                Image(
                                    bitmap = previewBitmap.asImageBitmap(),
                                    contentDescription = "Pratinjau foto grup",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(54.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                )
                            }
                        }
                        if (pendingFile != null) {
                            val thumb = pendingVideoThumb
                            if (thumb != null) {
                                Box(contentAlignment = Alignment.Center) {
                                    Image(
                                        bitmap = thumb.asImageBitmap(),
                                        contentDescription = "Pratinjau video grup",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(54.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(54.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MuseColors.AccentSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Description,
                                        contentDescription = "Pratinjau file grup",
                                        tint = MuseColors.Accent,
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = when {
                                isPreparingPhoto -> "Menyiapkan lampiran..."
                                pendingFile != null ->
                                    "${pendingFile.name} (${formatGroupAttachmentSize(pendingFile.sizeBytes)}) siap dikirim. Tulis keterangan bila perlu, lalu ketuk kirim."
                                else ->
                                    "Foto siap dikirim. Tulis keterangan bila perlu, lalu ketuk kirim."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MuseColors.TextSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        if (pendingPhoto != null || pendingFile != null) {
                            Text(
                                text = "Batal",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MuseColors.StatusDanger,
                                modifier = Modifier
                                    .clickable {
                                        pendingPhotoDataUri = null
                                        pendingFile?.let { deleteGroupAttachment(context, it) }
                                        pendingAttachment = null
                                        pendingVideoThumb = null
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        onClick = {
                            if (room.activeMentionQuery() == null) {
                                val sep = if (room.draft.isEmpty() || room.draft.endsWith(" ")) "" else " "
                                room.draft = "${room.draft}$sep@"
                            }
                            localError = null
                        },
                        enabled = room.members.isNotEmpty(),
                        shape = CircleShape,
                        color = MuseColors.AccentSoft,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.AlternateEmail,
                                contentDescription = "Pilih akun Muse (@)",
                                tint = MuseColors.Accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            if (room.config.isConfigured) {
                                attachmentPickerLauncher.launch("*/*")
                            } else {
                                showSpaceConfig = true
                            }
                        },
                        enabled = !isPreparingPhoto && !room.isSending,
                        shape = CircleShape,
                        color = MuseColors.AccentSoft,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (isPreparingPhoto) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MuseColors.Accent
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.AttachFile,
                                    contentDescription = "Lampirkan foto, video, atau file ke grup",
                                    tint = MuseColors.Accent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = draftFieldValue,
                        onValueChange = { value ->
                            draftFieldValue = value
                            room.draft = value.text
                            localError = null
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = chatFontSettings.sizeSp.sp,
                            lineHeight = (chatFontSettings.sizeSp + 6).sp,
                            fontFamily = chatFontSettings.fontFamily
                        ),
                        placeholder = {
                            Text(
                                text = "Ketik @ untuk pilih akun, lalu pesan...",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = (chatFontSettings.sizeSp - 1).coerceAtLeast(12).sp,
                                    fontFamily = chatFontSettings.fontFamily
                                ),
                                color = MuseColors.TextMuted
                            )
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MuseColors.Accent,
                            unfocusedBorderColor = MuseColors.BorderStrong,
                            focusedContainerColor = MuseColors.SurfaceSoft,
                            unfocusedContainerColor = MuseColors.SurfaceSoft,
                            focusedTextColor = MuseColors.TextPrimary,
                            unfocusedTextColor = MuseColors.TextPrimary,
                            cursorColor = MuseColors.Accent
                        ),
                        maxLines = 4,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(composerFocusRequester)
                    )

                    Surface(
                        onClick = {
                            if (room.config.isConfigured) {
                                val sendError = room.send(pendingPhotoDataUri, pendingAttachment)
                                localError = sendError
                                if (sendError == null) {
                                    pendingPhotoDataUri = null
                                    pendingAttachment = null
                                    pendingVideoThumb = null
                                }
                                runCatching { composerFocusRequester.requestFocus() }
                            } else {
                                showSpaceConfig = true
                            }
                        },
                        enabled = (room.draft.isNotBlank() || pendingPhotoDataUri != null || pendingAttachment != null) &&
                            !room.isSending && !isPreparingPhoto,
                        shape = CircleShape,
                        color = if ((room.draft.isNotBlank() || pendingPhotoDataUri != null || pendingAttachment != null) &&
                            !room.isSending
                        ) MuseColors.Accent else MuseColors.SurfaceMuted,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (room.isSending) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = "Kirim pesan ke Space",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Bubble melayang pemindah akun: melayang di dalam aplikasi di atas
    // area chat grup, bisa digeser dan snap ke tepi terdekat.
    FloatingAccountBubble(
        accounts = accounts,
        activeAccountId = activeAccountId,
        warmAccountIds = warmAccountIds,
        containerWidthPx = constraints.maxWidth.toFloat(),
        containerHeightPx = constraints.maxHeight.toFloat(),
        onOpenAccount = onOpenAccount
    )
    }

    if (showFontSettings) {
        FontSettingsSheet(
            current = chatFontSettings,
            onDismiss = { showFontSettings = false },
            onSelect = { settings ->
                chatFontSettings = settings
                saveChatFontSettings(context, settings)
            }
        )
    }

    if (showVoiceSettings) {
        VoiceSettingsSheet(
            members = room.members,
            voiceFor = { member ->
                agentVoices[member.account.id]
                    ?: agentVoiceFor(context, member.account.id, member.account.label)
            },
            onDismiss = { showVoiceSettings = false },
            onSelect = { member, voiceName ->
                agentVoices = agentVoices + (member.account.id to voiceName)
                saveAgentVoice(context, member.account.id, voiceName)
            }
        )
    }

    if (showSpaceConfig) {
        SpaceConfigSheet(
            currentConfig = room.config,
            isTesting = room.isTestingConnection,
            statusMessage = room.connectionStatus,
            onDismiss = { showSpaceConfig = false },
            onSaveAndTest = { config ->
                room.updateConfig(config) { success, _ ->
                    if (success) showSpaceConfig = false
                }
            },
            onCreateNewPrivateRoom = {
                room.createNewPrivateRoom { success, _ ->
                    if (success) showSpaceConfig = false
                }
            }
        )
    }
}

/**
 * Bubble melayang di dalam aplikasi (bukan overlay sistem) untuk pindah
 * cepat ke chat akun Muse lain dari ruang grup. Bisa digeser ke mana pun
 * di area chat, snap ke tepi terdekat setelah drag, dan posisinya diingat
 * selama sesi. Area bawah (composer + tombol kirim) dijaga bebas: posisi
 * vertikal bubble dibatasi di atas composer.
 */
@Composable
private fun FloatingAccountBubble(
    accounts: List<MuseAccount>,
    activeAccountId: String?,
    warmAccountIds: Set<String>,
    containerWidthPx: Float,
    containerHeightPx: Float,
    onOpenAccount: (MuseAccount) -> Unit
) {
    if (accounts.isEmpty() || containerWidthPx <= 0f || containerHeightPx <= 0f) return

    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val bubbleSizePx = with(density) { 56.dp.toPx() }
    val edgeMarginPx = with(density) { 12.dp.toPx() }
    // Cadangan area bawah: composer + navigasi bawah, agar bubble tidak
    // menutupi tombol kirim secara permanen.
    val bottomReservePx = with(density) { 168.dp.toPx() }
    val topReservePx = with(density) { 108.dp.toPx() }
    val minX = edgeMarginPx
    val maxX = (containerWidthPx - bubbleSizePx - edgeMarginPx).coerceAtLeast(minX)
    val minY = topReservePx
    val maxY = (containerHeightPx - bubbleSizePx - bottomReservePx).coerceAtLeast(minY)

    var offsetX by rememberSaveable { mutableFloatStateOf(-1f) }
    var offsetY by rememberSaveable { mutableFloatStateOf(-1f) }
    var expanded by remember { mutableStateOf(false) }
    var snapJob by remember { mutableStateOf<Job?>(null) }

    // Posisi awal: tepi kanan, sekitar tengah area chat. Posisi tersimpan
    // selalu dijaga di dalam batas layar saat ini.
    val currentX = if (offsetX < 0f) maxX else offsetX.coerceIn(minX, maxX)
    val currentY = if (offsetY < 0f) {
        (minY + (maxY - minY) * 0.55f).coerceIn(minY, maxY)
    } else {
        offsetY.coerceIn(minY, maxY)
    }
    val activeAccount = accounts.firstOrNull { it.id == activeAccountId }
    // Penanda persetujuan menunggu: memakai hitungan approval per akun
    // yang sudah dideteksi aplikasi (pendingApprovalsCount). Ini hanya
    // penanda visual; pengguna tetap menyetujui sendiri di chat akun itu.
    val accountsWaitingApproval = accounts.count { it.pendingApprovalsCount > 0 }
    val sortedAccounts = accounts.sortedWith(
        compareByDescending<MuseAccount> { it.pendingApprovalsCount > 0 }
            .thenByDescending { it.pendingApprovalsCount }
    )

    if (expanded) {
        // Ketuk di luar panel untuk menutup pemilih akun.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable { expanded = false }
        )
        val panelWidthPx = with(density) { 248.dp.toPx() }
        val panelMaxHeightPx = with(density) { 340.dp.toPx() }
        val panelX = if (currentX + bubbleSizePx / 2f < containerWidthPx / 2f) {
            (currentX + bubbleSizePx + edgeMarginPx / 2f)
                .coerceAtMost((containerWidthPx - panelWidthPx - edgeMarginPx).coerceAtLeast(edgeMarginPx))
        } else {
            (currentX - panelWidthPx - edgeMarginPx / 2f).coerceAtLeast(edgeMarginPx)
        }
        val panelY = currentY.coerceIn(
            edgeMarginPx,
            (containerHeightPx - panelMaxHeightPx - bottomReservePx).coerceAtLeast(edgeMarginPx)
        )
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MuseColors.SurfaceWhite,
            border = BorderStroke(1.dp, MuseColors.BorderSubtle),
            shadowElevation = 10.dp,
            modifier = Modifier
                .offset { IntOffset(panelX.toInt(), panelY.toInt()) }
                .width(248.dp)
        ) {
            Column(modifier = Modifier.padding(vertical = 8.dp)) {
                Text(
                    text = "Pindah ke akun Muse",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MuseColors.TextPrimary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
                Column(
                    modifier = Modifier
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    sortedAccounts.forEach { account ->
                        val isActive = account.id == activeAccountId
                        val waitingApproval = account.pendingApprovalsCount > 0
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (waitingApproval) MuseColors.StatusDangerBg
                                    else Color.Transparent
                                )
                                .clickable {
                                    expanded = false
                                    onOpenAccount(account)
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            AccountAvatar(
                                account = account,
                                size = 38.dp,
                                showLiveDot = account.id in warmAccountIds
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = account.label,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = MuseColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = when {
                                        waitingApproval ->
                                            "Menunggu persetujuan (${account.pendingApprovalsCount})"
                                        isActive -> "Akun aktif terakhir"
                                        else -> "Ketuk untuk pindah"
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 11.sp,
                                        fontWeight = if (waitingApproval) {
                                            FontWeight.Bold
                                        } else {
                                            FontWeight.Normal
                                        }
                                    ),
                                    color = if (waitingApproval) {
                                        MuseColors.StatusDangerText
                                    } else {
                                        MuseColors.TextSecondary
                                    },
                                    maxLines = 1
                                )
                            }
                            if (waitingApproval) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(MuseColors.StatusDanger)
                                )
                            }
                            if (isActive) {
                                Surface(shape = CircleShape, color = MuseColors.Accent) {
                                    Box(
                                        modifier = Modifier.size(22.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "Akun aktif",
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    Surface(
        shape = CircleShape,
        color = MuseColors.Accent,
        border = BorderStroke(2.dp, MuseColors.SurfaceWhite),
        shadowElevation = 8.dp,
        modifier = Modifier
            .offset { IntOffset(currentX.toInt(), currentY.toInt()) }
            .size(56.dp)
            // Ketukan ditangani detector terpisah: detectDragGestures baru
            // aktif setelah gerakan melewati touch slop, jadi ketukan biasa
            // tidak pernah sampai ke onDragEnd dan panel tidak terbuka.
            // detectTapGestures batal sendiri bila jari bergerak jadi drag.
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        expanded = !expanded
                    }
                )
            }
            .pointerInput(minX, maxX, minY, maxY) {
                detectDragGestures(
                    onDragStart = {
                        snapJob?.cancel()
                        // Baca dari state langsung (bukan currentX/currentY
                        // hasil komposisi) agar tidak basi di pointerInput.
                        offsetX = if (offsetX < 0f) maxX else offsetX.coerceIn(minX, maxX)
                        offsetY = if (offsetY < 0f) {
                            (minY + (maxY - minY) * 0.55f).coerceIn(minY, maxY)
                        } else {
                            offsetY.coerceIn(minY, maxY)
                        }
                    },
                    onDragEnd = {
                        // Ketukan ditangani detectTapGestures terpisah di
                        // atas; drag yang sampai sini selalu berakhir snap
                        // ke tepi kiri/kanan terdekat.
                        val targetX = if (offsetX + bubbleSizePx / 2f < containerWidthPx / 2f) {
                            minX
                        } else {
                            maxX
                        }
                        val startX = offsetX
                        snapJob = scope.launch {
                            animate(
                                initialValue = startX,
                                targetValue = targetX,
                                animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f)
                            ) { value, _ -> offsetX = value }
                        }
                    },
                    onDragCancel = {
                        offsetX = offsetX.coerceIn(minX, maxX)
                        offsetY = offsetY.coerceIn(minY, maxY)
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        offsetX = (offsetX + dragAmount.x).coerceIn(minX, maxX)
                        offsetY = (offsetY + dragAmount.y).coerceIn(minY, maxY)
                    }
                )
            }
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (activeAccount != null) {
                AccountAvatar(account = activeAccount, size = 46.dp)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(MuseColors.SurfaceWhite),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.SwapHoriz,
                    contentDescription = "Pindah akun Muse",
                    tint = MuseColors.Accent,
                    modifier = Modifier.size(14.dp)
                )
            }
            if (accountsWaitingApproval > 0) {
                Surface(
                    shape = CircleShape,
                    color = MuseColors.StatusDanger,
                    border = BorderStroke(2.dp, MuseColors.SurfaceWhite),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(22.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (accountsWaitingApproval > 9) {
                                "9+"
                            } else {
                                accountsWaitingApproval.toString()
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SwipeableReplyMessageItem(
    modifier: Modifier = Modifier,
    message: SpaceMessage,
    members: List<RoomMember>,
    fontSettings: ChatFontSettings,
    onSwipeReply: (SpaceMessage) -> Unit,
    onSwipeTagOnly: (SpaceMessage) -> Unit,
    onDeleteMessage: (SpaceMessage) -> Unit,
    onResendMessage: (SpaceMessage) -> Unit
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val maxDragPx = with(density) { 78.dp.toPx() }
    val triggerPx = with(density) { 48.dp.toPx() }
    // Swipe offset as plain float state, read only in graphicsLayer below,
    // so swiping a message does not recompose the bubble every frame.
    var offsetX by remember(message.id) { mutableFloatStateOf(0f) }
    var settleJob by remember(message.id) { mutableStateOf<Job?>(null) }
    var hapticTriggered by remember(message.id) { mutableStateOf(false) }

    val showLeftIndicator by remember(message.id, triggerPx) {
        derivedStateOf { offsetX < -triggerPx * 0.05f }
    }
    val showRightIndicator by remember(message.id, triggerPx) {
        derivedStateOf { offsetX > triggerPx * 0.05f }
    }
    val leftReached by remember(message.id, triggerPx) {
        derivedStateOf { offsetX <= -triggerPx }
    }
    val rightReached by remember(message.id, triggerPx) {
        derivedStateOf { offsetX >= triggerPx }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(message.id) {
                detectHorizontalDragGestures(
                    onDragStart = { settleJob?.cancel() },
                    onDragEnd = {
                        val current = offsetX
                        hapticTriggered = false
                        when {
                            -current >= triggerPx -> onSwipeReply(message)
                            current >= triggerPx -> onSwipeTagOnly(message)
                        }
                        settleJob = scope.launch {
                            animate(
                                initialValue = current,
                                targetValue = 0f,
                                animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f)
                            ) { value, _ -> offsetX = value }
                        }
                    },
                    onDragCancel = {
                        val current = offsetX
                        hapticTriggered = false
                        settleJob = scope.launch {
                            animate(
                                initialValue = current,
                                targetValue = 0f,
                                animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f)
                            ) { value, _ -> offsetX = value }
                        }
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        val next = (offsetX + dragAmount).coerceIn(-maxDragPx, maxDragPx)
                        offsetX = next
                        val absNext = kotlin.math.abs(next)
                        if (!hapticTriggered && absNext >= triggerPx) {
                            hapticTriggered = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        } else if (hapticTriggered && absNext < triggerPx * 0.7f) {
                            hapticTriggered = false
                        }
                    }
                )
            }
    ) {
        // Right swipe indicator: tag name only (@)
        if (showRightIndicator) {
            Surface(
                shape = CircleShape,
                color = if (rightReached) MuseColors.Accent else MuseColors.AccentSoft,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 6.dp)
                    .size(34.dp)
                    .graphicsLayer {
                        alpha = (offsetX / triggerPx).coerceIn(0f, 1f)
                    }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.AlternateEmail,
                        contentDescription = "Tag nama akun",
                        tint = if (rightReached) Color.White else MuseColors.Accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Left swipe indicator: quote reply
        if (showLeftIndicator) {
            Surface(
                shape = CircleShape,
                color = if (leftReached) MuseColors.Accent else MuseColors.AccentSoft,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 6.dp)
                    .size(34.dp)
                    .graphicsLayer {
                        alpha = ((-offsetX) / triggerPx).coerceIn(0f, 1f)
                    }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Reply,
                        contentDescription = "Balas pesan ini",
                        tint = if (leftReached) Color.White else MuseColors.Accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = offsetX }
        ) {
            SpaceMessageBubble(
                message = message,
                members = members,
                fontSettings = fontSettings,
                onReplyClick = { onSwipeReply(message) },
                onDeleteClick = { onDeleteMessage(message) },
                onResendClick = if (message.role != "agent") ({ onResendMessage(message) }) else null
            )
        }
    }
}

@Composable
private fun SpaceMessageBubble(
    message: SpaceMessage,
    members: List<RoomMember>,
    fontSettings: ChatFontSettings,
    onReplyClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onResendClick: (() -> Unit)? = null
) {
    var menuExpanded by remember(message.id) { mutableStateOf(false) }
    val isUser = message.role != "agent"
    // Voice note agen: link audio disembunyikan, diganti pemutar di bubble.
    val voiceContent = remember(message.id, message.text, isUser) {
        val bubbleText = stripGroupAttachmentMarker(stripGroupPhotoData(message.text))
        if (isUser) {
            VoiceNoteContent(bubbleText, null)
        } else {
            parseVoiceNote(bubbleText)
        }
    }
    val attachmentRef = remember(message.id, message.text) {
        extractGroupAttachment(message.text)
    }
    val photoBitmap = remember(message.id, message.text) {
        extractGroupPhotoDataUri(message.text)?.let { decodeGroupPhotoBitmap(it) }
    }
    val matchedAccount = remember(members, message.sender) {
        members.firstOrNull {
            it.account.label.equals(message.sender, ignoreCase = true) ||
                it.mention.equals(message.sender, ignoreCase = true)
        }?.account
    }
    val timeText = remember(message.createdAt) {
        if (message.createdAt > 0L) {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.createdAt))
        } else {
            ""
        }
    }
    // Warna nama per agen, gaya grup chat: tiap pengirim punya warna sendiri.
    val senderNameColor = remember(message.sender) {
        val palette = listOf(
            Color(0xFF128C7E), Color(0xFF7C4DBE), Color(0xFFD35400),
            Color(0xFF2471A3), Color(0xFFB03A5B), Color(0xFF1E8449)
        )
        palette[kotlin.math.abs(message.sender.lowercase().hashCode()) % palette.size]
    }

    @Composable
    fun MenuButton(tint: Color) {
        Box {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .clickable { menuExpanded = true },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Aksi pesan",
                    tint = tint,
                    modifier = Modifier.size(15.dp)
                )
            }
            MessageActionDropdown(
                expanded = menuExpanded,
                onDismiss = { menuExpanded = false },
                onReply = {
                    menuExpanded = false
                    onReplyClick()
                },
                onResend = onResendClick?.let { resend ->
                    {
                        menuExpanded = false
                        resend()
                    }
                },
                onDelete = {
                    menuExpanded = false
                    onDeleteClick()
                }
            )
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val bubbleMaxWidth = maxWidth * 0.8f
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Bottom
        ) {
            if (!isUser) {
                if (matchedAccount != null) {
                    AccountAvatar(account = matchedAccount, size = 28.dp)
                } else {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(MuseColors.AccentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = message.sender.take(1).uppercase(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MuseColors.AccentText
                        )
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
            }
            Surface(
                shape = if (isUser) {
                    RoundedCornerShape(
                        topStart = 18.dp, topEnd = 4.dp,
                        bottomEnd = 18.dp, bottomStart = 18.dp
                    )
                } else {
                    RoundedCornerShape(
                        topStart = 4.dp, topEnd = 18.dp,
                        bottomEnd = 18.dp, bottomStart = 18.dp
                    )
                },
                color = if (isUser) MuseColors.AccentSoft else MuseColors.SurfaceWhite,
                shadowElevation = 1.dp,
                modifier = Modifier.widthIn(max = bubbleMaxWidth)
            ) {
                Column(
                    modifier = Modifier.padding(
                        start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = message.sender,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = ((fontSettings.sizeSp - 3).coerceAtLeast(11)).toFloat().sp,
                                lineHeight = (((fontSettings.sizeSp - 3).coerceAtLeast(11) + 3)).toFloat().sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = fontSettings.fontFamily
                            ),
                            color = if (isUser) MuseColors.AccentText else senderNameColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        MenuButton(tint = MuseColors.TextMuted)
                    }
                    if (photoBitmap != null) {
                        Image(
                            bitmap = photoBitmap.asImageBitmap(),
                            contentDescription = "Foto dari ${message.sender}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .widthIn(max = 230.dp)
                                .heightIn(max = 280.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .padding(end = 4.dp)
                        )
                    }
                    if (attachmentRef != null) {
                        GroupAttachmentCard(attachmentRef)
                    }
                    if (voiceContent.displayText.isNotBlank()) {
                        SelectionContainer {
                            Text(
                                text = voiceContent.displayText,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = fontSettings.sizeSp.toFloat().sp,
                                    lineHeight = (fontSettings.sizeSp + 6).toFloat().sp,
                                    fontFamily = fontSettings.fontFamily
                                ),
                                color = MuseColors.TextPrimary,
                                modifier = Modifier.padding(end = 4.dp)
                            )
                        }
                    }
                    if (voiceContent.audioUrl != null) {
                        VoiceNotePlayerView(
                            playerKey = "voice-${message.id}",
                            audioUrl = voiceContent.audioUrl,
                            sender = message.sender
                        )
                    }
                    if (timeText.isNotEmpty()) {
                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = MuseColors.TextMuted,
                            modifier = Modifier
                                .align(Alignment.End)
                                .padding(end = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

// --- Voice note di bubble pesan grup ---
// Link audio dari agen tidak ditampilkan mentah; bubble menampilkan pemutar
// gaya aplikasi pesan: tombol play/pause, waveform, durasi, avatar pengirim.

private data class VoiceNoteContent(
    val displayText: String,
    val audioUrl: String?
)

private val voiceAudioUrlRegex = Regex(
    """https?://[^\s<>"')\]]+?\.(?:wav|mp3|m4a|ogg)(?:\?[^\s<>"')\]]*)?""",
    RegexOption.IGNORE_CASE
)
private val voiceExpiryLineRegex = Regex(
    """(?im)^[^\n]*link voice[^\n]*berlaku sampai[^\n]*$"""
)

private fun parseVoiceNote(text: String): VoiceNoteContent {
    val match = voiceAudioUrlRegex.find(text) ?: return VoiceNoteContent(text, null)
    val audioUrl = match.value.trimEnd('.', ',', ';', ':', '!', '?')
    val cleaned = text
        .replace(voiceAudioUrlRegex, "")
        .replace(voiceExpiryLineRegex, "")
        .replace("```", "")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()
    return VoiceNoteContent(cleaned, audioUrl)
}

/**
 * Pemutar tunggal untuk semua voice note: hanya satu yang bunyi pada satu
 * waktu, memutar voice lain menghentikan yang sedang jalan.
 */
private object VoiceNotePlayer {
    var activeKey by mutableStateOf<String?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isLoading by mutableStateOf(false)
        private set
    var positionMs by mutableIntStateOf(0)
        private set
    var durationMs by mutableIntStateOf(0)
        private set
    var errorKey by mutableStateOf<String?>(null)
        private set

    private var player: MediaPlayer? = null

    fun toggle(key: String, url: String) {
        val current = player
        if (activeKey == key && current != null) {
            try {
                if (isPlaying) {
                    current.pause()
                    isPlaying = false
                    refreshPosition()
                } else if (!isLoading) {
                    current.start()
                    isPlaying = true
                }
            } catch (_: Exception) {
                fail(key)
            }
            return
        }
        startNew(key, url)
    }

    private fun startNew(key: String, url: String) {
        releasePlayer()
        errorKey = null
        activeKey = key
        isPlaying = false
        isLoading = true
        positionMs = 0
        durationMs = 0
        try {
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(url)
                setOnPreparedListener { prepared ->
                    if (activeKey != key) return@setOnPreparedListener
                    durationMs = prepared.duration.coerceAtLeast(0)
                    isLoading = false
                    try {
                        prepared.start()
                        this@VoiceNotePlayer.isPlaying = true
                    } catch (_: Exception) {
                        fail(key)
                    }
                }
                setOnCompletionListener {
                    if (activeKey != key) return@setOnCompletionListener
                    this@VoiceNotePlayer.isPlaying = false
                    positionMs = 0
                    try {
                        it.seekTo(0)
                    } catch (_: Exception) {
                        // Biarkan; ketuk play berikutnya memulai dari awal.
                    }
                }
                setOnErrorListener { _, _, _ ->
                    if (activeKey == key) fail(key)
                    true
                }
                prepareAsync()
            }
        } catch (_: Exception) {
            fail(key)
        }
    }

    private fun fail(key: String) {
        releasePlayer()
        if (activeKey == key) activeKey = null
        isPlaying = false
        isLoading = false
        positionMs = 0
        durationMs = 0
        errorKey = key
    }

    fun refreshPosition() {
        val current = player ?: return
        if (activeKey == null) return
        try {
            positionMs = current.currentPosition.coerceAtLeast(0)
            if (durationMs <= 0) durationMs = current.duration.coerceAtLeast(0)
        } catch (_: Exception) {
            // Player sedang dilepas; abaikan.
        }
    }

    /** Lepaskan player bila voice ini yang sedang aktif (komponen hilang). */
    fun stopIfActive(key: String) {
        if (activeKey != key) return
        releasePlayer()
        activeKey = null
        isPlaying = false
        isLoading = false
        positionMs = 0
        durationMs = 0
    }

    private fun releasePlayer() {
        try {
            player?.release()
        } catch (_: Exception) {
            // Sudah dilepas.
        }
        player = null
    }
}

/** Cache durasi voice agar tampil sebelum diputar dan tidak diambil berulang. */
private object VoiceNoteDurations {
    val cache = mutableStateMapOf<String, Int>()

    suspend fun load(url: String) {
        if (cache.containsKey(url)) return
        val duration = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(url, HashMap<String, String>())
                retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toIntOrNull() ?: 0
            } catch (_: Exception) {
                0
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                    // Sudah dilepas.
                }
            }
        }
        if (duration > 0) cache[url] = duration
    }
}

private fun formatVoiceTime(ms: Int): String {
    val totalSeconds = (ms.coerceAtLeast(0) + 500) / 1000
    return "%d:%02d".format(Locale.getDefault(), totalSeconds / 60, totalSeconds % 60)
}

@Composable
private fun VoiceNotePlayerView(
    playerKey: String,
    audioUrl: String,
    sender: String
) {
    val isActive = VoiceNotePlayer.activeKey == playerKey
    val isPlaying = isActive && VoiceNotePlayer.isPlaying
    val isLoading = isActive && VoiceNotePlayer.isLoading
    val hasError = VoiceNotePlayer.errorKey == playerKey
    val durationMs = if (isActive && VoiceNotePlayer.durationMs > 0) {
        VoiceNotePlayer.durationMs
    } else {
        VoiceNoteDurations.cache[audioUrl] ?: 0
    }
    val positionMs = if (isActive) VoiceNotePlayer.positionMs else 0

    LaunchedEffect(audioUrl) {
        VoiceNoteDurations.load(audioUrl)
    }
    val progress = if (durationMs > 0) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    // Ikuti posisi putar selama voice ini bunyi.
    LaunchedEffect(isActive, isPlaying) {
        while (isActive && isPlaying) {
            VoiceNotePlayer.refreshPosition()
            delay(200)
        }
    }
    DisposableEffect(playerKey) {
        onDispose { VoiceNotePlayer.stopIfActive(playerKey) }
    }

    // Tinggi batang waveform tetap per URL agar tidak berubah-ubah saat recompose.
    val barHeights = remember(audioUrl) {
        var seed = audioUrl.hashCode()
        List(28) {
            seed = seed * 1103515245 + 12345
            6 + ((seed ushr 16) and 0x7fff) % 17
        }
    }

    Column(
        modifier = Modifier
            .widthIn(min = 220.dp, max = 300.dp)
            .padding(top = 4.dp, end = 4.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MuseColors.Accent)
                    .clickable { VoiceNotePlayer.toggle(playerKey, audioUrl) },
                contentAlignment = Alignment.Center
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        color = MuseColors.InkOnAccent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    Icon(
                        imageVector = if (isPlaying) {
                            Icons.Rounded.Pause
                        } else {
                            Icons.Rounded.PlayArrow
                        },
                        contentDescription = if (isPlaying) {
                            "Jeda voice note"
                        } else {
                            "Putar voice note"
                        },
                        tint = MuseColors.InkOnAccent,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.height(24.dp)
                ) {
                    barHeights.forEachIndexed { index, barHeight ->
                        val played = (index + 1).toFloat() / barHeights.size <= progress
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(barHeight.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(
                                    if (played) MuseColors.Accent else MuseColors.BorderStrong
                                )
                        )
                    }
                }
                Text(
                    text = when {
                        hasError -> "Gagal memuat voice, ketuk untuk coba lagi"
                        isLoading -> "Memuat voice..."
                        durationMs > 0 -> "${formatVoiceTime(positionMs)} / " +
                            formatVoiceTime(durationMs)
                        else -> "0:00"
                    },
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                    color = if (hasError) MuseColors.StatusDanger else MuseColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(contentAlignment = Alignment.BottomEnd) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MuseColors.AccentSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = sender.take(1).uppercase(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MuseColors.AccentText
                    )
                }
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(MuseColors.Accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = null,
                        tint = MuseColors.InkOnAccent,
                        modifier = Modifier.size(10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageActionDropdown(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onReply: () -> Unit,
    onResend: (() -> Unit)? = null,
    onDelete: () -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = MuseColors.SurfaceWhite
    ) {
        DropdownMenuItem(
            text = { Text("Balas", color = MuseColors.TextPrimary) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Reply,
                    contentDescription = null,
                    tint = MuseColors.Accent,
                    modifier = Modifier.size(18.dp)
                )
            },
            onClick = onReply
        )
        if (onResend != null) {
            DropdownMenuItem(
                text = { Text("Kirim ulang ke Muse", color = MuseColors.TextPrimary) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Replay,
                        contentDescription = null,
                        tint = MuseColors.Accent,
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = onResend
            )
        }
        DropdownMenuItem(
            text = { Text("Hapus", color = MuseColors.StatusDanger) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = MuseColors.StatusDanger,
                    modifier = Modifier.size(18.dp)
                )
            },
            onClick = onDelete
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpaceConfigSheet(
    currentConfig: SpaceConfig,
    isTesting: Boolean,
    statusMessage: String?,
    onDismiss: () -> Unit,
    onSaveAndTest: (SpaceConfig) -> Unit,
    onCreateNewPrivateRoom: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var url by remember(currentConfig) { mutableStateOf(currentConfig.baseUrl) }
    var roomName by remember(currentConfig) { mutableStateOf(currentConfig.roomName) }
    var token by remember(currentConfig) { mutableStateOf(currentConfig.token) }
    var displayName by remember(currentConfig) { mutableStateOf(currentConfig.displayName) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MuseColors.SurfaceWhite,
        contentColor = MuseColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Pengaturan Cloudflare Space",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MuseColors.TextPrimary
                )
                Text(
                    text = "Tiap perangkat otomatis mendapat ruang privat sendiri. Ubah hanya jika ingin gabung room lain atau pakai server pribadi.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            }

            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                singleLine = true,
                label = { Text("URL Cloudflare Worker") },
                placeholder = { Text("https://muse-space.nama.workers.dev", color = MuseColors.TextMuted) },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = roomName,
                    onValueChange = { if (it.length <= 32) roomName = it },
                    singleLine = true,
                    label = { Text("Room") },
                    placeholder = { Text("main") },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { if (it.length <= 24) displayName = it },
                    singleLine = true,
                    label = { Text("Nama Anda") },
                    placeholder = { Text("Anda") },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f)
                )
            }

            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                singleLine = true,
                label = { Text("Token Rahasia (opsional)") },
                placeholder = { Text("Sesuai SPACE_TOKEN di Worker", color = MuseColors.TextMuted) },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )

            if (!statusMessage.isNullOrBlank()) {
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    onClick = { if (!isTesting) onCreateNewPrivateRoom() },
                    shape = CircleShape,
                    color = MuseColors.SurfaceSoft,
                    border = BorderStroke(1.dp, MuseColors.BorderSubtle),
                    modifier = Modifier.height(48.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Room Baru",
                            style = MaterialTheme.typography.labelLarge,
                            color = MuseColors.TextPrimary
                        )
                    }
                }
                Button(
                    onClick = {
                        onSaveAndTest(
                            SpaceConfig(
                                baseUrl = url,
                                roomName = roomName,
                                token = token,
                                displayName = displayName
                            )
                        )
                    },
                    enabled = !isTesting && url.trim().startsWith("https://"),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MuseColors.Accent,
                        contentColor = Color.White
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text(
                        text = if (isTesting) "Menguji Koneksi..." else "Simpan & Uji",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpaceAgentGuideSheet(
    room: GroupRoom,
    onDismiss: () -> Unit,
    onCopyPrompt: (RoomMember) -> Unit,
    onCopyAndOpen: (RoomMember) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MuseColors.SurfaceWhite,
        contentColor = MuseColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Undang Akun Muse ke Space",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MuseColors.TextPrimary
                )
                Text(
                    text = "Salin instruksi lalu tempel sekali ke chat akun muse.ai agar agent mulai membaca & membalas di #${room.config.normalizedRoom}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            }

            if (room.members.isEmpty()) {
                Text(
                    text = "Belum ada akun Muse. Tambahkan akun dari tab Akun terlebih dahulu.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(room.members, key = { it.account.id }) { member ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MuseColors.SurfaceSoft,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                AccountAvatar(account = member.account, size = 36.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = member.account.label,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = MuseColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "@${member.mention}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MuseColors.TextSecondary
                                    )
                                }
                                Surface(
                                    onClick = { onCopyPrompt(member) },
                                    shape = CircleShape,
                                    color = MuseColors.SurfaceWhite,
                                    border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                                ) {
                                    Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.ContentCopy,
                                            contentDescription = "Salin instruksi ${member.account.label}",
                                            tint = MuseColors.TextPrimary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Surface(
                                    onClick = { onCopyAndOpen(member) },
                                    shape = CircleShape,
                                    color = MuseColors.Accent
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "Buka",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.White
                                        )
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedRecipientChip(
    member: RoomMember,
    onRemove: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = MuseColors.AccentSoft,
        border = BorderStroke(1.dp, MuseColors.AccentBorder)
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onRemove)
                .padding(start = 5.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            AccountAvatar(account = member.account, size = 20.dp)
            Text(
                text = member.account.label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = MuseColors.AccentText,
                maxLines = 1
            )
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Hapus ${member.account.label}",
                tint = MuseColors.AccentText,
                modifier = Modifier.size(13.dp)
            )
        }
    }
}

@Composable
private fun MandorSelector(room: GroupRoom) {
    if (room.members.isEmpty()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MuseColors.CanvasBg)
            .padding(horizontal = 14.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Mandor:",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = MuseColors.AccentText,
            maxLines = 1
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            room.members.forEach { member ->
                Surface(
                    onClick = { room.toggleMandor(member) },
                    shape = CircleShape,
                    color = if (member.isMandor) MuseColors.Accent else MuseColors.SurfaceWhite,
                    border = BorderStroke(
                        1.dp,
                        if (member.isMandor) MuseColors.Accent else MuseColors.BorderSubtle
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(start = 4.dp, end = 9.dp, top = 3.dp, bottom = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        AccountAvatar(account = member.account, size = 18.dp, showLiveDot = member.hasSavedCookie)
                        Text(
                            text = if (member.isMandor) "\u2713 ${member.account.label}" else member.account.label,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (member.isMandor) Color.White else MuseColors.TextPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}


// --- Pengaturan font chat grup (ukuran + gaya), tersimpan persisten ---

internal data class ChatFontSettings(
    val sizeSp: Int = 16,
    val familyName: String = "SansSerif"
) {
    val fontFamily: FontFamily
        get() = when (familyName) {
            "Serif" -> FontFamily.Serif
            "Monospace" -> FontFamily.Monospace
            "Cursive" -> FontFamily.Cursive
            else -> FontFamily.SansSerif
        }
}

private const val CHAT_FONT_PREFS = "chat_font_settings"
private const val KEY_FONT_SIZE = "font_size_sp"
private const val KEY_FONT_FAMILY = "font_family"

private fun loadChatFontSettings(context: Context): ChatFontSettings {
    val prefs = context.getSharedPreferences(CHAT_FONT_PREFS, Context.MODE_PRIVATE)
    return ChatFontSettings(
        sizeSp = prefs.getInt(KEY_FONT_SIZE, 16),
        familyName = prefs.getString(KEY_FONT_FAMILY, "SansSerif") ?: "SansSerif"
    )
}

private fun saveChatFontSettings(context: Context, settings: ChatFontSettings) {
    context.getSharedPreferences(CHAT_FONT_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putInt(KEY_FONT_SIZE, settings.sizeSp)
        .putString(KEY_FONT_FAMILY, settings.familyName)
        .apply()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FontSettingsSheet(
    current: ChatFontSettings,
    onDismiss: () -> Unit,
    onSelect: (ChatFontSettings) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sizeOptions = listOf(
        14 to "Kecil",
        16 to "Sedang",
        18 to "Besar",
        20 to "Sangat besar"
    )
    val familyOptions = listOf(
        "SansSerif" to "Sans (biasa)",
        "Serif" to "Serif (klasik)",
        "Monospace" to "Monospace (mesin ketik)",
        "Cursive" to "Cursive (tulisan tangan)"
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MuseColors.SurfaceWhite
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Pengaturan Font Chat",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = MuseColors.TextPrimary
            )

            Text(
                text = "Ukuran font",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = MuseColors.TextSecondary
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                sizeOptions.forEach { (size, label) ->
                    val selected = current.sizeSp == size
                    Surface(
                        onClick = { onSelect(current.copy(sizeSp = size)) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) MuseColors.AccentSoft else MuseColors.SurfaceSoft,
                        border = BorderStroke(
                            1.dp,
                            if (selected) MuseColors.Accent else MuseColors.BorderSubtle
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Aa",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = size.sp,
                                    fontFamily = current.fontFamily
                                ),
                                color = MuseColors.TextPrimary
                            )
                            Text(
                                text = "$label ${size}sp",
                                style = MaterialTheme.typography.labelMedium,
                                color = MuseColors.TextSecondary
                            )
                        }
                    }
                }
            }

            Text(
                text = "Gaya font",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = MuseColors.TextSecondary
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                familyOptions.forEach { (familyName, label) ->
                    val selected = current.familyName == familyName
                    val family = ChatFontSettings(familyName = familyName).fontFamily
                    Surface(
                        onClick = { onSelect(current.copy(familyName = familyName)) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) MuseColors.AccentSoft else MuseColors.SurfaceSoft,
                        border = BorderStroke(
                            1.dp,
                            if (selected) MuseColors.Accent else MuseColors.BorderSubtle
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MuseColors.TextSecondary
                            )
                            Text(
                                text = "Halo bre, ini contoh tulisan di grup.",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = current.sizeSp.sp,
                                    lineHeight = (current.sizeSp + 6).sp,
                                    fontFamily = family
                                ),
                                color = MuseColors.TextPrimary
                            )
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MuseColors.AccentSoft,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Pratinjau",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = (current.sizeSp - 3).coerceAtLeast(11).sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = current.fontFamily
                        ),
                        color = MuseColors.AccentText
                    )
                    Text(
                        text = "Pesan di ruang Buruh Harian Lepas akan tampil seperti ini.",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = current.sizeSp.sp,
                            lineHeight = (current.sizeSp + 6).sp,
                            fontFamily = current.fontFamily
                        ),
                        color = MuseColors.TextPrimary
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

// --- Pengaturan suara voice over per agen khusus chat grup ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceSettingsSheet(
    members: List<RoomMember>,
    voiceFor: (RoomMember) -> String,
    onDismiss: () -> Unit,
    onSelect: (RoomMember, String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MuseColors.SurfaceWhite
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Pengaturan Suara Agen Grup",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = MuseColors.TextPrimary
            )
            Text(
                text = "Pilih suara voice over tiap agen khusus buat chat di grup ini. Pilihan langsung tersimpan dan dipakai agen itu setiap balas di grup.",
                style = MaterialTheme.typography.bodySmall,
                color = MuseColors.TextSecondary
            )

            if (members.isEmpty()) {
                Text(
                    text = "Belum ada profil agen. Tambahkan profil dulu di tab Akun.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MuseColors.TextSecondary
                )
            }

            members.forEach { member ->
                val selectedVoice = voiceFor(member)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = null,
                            tint = MuseColors.Accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "${member.account.label} (@${member.mention})",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = MuseColors.TextPrimary
                        )
                        Text(
                            text = "• $selectedVoice",
                            style = MaterialTheme.typography.labelMedium,
                            color = MuseColors.TextSecondary
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AGENT_VOICE_OPTIONS.forEach { option ->
                            val selected = selectedVoice == option.name
                            Surface(
                                onClick = { onSelect(member, option.name) },
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) MuseColors.AccentSoft else MuseColors.SurfaceSoft,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) MuseColors.Accent else MuseColors.BorderSubtle
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(1.dp)
                                ) {
                                    Text(
                                        text = option.name,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = MuseColors.TextPrimary
                                    )
                                    Text(
                                        text = option.character,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MuseColors.TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

// --- Foto grup: kompres kecil agar muat batas pesan teks Worker ---

private fun decodeGroupPhotoBitmap(dataUri: String): Bitmap? = runCatching {
    val base64 = dataUri.substringAfter("base64,", "")
    if (base64.isBlank()) return null
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrNull()

/**
 * Baca foto galeri, betulkan orientasi EXIF, lalu kompres JPEG bertahap
 * sampai base64 <= 14.000 karakter (batas pesan Worker 20.000 karakter,
 * sisa untuk caption/mention). Mengembalikan data URI atau null.
 */
private fun prepareGroupPhotoDataUri(context: Context, uri: Uri): String? {
    return runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 512 &&
            bounds.outHeight / (sample * 2) >= 512
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        var bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null

        val orientation = resolver.openInputStream(uri)?.use { input ->
            runCatching {
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees != 0f) {
            val matrix = Matrix().apply { postRotate(degrees) }
            bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }

        var maxDim = 512
        while (maxDim >= 160) {
            val scale = maxDim.toFloat() / maxOf(bitmap.width, bitmap.height)
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                bitmap
            }
            for (quality in intArrayOf(70, 55, 42, 32, 24)) {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                val base64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                if (base64.length <= 14_000) {
                    return "data:image/jpeg;base64,$base64"
                }
            }
            maxDim = (maxDim * 0.75f).toInt()
        }
        null
    }.getOrNull()
}

// --- Lampiran video/file di bubble grup ---

/** Thumbnail frame pertama video lokal, atau null bila tidak terbaca. */
private fun videoThumbnailBitmap(path: String): Bitmap? = runCatching {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(path)
        retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } finally {
        runCatching { retriever.release() }
    }
}.getOrNull()

/**
 * Kartu video/file di bubble grup. Berkas aslinya hanya ada di HP
 * pengirim (tidak lewat Worker), jadi video bisa diputar dan file bisa
 * dibuka selama salinan lokalnya masih ada; bila sudah tidak ada,
 * kartu menampilkan nama/ukuran saja.
 */
@Composable
private fun GroupAttachmentCard(ref: GroupAttachmentRef) {
    val context = LocalContext.current
    val localFile = remember(ref.id) { groupAttachmentFile(context, ref) }
    val exists = remember(ref.id) { localFile.isFile && localFile.length() > 0L }
    var playing by remember(ref.id) { mutableStateOf(false) }
    val thumb = remember(ref.id) {
        if (ref.isVideo && exists) videoThumbnailBitmap(localFile.absolutePath) else null
    }
    Column(
        modifier = Modifier
            .widthIn(max = 230.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MuseColors.SurfaceSoft)
            .padding(end = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (ref.isVideo && exists && playing) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        setVideoPath(localFile.absolutePath)
                        setOnCompletionListener { playing = false }
                        setOnErrorListener { _, _, _ ->
                            playing = false
                            true
                        }
                        start()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 140.dp, max = 280.dp)
                    .clip(RoundedCornerShape(12.dp))
            )
        } else if (ref.isVideo && thumb != null) {
            Box(
                modifier = Modifier.clickable { playing = true },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = "Video ${ref.name}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .widthIn(max = 230.dp)
                        .heightIn(max = 280.dp)
                        .clip(RoundedCornerShape(12.dp))
                )
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Putar video",
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = exists && !ref.isVideo) {
                    runCatching {
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            localFile
                        )
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, ref.mime)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(intent)
                    }.onFailure {
                        Toast.makeText(
                            context,
                            "Tidak ada aplikasi untuk membuka file ini.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (ref.isVideo) {
                    Icons.Rounded.PlayArrow
                } else {
                    Icons.Rounded.Description
                },
                contentDescription = null,
                tint = MuseColors.Accent,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = ref.name,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = MuseColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (exists) {
                        formatGroupAttachmentSize(ref.sizeBytes)
                    } else {
                        "${formatGroupAttachmentSize(ref.sizeBytes)} - berkas hanya ada di HP pengirim"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MuseColors.TextMuted
                )
            }
        }
    }
}
