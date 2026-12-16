package com.museai.container.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.museai.container.agentSkillsFilledAt
import com.museai.container.agentSkillsFor
import com.museai.container.saveAgentSkills
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Menu Skill Agen di Pengaturan: kartu per profil berisi daftar skill agen
 * itu. Jalur utamanya agen mengisi sendiri lewat tombol "Minta agen isi"
 * (atau "Minta semua agen isi"); aplikasi mengirim prompt ke akun agen dan
 * menyimpan balasannya otomatis. Pengguna tetap bisa menambah/mengubah/
 * menghapus manual bila mau.
 */
internal fun LazyListScope.agentSkillsItems(
    accounts: List<MuseAccount>,
    cookieAccountIds: Set<String>,
    skillRequestStatusByAccount: Map<String, String>,
    skillRequestingAccountIds: Set<String>,
    onRequestAgentSkills: (MuseAccount) -> Unit,
    onRequestAllAgentSkills: () -> Unit,
    onOpenAccount: (MuseAccount) -> Unit
) {
    item(key = "agent_skills_header", contentType = "agent_skills_header") {
        Box(modifier = Modifier.padding(horizontal = 18.dp)) {
            EditorialCard(
                shape = RoundedCornerShape(24.dp),
                containerColor = MuseColors.SurfaceWhite,
                borderColor = MuseColors.BorderSubtle
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MuseColors.AccentSoft,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Bolt,
                                    contentDescription = null,
                                    tint = MuseColors.AccentText,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Skill Agen",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MuseColors.TextPrimary
                            )
                            Text(
                                text = "Tiap agen mengisi daftar skill-nya sendiri. Ketuk \"Minta agen isi\", " +
                                    "aplikasi bertanya ke akun agen itu dan menyimpan jawabannya otomatis di sini.",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = MuseColors.TextSecondary
                            )
                        }
                    }

                    val anyRequesting = skillRequestingAccountIds.isNotEmpty()
                    Surface(
                        onClick = onRequestAllAgentSkills,
                        enabled = !anyRequesting && accounts.isNotEmpty(),
                        shape = CircleShape,
                        color = if (!anyRequesting && accounts.isNotEmpty()) {
                            MuseColors.Accent
                        } else {
                            MuseColors.SurfaceSoft
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .height(44.dp)
                                .padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (anyRequesting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = MuseColors.AccentText,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                            Text(
                                text = if (anyRequesting) {
                                    "  Agen sedang mengisi..."
                                } else {
                                    "  Minta semua agen isi"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = if (!anyRequesting && accounts.isNotEmpty()) {
                                    Color.White
                                } else {
                                    MuseColors.TextMuted
                                },
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }

    if (accounts.isEmpty()) {
        item(key = "agent_skills_empty", contentType = "agent_skills_empty") {
            Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                Text(
                    text = "Belum ada profil agen. Tambah profil dulu di tab Akun.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }
    }

    accounts.forEach { account ->
        item(key = "agent_skills_${account.id}", contentType = "agent_skills_card") {
            Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                AgentSkillsCard(
                    account = account,
                    hasSavedCookie = account.id in cookieAccountIds,
                    requestStatus = skillRequestStatusByAccount[account.id],
                    isRequesting = account.id in skillRequestingAccountIds,
                    onRequestAgentSkills = { onRequestAgentSkills(account) },
                    onOpenAccount = { onOpenAccount(account) }
                )
            }
        }
    }
}

@Composable
private fun AgentSkillsCard(
    account: MuseAccount,
    hasSavedCookie: Boolean,
    requestStatus: String?,
    isRequesting: Boolean,
    onRequestAgentSkills: () -> Unit,
    onOpenAccount: () -> Unit
) {
    val context = LocalContext.current
    // Dibaca ulang tiap recomposition (status permintaan berubah saat agen
    // selesai) agar daftar yang baru disimpan agen langsung tampil.
    var manualEditEpoch by remember(account.id) { mutableIntStateOf(0) }
    val skills = remember(account.id, manualEditEpoch, requestStatus, isRequesting) {
        agentSkillsFor(context, account.id)
    }
    val filledAt = remember(account.id, manualEditEpoch, requestStatus, isRequesting) {
        agentSkillsFilledAt(context, account.id)
    }

    var editingSkillIndex by remember(account.id) { mutableStateOf<Int?>(null) }
    var showAddSkill by remember(account.id) { mutableStateOf(false) }
    var deletingSkillIndex by remember(account.id) { mutableStateOf<Int?>(null) }

    EditorialCard(
        shape = RoundedCornerShape(24.dp),
        containerColor = MuseColors.SurfaceWhite,
        borderColor = MuseColors.BorderSubtle
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = account.accentColor,
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = account.initials,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = Color.White
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = account.label,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = MuseColors.TextPrimary
                    )
                    Text(
                        text = when {
                            skills.isNotEmpty() && filledAt > 0L ->
                                "${skills.size} skill tercatat • diisi ${formatFilledAt(filledAt)}"
                            skills.isNotEmpty() -> "${skills.size} skill tercatat"
                            else -> "Skill belum diisi"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MuseColors.TextSecondary
                    )
                }
            }

            if (!hasSavedCookie) {
                Text(
                    text = "${account.label} belum login di muse.ai. Login dulu lewat tab Akun, " +
                        "baru ia bisa mengisi daftar skill-nya.",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MuseColors.StatusDangerText
                )
            }

            if (skills.isEmpty()) {
                Text(
                    text = "Belum ada daftar skill. Ketuk \"Minta agen isi\" dan ${account.label} " +
                        "akan menyebutkan skill-nya sendiri.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    skills.forEachIndexed { index, skill ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = MuseColors.Accent,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = skill,
                                style = MaterialTheme.typography.bodySmall,
                                color = MuseColors.TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { editingSkillIndex = index },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = "Ubah skill",
                                    tint = MuseColors.TextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            IconButton(
                                onClick = { deletingSkillIndex = index },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Hapus skill",
                                    tint = MuseColors.TextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        if (index < skills.lastIndex) {
                            HorizontalDivider(color = MuseColors.BorderSubtle)
                        }
                    }
                }
            }

            if (requestStatus != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MuseColors.SurfaceSoft,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        if (isRequesting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                color = MuseColors.AccentText,
                                strokeWidth = 2.dp
                            )
                        }
                        Text(
                            text = requestStatus,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = MuseColors.TextSecondary
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = onRequestAgentSkills,
                    enabled = !isRequesting,
                    shape = CircleShape,
                    color = if (!isRequesting) MuseColors.Accent else MuseColors.SurfaceSoft,
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier
                            .height(40.dp)
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isRequesting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                color = MuseColors.AccentText,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            text = if (isRequesting) "  Menunggu ${account.label}..." else "  Minta agen isi",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = if (!isRequesting) Color.White else MuseColors.TextMuted,
                            maxLines = 1
                        )
                    }
                }

                Surface(
                    onClick = { showAddSkill = true },
                    shape = CircleShape,
                    color = MuseColors.SurfaceSoft,
                    border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .height(40.dp)
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = MuseColors.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = " Tambah",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = MuseColors.TextPrimary,
                            maxLines = 1
                        )
                    }
                }

                Surface(
                    onClick = onOpenAccount,
                    shape = CircleShape,
                    color = MuseColors.SurfaceSoft,
                    border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .height(40.dp)
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChatBubbleOutline,
                            contentDescription = "Buka chat ${account.label}",
                            tint = MuseColors.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }

    if (showAddSkill) {
        SkillEditDialog(
            title = "Tambah skill ${account.label}",
            initialText = "",
            confirmLabel = "Tambah",
            onDismiss = { showAddSkill = false },
            onConfirm = { text ->
                saveAgentSkills(context, account.id, skills + text)
                manualEditEpoch++
                showAddSkill = false
            }
        )
    }

    editingSkillIndex?.let { index ->
        val current = skills.getOrNull(index)
        if (current != null) {
            SkillEditDialog(
                title = "Ubah skill ${account.label}",
                initialText = current,
                confirmLabel = "Simpan",
                onDismiss = { editingSkillIndex = null },
                onConfirm = { text ->
                    saveAgentSkills(
                        context,
                        account.id,
                        skills.mapIndexed { i, item -> if (i == index) text else item }
                    )
                    manualEditEpoch++
                    editingSkillIndex = null
                }
            )
        }
    }

    deletingSkillIndex?.let { index ->
        val current = skills.getOrNull(index)
        if (current != null) {
            AlertDialog(
                onDismissRequest = { deletingSkillIndex = null },
                title = { Text("Hapus skill?") },
                text = { Text("\"$current\" akan dihapus dari daftar skill ${account.label}.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            saveAgentSkills(
                                context,
                                account.id,
                                skills.filterIndexed { i, _ -> i != index }
                            )
                            manualEditEpoch++
                            deletingSkillIndex = null
                        }
                    ) {
                        Text("Hapus", color = MuseColors.StatusDangerText)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deletingSkillIndex = null }) {
                        Text("Batal")
                    }
                }
            )
        }
    }
}

@Composable
private fun SkillEditDialog(
    title: String,
    initialText: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember(initialText) { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Nama skill dan keterangan singkat") },
                singleLine = false,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text.trim()) },
                enabled = text.isNotBlank()
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal")
            }
        }
    )
}

private fun formatFilledAt(epochMs: Long): String =
    SimpleDateFormat("d MMM yyyy HH.mm", Locale("id", "ID")).format(Date(epochMs))
