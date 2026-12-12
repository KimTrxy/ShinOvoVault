package com.shin.ovovault

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import java.io.File

object QrisAutoExecutor {

    fun prepareAndLaunchQris(context: Context, qrisUri: Uri, onStatus: (String) -> Unit) {
        try {
            val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
            if (!picturesDir.exists()) picturesDir.mkdirs()
            val qrisFile = File(picturesDir, "SHIN_AUTO_QRIS.jpg")

            context.contentResolver.openInputStream(qrisUri)?.use { input ->
                qrisFile.outputStream().use { output -> input.copyTo(output) }
            }

            MediaScannerConnection.scanFile(
                context,
                arrayOf(qrisFile.absolutePath),
                arrayOf("image/jpeg")
            ) { _, _ ->
                val launchIntent = context.packageManager.getLaunchIntentForPackage("ovo.id")
                launchIntent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (launchIntent != null) {
                    context.startActivity(launchIntent)
                    onStatus("Membuka OVO & menjalankan auto-scan...")
                    triggerAutoGalleryPick()
                } else {
                    onStatus("Aplikasi OVO tidak terpasang!")
                }
            }
        } catch (e: Exception) {
            onStatus("Error QRIS: ${e.message}")
        }
    }

    private fun triggerAutoGalleryPick() {
        Thread {
            try {
                Thread.sleep(3800)
                val dumpCmd = "uiautomator dump /data/local/tmp/ovo_dump.xml && cat /data/local/tmp/ovo_dump.xml"
                val xml = AccountBackupManager.runRootCommand(dumpCmd).second

                val scanCoords = findCenterCoordsByText(xml, listOf("Scan", "QRIS", "Bayar"))
                if (scanCoords != null) {
                    AccountBackupManager.runRootCommand("input tap ${scanCoords.first} ${scanCoords.second}")
                    Thread.sleep(1600)

                    val camXml = AccountBackupManager.runRootCommand(dumpCmd).second
                    val galleryCoords = findCenterCoordsByText(camXml, listOf("Galeri", "Gallery", "Unggah"))
                    if (galleryCoords != null) {
                        AccountBackupManager.runRootCommand("input tap ${galleryCoords.first} ${galleryCoords.second}")
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }.start()
    }

    private fun findCenterCoordsByText(xml: String, keywords: List<String>): Pair<Int, Int>? {
        for (kw in keywords) {
            val regex = Regex(
                """(?:text|content-desc)="[^"]*$kw[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]" """,
                RegexOption.IGNORE_CASE
            )
            val match = regex.find(xml)
            if (match != null) {
                val (x1, y1, x2, y2) = match.destructured
                return Pair((x1.toInt() + x2.toInt()) / 2, (y1.toInt() + y2.toInt()) / 2)
            }
        }
        return null
    }
}