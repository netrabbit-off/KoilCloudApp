package com.thekoil.koilcloud.model

sealed class UploadResult {
    object Success : UploadResult()
    object StorageFull : UploadResult()
    object NetworkError : UploadResult()
    object SizeUnknown : UploadResult()
    data class Other(val error: String?) : UploadResult()
}