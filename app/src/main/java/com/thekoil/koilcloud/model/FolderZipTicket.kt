// model/FolderZipTicket.kt
package com.thekoil.koilcloud.model

import com.google.gson.annotations.SerializedName

data class FolderZipTicket(
    @SerializedName("download_url") val downloadUrl: String? = null
)