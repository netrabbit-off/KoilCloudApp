package com.thekoil.koilcloud.model

import com.google.gson.annotations.SerializedName

data class UploadTicket(
    @SerializedName("file_id") val fileId: String,
    @SerializedName("upload_url") val uploadUrl: String,
    @SerializedName("object_key") val objectKey: String
)