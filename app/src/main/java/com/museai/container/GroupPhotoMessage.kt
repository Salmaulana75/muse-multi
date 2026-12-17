package com.museai.container

/**
 * Foto grup dikirim sebagai data URI JPEG kecil di dalam teks pesan,
 * karena Worker Cloudflare ruang grup hanya menyimpan pesan teks
 * (batas 20.000 karakter per pesan). Foto dikompres di aplikasi sampai
 * base64-nya muat; bubble grup men-decode dan menampilkannya sebagai
 * gambar, sedangkan prompt ke agen mengganti data URI dengan penanda
 * teks (dan bridge mencoba menempel fotonya ke composer muse.ai).
 */
internal val GROUP_PHOTO_DATA_URI_REGEX =
    Regex("""data:image/jpeg;base64,[A-Za-z0-9+/=]+""")

internal fun extractGroupPhotoDataUri(text: String): String? =
    GROUP_PHOTO_DATA_URI_REGEX.find(text)?.value

internal fun stripGroupPhotoData(text: String): String =
    describeGroupAttachmentMarker(text)
        .replace(GROUP_PHOTO_DATA_URI_REGEX, "[Foto terlampir di grup]")
        .replace("[Foto grup]", "")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()

// foto grup: verifikasi lampiran sebelum kirim (build ulang)
