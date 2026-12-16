package com.museai.container

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class DownloadStatus { MENUNGGU, MENGUNDUH, SELESAI, GAGAL }

data class TrackedDownload(
    val id: String,
    val fileName: String,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val status: DownloadStatus = DownloadStatus.MENUNGGU,
    val detail: String? = null,
    val startedAtMs: Long = System.currentTimeMillis()
) {
    val percent: Int?
        get() = if (totalBytes > 0) {
            ((downloadedBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
        } else null
}

/**
 * Daftar unduhan dalam aplikasi (http/https, blob, data:) agar
 * progresnya kelihatan di tab Light Browser, bukan cuma toast.
 * Diisi MuseWebViewManager; UI membaca [downloads].
 */
object DownloadTracker {
    private const val MAX_ITEMS = 30
    private val _downloads = MutableStateFlow<List<TrackedDownload>>(emptyList())
    val downloads: StateFlow<List<TrackedDownload>> = _downloads.asStateFlow()

    fun start(id: String, fileName: String, totalBytes: Long = -1L) {
        _downloads.update { list ->
            (listOf(
                TrackedDownload(
                    id = id,
                    fileName = fileName.ifBlank { "unduhan" },
                    totalBytes = totalBytes,
                    status = DownloadStatus.MENGUNDUH
                )
            ) + list.filterNot { it.id == id }).take(MAX_ITEMS)
        }
    }

    fun progress(id: String, downloadedBytes: Long, totalBytes: Long) {
        _downloads.update { list ->
            list.map {
                if (it.id == id && it.status != DownloadStatus.SELESAI &&
                    it.status != DownloadStatus.GAGAL
                ) {
                    it.copy(
                        downloadedBytes = downloadedBytes.coerceAtLeast(0L),
                        totalBytes = if (totalBytes > 0) totalBytes else it.totalBytes,
                        status = DownloadStatus.MENGUNDUH
                    )
                } else it
            }
        }
    }

    fun finish(id: String, detail: String? = null) {
        _downloads.update { list ->
            list.map {
                if (it.id == id) it.copy(
                    status = DownloadStatus.SELESAI,
                    downloadedBytes = if (it.totalBytes > 0) it.totalBytes else it.downloadedBytes,
                    detail = detail
                ) else it
            }
        }
    }

    fun fail(id: String, detail: String? = null) {
        _downloads.update { list ->
            list.map {
                if (it.id == id) it.copy(status = DownloadStatus.GAGAL, detail = detail) else it
            }
        }
    }

    fun clearFinished() {
        _downloads.update { list ->
            list.filter {
                it.status == DownloadStatus.MENGUNDUH || it.status == DownloadStatus.MENUNGGU
            }
        }
    }
}
