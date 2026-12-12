package com.shin.ovovault

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class OvoAccount(
    val id: String,
    val label: String,
    val phone: String,
    val deviceId: String,
    val authToken: String,
    val refreshToken: String = "",
    val ovoCash: String = "Rp -",
    val ovoPoints: String = "0",
    val lastUpdated: Long = 0L
)

object VaultStorage {

    private const val PREF_NAME = "shin_ovo_api_vault"
    private const val KEY_ACCOUNTS = "saved_accounts_json"
    private const val KEY_ACTIVE_ID = "active_account_id"
    private const val KEY_BASE_URL = "api_base_url"
    private const val KEY_APP_VERSION = "api_app_version"

    fun decodeJwtClaims(jwt: String): JSONObject? {
        return try {
            val clean = jwt.removePrefix("Bearer ").trim()
            val parts = clean.split(".")
            if (parts.size < 2) return null
            val bytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            JSONObject(String(bytes, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    private fun isLikelyThirdPartyJwt(jwt: String): Boolean {
        val claims = decodeJwtClaims(jwt) ?: return false
        val iss = claims.optString("iss", "").lowercase()
        val aud = claims.optString("aud", "").lowercase()
        val blocked = listOf("firebase", "google", "sentry", "appsflyer", "adjust", "onesignal", "braze")
        return blocked.any { iss.contains(it) || aud.contains(it) }
    }

    fun getJwtDiagnosticInfo(jwt: String): String {
        val claims = decodeJwtClaims(jwt) ?: return "Non-JWT"
        val iss = claims.optString("iss", "-").take(24)
        val exp = claims.optLong("exp", 0L)
        val expStr = if (exp > 0L) {
            SimpleDateFormat("dd/MM/yy HH:mm", Locale.getDefault()).format(Date(exp * 1000L))
        } else "-"
        return "iss=$iss, exp=$expStr"
    }

    fun extractDeviceIdFromJwt(jwt: String): String? {
        val claims = decodeJwtClaims(jwt) ?: return null
        return listOf("did", "device_id", "deviceId", "uuid")
            .map { claims.optString(it, "") }
            .firstOrNull { it.isNotBlank() }
    }

    fun isTokenExpiringSoon(jwt: String, thresholdMinutes: Long = 720L): Boolean {
        val claims = decodeJwtClaims(jwt) ?: return false
        val exp = claims.optLong("exp", 0L)
        if (exp <= 0L) return false
        val remainingMillis = (exp * 1000L) - System.currentTimeMillis()
        return remainingMillis < (thresholdMinutes * 60_000L)
    }

    fun getTokenExpiryStatus(jwt: String): Pair<Boolean, String> {
        val claims = decodeJwtClaims(jwt) ?: return Pair(false, "Token Non-JWT")
        val exp = claims.optLong("exp", 0L)
        if (exp <= 0L) return Pair(false, "Token Aktif")
        val expMillis = exp * 1000L
        val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(expMillis))
        return if (expMillis < System.currentTimeMillis()) {
            Pair(true, "Kedaluwarsa ($fmt)")
        } else {
            Pair(false, "Aktif s/d $fmt")
        }
    }

    fun getBaseUrl(context: Context): String {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BASE_URL, "https://api.ovo.id") ?: "https://api.ovo.id"
    }

    fun getAppVersion(context: Context): String {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APP_VERSION, "3.128.0") ?: "3.128.0"
    }

    fun saveApiConfig(context: Context, baseUrl: String, appVersion: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_BASE_URL, baseUrl.trim().trimEnd('/'))
            .putString(KEY_APP_VERSION, appVersion.trim())
            .apply()
    }

