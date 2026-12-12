package com.shin.ovovault

import android.net.Uri
import android.provider.DocumentsContract
import java.io.File

object AccountBackupManager {

    private const val TARGET_PKG = "ovo.id"
    private const val BACKUP_DIR = "/data/local/tmp/shin_ovo_backups"

    private fun escapeSingleQuotes(str: String): String {
        return "'" + str.replace("'", "'\\''") + "'"
    }

    fun runRootCommand(cmd: String): Pair<Int, String> {
        return try {
            val wrappedCmd = """
                if command -v nsenter >/dev/null 2>&1; then
                    nsenter -t 1 -m -- sh -c ${escapeSingleQuotes(cmd)}
                else
                    sh -c ${escapeSingleQuotes(cmd)}
                fi
            """.trimIndent()
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", wrappedCmd))
            val output = process.inputStream.bufferedReader().readText()
            val error = process.errorStream.bufferedReader().readText()
            val exitCode = process.waitFor()
            val combined = listOf(output.trim(), error.trim()).filter { it.isNotEmpty() }.joinToString("\n")
            Pair(exitCode, combined)
        } catch (e: Exception) {
            Pair(-1, e.message ?: "Root error")
        }
    }

    fun checkRoot(): Boolean {
        return runRootCommand("id").second.contains("uid=0")
    }

    private fun resolveTargetDataDir(): String? {
        val candidates = listOf("/data/user/0/$TARGET_PKG", "/data/data/$TARGET_PKG")
        for (path in candidates) {
            val (code, _) = runRootCommand("[ -d \"$path\" ]")
            if (code == 0) return path
        }
        return null
    }

    fun listSavedAccounts(): List<String> {
        val (code, out) = runRootCommand("ls -1 $BACKUP_DIR 2>/dev/null")
        if (code != 0 || out.isBlank()) return emptyList()
        return out.lines()
            .map { it.trim() }
            .filter { it.startsWith("${TARGET_PKG}_") && it.endsWith(".tar.gz") }
            .map { it.removePrefix("${TARGET_PKG}_").removeSuffix(".tar.gz") }
            .sorted()
    }

    fun backupAccount(rawAlias: String): Pair<Boolean, String> {
        val alias = rawAlias.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
        if (alias.isEmpty()) return Pair(false, "Nama akun tidak valid")

        val dataDir = resolveTargetDataDir()
            ?: return Pair(false, "Folder data OVO ($TARGET_PKG) tidak ditemukan. Pastikan OVO terpasang & sudah pernah dibuka.")

        val parentDir = dataDir.substringBeforeLast("/")
        val archivePath = "$BACKUP_DIR/${TARGET_PKG}_$alias.tar.gz"

        val cmd = "mkdir -p \"$BACKUP_DIR\" && " +
            "am force-stop $TARGET_PKG && " +
            "tar -czf \"$archivePath\" --exclude=\"$TARGET_PKG/cache\" --exclude=\"$TARGET_PKG/code_cache\" --exclude=\"$TARGET_PKG/no_backup\" --exclude=\"$TARGET_PKG/lib\" -C \"$parentDir\" \"$TARGET_PKG\" && " +
            "[ -s \"$archivePath\" ]"

        val (code, msg) = runRootCommand(cmd)
        return if (code == 0) {
            Pair(true, "Akun '$alias' berhasil di-backup!")
        } else {
            Pair(false, "Gagal backup: $msg")
        }
    }

