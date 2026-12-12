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
        val idx = list.indexOfFirst {
            it.id == account.id ||
                (account.phone != "-" && it.phone == account.phone) ||
                it.label == account.label
        }
        if (idx >= 0) {
            val existing = list[idx]
            val mergedLabel = if (account.label.startsWith("OVO_") && !existing.label.startsWith("OVO_")) {
                existing.label
            } else {
                account.label
            }
            val mergedRefresh = account.refreshToken.ifBlank { existing.refreshToken }
            list[idx] = account.copy(id = existing.id, label = mergedLabel, refreshToken = mergedRefresh)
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

    fun deleteExpiredAccounts(context: Context): Int {
        val all = getAccounts(context)
        val activeOnly = all.filterNot { getTokenExpiryStatus(it.authToken).first }
        val removed = all.size - activeOnly.size
        saveAccounts(context, activeOnly)
        if (activeOnly.none { it.id == getActiveAccountId(context) }) {
            setActiveAccountId(context, activeOnly.firstOrNull()?.id ?: "")
        }
        return removed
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

    private fun buildNestedExtractSnippet(qSourceDir: String, stageDir: String): String {
        return """
            BB=""
            for b in /data/adb/magisk/busybox /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox; do
                if [ -x "${'$'}b" ]; then BB="${'$'}b"; break; fi
            done
            rm -rf "$stageDir" && mkdir -p "$stageDir"
            extract_one() {
                af="${'$'}1"
                dest="${'$'}2"
                case "${'$'}af" in
                    *.tar.zst|*.zst)
                        if command -v zstd >/dev/null 2>&1; then
                            zstd -dc "${'$'}af" 2>/dev/null | tar -xf - -C "${'$'}dest" 2>/dev/null
                        elif [ -n "${'$'}BB" ]; then
                            "${'$'}BB" zstd -dc "${'$'}af" 2>/dev/null | "${'$'}BB" tar -xf - -C "${'$'}dest" 2>/dev/null
                        fi
                        ;;
                    *.tar.gz|*.tgz)
                        tar -xzf "${'$'}af" -C "${'$'}dest" 2>/dev/null || { [ -n "${'$'}BB" ] && "${'$'}BB" tar -xzf "${'$'}af" -C "${'$'}dest" 2>/dev/null; }
                        ;;
                    *.tar.lz4|*.lz4)
                        if command -v lz4 >/dev/null 2>&1; then
                            lz4 -dc "${'$'}af" 2>/dev/null | tar -xf - -C "${'$'}dest" 2>/dev/null
                        elif [ -n "${'$'}BB" ]; then
                            "${'$'}BB" lz4 -dc "${'$'}af" 2>/dev/null | "${'$'}BB" tar -xf - -C "${'$'}dest" 2>/dev/null
                        fi
                        ;;
                    *.tar)
                        tar -xf "${'$'}af" -C "${'$'}dest" 2>/dev/null || { [ -n "${'$'}BB" ] && "${'$'}BB" tar -xf "${'$'}af" -C "${'$'}dest" 2>/dev/null; }
                        ;;
                    *.zip)
                        unzip -qo "${'$'}af" -d "${'$'}dest" 2>/dev/null || { [ -n "${'$'}BB" ] && "${'$'}BB" unzip -qo "${'$'}af" -C "${'$'}dest" 2>/dev/null; }
                        ;;
                esac
            }
            find $qSourceDir -maxdepth 4 -type f 2>/dev/null | while IFS= read -r f; do
                extract_one "${'$'}f" "$stageDir"
            done
            for pass in 1 2; do
                find "$stageDir" -maxdepth 7 -type f \( -name '*.tar.gz' -o -name '*.tgz' -o -name '*.tar.zst' -o -name '*.zst' -o -name '*.tar.lz4' -o -name '*.lz4' -o -name '*.tar' -o -name '*.zip' \) 2>/dev/null | while IFS= read -r nf; do
                    extract_one "${'$'}nf" "$stageDir"
                    rm -f "${'$'}nf" 2>/dev/null
                done
            done
        """.trimIndent()
    }

    private fun unescapeXmlText(raw: String): String {
        return raw
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    private fun parseAccountFromRawDump(rawInput: String, fallbackLabel: String): OvoAccount? {
        val rawDump = unescapeXmlText(rawInput)
        val jwtRegex = Regex("""eyJ[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{15,}""")
        val keyedEntryRegex = Regex("""<string name="([^"]+)">([^<]+)</string>""")
        val jsonKvRegex = Regex(""""([^"]+)"\s*:\s*"([^"]{12,})"""")
        val phoneRegex = Regex("""(?:\+62|62|0)8[1-9][0-9]{7,10}""")
        val uuidRegex = Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")

        var explicitAuth = ""
        var explicitRefresh = ""
        var explicitDevId = ""

        val pairs = mutableListOf<Pair<String, String>>()
        keyedEntryRegex.findAll(rawDump).forEach { pairs.add(Pair(it.groupValues[1], it.groupValues[2])) }
        jsonKvRegex.findAll(rawDump).forEach { pairs.add(Pair(it.groupValues[1], it.groupValues[2])) }

        val lines = rawDump.lines().map { it.trim() }.filter { it.isNotEmpty() }
        for (i in 0 until lines.size - 1) {
            val k = lines[i]
            val v = lines[i + 1]
            if (k.length in 2..40 && v.length >= 16 && !v.startsWith("<")) {
                pairs.add(Pair(k, v))
            }
        }

        for ((rawKey, rawVal) in pairs) {
            val k = rawKey.lowercase()
            val v = rawVal.trim()
            if ((k.contains("refresh") || k == "rt" || k == "r_token" || k.contains("renew")) && v.length >= 16) {
                explicitRefresh = v
            }
            if ((k.contains("auth_token") || k.contains("access_token") || k == "token" || k == "user_token" || k == "jwt") && v.length > 20) {
                explicitAuth = v
            }
            if (k.contains("device") && v.length >= 16) {
                explicitDevId = v
            }
        }

        val candidateJwts = jwtRegex.findAll(rawDump)
            .map { it.value }
            .distinct()
            .filterNot { isLikelyThirdPartyJwt(it) }
            .sortedByDescending { decodeJwtClaims(it)?.optLong("exp", 0L) ?: 0L }
            .toList()

        val token = explicitAuth.ifBlank { candidateJwts.firstOrNull() ?: "" }
        if (token.isBlank()) return null

        val refToken = explicitRefresh.ifBlank {
            candidateJwts.firstOrNull { it != token } ?: ""
        }

        val claims = decodeJwtClaims(token)
        val claimPhone = listOf("msisdn", "phone", "mobile")
            .map { claims?.optString(it, "") ?: "" }
            .firstOrNull { it.isNotBlank() }
        val phone = claimPhone ?: phoneRegex.find(rawDump)?.value ?: "-"
        val devId = extractDeviceIdFromJwt(token)
            ?: explicitDevId.ifBlank { null }
            ?: uuidRegex.find(rawDump)?.value
            ?: UUID.randomUUID().toString()

        val finalLabel = if (fallbackLabel.startsWith("OVO_") && phone != "-") {
            "OVO_$phone"
        } else {
            fallbackLabel
        }

        return OvoAccount(
            id = UUID.randomUUID().toString(),
            label = finalLabel,
            phone = phone,
            deviceId = devId,
            authToken = token,
            refreshToken = refToken
        )
    }

    fun inspectSingleBackupFolder(folderUri: Uri): String {
        val srcPath = resolveTreeUriToPath(folderUri)
            ?: return "Gagal membaca path folder."
        val qSrc = escapeSingleQuotes(srcPath)
        val stageDir = "/data/local/tmp/shin_inspect_stage"
        val extractSnippet = buildNestedExtractSnippet(qSrc, stageDir)

        val cmd = """
            $extractSnippet
            echo "=== FILE DALAM FOLDER ==="
            find $qSrc -maxdepth 4 -type f 2>/dev/null | sed "s|$srcPath/||" | head -n 25
            echo "=== FILE HASIL EKSTRAK NESTED ==="
            find "$stageDir" -maxdepth 7 -type f 2>/dev/null | sed "s|$stageDir/||" | head -n 40
            echo "=== DATA TERBACA ==="
            find $qSrc "$stageDir" -maxdepth 8 -type f -size -3M ! -name '*.so' ! -name '*.dex' ! -name '*.apk' ! -name '*.png' ! -name '*.jpg' ! -name '*.webp' 2>/dev/null | while IFS= read -r f; do
                tr -cs '\40-\176' '\12' < "${'$'}f" 2>/dev/null
                echo ""
            done
            rm -rf "$stageDir"
        """.trimIndent()

        val (_, out) = runRootCommand(cmd)
        val parts = out.split("=== DATA TERBACA ===")
        val fileTree = parts.firstOrNull()?.trim() ?: "-"
        val rawDump = unescapeXmlText(parts.getOrNull(1) ?: "")

        val xmlKeys = Regex("""<string name="([^"]+)">([^<]*)</string>""")
            .findAll(rawDump)
            .map { "${it.groupValues[1]} (len=${it.groupValues[2].length})" }
            .distinct()
            .take(40)
            .toList()

        val abxTokens = rawDump.lines()
            .map { it.trim() }
            .filter { it.length >= 4 && !it.startsWith("===") && !it.startsWith("data/") }
            .distinct()
            .map { if (it.length > 32) "${it.take(26)}... (len=${it.length})" else it }
            .take(45)
            .toList()

        val jwtCount = Regex("""eyJ[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{15,}""")
            .findAll(rawDump)
            .map { it.value }
            .distinct()
            .filterNot { isLikelyThirdPartyJwt(it) }
            .count()

        return buildString {
            appendLine("Folder: $srcPath")
            appendLine("JWT OVO terdeteksi: $jwtCount")
            appendLine()
            appendLine(fileTree)
            appendLine()
            appendLine("=== XML KEYS ===")
            appendLine(if (xmlKeys.isEmpty()) "(tidak ada)" else xmlKeys.joinToString("\n"))
            appendLine()
            appendLine("=== STRING / ABX ENTRIES ===")
            appendLine(if (abxTokens.isEmpty()) "(tidak ada)" else abxTokens.joinToString("\n"))
        }
    }

    fun restoreFolderToOfficialOvo(context: Context, folderUri: Uri): Pair<Boolean, String> {
        val srcPath = resolveTreeUriToPath(folderUri)
            ?: return Pair(false, "Gagal membaca path folder backup.")

        val targetDir = listOf("/data/data/ovo.id", "/data/user/0/ovo.id")
            .firstOrNull { runRootCommand("[ -d ${escapeSingleQuotes(it)} ]").first == 0 }
            ?: return Pair(false, "Aplikasi OVO resmi (ovo.id) belum terpasang di HP ini.")

        val qSrc = escapeSingleQuotes(srcPath)
        val qTarget = escapeSingleQuotes(targetDir)
        val stageDir = "/data/local/tmp/shin_ovo_restore_stage"
        val extractSnippet = buildNestedExtractSnippet(qSrc, stageDir)

        val restoreCmd = """
            am force-stop ovo.id && \
            pm clear ovo.id >/dev/null 2>&1 && \
            $extractSnippet
            for sub in shared_prefs databases files no_backup; do
                found_sub=${'$'}(find $qSrc "$stageDir" -maxdepth 7 -type d -name "${'$'}sub" 2>/dev/null | head -n 1)
                if [ -n "${'$'}found_sub" ]; then
                    rm -rf $qTarget/${'$'}sub && cp -a "${'$'}found_sub" $qTarget/
                fi
            done; \
            uid=${'$'}(stat -c '%u' $qTarget 2>/dev/null); \
            if [ -n "${'$'}uid" ]; then
                chown -R "${'$'}uid:${'$'}uid" $qTarget/shared_prefs $qTarget/databases $qTarget/files $qTarget/no_backup 2>/dev/null
            fi; \
            restorecon -RF $qTarget 2>/dev/null; \
            rm -rf "$stageDir"; \
            monkey -p ovo.id -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
        """.trimIndent()

        val (code, out) = runRootCommand(restoreCmd)
        val folderName = srcPath.substringAfterLast("/")
        return if (code == 0) {
            Pair(true, "Backup '$folderName' dipulihkan ke ovo.id! Tunggu OVO terbuka & refresh otomatis, lalu tekan '3. Tarik Sesi Aktif'.")
        } else {
            Pair(false, "Gagal restore ke ovo.id: $out")
        }
    }

    // Baca token terdekripsi langsung dari RAM proses ovo.id (/proc/<PID>/mem) + cadangan disk
    fun harvestFromOfficialOvoApp(
        context: Context,
        customLabel: String,
        resetOfficialAppAfter: Boolean
    ): Pair<Boolean, String> {
        val label = customLabel.trim().ifBlank { "OVO_${System.currentTimeMillis() % 100000}" }

        // 1. Prioritas utama: Baca dari RAM proses ovo.id yang sedang berjalan (bypass ovo_encrypted_prefs.xml)
        val ramDumpCmd = """
            PID=${'$'}(pidof ovo.id 2>/dev/null | awk '{print ${'$'}1}')
            [ -z "${'$'}PID" ] && PID=${'$'}(ps -A 2>/dev/null | grep -E '[[:space:]]ovo\.id$' | awk '{print ${'$'}2}' | head -n 1)
            echo "OVO_PID=${'$'}PID"
            if [ -n "${'$'}PID" ] && [ -r "/proc/${'$'}PID/maps" ]; then
                while IFS= read -r line; do
                    case "${'$'}line" in
                        *" rw-p "*)
                            case "${'$'}line" in
                                *dalvik*|*anon*|*malloc*|*scudo*|*\[heap\]*)
                                    range="${'$'}{line%% *}"
                                    s_hex="${'$'}{range%-*}"
                                    e_hex="${'$'}{range#*-}"
                                    s_dec=${'$'}((0x${'$'}s_hex))
                                    e_dec=${'$'}((0x${'$'}e_hex))
                                    size=${'$'}((e_dec - s_dec))
                                    if [ "${'$'}size" -gt 0 ] && [ "${'$'}size" -le 67108864 ]; then
                                        skip=${'$'}((s_dec / 4096))
                                        cnt=${'$'}((size / 4096))
                                        dd if="/proc/${'$'}PID/mem" bs=4096 skip="${'$'}skip" count="${'$'}cnt" 2>/dev/null | tr -cs '\40-\176' '\12' | grep -E 'eyJ[A-Za-z0-9_-]{15,}|refresh|device_id|msisdn|auth_token|access_token'
                                    fi
                                    ;;
                            esac
                            ;;
                    esac
                done < "/proc/${'$'}PID/maps"
            fi
        """.trimIndent()

        val (_, ramOut) = runRootCommand(ramDumpCmd)
        val pidDetected = ramOut.lines().firstOrNull { it.startsWith("OVO_PID=") }?.substringAfter("=")?.trim() ?: ""
        var parsed = parseAccountFromRawDump(ramOut, label)

        // 2. Cadangan: Baca dari file penyimpanan jika tidak ketemu di RAM
        if (parsed == null) {
            val candidateDirs = listOf(
                "/data/data/ovo.id",
                "/data/user/0/ovo.id",
                "/data/user/999/ovo.id",
                "/data/user/10/ovo.id"
            )
            val existingDirs = candidateDirs.filter {
                runRootCommand("[ -d ${escapeSingleQuotes(it)} ]").first == 0
            }
            if (existingDirs.isNotEmpty()) {
                val diskDumpCmd = existingDirs.joinToString("; ") { dir ->
                    val qDir = escapeSingleQuotes(dir)
                    """
                        find $qDir/shared_prefs $qDir/databases $qDir/files $qDir/no_backup -maxdepth 4 -type f -size -3M 2>/dev/null | while IFS= read -r f; do
                            tr -cs '\40-\176' '\12' < "${'$'}f" 2>/dev/null
                            echo ""
                        done
                    """.trimIndent()
                }
                val (_, diskOut) = runRootCommand(diskDumpCmd)
                parsed = parseAccountFromRawDump(diskOut, label)
            }
        }

        if (parsed == null) {
            return if (pidDetected.isBlank()) {
                Pair(false, "Proses ovo.id tidak aktif di RAM. Buka APK OVO resmi sampai halaman beranda (jangan di-close), lalu tekan Tarik Sesi.")
            } else {
                Pair(false, "Token OVO belum muncul di memori (PID=$pidDetected). Buka menu Profil/Saldo di APK OVO resmi dulu lalu coba lagi.")
            }
        }

        upsertAccount(context, parsed)
        setActiveAccountId(context, parsed.id)

        if (resetOfficialAppAfter) {
            runRootCommand("am force-stop ovo.id; pm clear ovo.id")
        }

        val refStatus = if (parsed.refreshToken.isNotBlank()) " + RefreshToken" else ""
        val resetNote = if (resetOfficialAppAfter) " & data ovo.id di-reset." else "."
        return Pair(true, "Berhasil tarik sesi '${parsed.label}' (${parsed.phone}$refStatus)$resetNote")
    }

    fun importTokensFromBackupFolder(context: Context, treeUri: Uri): String {
        val parentPath = resolveTreeUriToPath(treeUri)
            ?: return "Gagal membaca path folder. Pastikan akses root diizinkan."

        val (code, out) = runRootCommand("find ${escapeSingleQuotes(parentPath)} -mindepth 1 -maxdepth 1 -type d | sort")
        if (code != 0 || out.isBlank()) {
            return "Tidak ditemukan subfolder akun di dalam folder tersebut."
        }

        var imported = 0
        var withRefresh = 0
        var keystoreEncrypted = 0
        var emptyOrUnreadable = 0
        val stageDir = "/data/local/tmp/shin_xml_stage"

        for (subDir in out.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            val label = subDir.substringAfterLast("/")
            val qSub = escapeSingleQuotes(subDir)
            val extractSnippet = buildNestedExtractSnippet(qSub, stageDir)

            val extractAndReadCmd = """
                $extractSnippet
                find $qSub "$stageDir" -maxdepth 8 -type f -size -3M ! -name '*.so' ! -name '*.dex' ! -name '*.apk' ! -name '*.png' ! -name '*.jpg' ! -name '*.webp' ! -name '*.tar*' ! -name '*.zst' ! -name '*.zip' ! -name '*.lz4' 2>/dev/null | while IFS= read -r f; do
                    tr -cs '\40-\176' '\12' < "${'$'}f" 2>/dev/null
                    echo ""
                done
                rm -rf "$stageDir"
            """.trimIndent()

            val (_, rawDump) = runRootCommand(extractAndReadCmd)
            val parsed = parseAccountFromRawDump(rawDump, label)

            if (parsed != null) {
                if (parsed.refreshToken.isNotBlank()) withRefresh++
                upsertAccount(context, parsed)
                imported++
            } else if (rawDump.contains("__androidx_security_crypto_encrypted_prefs")) {
                keystoreEncrypted++
            } else {
                emptyOrUnreadable++
            }
        }

        return "Impor: $imported akun ($withRefresh punya RefreshToken) | $keystoreEncrypted Keystore | $emptyOrUnreadable kosong."
    }
}