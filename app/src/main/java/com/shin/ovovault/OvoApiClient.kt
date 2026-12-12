package com.shin.ovovault

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

object OvoApiClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val JSON_MEDIA = "application/json; charset=UTF-8".toMediaType()
    private const val OVO_APP_ID = "C7UMRSMFRZ46D9GW9IK7"

    private data class OtpSession(
        val refId: String,
        val phoneUsed: String,
        val baseUrl: String
    )

    @Volatile
    private var lastOtpSession: OtpSession? = null

    private fun toPlus62(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return when {
            digits.startsWith("08") -> "+62" + digits.substring(1)
            digits.startsWith("628") -> "+$digits"
            digits.startsWith("8") -> "+62$digits"
            else -> raw.trim()
        }
    }

    private fun buildHeaders(context: Context, deviceId: String, authToken: String? = null): Request.Builder {
        val appVer = VaultStorage.getAppVersion(context)
        val builder = Request.Builder()
            .header("app-id", OVO_APP_ID)
            .header("App-Version", appVer)
            .header("OS", "Android")
            .header("OS-Version", "14")
            .header("Device-Id", deviceId)
            .header("User-Agent", "OVO/$appVer (Android; 14)")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json; charset=UTF-8")
        if (!authToken.isNullOrBlank()) {
            builder.header("Authorization", if (authToken.startsWith("Bearer ")) authToken else "Bearer $authToken")
        }
        return builder
    }

    // Step 1: Kirim OTP lewat endpoint v3.0 (agw.ovo.id & api.ovo.id) dengan channel_code = OVO
    fun requestOtp(context: Context, rawPhone: String, deviceId: String): Pair<Boolean, String> {
        val customBase = VaultStorage.getBaseUrl(context)
        val plus62 = toPlus62(rawPhone)
        val hosts = listOf("https://agw.ovo.id", customBase).distinct()

        val payload = JSONObject().apply {
            put("msisdn", plus62)
            put("device_id", deviceId)
            put("channel_code", "OVO")
            put("otp", JSONObject().apply {
                put("locale", "ID")
            })
        }

        val errors = mutableListOf<String>()
        for (host in hosts) {
            val req = buildHeaders(context, deviceId)
                .url("$host/v3.0/api/auth/customer/login2FA")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()

            try {
                client.newCall(req).execute().use { res ->
                    val respStr = res.body?.string() ?: ""
                    if (res.isSuccessful) {
                        val json = try { JSONObject(respStr) } catch (_: Exception) { JSONObject() }
                        val refId = json.optJSONObject("data")?.optString("otp_ref_id")
                            ?.ifBlank { null }
                            ?: json.optString("otp_ref_id", "ref_ok")
                        lastOtpSession = OtpSession(refId, plus62, host)
                        return Pair(true, refId)
                    } else {
                        errors.add("[$host] HTTP ${res.code}: $respStr")
                    }
                }
            } catch (e: Exception) {
                errors.add("[$host] Error: ${e.message}")
            }
        }
        return Pair(false, errors.joinToString("\n"))
    }

    // Step 2 & 3: Verifikasi OTP + PIN
    fun verifyOtpAndPin(
        context: Context,
        rawPhone: String,
        deviceId: String,
        otpRefId: String,
        otpCode: String,
        securityPin: String
    ): Triple<Boolean, String, String> {
        val session = lastOtpSession ?: OtpSession(
            refId = otpRefId,
            phoneUsed = toPlus62(rawPhone),
            baseUrl = "https://agw.ovo.id"
        )

        return try {
            val otpBody = JSONObject().apply {
                put("msisdn", session.phoneUsed)
                put("device_id", deviceId)
                put("otp_ref_id", session.refId)
                put("otp", otpCode.trim())
            }
            val otpReq = buildHeaders(context, deviceId)
                .url("${session.baseUrl}/v3.0/api/auth/customer/login2FA/verify")
                .post(otpBody.toString().toRequestBody(JSON_MEDIA))
                .build()

            val otpToken = client.newCall(otpReq).execute().use { res ->
                val str = res.body?.string() ?: ""
                if (!res.isSuccessful) return Triple(false, "OTP Gagal (HTTP ${res.code}): $str", "")
                val j = JSONObject(str)
                j.optJSONObject("data")?.optString("otp_token")
                    ?: j.optString("otp_token", "")
            }

            val pinBody = JSONObject().apply {
                put("msisdn", session.phoneUsed)
                put("device_id", deviceId)
                put("otp_token", otpToken)
                put("security_code", securityPin.trim())
                put("app_version", VaultStorage.getAppVersion(context))
            }
            val pinReq = buildHeaders(context, deviceId)
                .url("${session.baseUrl}/v3.0/api/auth/customer/loginSecurityCode/verify")
                .post(pinBody.toString().toRequestBody(JSON_MEDIA))
                .build()

            client.newCall(pinReq).execute().use { res ->
                val str = res.body?.string() ?: ""
                if (!res.isSuccessful) return Triple(false, "PIN Gagal (HTTP ${res.code}): $str", "")
                val j = JSONObject(str)
                val data = j.optJSONObject("data") ?: j
                val authToken = data.optString("auth_token")
                    .ifBlank { data.optString("token") }
                    .ifBlank { data.optString("access_token") }
                val refreshToken = data.optString("refresh_token", "")

                if (authToken.isBlank()) {
                    Triple(false, "Token tidak ditemukan: $str", "")
                } else {
                    Triple(true, authToken, refreshToken)
                }
            }
        } catch (e: Exception) {
            Triple(false, "Error jaringan: ${e.message}", "")
        }
    }

    // Cek Saldo OVO Cash & OVO Points
    fun fetchBalance(context: Context, account: OvoAccount): Triple<Boolean, String, String> {
        val hosts = listOf(VaultStorage.getBaseUrl(context), "https://agw.ovo.id").distinct()
        var lastErr = "Gagal mengambil saldo"

        for (host in hosts) {
            val req = buildHeaders(context, account.deviceId, account.authToken)
                .url("$host/wallet/inquiry")
                .get()
                .build()

            try {
                client.newCall(req).execute().use { res ->
                    val str = res.body?.string() ?: ""
                    if (res.isSuccessful) {
                        val json = JSONObject(str)
                        val data = json.optJSONObject("data") ?: json
                        var cashBalance = 0L
                        var pointsBalance = 0L

                        val keys = data.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val wallet = data.optJSONObject(k) ?: continue
                            val type = wallet.optString("card_type", k)
                            val bal = wallet.optLong("card_balance", 0L)
                            if (type.contains("CASH", true) || k == "001") cashBalance = bal
                            if (type.contains("POINT", true) || k == "600") pointsBalance = bal
                        }

                        val formattedCash = "Rp " + NumberFormat.getInstance(Locale("id", "ID")).format(cashBalance)
                        val formattedPoints = NumberFormat.getInstance(Locale("id", "ID")).format(pointsBalance) + " Pts"
                        return Triple(true, formattedCash, formattedPoints)
                    } else {
                        lastErr = "HTTP ${res.code}: $str"
                    }
                }
            } catch (e: Exception) {
                lastErr = "Error: ${e.message}"
            }
        }
        return Triple(false, lastErr, account.ovoPoints)
    }

    // Eksekusi Bayar QRIS
    fun payQris(
        context: Context,
        account: OvoAccount,
        qrisPayload: String,
        amount: Long,
        pin: String
    ): Pair<Boolean, String> {
        val baseUrl = VaultStorage.getBaseUrl(context)
        val body = JSONObject().apply {
            put("qr_data", qrisPayload)
            put("amount", amount)
            put("payment_method", "OVO_CASH")
            put("security_code", pin.trim())
            put("device_id", account.deviceId)
        }

        val req = buildHeaders(context, account.deviceId, account.authToken)
            .url("$baseUrl/wallet/purchase/qr")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()

        return try {
            client.newCall(req).execute().use { res ->
                val str = res.body?.string() ?: ""
                if (res.isSuccessful) {
                    Pair(true, "Pembayaran QRIS Rp $amount berhasil diproses!")
                } else {
                    Pair(false, "Gagal bayar QRIS (HTTP ${res.code}): $str")
                }
            }
        } catch (e: Exception) {
            Pair(false, "Error transaksi: ${e.message}")
        }
    }
}