package com.thekoil.koilcloud.model

import com.google.gson.annotations.SerializedName

data class DownloadTicket(
    @SerializedName("download_url") val downloadUrl: String
)