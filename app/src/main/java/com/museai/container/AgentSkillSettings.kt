package com.museai.container

import android.content.Context
import org.json.JSONArray

/**
 * Daftar skill per profil agen, ditampilkan di menu Skill Agen (Pengaturan).
 *
 * Aplikasi tidak bisa membaca skill akun Muse secara otomatis. Daftar ini
 * diisi oleh agennya sendiri: pengguna mengetuk "Minta agen isi", aplikasi
 * mengirim prompt ke akun agen itu lewat jalur dispatch WebView yang sudah
 * ada, lalu balasan agen diparse dan disimpan di sini. Pengguna tetap bisa
 * mengubah/menghapus isinya manual.
 */

private const val AGENT_SKILL_PREFS = "agent_skill_settings"
private const val KEY_SKILLS_PREFIX = "skills_"
private const val KEY_FILLED_AT_PREFIX = "filled_at_"

/** Batas aman jumlah skill tersimpan per profil. */
internal const val MAX_AGENT_SKILLS = 40

internal fun agentSkillsFor(context: Context, accountId: String): List<String> {
    val raw = context.getSharedPreferences(AGENT_SKILL_PREFS, Context.MODE_PRIVATE)
        .getString(KEY_SKILLS_PREFIX + accountId, null)
        ?: return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        buildList {
            for (i in 0 until array.length()) {
                val item = array.optString(i).trim()
                if (item.isNotEmpty()) add(item)
            }
        }
    }.getOrDefault(emptyList())
}

internal fun saveAgentSkills(context: Context, accountId: String, skills: List<String>) {
    val cleaned = skills.map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }
        .take(MAX_AGENT_SKILLS)
    val array = JSONArray()
    cleaned.forEach { array.put(it) }
    context.getSharedPreferences(AGENT_SKILL_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_SKILLS_PREFIX + accountId, array.toString())
        .putLong(KEY_FILLED_AT_PREFIX + accountId, System.currentTimeMillis())
        .apply()
}

/** Waktu terakhir daftar skill profil ini diisi/diubah, 0 bila belum pernah. */
internal fun agentSkillsFilledAt(context: Context, accountId: String): Long =
    context.getSharedPreferences(AGENT_SKILL_PREFS, Context.MODE_PRIVATE)
        .getLong(KEY_FILLED_AT_PREFIX + accountId, 0L)

/**
 * Prompt yang dikirim ke agen saat pengguna mengetuk "Minta agen isi".
 * Format balasan diminta satu skill per baris diawali "- " agar mudah
 * diparse aplikasi. Penanda unik di baris pertama dipakai jalur dispatch
 * untuk memastikan prompt benar-benar terkirim.
 */
internal fun agentSkillRequestPrompt(label: String): String = buildString {
    appendLine("[DAFTAR SKILL AGEN] Halo $label, pengguna memintamu mengisi daftar skill-mu sendiri di aplikasi Muse Multi.")
    appendLine("Sebutkan skill/kemampuan yang kamu punya di akun ini: skill khusus yang terpasang untukmu (misalnya skill buatan sendiri atau dari agen lain) dan kemampuan utama yang bisa kamu kerjakan (dokumen, media, coding, riset, dan sebagainya).")
    appendLine("Jawab HANYA dengan daftar, satu skill per baris, tiap baris diawali \"- \" lalu nama skill dan keterangan singkatnya. Contoh:")
    appendLine("- TTS dialog Gemini: membuat audio dialog dua suara")
    appendLine("- Dokumen: membuat dan mengedit dokumen, spreadsheet, presentasi")
    appendLine("Maksimal $MAX_AGENT_SKILLS baris. Jangan ada kalimat pembuka, penutup, judul, atau penjelasan lain di luar daftar itu, karena balasanmu dibaca otomatis oleh aplikasi.")
    append("Jangan menyebut skill yang tidak benar-benar kamu punya.")
}

/**
 * Parse balasan agen menjadi daftar skill. Baris yang diterima: diawali
 * "- ", "* ", "• ", atau nomor ("1. " / "1) "). Penanda markdown tebal
 * dibersihkan. Baris lain (pembuka/penutup) diabaikan.
 */
internal fun parseAgentSkillReply(reply: String): List<String> {
    val bullet = Regex("""^\s*(?:[-*•]|\d{1,2}[.)])\s+(.*)$""")
    return reply.lines()
        .mapNotNull { line -> bullet.find(line)?.groupValues?.getOrNull(1) }
        .map { item ->
            item.replace("**", "")
                .replace("__", "")
                .trim()
                .trimEnd('.')
                .trim()
        }
        .filter { it.length in 2..160 }
        .distinctBy { it.lowercase() }
        .take(MAX_AGENT_SKILLS)
}
