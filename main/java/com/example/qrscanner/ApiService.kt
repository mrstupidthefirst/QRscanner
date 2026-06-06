package com.example.qrscanner

import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.POST

data class QrRequest(val cedcode: String)

data class QrResponse(
    val found: Boolean,
    val nom_prenom: String?,
    val statut: String?,
    val approved: Boolean?,
    val message: String?,
    val error: String?
)

interface ApiService {
    @POST("verify_qr")
    fun verifyQr(@Body request: QrRequest): Call<QrResponse>
}
