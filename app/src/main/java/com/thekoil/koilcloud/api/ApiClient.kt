package com.thekoil.koilcloud.api

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.thekoil.koilcloud.auth.AuthError
import com.thekoil.koilcloud.auth.AuthManager
import com.thekoil.koilcloud.auth.AuthResult
import com.thekoil.koilcloud.auth.UnauthorizedException
import com.thekoil.koilcloud.model.AuthResponse
import com.thekoil.koilcloud.model.DownloadTicket
import com.thekoil.koilcloud.model.FileItem
import com.thekoil.koilcloud.model.FilesResponse
import com.thekoil.koilcloud.model.FolderZipTicket
import com.thekoil.koilcloud.model.StorageInfo
import com.thekoil.koilcloud.model.UploadRequestResult
import com.thekoil.koilcloud.model.UploadResult
import com.thekoil.koilcloud.model.UploadTicket
import com.thekoil.koilcloud.util.ProgressRequestBody
import com.thekoil.koilcloud.util.getMimeType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.source
import java.util.concurrent.TimeUnit

object ApiClient {
    var baseUrl: String = "http://77.91.66.163:8088"
    var authUrl: String = "http://77.91.66.163:8089"

    const val TOTAL_STORAGE_BYTES: Long = 128L * 1024 * 1024 * 1024

    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun accessToken(): String? = appContext?.let { AuthManager.getAccessToken(it) }
    fun refreshToken(): String? = appContext?.let { AuthManager.getRefreshToken(it) }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(0, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()
    private val jsonMedia = "application/json".toMediaType()

    private val refreshMutex = Mutex()

    fun authHeaders(): Map<String, String> =
        accessToken()?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()

    suspend fun getStorage(): StorageInfo? = withContext(Dispatchers.IO) {
        try {
            val response = executeWithAuth { access ->
                Request.Builder()
                    .url("$baseUrl/storage")
                    .addHeader("Authorization", "Bearer $access")
                    .get()
                    .build()
            }
            response.use { r ->
                val text = r.body?.string().orEmpty()
                android.util.Log.d("Storage", "code=${r.code}, body=$text")
                if (!r.isSuccessful) return@withContext null
                try { gson.fromJson(text, StorageInfo::class.java) } catch (e: Exception) { null }
            }
        } catch (e: Exception) {
            android.util.Log.e("Storage", "getStorage failed", e)
            null
        }
    }

    suspend fun togglePublic(id: String): Boolean = withContext(Dispatchers.IO) {
        val response = executeWithAuth { access ->
            Request.Builder()
                .url("$baseUrl/toggle_public/$id")
                .addHeader("Authorization", "Bearer $access")
                .get()
                .build()
        }
        response.use { it.isSuccessful }
    }

    // ==================== AUTH ====================

    suspend fun login(login: String, password: String): AuthResult = withContext(Dispatchers.IO) {
        val body = gson.toJson(mapOf("user" to login, "password" to password))
        val request = Request.Builder()
            .url("$authUrl/login")
            .post(body.toRequestBody(jsonMedia))
            .build()

        try {
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                android.util.Log.d("Auth", "login: code=${response.code}, body=$text")
                val json = try { gson.fromJson(text, AuthResponse::class.java) } catch (e: Exception) { null }

                if (response.isSuccessful && !json?.accessToken.isNullOrBlank()) {
                    AuthResult.Success(json!!.accessToken!!, json.refreshToken.orEmpty(), json.message)
                } else {
                    AuthResult.Failure(mapAuthError(json?.error, response.code))
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("Auth", "login failed", e)
            AuthResult.Failure(AuthError.NETWORK)
        }
    }

    suspend fun register(login: String, password: String, inviteCode: String): AuthResult = withContext(Dispatchers.IO) {
        val body = gson.toJson(
            mapOf("user" to login, "password" to password, "invite" to inviteCode)
        )
        val request = Request.Builder()
            .url("$authUrl/register")
            .post(body.toRequestBody(jsonMedia))
            .build()

        try {
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                android.util.Log.d("Auth", "register: code=${response.code}, body=$text")
                val json = try { gson.fromJson(text, AuthResponse::class.java) } catch (e: Exception) { null }

                if (response.isSuccessful && !json?.accessToken.isNullOrBlank()) {
                    AuthResult.Success(json!!.accessToken!!, json.refreshToken.orEmpty(), json.message)
                } else {
                    AuthResult.Failure(mapAuthError(json?.error, response.code))
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("Auth", "register failed", e)
            AuthResult.Failure(AuthError.NETWORK)
        }
    }

    private suspend fun refreshAccessToken(failedAccess: String?): String? = refreshMutex.withLock {
        withContext(Dispatchers.IO) {
            val currentAccess = accessToken()
            if (!failedAccess.isNullOrBlank()
                && !currentAccess.isNullOrBlank()
                && currentAccess != failedAccess
            ) {
                android.util.Log.d("Auth", "refresh skipped: already updated")
                return@withContext currentAccess
            }

            val refresh = refreshToken() ?: run {
                android.util.Log.w("Auth", "refresh: no refresh token")
                return@withContext null
            }

            val body = gson.toJson(mapOf("refresh_token" to refresh))
            val request = Request.Builder()
                .url("$authUrl/update")
                .post(body.toRequestBody(jsonMedia))
                .build()

            try {
                http.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    android.util.Log.d("Auth", "refresh response: code=${response.code}, body=$text")
                    if (!response.isSuccessful) return@withContext null

                    val json = try { gson.fromJson(text, AuthResponse::class.java) } catch (e: Exception) { null }
                    val newAccess = json?.accessToken
                    val newRefresh = json?.refreshToken
                    if (newAccess.isNullOrBlank() || newRefresh.isNullOrBlank()) {
                        return@withContext null
                    }
                    appContext?.let { AuthManager.saveTokens(it, newAccess, newRefresh) }
                    android.util.Log.d("Auth", "refresh success")
                    newAccess
                }
            } catch (e: Exception) {
                android.util.Log.e("Auth", "refresh error", e)
                null
            }
        }
    }

    private suspend fun executeWithAuth(builder: (String) -> Request): Response =
        withContext(Dispatchers.IO) {
            val access = accessToken() ?: throw UnauthorizedException()

            val first = http.newCall(builder(access)).execute()
            if (first.code != 401) return@withContext first
            first.close()

            val newAccess = refreshAccessToken(access) ?: throw UnauthorizedException()

            http.newCall(builder(newAccess)).execute().also { second ->
                if (second.code == 401) {
                    second.close()
                    throw UnauthorizedException()
                }
            }
        }

    suspend fun ensureAuthorized(): Boolean = withContext(Dispatchers.IO) {
        val access = accessToken()
        if (access.isNullOrBlank()) return@withContext false

        val check = Request.Builder()
            .url("$authUrl/check")
            .addHeader("Authorization", "Bearer $access")
            .get()
            .build()

        try {
            http.newCall(check).execute().use { response ->
                if (response.isSuccessful) return@withContext true
                if (response.code != 401) return@withContext false
            }
            refreshAccessToken(access) != null
        } catch (e: Exception) {
            android.util.Log.e("Auth", "ensureAuthorized failed", e)
            false
        }
    }

    private fun mapAuthError(errorCode: String?, httpCode: Int): AuthError = when {
        errorCode == "invalid_credentials" -> AuthError.INVALID_CREDENTIALS
        errorCode == "login_taken" -> AuthError.LOGIN_TAKEN
        errorCode == "invalid_invite" -> AuthError.INVALID_INVITE
        errorCode == "UNAUTHORIZED" -> AuthError.UNAUTHORIZED
        httpCode == 401 -> AuthError.UNAUTHORIZED
        httpCode == 409 -> AuthError.LOGIN_TAKEN
        httpCode == 403 -> AuthError.INVALID_INVITE
        else -> AuthError.UNKNOWN
    }

    suspend fun getMe(): com.thekoil.koilcloud.model.User? = withContext(Dispatchers.IO) {
        try {
            val response = executeWithAuth { access ->
                Request.Builder()
                    .url("$authUrl/get_me")
                    .addHeader("Authorization", "Bearer $access")
                    .get()
                    .build()
            }
            response.use { r ->
                if (!r.isSuccessful) return@withContext null
                val body = r.body?.string().orEmpty()
                try { gson.fromJson(body, com.thekoil.koilcloud.model.User::class.java) }
                catch (e: Exception) { null }
            }
        } catch (e: Exception) {
            null
        }
    }

    // ==================== READ ====================

    suspend fun getFiles(path: String = "/"): List<FileItem> = withContext(Dispatchers.IO) {
        val response = executeWithAuth { access ->
            Request.Builder()
                .url("$baseUrl/files")
                .addHeader("Authorization", "Bearer $access")
                .get()
                .build()
        }

        response.use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            val body = r.body?.string() ?: error("Empty body")
            val all = gson.fromJson(body, FilesResponse::class.java).data ?: emptyList()

            filterChildren(all, path)
                .sortedWith(
                    compareBy<FileItem> { if (it.type == "folder") 0 else 1 }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                )
        }
    }

    private fun filterChildren(all: List<FileItem>, parentPath: String): List<FileItem> {
        val trimmed = parentPath.trim('/')
        val normalizedParent = if (trimmed.isEmpty()) "/" else "/$trimmed"

        return all.filter { item ->
            val itemTrimmed = item.path.trim('/')
            val itemParent = if (itemTrimmed.isEmpty()) "/" else "/$itemTrimmed"
            itemParent == normalizedParent
        }
    }

    suspend fun getUsedStorage(): Long = withContext(Dispatchers.IO) {
        val response = executeWithAuth { access ->
            Request.Builder()
                .url("$baseUrl/files")
                .addHeader("Authorization", "Bearer $access")
                .get()
                .build()
        }

        response.use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            val body = r.body?.string() ?: error("Empty body")
            val all = gson.fromJson(body, FilesResponse::class.java).data ?: emptyList()
            all.filter { it.type != "folder" }.sumOf { it.size }
        }
    }

