package com.museai.container

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Lampiran video/file ruang grup.
 *
 * Worker Cloudflare ruang grup hanya menyimpan pesan teks (batas 20.000
 * karakter), jadi berkas asli TIDAK dikirim lewat Worker dan tidak
 * diunggah ke layanan publik. Berkas disalin ke penyimpanan internal
 * aplikasi di HP pengirim, pesan grup hanya membawa penanda berisi
 * id/nama/ukuran/jenis, dan saat dispatch ke tiap agen bridge menempel
 * berkas lokal itu langsung ke composer muse.ai agen tersebut (jalur
 * yang sama dengan foto grup yang sudah terbukti jalan). Konsekuensinya:
 * berkas hanya bisa ditempel selama salinan lokalnya masih ada di HP ini
 * (disimpan maks 7 hari / 20 berkas terakhir), dan bubble di HP lain
 * hanya menampilkan nama/ukurannya.
 */
internal data class GroupAttachmentRef(
    val id: String,
    val kind: String, // "video" atau "file"
    val name: String,
    val sizeBytes: Long,
    val mime: String
) {
    val isVideo: Boolean get() = kind == "video"

    fun markerLine(): String {
        val json = JSONObject()
            .put("id", id)
            .put("kind", kind)
            .put("name", name)
            .put("size", sizeBytes)
            .put("mime", mime)
        return "[Lampiran grup] $json"
    }
}

internal const val GROUP_ATTACHMENT_MAX_BYTES: Long = 20L * 1024L * 1024L

private val GROUP_ATTACHMENT_MARKER_REGEX =
    Regex("""\[Lampiran grup\]\s*(\{[^\n]*\})""")

internal fun extractGroupAttachment(text: String): GroupAttachmentRef? {
    val match = GROUP_ATTACHMENT_MARKER_REGEX.find(text) ?: return null
    return runCatching {
        val json = JSONObject(match.groupValues[1])
        val id = json.optString("id", "")
        if (id.isBlank() || !id.all { it.isLetterOrDigit() || it == '-' }) return null
        GroupAttachmentRef(
            id = id,
            kind = if (json.optString("kind", "file") == "video") "video" else "file",
            name = json.optString("name", "berkas").ifBlank { "berkas" },
            sizeBytes = json.optLong("size", 0L),
            mime = json.optString("mime", "application/octet-stream")
                .ifBlank { "application/octet-stream" }
        )
    }.getOrNull()
}

/** Ganti penanda lampiran dengan keterangan terbaca (untuk prompt/riwayat). */
internal fun describeGroupAttachmentMarker(text: String): String {
    val ref = extractGroupAttachment(text) ?: return text
    val label = if (ref.isVideo) "Video" else "File"
    return text.replace(
        GROUP_ATTACHMENT_MARKER_REGEX,
        "[$label terlampir di grup: ${ref.name} (${formatGroupAttachmentSize(ref.sizeBytes)})]"
    )
}

/** Buang penanda lampiran sama sekali (bubble menampilkan kartunya sendiri). */
internal fun stripGroupAttachmentMarker(text: String): String =
    text.replace(GROUP_ATTACHMENT_MARKER_REGEX, "")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()

internal fun formatGroupAttachmentSize(bytes: Long): String = when {
    bytes <= 0L -> "ukuran tidak diketahui"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

internal fun groupAttachmentDir(context: Context): File =
    File(context.filesDir, "group_attachments").apply { mkdirs() }

internal fun groupAttachmentFile(context: Context, ref: GroupAttachmentRef): File =
    File(groupAttachmentDir(context), "${ref.id}.bin")

internal fun deleteGroupAttachment(context: Context, ref: GroupAttachmentRef) {
    runCatching { groupAttachmentFile(context, ref).delete() }
}

/**
 * Salin berkas pilihan pengguna ke penyimpanan internal aplikasi.
 * Mengembalikan ref, atau null + pesan error lewat [onError] bila berkas
 * kegedean / gagal dibaca. Batas [GROUP_ATTACHMENT_MAX_BYTES] karena
 * berkas ditempel ke composer muse.ai tiap agen dari HP ini.
 */
internal fun copyGroupAttachment(
    context: Context,
    uri: Uri,
    onError: (String) -> Unit
): GroupAttachmentRef? {
    val resolver = context.contentResolver
    val mime = resolver.getType(uri)?.lowercase(Locale.ROOT)
        ?: "application/octet-stream"
    var displayName = "berkas"
    var declaredSize = -1L
    runCatching {
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIdx >= 0) {
                    cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }
                        ?.let { displayName = it }
                }
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    declaredSize = cursor.getLong(sizeIdx)
                }
            }
        }
    }
    if (declaredSize > GROUP_ATTACHMENT_MAX_BYTES) {
        onError(
            "Berkas terlalu besar (${formatGroupAttachmentSize(declaredSize)}). " +
                "Maksimal ${formatGroupAttachmentSize(GROUP_ATTACHMENT_MAX_BYTES)} " +
                "untuk kirim ke grup, coba video/file yang lebih kecil."
        )
        return null
    }
    val id = UUID.randomUUID().toString()
    val ref = GroupAttachmentRef(
        id = id,
        kind = if (mime.startsWith("video/")) "video" else "file",
        name = displayName.take(120),
        sizeBytes = 0L,
        mime = mime
    )
    val dest = groupAttachmentFile(context, ref)
    val copied = runCatching {
        var total = 0L
        resolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > GROUP_ATTACHMENT_MAX_BYTES) {
                        throw IllegalStateException("too_large")
                    }
                    output.write(buffer, 0, read)
                }
            }
        } ?: throw IllegalStateException("unreadable")
        total
    }.getOrElse { err ->
        dest.delete()
        if (err.message == "too_large") {
            onError(
                "Berkas terlalu besar. Maksimal " +
                    "${formatGroupAttachmentSize(GROUP_ATTACHMENT_MAX_BYTES)} " +
                    "untuk kirim ke grup, coba video/file yang lebih kecil."
            )
        } else {
            onError("Berkas gagal dibaca. Coba berkas lain.")
        }
        return null
    }
    if (copied <= 0L) {
        dest.delete()
        onError("Berkas kosong atau gagal dibaca. Coba berkas lain.")
        return null
    }
    pruneGroupAttachments(context)
    return ref.copy(sizeBytes = copied)
}

/** Simpan maks 20 berkas / 7 hari agar penyimpanan HP tidak bengkak. */
private fun pruneGroupAttachments(context: Context) {
    runCatching {
        val files = groupAttachmentDir(context).listFiles()
            ?.filter { it.isFile }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        val cutoff = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
        files.forEachIndexed { index, file ->
            if (index >= 20 || file.lastModified() < cutoff) file.delete()
        }
    }
}
