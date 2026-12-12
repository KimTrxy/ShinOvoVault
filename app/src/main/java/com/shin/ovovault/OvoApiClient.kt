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
        val isV2: Boolean,
        val refId: String,
        val phoneUsed: String,
        val baseUrl: String
    )

    @Volatile
    private var lastOtpSession: OtpSession? = null

    private fun toLocal08(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return when {
            digits.startsWith("628") -> "0" + digits.substring(2)
            digits.startsWith("8") -> "0$digits"
            else -> digits
        }
    }

    private fun toNoPlus62(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return when {
            digits.startsWith("08") -> "62" + digits.substring(1)
            digits.startsWith("8") -> "62$digits"
            else -> digits
        }
    }

    private fun toPlus62(raw: String): String {
        val noPlus = toNoPlus62(raw)
        return if (noPlus.startsWith("62")) "+$noPlus" else raw.trim()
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

    // Step 1: Prioritaskan v2.0 dengan format nomor lokal 08...
    fun requestOtp(context: Context, rawPhone: String, deviceId: String): Pair<Boolean, String> {
        val baseUrl = VaultStorage.getBaseUrl(context)
        val local08 = toLocal08(rawPhone)
        val noPlus62 = toNoPlus62(rawPhone)
        val plus62 = toPlus62(rawPhone)

        data class Variant(val name: String, val isV2: Boolean, val url: String, val phone: String, val payload: JSONObject)

        val variants = listOf(
            Variant(
                name = "v2_08",
                isV2 = true,
                url = "$baseUrl/v2.0/api/auth/customer/login2FA",
                phone = local08,
                payload = JSONObject().apply {
                    put("mobile", local08)
                    put("deviceId", deviceId)
                }
            ),
            Variant(
                name = "v2_62",
                isV2 = true,
                url = "$baseUrl/v2.0/api/auth/customer/login2FA",
                phone = noPlus62,
                payload = JSONObject().apply {
                    put("mobile", noPlus62)
                    put("deviceId", deviceId)
                }
            ),
            Variant(
                name = "v3_62",
                isV2 = false,
                url = "$baseUrl/v3.0/api/auth/customer/login2FA",
                phone = noPlus62,
                payload = JSONObject().apply {
                    put("msisdn", noPlus62)
                    put("device_id", deviceId)
                    put("channel_code", "SMS")
                }
            ),
            Variant(
                name = "v3_plus62",
                isV2 = false,
                url = "$baseUrl/v3.0/api/auth/customer/login2FA",
                phone = plus62,
                payload = JSONObject().apply {
                    put("msisdn", plus62)
                    put("device_id", deviceId)
                    put("channel_code", "SMS")
                }
            )
        )

        val errors = mutableListOf<String>()
        for (v in variants) {
            val req = buildHeaders(context, deviceId)
                .url(v.url)
                .post(v.payload.toString().toRequestBody(JSON_MEDIA))
                .build()

            try {
                client.newCall(req).execute().use { res ->
                    val respStr = res.body?.string() ?: ""
                    if (res.isSuccessful) {
                        val json = try { JSONObject(respStr) } catch (_: Exception) { JSONObject() }
                        val refId = json.optJSONObject("data")?.optString("otp_ref_id")
                            ?.ifBlank { null }
                            ?: json.optString("otp_ref_id", "ref_ok")
                        lastOtpSession = OtpSession(v.isV2, refId, v.phone, baseUrl)
                        return Pair(true, refId)
                    } else {
                        errors.add("[${v.name}] HTTP ${res.code}: $respStr")
                    }
                }
            } catch (e: Exception) {
                errors.add("[${v.name}] Error: ${e.message}")
            }
        }
        return Pair(false, errors.joinToString("\n"))
    }

    // Step 2 & 3: Verifikasi OTP + PIN menggunakan nomor & jalur yang berhasil saat requestOtp
    fun verifyOtpAndPin(
        context: Context,
        rawPhone: String,
        deviceId: String,
        otpRefId: String,
        otpCode: String,
        securityPin: String
    ): Triple<Boolean, String, String> {
        val session = lastOtpSession ?: OtpSession(
            isV2 = true,
            refId = otpRefId,
            phoneUsed = toLocal08(rawPhone),
            baseUrl = VaultStorage.getBaseUrl(context)
        )

        return try {
            if (session.isV2) {
                val otpBody = JSONObject().apply {
                    put("mobile", session.phoneUsed)
                    put("deviceId", deviceId)
                    put("verificationCode", otpCode.trim())
                }
                val otpReq = buildHeaders(context, deviceId)
                    .url("${session.baseUrl}/v2.0/api/auth/customer/login2FA/verify")
                    .post(otpBody.toString().toRequestBody(JSON_MEDIA))
                    .build()

                val updateToken = client.newCall(otpReq).execute().use { res ->
                    val str = res.body?.string() ?: ""
                    if (!res.isSuccessful) return Triple(false, "OTP v2 Gagal (HTTP ${res.code}): $str", "")
                    val j = JSONObject(str)
                    val d = j.optJSONObject("data") ?: j
                    d.optString("updateAccessToken").ifBlank { d.optString("otp_token") }
                }

                val pinBody = JSONObject().apply {
                    put("mobile", session.phoneUsed)
                    put("deviceId", deviceId)
                    put("securityCode", securityPin.trim())
                    put("updateAccessToken", updateToken)
                    put("message", "")
                }
                val pinReq = buildHeaders(context, deviceId)
                    .url("${session.baseUrl}/v2.0/api/auth/customer/loginSecurityCode/verify")
                    .post(pinBody.toString().toRequestBody(JSON_MEDIA))
                    .build()

                client.newCall(pinReq).execute().use { res ->
                    val str = res.body?.string() ?: ""
                    if (!res.isSuccessful) return Triple(false, "PIN v2 Gagal (HTTP ${res.code}): $str", "")
                    val j = JSONObject(str)
                    val d = j.optJSONObject("data") ?: j
                    val token = d.optString("token").ifBlank { d.optString("auth_token") }
                    if (token.isBlank()) Triple(false, "Token kosong: $str", "") else Triple(true, token, "")
                }
            } else {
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
                    if (!res.isSuccessful) return Triple(false, "OTP v3 Gagal (HTTP ${res.code}): $str", "")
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
                    if (!res.isSuccessful) return Triple(false, "PIN v3 Gagal (HTTP ${res.code}): $str", "")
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