    fun importExternalBackup(tempFile: File, rawAlias: String): Pair<Boolean, String> {
        val alias = rawAlias.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
        if (alias.isEmpty()) return Pair(false, "Nama akun tidak valid")

        val srcPath = tempFile.absolutePath
        val stageDir = "/data/local/tmp/shin_import_stage"
        val cleanRoot = "/data/local/tmp/shin_import_clean"
        val finalArchive = "$BACKUP_DIR/${TARGET_PKG}_$alias.tar.gz"

        val cmd = """
            rm -rf "$stageDir" "$cleanRoot" && \
            mkdir -p "$stageDir" "$cleanRoot/$TARGET_PKG" "$BACKUP_DIR" && \
            if tar -xzf "$srcPath" -C "$stageDir" 2>/dev/null || tar -xf "$srcPath" -C "$stageDir" 2>/dev/null; then
                true
            elif command -v unzip >/dev/null 2>&1 && unzip -q "$srcPath" -d "$stageDir" 2>/dev/null; then
                true
            elif [ -x /data/adb/magisk/busybox ] && /data/adb/magisk/busybox unzip -q "$srcPath" -d "$stageDir" 2>/dev/null; then
                true
            elif [ -x /data/adb/ksu/bin/busybox ] && /data/adb/ksu/bin/busybox unzip -q "$srcPath" -d "$stageDir" 2>/dev/null; then
                true
            else
                echo "Format arsip tidak didukung (gunakan .tar.gz, .tar, atau .zip)" >&2
                exit 1
            fi && \
            PREFS_DIR=$(find "$stageDir" -maxdepth 5 -type d -name "shared_prefs" | head -n 1) && \
            if [ -z "${'$'}PREFS_DIR" ]; then
                echo "Folder data OVO (shared_prefs) tidak ditemukan di dalam arsip" >&2
                exit 1
            fi && \
            DATA_ROOT=$(dirname "${'$'}PREFS_DIR") && \
            cp -a "${'$'}DATA_ROOT"/. "$cleanRoot/$TARGET_PKG/" && \
            rm -rf "$cleanRoot/$TARGET_PKG/cache" "$cleanRoot/$TARGET_PKG/code_cache" "$cleanRoot/$TARGET_PKG/no_backup" "$cleanRoot/$TARGET_PKG/lib" && \
            tar -czf "$finalArchive" -C "$cleanRoot" "$TARGET_PKG" && \
            rm -rf "$stageDir" "$cleanRoot" && \
            [ -s "$finalArchive" ]
        """.trimIndent()

        val (code, msg) = runRootCommand(cmd)
        tempFile.delete()
        return if (code == 0) {
            Pair(true, "Backup eksternal berhasil diimpor sebagai '$alias'!")
        } else {
            Pair(false, "Gagal impor: $msg")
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
                if (relPath.isEmpty()) "/data/media/0" else "/data/media/0/$relPath",
                if (relPath.isEmpty()) "/sdcard" else "/sdcard/$relPath"
            )
        } else {
            listOf(
                if (relPath.isEmpty()) "/storage/$volume" else "/storage/$volume/$relPath",
                if (relPath.isEmpty()) "/mnt/media_rw/$volume" else "/mnt/media_rw/$volume/$relPath"
            )
        }

