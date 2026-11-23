package com.thekoil.koilcloud.model

sealed class UploadRequestResult {
    data class Success(val ticket: UploadTicket) : UploadRequestResult()
    data class Failure(val error: String?) : UploadRequestResult()
}