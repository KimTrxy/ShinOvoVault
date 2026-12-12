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

    private fun buildHeaders(
        context: Context,
        deviceId: String,
        authToken: String? = null,
        useBearerPrefix: Boolean = false
    ): Request.Builder {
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
            val raw = authToken.removePrefix("Bearer ").trim()
            val headerVal = if (useBearerPrefix) "Bearer $raw" else raw
            builder.header("Authorization", headerVal)
        }
        return builder
    }

    fun refreshTokenIfPossible(context: Context, account: OvoAccount): OvoAccount? {
        val ref = account.refreshToken.removePrefix("Bearer ").trim()
        if (ref.isBlank()) return null

        val effectiveDevId = VaultStorage.extractDeviceIdFromJwt(account.authToken) ?: account.deviceId
        val baseUrl = VaultStorage.getBaseUrl(context)

        data class RefreshVariant(val url: String, val body: JSONObject, val useBearer: Boolean)
        val variants = listOf(
            RefreshVariant(
                "$baseUrl/v3.0/api/auth/customer/refreshToken",
                JSONObject().apply {
                    put("refresh_token", ref)
                    put("device_id", effectiveDevId)
                },
                true
            ),
            RefreshVariant(
                "https://agw.ovo.id/v3.0/api/auth/customer/refreshToken",
                JSONObject().apply {
                    put("refresh_token", ref)
                    put("device_id", effectiveDevId)
                },
                true
            ),
            RefreshVariant(
                "$baseUrl/v2.0/api/auth/customer/refreshToken",
                JSONObject().apply {
                    put("refreshToken", ref)
                    put("deviceId", effectiveDevId)
                },
                false
            )
        )

        for (v in variants) {
            val req = buildHeaders(context, effectiveDevId, ref, useBearerPrefix = v.useBearer)
                .url(v.url)
                .post(v.body.toString().toRequestBody(JSON_MEDIA))
                .build()

            try {
                client.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val j = JSONObject(res.body?.string() ?: "")
                        val d = j.optJSONObject("data") ?: j
                        val newAuth = d.optString("auth_token")
                            .ifBlank { d.optString("access_token") }
                            .ifBlank { d.optString("token") }
                        val newRef = d.optString("refresh_token")
                            .ifBlank { d.optString("refreshToken") }
                            .ifBlank { ref }
                        if (newAuth.isNotBlank()) {
                            val updated = account.copy(
                                deviceId = effectiveDevId,
                                authToken = newAuth,
                                refreshToken = newRef
                            )
                            VaultStorage.upsertAccount(context, updated)
                            return updated
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    fun fetchBalance(context: Context, account: OvoAccount): Triple<Boolean, String, String> {
        val currentAcc = if (VaultStorage.isTokenExpiringSoon(account.authToken, 720L)) {
            refreshTokenIfPossible(context, account) ?: account
        } else {
            account
        }

        val effectiveDevId = VaultStorage.extractDeviceIdFromJwt(currentAcc.authToken) ?: currentAcc.deviceId
        val customBase = VaultStorage.getBaseUrl(context)

        data class Attempt(val label: String, val url: String, val bearer: Boolean)
        val attempts = listOf(
            Attempt("front_raw", "$customBase/v1.0/api/front/", false),
            Attempt("inquiry_raw", "$customBase/wallet/inquiry", false),
            Attempt("inquiry_bearer", "$customBase/wallet/inquiry", true),
            Attempt("agw_v2_bearer", "https://agw.ovo.id/wallet/v2/inquiry", true),
            Attempt("agw_v1_bearer", "https://agw.ovo.id/api/v1/wallet/inquiry", true)
        )

        var lastSummary = ""

        for (att in attempts) {
            val req = buildHeaders(context, effectiveDevId, currentAcc.authToken, useBearerPrefix = att.bearer)
                .url(att.url)
                .get()
                .build()

            try {
                client.newCall(req).execute().use { res ->
                    val str = res.body?.string() ?: ""
                    if (res.isSuccessful) {
                        return parseWalletResponse(str, currentAcc.ovoPoints)
                    } else {
                        lastSummary = "[${att.label}] HTTP ${res.code}: ${str.take(140)}"
                    }
                }
            } catch (e: Exception) {
                lastSummary = "[${att.label}] Error: ${e.message}"
            }
        }

        val refreshed = refreshTokenIfPossible(context, currentAcc)
        if (refreshed != null && refreshed.authToken != currentAcc.authToken) {
            for (att in attempts.take(3)) {
                val req = buildHeaders(context, effectiveDevId, refreshed.authToken, useBearerPrefix = att.bearer)
                    .url(att.url)
                    .get()
                    .build()
                try {
                    client.newCall(req).execute().use { res ->
                        val str = res.body?.string() ?: ""
                        if (res.isSuccessful) return parseWalletResponse(str, refreshed.ovoPoints)
                    }
                } catch (_: Exception) {}
            }
        }

        val jwtDiag = VaultStorage.getJwtDiagnosticInfo(currentAcc.authToken)
        return Triple(false, "$lastSummary ($jwtDiag)", currentAcc.ovoPoints)
    }

    private fun parseWalletResponse(str: String, fallbackPoints: String): Triple<Boolean, String, String> {
        val json = JSONObject(str)
        val root = json.optJSONObject("data") ?: json
        val balanceContainer = root.optJSONObject("balance") ?: root

        var cashBalance = 0L
        var pointsBalance = 0L

        val keys = balanceContainer.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val wallet = balanceContainer.optJSONObject(k) ?: continue
            val type = wallet.optString("card_type", k)
            val bal = wallet.optLong("card_balance", 0L)
            if (type.contains("CASH", true) || k == "001") cashBalance = bal
            if (type.contains("POINT", true) || k == "600") pointsBalance = bal
        }

        val formattedCash = "Rp " + NumberFormat.getInstance(Locale("id", "ID")).format(cashBalance)
        val formattedPoints = NumberFormat.getInstance(Locale("id", "ID")).format(pointsBalance) + " Pts"
        return Triple(true, formattedCash, formattedPoints)
    }

    fun payQris(
        context: Context,
        account: OvoAccount,
        qrisPayload: String,
        amount: Long,
        pin: String
    ): Pair<Boolean, String> {
        val activeAcc = if (VaultStorage.isTokenExpiringSoon(account.authToken, 360L)) {
            refreshTokenIfPossible(context, account) ?: account
        } else {
            account
        }
        val effectiveDevId = VaultStorage.extractDeviceIdFromJwt(activeAcc.authToken) ?: activeAcc.deviceId
        val baseUrl = VaultStorage.getBaseUrl(context)
        val body = JSONObject().apply {
            put("qr_data", qrisPayload)
            put("amount", amount)
            put("payment_method", "OVO_CASH")
            put("security_code", pin.trim())
            put("device_id", effectiveDevId)
        }

        val req = buildHeaders(context, effectiveDevId, activeAcc.authToken, useBearerPrefix = false)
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