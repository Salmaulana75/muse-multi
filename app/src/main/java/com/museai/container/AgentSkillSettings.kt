package com.museai.container

import android.content.Context
import org.json.JSONArray

/**
 * Daftar skill per agen/akun Muse yang dicatat pengguna di aplikasi.
 *
 * Aplikasi tidak bisa membaca skill akun Muse secara otomatis, jadi daftar
 * ini adalah catatan lokal pengguna: bisa ditambah, diubah, dan dihapus
 * sendiri per profil, tersimpan persisten di SharedPreferences.
 */

private const val AGENT_SKILL_PREFS = "agent_skill_settings"
private const val KEY_SKILLS_PREFIX = "skills_"

/** Skill awal yang sudah diketahui untuk joni; profil lain mulai kosong. */
internal fun defaultAgentSkills(label: String): List<String> =
    if (label.trim().equals("joni", ignoreCase = true)) {
        listOf(
            "TTS dialog Gemini — voice note dan dialog dua suara",
            "Build dan kirim APK lewat GitHub Actions",
            "Dokumen, spreadsheet, dan presentasi",
            "Belanja dan perbandingan produk",
            "Perjalanan: penerbangan, hotel, dan itinerary",
            "Email, kalender, dan penjadwalan",
            "Riset web dan ringkasan",
            "Gambar, video pendek, dan audio",
            "Coding dan otomasi proyek"
        )
    } else {
        emptyList()
    }

/**
 * Skill tersimpan untuk satu profil. Bila pengguna belum pernah mencatat
 * apa pun untuk profil itu, dipakai daftar awal yang diketahui (joni) atau
 * kosong (profil lain). Daftar kosong yang disimpan pengguna tetap kosong,
 * tidak diisi ulang daftar awal.
 */
internal fun agentSkillsFor(context: Context, accountId: String, label: String): List<String> {
    val prefs = context.getSharedPreferences(AGENT_SKILL_PREFS, Context.MODE_PRIVATE)
    val saved = prefs.getString(KEY_SKILLS_PREFIX + accountId, null)
        ?: return defaultAgentSkills(label)
    return runCatching {
        val array = JSONArray(saved)
        List(array.length()) { index -> array.optString(index).trim() }
            .filter { it.isNotEmpty() }
    }.getOrElse { defaultAgentSkills(label) }
}

internal fun saveAgentSkills(context: Context, accountId: String, skills: List<String>) {
    val cleaned = skills.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    val array = JSONArray()
    cleaned.forEach { array.put(it) }
    context.getSharedPreferences(AGENT_SKILL_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_SKILLS_PREFIX + accountId, array.toString())
        .apply()
}
