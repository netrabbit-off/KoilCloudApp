package com.thekoil.koilcloud.util

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import androidx.core.net.toUri

object DownloadHelper {

    /**
     * Запускает скачивание по готовому URL (pre-signed S3 или бэкенд-прокси).
     * Authorization НЕ добавляется — подпись уже в URL.
     */
    fun download(context: Context, downloadUrl: String, fileName: String): Long {
        val safeName = fileName.replace("/", "_")
        val request = DownloadManager.Request(downloadUrl.toUri())
            .setTitle(safeName)
            .setDescription("Downloading from KoilCloud")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS,
                "KoilCloud/$safeName"
            )
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)

        return try {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
        } catch (e: Exception) {
            android.util.Log.e("DownloadHelper", "enqueue failed", e)
            -1L
        }
    }
}