    // ==================== DOWNLOAD URL ====================

    /**
     * Pre-signed GET URL для скачивания, предпросмотра и плеера.
     * Запрос с Authorization, ответ — { download_url }.
     */
    suspend fun getDownloadUrl(fileId: String): String? = withContext(Dispatchers.IO) {
        try {
            val response = executeWithAuth { access ->
                Request.Builder()
                    .url("$baseUrl/files/$fileId/download/request")
                    .addHeader("Authorization", "Bearer $access")
                    .get()
                    .build()
            }
            response.use { r ->
                val text = r.body?.string().orEmpty()
                android.util.Log.d("Download", "url: code=${r.code}, body=$text")
                if (!r.isSuccessful) return@withContext null
                val ticket = try { gson.fromJson(text, DownloadTicket::class.java) } catch (e: Exception) { null }
                ticket?.downloadUrl
            }
        } catch (e: Exception) {
            android.util.Log.e("Download", "getDownloadUrl failed", e)
            null
        }
    }

    // ==================== UPLOAD ====================

    suspend fun uploadFile(
        context: Context,
        uri: Uri,
        parentPath: String = "/",
        onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null
    ): UploadResult = withContext(Dispatchers.IO) {
        val rawName = getFileName(context, uri) ?: return@withContext UploadResult.Other("no_name")
        val safeName = rawName.replace("/", "_")
        val size = getFileSize(context, uri)
        if (size <= 0) {
            android.util.Log.e("Upload", "Cannot determine file size for $uri")
            return@withContext UploadResult.SizeUnknown
        }
        val mime = getMimeType(safeName)

        when (val req = requestUploadUrl(safeName, size, parentPath, mime)) {
            is UploadRequestResult.Failure -> {
                return@withContext when (req.error) {
                    "storage_full", "quota_exceeded" -> UploadResult.StorageFull
                    "network" -> UploadResult.NetworkError
                    else -> UploadResult.Other(req.error)
                }
            }
            is UploadRequestResult.Success -> {
                val uploaded = putToS3(context, uri, req.ticket.uploadUrl, mime, size, onProgress)
                if (!uploaded) return@withContext UploadResult.Other("s3_failed")
                val confirmed = confirmUpload(req.ticket.fileId)
                return@withContext if (confirmed) UploadResult.Success else UploadResult.Other("confirm_failed")
            }
        }
    }

