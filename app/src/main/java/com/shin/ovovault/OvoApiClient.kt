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

    private fun normalizePhone(raw: String): String {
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
            .header("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 14; Pixel 7 Build/UP1A.231005.007)")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json; charset=UTF-8")
        if (!authToken.isNullOrBlank()) {
            builder.header("Authorization", if (authToken.startsWith("Bearer ")) authToken else "Bearer $authToken")
        }
        return builder
    }

    // Step 1: Kirim Nomor HP -> Minta OTP
    fun requestOtp(context: Context, rawPhone: String, deviceId: String): Pair<Boolean, String> {
        val phone = normalizePhone(rawPhone)
        val baseUrl = VaultStorage.getBaseUrl(context)
        val bodyJson = JSONObject().apply {
            put("msisdn", phone)
            put("device_id", deviceId)
        }

        val req = buildHeaders(context, deviceId)
            .url("$baseUrl/v3.0/api/auth/customer/login2FA")
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA))
            .build()

        return try {
            client.newCall(req).execute().use { res ->
                val respStr = res.body?.string() ?: ""
                if (res.isSuccessful) {
                    val json = JSONObject(respStr)
                    val refId = json.optJSONObject("data")?.optString("otp_ref_id")
                        ?: json.optString("otp_ref_id", "ref_ok")
                    Pair(true, refId)
                } else {
                    Pair(false, "HTTP ${res.code}: $respStr")
                }
            }
        } catch (e: Exception) {
            Pair(false, "Koneksi gagal: ${e.message}")
        }
    }

    // Step 2 & 3: Verifikasi OTP + Verifikasi PIN -> Dapatkan Auth Token
    fun verifyOtpAndPin(
        context: Context,
        rawPhone: String,
        deviceId: String,
        otpRefId: String,
        otpCode: String,
        securityPin: String
    ): Triple<Boolean, String, String> {
        val phone = normalizePhone(rawPhone)
        val baseUrl = VaultStorage.getBaseUrl(context)

        val otpBody = JSONObject().apply {
            put("msisdn", phone)
            put("device_id", deviceId)
            put("otp_ref_id", otpRefId)
            put("otp", otpCode.trim())
        }

        val otpReq = buildHeaders(context, deviceId)
            .url("$baseUrl/v3.0/api/auth/customer/login2FA/verify")
            .post(otpBody.toString().toRequestBody(JSON_MEDIA))
            .build()

        return try {
            val otpToken = client.newCall(otpReq).execute().use { res ->
                val str = res.body?.string() ?: ""
                if (!res.isSuccessful) return Triple(false, "OTP Gagal (HTTP ${res.code}): $str", "")
                val j = JSONObject(str)
                j.optJSONObject("data")?.optString("otp_token")
                    ?: j.optString("otp_token", "")
            }

            val pinBody = JSONObject().apply {
                put("msisdn", phone)
                put("device_id", deviceId)
                put("otp_token", otpToken)
                put("security_code", securityPin.trim())
                put("app_version", VaultStorage.getAppVersion(context))
            }

            val pinReq = buildHeaders(context, deviceId)
                .url("$baseUrl/v3.0/api/auth/customer/loginSecurityCode/verify")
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
                    Triple(false, "Token tidak ditemukan di respons: $str", "")
                } else {
                    Triple(true, authToken, refreshToken)
                }
            }
        } catch (e: Exception) {
            Triple(false, "Error jaringan: ${e.message}", "")
        }
    }

    // Cek Saldo OVO Cash & OVO Points via API
    fun fetchBalance(context: Context, account: OvoAccount): Triple<Boolean, String, String> {
        val baseUrl = VaultStorage.getBaseUrl(context)
        val req = buildHeaders(context, account.deviceId, account.authToken)
            .url("$baseUrl/wallet/inquiry")
            .get()
            .build()

        return try {
            client.newCall(req).execute().use { res ->
                val str = res.body?.string() ?: ""
                if (!res.isSuccessful) {
                    return Triple(false, "HTTP ${res.code}: $str", account.ovoPoints)
                }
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
                Triple(true, formattedCash, formattedPoints)
            }
        } catch (e: Exception) {
            Triple(false, "Error: ${e.message}", account.ovoPoints)
        }
    }

    // Eksekusi Bayar QRIS via API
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