        for (candidate in candidates) {
            if (runRootCommand("[ -d ${escapeSingleQuotes(candidate)} ]").first == 0) {
                return candidate
            }
        }
        return null
    }

    fun importBatchFolder(treeUri: Uri, onProgress: (String) -> Unit): Pair<Int, String> {
        val parentPath = resolveTreeUriToPath(treeUri)
            ?: return Pair(0, "Gagal membaca lokasi folder. Pastikan memilih folder dari penyimpanan internal/SD.")

        val (listCode, listOut) = runRootCommand("find ${escapeSingleQuotes(parentPath)} -mindepth 1 -maxdepth 1 | sort")
        if (listCode != 0 || listOut.isBlank()) {
            return Pair(0, "Folder kosong atau tidak ada subfolder di dalamnya.")
        }

        val entries = listOut.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var successCount = 0
        var skippedCount = 0
        val cleanRoot = "/data/local/tmp/shin_batch_clean"
        val stageDir = "/data/local/tmp/shin_batch_stage"

        entries.forEachIndexed { index, entryPath ->
            val rawName = entryPath.substringAfterLast("/")
            val baseName = rawName
                .removeSuffix(".tar.gz")
                .removeSuffix(".tgz")
                .removeSuffix(".tar")
                .removeSuffix(".zip")
            val alias = baseName.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_").trim('_')
            if (alias.isEmpty()) {
                skippedCount++
                return@forEachIndexed
            }

            onProgress("Memproses (${index + 1}/${entries.size}): $alias...")
            val finalArchive = "$BACKUP_DIR/${TARGET_PKG}_$alias.tar.gz"
            val qEntry = escapeSingleQuotes(entryPath)

            val isDir = runRootCommand("[ -d $qEntry ]").first == 0
            val cmd = if (isDir) {
                """
                rm -rf "$cleanRoot" && \
                mkdir -p "$cleanRoot/$TARGET_PKG" "$BACKUP_DIR" && \
                PREFS_DIR=$(find $qEntry -maxdepth 5 -type d -name "shared_prefs" | head -n 1) && \
                [ -n "${'$'}PREFS_DIR" ] && \
                DATA_ROOT=$(dirname "${'$'}PREFS_DIR") && \
                cp -a "${'$'}DATA_ROOT"/. "$cleanRoot/$TARGET_PKG/" && \
                rm -rf "$cleanRoot/$TARGET_PKG/cache" "$cleanRoot/$TARGET_PKG/code_cache" "$cleanRoot/$TARGET_PKG/no_backup" "$cleanRoot/$TARGET_PKG/lib" && \
                tar -czf "$finalArchive" -C "$cleanRoot" "$TARGET_PKG" && \
                rm -rf "$cleanRoot" && \
                [ -s "$finalArchive" ]
                """.trimIndent()
            } else {
                """
                rm -rf "$stageDir" "$cleanRoot" && \
                mkdir -p "$stageDir" "$cleanRoot/$TARGET_PKG" "$BACKUP_DIR" && \
                if tar -xzf $qEntry -C "$stageDir" 2>/dev/null || tar -xf $qEntry -C "$stageDir" 2>/dev/null; then
                    true
                elif command -v unzip >/dev/null 2>&1 && unzip -q $qEntry -d "$stageDir" 2>/dev/null; then
                    true
                elif [ -x /data/adb/magisk/busybox ] && /data/adb/magisk/busybox unzip -q $qEntry -d "$stageDir" 2>/dev/null; then
                    true
                elif [ -x /data/adb/ksu/bin/busybox ] && /data/adb/ksu/bin/busybox unzip -q $qEntry -d "$stageDir" 2>/dev/null; then
                    true
                else
                    exit 1
                fi && \
                PREFS_DIR=$(find "$stageDir" -maxdepth 5 -type d -name "shared_prefs" | head -n 1) && \
                [ -n "${'$'}PREFS_DIR" ] && \
                DATA_ROOT=$(dirname "${'$'}PREFS_DIR") && \
                cp -a "${'$'}DATA_ROOT"/. "$cleanRoot/$TARGET_PKG/" && \
                rm -rf "$cleanRoot/$TARGET_PKG/cache" "$cleanRoot/$TARGET_PKG/code_cache" "$cleanRoot/$TARGET_PKG/no_backup" "$cleanRoot/$TARGET_PKG/lib" && \
                tar -czf "$finalArchive" -C "$cleanRoot" "$TARGET_PKG" && \
                rm -rf "$stageDir" "$cleanRoot" && \
                [ -s "$finalArchive" ]
                """.trimIndent()
            }

            if (runRootCommand(cmd).first == 0) {
                successCount++
            } else {
                skippedCount++
            }
        }

        val summary = "Selesai impor massal! Berhasil: $successCount akun" +
            if (skippedCount > 0) " (Dilewati: $skippedCount item bukan data OVO)" else ""
        return Pair(successCount, summary)
    }

    fun restoreAccount(alias: String): Pair<Boolean, String> {
        val archivePath = "$BACKUP_DIR/${TARGET_PKG}_$alias.tar.gz"
        val (existsCode, _) = runRootCommand("[ -s \"$archivePath\" ]")
        if (existsCode != 0) {
            return Pair(false, "File backup '$alias' tidak ditemukan. Lakukan backup dulu.")
        }

        val dataDir = resolveTargetDataDir()
            ?: return Pair(false, "Folder data OVO ($TARGET_PKG) tidak ditemukan.")

        val parentDir = dataDir.substringBeforeLast("/")
        val (_, uidRaw) = runRootCommand("stat -c '%u' \"$dataDir\"")
        val uid = uidRaw.lines().lastOrNull()?.trim() ?: ""
        if (uid.isEmpty() || !uid.all { it.isDigit() }) {
            return Pair(false, "Gagal membaca UID OVO ($uidRaw)")
        }

        val cmd = "am force-stop $TARGET_PKG && " +
            "find \"$dataDir\" -mindepth 1 -maxdepth 1 ! -name 'lib' -exec rm -rf {} + && " +
            "tar -xzf \"$archivePath\" -C \"$parentDir\" && " +
            "chown -R $uid:$uid \"$dataDir\" && " +
            "restorecon -R \"$dataDir\""

        val (code, msg) = runRootCommand(cmd)
        return if (code == 0) {
            Pair(true, "Berhasil pindah ke akun '$alias'!")
        } else {
            Pair(false, "Gagal restore: $msg")
        }
    }

    fun deleteAccount(alias: String): Boolean {
        val archivePath = "$BACKUP_DIR/${TARGET_PKG}_$alias.tar.gz"
        return runRootCommand("rm -f \"$archivePath\"").first == 0
    }
}