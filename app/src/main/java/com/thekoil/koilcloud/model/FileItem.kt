package com.thekoil.koilcloud.model

import com.google.gson.annotations.SerializedName

data class FileItem(
    val id: String,
    val name: String,
    val path: String,
    val size: Long,
    val modifiedAt: String,
    val type: String,
    @SerializedName("is_public") val isPublic: Boolean = false
)

data class FilesResponse(
    val data: List<FileItem>?,
    val error: Boolean = false
)