    private suspend fun requestUploadUrl(
        name: String,
        size: Long,
        path: String,
        mime: String
    ): UploadRequestResult = withContext(Dispatchers.IO) {
        val trimmed = path.trim('/')
        val normalizedParent = if (trimmed.isEmpty()) "/" else "/$trimmed"

        val body = gson.toJson(
            mapOf(
                "name" to name,
                "size" to size,
                "path" to normalizedParent,
                "mime" to mime
            )
        )

        try {
            val response = executeWithAuth { access ->
                Request.Builder()
                    .url("$baseUrl/upload/request")
                    .addHeader("Authorization", "Bearer $access")
                    .post(body.toRequestBody(jsonMedia))
                    .build()
            }
            response.use { r ->
                val text = r.body?.string().orEmpty()
                android.util.Log.d("Upload", "request: code=${r.code}, body=$text")
                if (!r.isSuccessful) {
                    // пробуем вытащить error из JSON
                    val err = try { gson.fromJson(text, com.google.gson.JsonObject::class.java)?.get("error")?.asString } catch (e: Exception) { null }
                    return@withContext UploadRequestResult.Failure(err)
                }
                val ticket = try { gson.fromJson(text, UploadTicket::class.java) } catch (e: Exception) { null }
                if (ticket == null) UploadRequestResult.Failure(null)
                else UploadRequestResult.Success(ticket)
            }
        } catch (e: Exception) {
            android.util.Log.e("Upload", "request failed", e)
            UploadRequestResult.Failure("network")
        }
    }