    fun getAccounts(context: Context): MutableList<OvoAccount> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ACCOUNTS, "[]") ?: "[]"
        val list = mutableListOf<OvoAccount>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    OvoAccount(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        label = obj.optString("label", "Akun ${i + 1}"),
                        phone = obj.optString("phone", "-"),
                        deviceId = obj.optString("deviceId", UUID.randomUUID().toString()),
                        authToken = obj.optString("authToken", ""),
                        refreshToken = obj.optString("refreshToken", ""),
                        ovoCash = obj.optString("ovoCash", "Rp -"),
                        ovoPoints = obj.optString("ovoPoints", "0"),
                        lastUpdated = obj.optLong("lastUpdated", 0L)
                    )
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return list
    }

    private fun saveAccounts(context: Context, accounts: List<OvoAccount>) {
        val arr = JSONArray()
        for (acc in accounts) {
            val obj = JSONObject().apply {
                put("id", acc.id)
                put("label", acc.label)
                put("phone", acc.phone)
                put("deviceId", acc.deviceId)
                put("authToken", acc.authToken)
                put("refreshToken", acc.refreshToken)
                put("ovoCash", acc.ovoCash)
                put("ovoPoints", acc.ovoPoints)
                put("lastUpdated", acc.lastUpdated)
            }
            arr.put(obj)
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_ACCOUNTS, arr.toString()).apply()
    }

    fun exportAccountsJson(context: Context): String {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ACCOUNTS, "[]") ?: "[]"
    }

    fun importAccountsJson(context: Context, rawJson: String): Int {
        val arr = JSONArray(rawJson.trim())
        var count = 0
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val token = obj.optString("authToken", "")
            if (token.isBlank()) continue
            upsertAccount(
                context,
                OvoAccount(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    label = obj.optString("label", "Akun_${i + 1}"),
                    phone = obj.optString("phone", "-"),
                    deviceId = obj.optString("deviceId", UUID.randomUUID().toString()),
                    authToken = token,
                    refreshToken = obj.optString("refreshToken", ""),
                    ovoCash = obj.optString("ovoCash", "Rp -"),
                    ovoPoints = obj.optString("ovoPoints", "0"),
                    lastUpdated = obj.optLong("lastUpdated", 0L)
                )
            )
            count++
        }
        return count
    }

    fun upsertAccount(context: Context, account: OvoAccount) {
        val list = getAccounts(context)
        val idx = list.indexOfFirst { it.id == account.id || it.label == account.label }
        if (idx >= 0) {
            list[idx] = account
        } else {
            list.add(account)
        }
        saveAccounts(context, list)
        if (getActiveAccountId(context).isEmpty()) {
            setActiveAccountId(context, account.id)
        }
    }

    fun deleteAccount(context: Context, id: String) {
        val list = getAccounts(context).filterNot { it.id == id }
        saveAccounts(context, list)
        if (getActiveAccountId(context) == id) {
            setActiveAccountId(context, list.firstOrNull()?.id ?: "")
        }
    }

    fun getActiveAccountId(context: Context): String {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ACTIVE_ID, "") ?: ""
    }

    fun setActiveAccountId(context: Context, id: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_ACTIVE_ID, id).apply()
    }

    fun getActiveAccount(context: Context): OvoAccount? {
        val activeId = getActiveAccountId(context)
        val list = getAccounts(context)
        return list.find { it.id == activeId } ?: list.firstOrNull()
    }

    private fun escapeSingleQuotes(str: String): String {
        return "'" + str.replace("'", "'\\''") + "'"
    }

    private fun runRootCommand(cmd: String): Pair<Int, String> {
        return try {
            val wrapped = """
                if command -v nsenter >/dev/null 2>&1; then
                    nsenter -t 1 -m -- sh -c ${escapeSingleQuotes(cmd)}
                else
                    sh -c ${escapeSingleQuotes(cmd)}
                fi
            """.trimIndent()
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", wrapped))
            val out = proc.inputStream.bufferedReader().readText()
            val code = proc.waitFor()
            Pair(code, out)
        } catch (e: Exception) {
            Pair(-1, "")
        }
    }

    private fun resolveTreeUriToPath(treeUri: Uri): String? {
        val docId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: Exception) {
            return null
        }
        val parts = docId.split(":", limit = 2)
        val volume = parts[0]
        val relPath = if (parts.size > 1) parts[1].trim('/') else ""
        val candidates = if (volume.equals("primary", ignoreCase = true)) {
            listOf(
                if (relPath.isEmpty()) "/storage/emulated/0" else "/storage/emulated/0/$relPath",
                if (relPath.isEmpty()) "/sdcard" else "/sdcard/$relPath"
            )
        } else {
            listOf(
                if (relPath.isEmpty()) "/storage/$volume" else "/storage/$volume/$relPath"
            )
        }
        return candidates.firstOrNull { runRootCommand("[ -d ${escapeSingleQuotes(it)} ]").first == 0 }
    }

    fun importTokensFromBackupFolder(context: Context, treeUri: Uri): String {
        val parentPath = resolveTreeUriToPath(treeUri)
            ?: return "Gagal membaca path folder. Pastikan akses root diizinkan."

        val (code, out) = runRootCommand("find ${escapeSingleQuotes(parentPath)} -mindepth 1 -maxdepth 1 -type d | sort")
        if (code != 0 || out.isBlank()) {
            return "Tidak ditemukan subfolder akun di dalam folder tersebut."
        }

        val jwtRegex = Regex("""eyJ[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{15,}""")
        val keyedEntryRegex = Regex("""<string name="([^"]+)">([^<]+)</string>""")
        val phoneRegex = Regex("""(?:\+62|62|0)8[1-9][0-9]{7,10}""")
        val uuidRegex = Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")

        var imported = 0
        var keystoreEncrypted = 0
        var emptyOrUnreadable = 0
        val stageDir = "/data/local/tmp/shin_xml_stage"

        for (subDir in out.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            val label = subDir.substringAfterLast("/")
            val qSub = escapeSingleQuotes(subDir)

            val extractAndReadCmd = """
                rm -rf "$stageDir" && mkdir -p "$stageDir" && \
                for f in $qSub/*.tar.gz $qSub/*.tgz $qSub/*.tar; do
                    [ -f "${'$'}f" ] && tar -xf "${'$'}f" -C "$stageDir" 2>/dev/null
                done; \
                for f in $qSub/*.tar.zst $qSub/*.zst; do
                    if [ -f "${'$'}f" ]; then
                        if command -v zstd >/dev/null 2>&1; then
                            zstd -dc "${'$'}f" | tar -xf - -C "$stageDir" 2>/dev/null
                        elif [ -x /data/adb/magisk/busybox ]; then
                            /data/adb/magisk/busybox zstd -dc "${'$'}f" 2>/dev/null | tar -xf - -C "$stageDir" 2>/dev/null
                        fi
                    fi
                done; \
                for f in $qSub/*.zip; do
                    if [ -f "${'$'}f" ]; then
                        unzip -qo "${'$'}f" -d "$stageDir" 2>/dev/null || /data/adb/magisk/busybox unzip -qo "${'$'}f" -d "$stageDir" 2>/dev/null
                    fi
                done; \
                find $qSub "$stageDir" -maxdepth 6 -name '*.xml' -exec cat {} + 2>/dev/null; \
                rm -rf "$stageDir"
            """.trimIndent()

            val (_, xmlDump) = runRootCommand(extractAndReadCmd)

            var explicitAuth = ""
            var explicitRefresh = ""
            var explicitDevId = ""

            for (m in keyedEntryRegex.findAll(xmlDump)) {
                val k = m.groupValues[1].lowercase()
                val v = m.groupValues[2].trim()
                if (k.contains("refresh") && v.length > 20) explicitRefresh = v
                if ((k.contains("auth_token") || k.contains("access_token") || k == "token" || k == "user_token") && v.length > 20) {
                    explicitAuth = v
                }
                if (k.contains("device") && v.length >= 16) explicitDevId = v
            }

            val candidateJwts = jwtRegex.findAll(xmlDump)
                .map { it.value }
                .distinct()
                .filterNot { isLikelyThirdPartyJwt(it) }
                .sortedByDescending { decodeJwtClaims(it)?.optLong("exp", 0L) ?: 0L }
                .toList()

            val token = explicitAuth.ifBlank { candidateJwts.firstOrNull() ?: "" }
            val refToken = explicitRefresh.ifBlank {
                candidateJwts.firstOrNull { it != token } ?: ""
            }

            if (token.isNotBlank()) {
                val claims = decodeJwtClaims(token)
                val claimPhone = listOf("msisdn", "phone", "mobile")
                    .map { claims?.optString(it, "") ?: "" }
                    .firstOrNull { it.isNotBlank() }
                val phone = claimPhone ?: phoneRegex.find(xmlDump)?.value ?: "-"
                val devId = extractDeviceIdFromJwt(token)
                    ?: explicitDevId.ifBlank { null }
                    ?: uuidRegex.find(xmlDump)?.value
                    ?: UUID.randomUUID().toString()

                upsertAccount(
                    context,
                    OvoAccount(
                        id = UUID.randomUUID().toString(),
                        label = label,
                        phone = phone,
                        deviceId = devId,
                        authToken = token,
                        refreshToken = refToken
                    )
                )
                imported++
            } else if (xmlDump.contains("__androidx_security_crypto_encrypted_prefs")) {
                keystoreEncrypted++
            } else {
                emptyOrUnreadable++
            }
        }

        return "Impor: $imported berhasil | $keystoreEncrypted terenkripsi | $emptyOrUnreadable kosong."
    }
}