package com.thekoil.koilcloud.model

import com.google.gson.annotations.SerializedName

data class StorageInfo(
    @SerializedName("used") val used: Long = 0,
    @SerializedName("total") val total: Long = 0,
    @SerializedName("free") val free: Long = 0
)