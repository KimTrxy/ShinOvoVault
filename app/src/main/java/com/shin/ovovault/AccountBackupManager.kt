package com.shin.ovovault

object AccountBackupManager {

    private const val TARGET_PKG = "ovo.id"
    private const val BACKUP_DIR = "/data/local/tmp/shin_ovo_backups"

    fun runRootCommand(cmd: String): Pair<Int, String> {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val output = process.inputStream.bufferedReader().readText()
            val error = process.errorStream.bufferedReader().readText()
            val exitCode = process.waitFor()
            Pair(exitCode, if (output.isNotEmpty()) output else error)
        } catch (e: Exception) {
            Pair(-1, e.message ?: "Root error")
        }
    }

    fun checkRoot(): Boolean {
        return runRootCommand("id").second.contains("uid=0")
    }

    fun listSavedAccounts(): List<String> {
        val (code, out) = runRootCommand("ls $BACKUP_DIR 2>/dev/null")
        if (code != 0 || out.isBlank()) return emptyList()
        return out.lines()
            .filter { it.startsWith("${TARGET_PKG}_") && it.endsWith(".tar.gz") }
            .map { it.removePrefix("${TARGET_PKG}_").removeSuffix(".tar.gz") }
            .sorted()
    }

    fun backupAccount(rawAlias: String): Pair<Boolean, String> {
        val alias = rawAlias.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
        if (alias.isEmpty()) return Pair(false, "Nama akun tidak valid")

        val archivePath = "$BACKUP_DIR/${TARGET_PKG}_$alias.tar.gz"
        val cmd = """
            mkdir -p $BACKUP_DIR && \
            am force-stop $TARGET_PKG && \
            tar -czf "$archivePath" --exclude="cache" --exclude="code_cache" -C /data/data $TARGET_PKG
        """.trimIndent()

        val (code, msg) = runRootCommand(cmd)
        return if (code == 0) Pair(true, "Akun '$alias' berhasil di-backup!") else Pair(false, "Gagal backup: $msg")
    }

    fun restoreAccount(alias: String): Pair<Boolean, String> {
        val archivePath = "$BACKUP_DIR/${TARGET_PKG}_$alias.tar.gz"
        val (_, uidRaw) = runRootCommand("stat -c '%u' /data/data/$TARGET_PKG")
        val uid = uidRaw.trim()
        if (uid.isEmpty()) return Pair(false, "Aplikasi OVO tidak ditemukan")

        val cmd = """
            am force-stop $TARGET_PKG && \
            rm -rf /data/data/$TARGET_PKG/* && \
            tar -xzf "$archivePath" -C /data/data && \
            chown -R $uid:$uid /data/data/$TARGET_PKG && \
            restorecon -R /data/data/$TARGET_PKG
        """.trimIndent()

        val (code, msg) = runRootCommand(cmd)
        return if (code == 0) Pair(true, "Berhasil pindah ke akun '$alias'!") else Pair(false, "Gagal restore: $msg")
    }

    fun deleteAccount(alias: String): Boolean {
        val archivePath = "$BACKUP_DIR/${TARGET_PKG}_$alias.tar.gz"
        return runRootCommand("rm -f \"$archivePath\"").first == 0
    }
}