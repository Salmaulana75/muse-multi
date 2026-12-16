package com.museai.container.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.museai.container.agentSkillsFor
import com.museai.container.saveAgentSkills

/**
 * Bagian "Skill Agen" di Pengaturan: daftar skill tiap profil Muse.
 *
 * Daftar ini catatan lokal pengguna (tambah/ubah/hapus sendiri, tersimpan
 * persisten) karena aplikasi tidak bisa membaca skill akun Muse secara
 * otomatis. Tombol "Tanya skill-nya" membuka chat akun itu agar pengguna
 * bertanya langsung ke agennya; tidak ada dispatch diam-diam.
 */
fun LazyListScope.agentSkillsItems(
    accounts: List<MuseAccount>,
    onOpenAccount: (MuseAccount) -> Unit
) {
    item(key = "agent_skills_header", contentType = "agent_skills_header") {
        Box(modifier = Modifier.padding(horizontal = 18.dp)) {
            EditorialCard(
                shape = RoundedCornerShape(24.dp),
                containerColor = MuseColors.SurfaceWhite,
                borderColor = MuseColors.BorderSubtle
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MuseColors.AccentSoft,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Extension,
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
                            text = "Daftar skill tiap agen Muse. Aplikasi tidak bisa membaca " +
                                "skill akun Muse secara otomatis, jadi daftar ini catatan " +
                                "kamu sendiri: tambah, ubah, atau hapus per profil. " +
                                "Ketuk \"Tanya skill-nya\" untuk bertanya langsung ke agennya, " +
                                "atau panggil @namanya di grup.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MuseColors.TextSecondary
                        )
                    }
                }
            }
        }
    }

    if (accounts.isEmpty()) {
        item(key = "agent_skills_empty", contentType = "agent_skills_empty") {
            Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                EditorialCard(
                    shape = RoundedCornerShape(24.dp),
                    containerColor = MuseColors.SurfaceWhite,
                    borderColor = MuseColors.BorderSubtle
                ) {
                    Text(
                        text = "Belum ada profil akun. Tambahkan akun dulu untuk mencatat skill agennya.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MuseColors.TextSecondary,
                        modifier = Modifier.padding(18.dp)
                    )
                }
            }
        }
    }

    items(
        items = accounts,
        key = { account -> "agent_skills_${account.id}" },
        contentType = { "agent_skills_account" }
    ) { account ->
        Box(modifier = Modifier.padding(horizontal = 18.dp)) {
            AgentSkillsCard(account = account, onOpenAccount = onOpenAccount)
        }
    }
}

@Composable
private fun AgentSkillsCard(
    account: MuseAccount,
    onOpenAccount: (MuseAccount) -> Unit
) {
    val context = LocalContext.current
    var skills by remember(account.id, account.label) {
        mutableStateOf(agentSkillsFor(context, account.id, account.label))
    }
    // null = dialog tertutup; -1 = tambah baru; >= 0 = ubah skill pada indeks itu.
    var editingIndex by remember(account.id) { mutableStateOf<Int?>(null) }
    var draft by remember(account.id) { mutableStateOf("") }
    var deletingSkill by remember(account.id) { mutableStateOf<String?>(null) }

    fun persist(updated: List<String>) {
        skills = updated
        saveAgentSkills(context, account.id, updated)
    }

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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AccountAvatar(account = account, size = 42.dp)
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
                        text = if (skills.isEmpty()) {
                            "Skill belum dicatat"
                        } else {
                            "${skills.size} skill tercatat"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MuseColors.TextSecondary
                    )
                }
            }

            if (skills.isEmpty()) {
                Text(
                    text = "Belum dicatat. Tanya agennya langsung, lalu catat skill-nya di sini.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextMuted
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    skills.forEachIndexed { index, skill ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .padding(end = 0.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MuseColors.Accent,
                                    modifier = Modifier.size(6.dp)
                                ) {}
                            }
                            Text(
                                text = skill,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MuseColors.TextPrimary,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 10.dp)
                            )
                            IconButton(
                                onClick = {
                                    draft = skill
                                    editingIndex = index
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = "Ubah skill $skill",
                                    tint = MuseColors.TextMuted,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                            IconButton(
                                onClick = { deletingSkill = skill },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Hapus skill $skill",
                                    tint = MuseColors.StatusDangerText,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                        if (index < skills.lastIndex) {
                            HorizontalDivider(color = MuseColors.BorderSubtle)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    onClick = { onOpenAccount(account) },
                    shape = CircleShape,
                    color = MuseColors.Accent,
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier
                            .height(42.dp)
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChatBubbleOutline,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = "  Tanya skill-nya",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            maxLines = 1
                        )
                    }
                }
                Surface(
                    onClick = {
                        draft = ""
                        editingIndex = -1
                    },
                    shape = CircleShape,
                    color = MuseColors.SurfaceSoft,
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        MuseColors.BorderSubtle
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .height(42.dp)
                            .padding(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = MuseColors.TextPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = " Tambah skill",
                            style = MaterialTheme.typography.labelLarge,
                            color = MuseColors.TextPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }

    editingIndex?.let { index ->
        AlertDialog(
            onDismissRequest = { editingIndex = null },
            title = {
                Text(
                    text = if (index < 0) {
                        "Tambah skill ${account.label}"
                    } else {
                        "Ubah skill ${account.label}"
                    }
                )
            },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("Nama skill") },
                    placeholder = { Text("Mis. Edit video pendek") },
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cleaned = draft.trim()
                        if (cleaned.isNotEmpty()) {
                            val updated = if (index < 0) {
                                skills + cleaned
                            } else {
                                skills.mapIndexed { i, old ->
                                    if (i == index) cleaned else old
                                }
                            }
                            persist(updated.distinct())
                        }
                        editingIndex = null
                    },
                    enabled = draft.isNotBlank()
                ) {
                    Text("Simpan")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingIndex = null }) {
                    Text("Batal")
                }
            }
        )
    }

    deletingSkill?.let { skill ->
        AlertDialog(
            onDismissRequest = { deletingSkill = null },
            title = { Text("Hapus skill?") },
            text = {
                Text("\"$skill\" akan dihapus dari daftar skill ${account.label}.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        persist(skills - skill)
                        deletingSkill = null
                    }
                ) {
                    Text("Hapus", color = MuseColors.StatusDangerText)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingSkill = null }) {
                    Text("Batal")
                }
            }
        )
    }
}
