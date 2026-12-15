package com.museai.container

import android.content.Context

/**
 * Pengaturan suara voice over per agen khusus ruang grup Buruh Harian Lepas.
 * Pilihan pengguna tersimpan persisten dan diteruskan ke prompt grup tiap agen
 * agar voice note-nya konsisten memakai suara terpilih untuk dirinya.
 */

internal data class AgentVoiceOption(
    val name: String,
    val character: String
)

internal val AGENT_VOICE_OPTIONS = listOf(
    AgentVoiceOption("Charon", "tegas, mandor"),
    AgentVoiceOption("Puck", "santai, ceria"),
    AgentVoiceOption("Fenrir", "berat, berwibawa"),
    AgentVoiceOption("Orus", "tenang, dewasa"),
    AgentVoiceOption("Leda", "lembut, muda"),
    AgentVoiceOption("Kore", "hangat, jelas"),
    AgentVoiceOption("Aoede", "ringan, ramah"),
    AgentVoiceOption("Zephyr", "cerah, energik"),
    AgentVoiceOption("Callirrhoe", "santai, mengalir"),
    AgentVoiceOption("Iapetus", "dalam, serius")
)

private const val AGENT_VOICE_PREFS = "agent_voice_settings"
private const val KEY_VOICE_PREFIX = "voice_"

/** Suara bawaan berbeda untuk agen awal; profil lain bergiliran dari daftar. */
internal fun defaultAgentVoice(label: String): String = when (label.trim().lowercase()) {
    "joni" -> "Charon"
    "jajang" -> "Puck"
    "ujang" -> "Fenrir"
    "asep" -> "Orus"
    else -> AGENT_VOICE_OPTIONS[
        (label.trim().lowercase().hashCode().mod(AGENT_VOICE_OPTIONS.size))
    ].name
}

internal fun agentVoiceFor(context: Context, accountId: String, label: String): String {
    val saved = context.getSharedPreferences(AGENT_VOICE_PREFS, Context.MODE_PRIVATE)
        .getString(KEY_VOICE_PREFIX + accountId, null)
    return saved?.takeIf { name -> AGENT_VOICE_OPTIONS.any { it.name == name } }
        ?: defaultAgentVoice(label)
}

internal fun saveAgentVoice(context: Context, accountId: String, voiceName: String) {
    if (AGENT_VOICE_OPTIONS.none { it.name == voiceName }) return
    context.getSharedPreferences(AGENT_VOICE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_VOICE_PREFIX + accountId, voiceName)
        .apply()
}
