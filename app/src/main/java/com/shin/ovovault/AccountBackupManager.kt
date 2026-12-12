package com.shin.ovovault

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