    private suspend fun putToS3(
        context: Context,
        uri: Uri,
        uploadUrl: String,
        mime: String,
        size: Long,
        onProgress: ((Long, Long) -> Unit)?
    ): Boolean = withContext(Dispatchers.IO) {
        val body = if (onProgress != null) {
            ProgressRequestBody(
                context = context,
                uri = uri,
                contentLength = size,
                contentType = mime.toMediaType(),
                onProgress = onProgress
            )
        } else {
            object : okhttp3.RequestBody() {
                override fun contentType() = mime.toMediaType()
                override fun contentLength() = size
                override fun writeTo(sink: okio.BufferedSink) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        sink.writeAll(input.source())
                    }
                }
            }
        }

        val request = Request.Builder()
            .url(uploadUrl)
            .put(body)
            .build()

        try {
            http.newCall(request).execute().use { response ->
                android.util.Log.d("Upload", "s3 PUT: code=${response.code}")
                response.isSuccessful
            }
        } catch (e: Exception) {
            android.util.Log.e("Upload", "s3 PUT failed", e)
            false
        }
    }

    private suspend fun confirmUpload(fileId: String): Boolean = withContext(Dispatchers.IO) {
        val body = gson.toJson(mapOf("file_id" to fileId))
        try {
            val response = executeWithAuth { access ->
                Request.Builder()
                    .url("$baseUrl/upload/confirm")
                    .addHeader("Authorization", "Bearer $access")
                    .post(body.toRequestBody(jsonMedia))
                    .build()
            }
            response.use { r ->
                android.util.Log.d("Upload", "confirm: code=${r.code}")
                r.isSuccessful
            }
        } catch (e: Exception) {
            android.util.Log.e("Upload", "confirm failed", e)
            false
        }
    }

    private fun getFileName(context: Context, uri: Uri): String? {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1) return cursor.getString(nameIndex)
                }
            }
        }
        return uri.lastPathSegment
    }

    private fun getFileSize(context: Context, uri: Uri): Long {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (sizeIndex != -1) {
                        val s = cursor.getLong(sizeIndex)
                        if (s > 0) return s
                    }
                }
            }
            try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    val len = afd.length
                    if (len > 0) return len
                }
            } catch (_: Exception) {}
        }
        return -1L
    }

    suspend fun getFolderZipUrl(folderId: String): String? = withContext(Dispatchers.IO) {
        try {
            val response = executeWithAuth { access ->
                Request.Builder()
                    .url("$baseUrl/folders/$folderId/download/zip/request")
                    .addHeader("Authorization", "Bearer $access")
                    .get()
                    .build()
            }
            response.use { r ->
                val text = r.body?.string().orEmpty()
                android.util.Log.d("Zip", "request: code=${r.code}, body=$text")
                if (!r.isSuccessful) return@withContext null
                val ticket = try { gson.fromJson(text, FolderZipTicket::class.java) } catch (e: Exception) { null }
                ticket?.downloadUrl
            }
        } catch (e: Exception) {
            android.util.Log.e("Zip", "getFolderZipUrl failed", e)
            null
        }
    }

    // ==================== CREATE FOLDER ====================

    suspend fun createFolder(parentPath: String, name: String): Boolean = withContext(Dispatchers.IO) {
        val trimmed = parentPath.trim('/')
        val normalizedParent = if (trimmed.isEmpty()) "/" else "/$trimmed/"

        val body = gson.toJson(
            mapOf(
                "name" to name,
                "path" to normalizedParent,
                "type" to "folder",
                "size" to 0,
                "content" to "",
                "owner" to "root"
            )
        )

        val response = executeWithAuth { access ->
            Request.Builder()
                .url("$baseUrl/create_folder")
                .addHeader("Authorization", "Bearer $access")
                .post(body.toRequestBody(jsonMedia))
                .build()
        }
        response.use { it.isSuccessful }
    }

    // ==================== DELETE ====================

    suspend fun deleteItem(id: String): Boolean = withContext(Dispatchers.IO) {
        val body = gson.toJson(mapOf("id" to id))
        val response = executeWithAuth { access ->
            Request.Builder()
                .url("$baseUrl/delete")
                .addHeader("Authorization", "Bearer $access")
                .post(body.toRequestBody(jsonMedia))
                .build()
        }
        response.use { it.isSuccessful }
    }

    // ==================== RENAME ====================

    suspend fun renameItem(id: String, newName: String): Boolean = withContext(Dispatchers.IO) {
        val body = gson.toJson(mapOf("id" to id, "name" to newName))
        val response = executeWithAuth { access ->
            Request.Builder()
                .url("$baseUrl/rename")
                .addHeader("Authorization", "Bearer $access")
                .post(body.toRequestBody(jsonMedia))
                .build()
        }
        response.use { it.isSuccessful }
    }

    // ==================== MOVE ====================

    suspend fun moveItem(id: String, newPath: String): Boolean = withContext(Dispatchers.IO) {
        val body = gson.toJson(mapOf("id" to id, "path" to newPath))
        val response = executeWithAuth { access ->
            Request.Builder()
                .url("$baseUrl/move")
                .addHeader("Authorization", "Bearer $access")
                .post(body.toRequestBody(jsonMedia))
                .build()
        }
        response.use { it.isSuccessful }
    }
}