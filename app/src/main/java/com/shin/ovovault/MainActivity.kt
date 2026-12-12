package com.shin.ovovault

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var tvStatus: TextView
    private lateinit var etAccountAlias: EditText
    private lateinit var containerAccounts: LinearLayout

    private val pickQrisLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            QrisAutoExecutor.prepareAndLaunchQris(this, uri) { msg ->
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private val pickBackupLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val rawName = etAccountAlias.text.toString().ifBlank { "impor_${System.currentTimeMillis() / 1000}" }
            tvStatus.text = "Status: Mengimpor file backup sebagai $rawName..."
            executor.execute {
                val tempFile = File(cacheDir, "temp_import_archive")
                contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { output -> input.copyTo(output) }
                }
                val (ok, msg) = AccountBackupManager.importExternalBackup(tempFile, rawName)
                runOnUiThread {
                    tvStatus.text = "Status: $msg"
                    if (ok) etAccountAlias.text.clear()
                    refreshAccountList()
                }
            }
        }
    }

    private val pickBatchFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            tvStatus.text = "Status: Memindai isi folder backup..."
            executor.execute {
                val (_, summary) = AccountBackupManager.importBatchFolder(uri) { progressMsg ->
                    runOnUiThread { tvStatus.text = "Status: $progressMsg" }
                }
                runOnUiThread {
                    tvStatus.text = "Status: $summary"
                    Toast.makeText(this, summary, Toast.LENGTH_LONG).show()
                    refreshAccountList()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        etAccountAlias = findViewById(R.id.etAccountAlias)
        containerAccounts = findViewById(R.id.containerAccounts)

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnBackup).setOnClickListener {
            val alias = etAccountAlias.text.toString()
            if (alias.isBlank()) {
                Toast.makeText(this, "Isi nama akun dulu!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            tvStatus.text = "Status: Mem-backup akun $alias..."
            executor.execute {
                val (ok, msg) = AccountBackupManager.backupAccount(alias)
                if (ok) {
                    val cleanAlias = alias.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
                    getSharedPreferences("shin_ovo_data", Context.MODE_PRIVATE)
                        .edit().putString("current_active_alias", cleanAlias).apply()
                }
                runOnUiThread {
                    tvStatus.text = "Status: $msg"
                    etAccountAlias.text.clear()
                    refreshAccountList()
                }
            }
        }

        findViewById<Button>(R.id.btnImportBatchFolder).setOnClickListener {
            pickBatchFolderLauncher.launch(null)
        }

        findViewById<Button>(R.id.btnImportBackup).setOnClickListener {
            pickBackupLauncher.launch(arrayOf("*/*"))
        }

        findViewById<Button>(R.id.btnPickQris).setOnClickListener {
            pickQrisLauncher.launch("image/*")
        }
    }

    override fun onResume() {
        super.onResume()
        executor.execute {
            val hasRoot = AccountBackupManager.checkRoot()
            runOnUiThread {
                tvStatus.text = if (hasRoot) {
                    "Status: Root Aktif (Siap Backup, Impor & Auto QRIS)"
                } else {
                    "Status: Akses Root Ditolak! Izinkan di Magisk/KernelSU"
                }
                refreshAccountList()
            }
        }
    }

    private fun refreshAccountList() {
        executor.execute {
            val accounts = AccountBackupManager.listSavedAccounts()
            val prefs = getSharedPreferences("shin_ovo_data", Context.MODE_PRIVATE)
            val activeAlias = prefs.getString("current_active_alias", "")

            runOnUiThread {
                containerAccounts.removeAllViews()
                if (accounts.isEmpty()) {
                    val emptyTv = TextView(this).apply {
                        text = "Belum ada akun OVO yang di-backup."
                        setTextColor(Color.parseColor("#64748B"))
                    }
                    containerAccounts.addView(emptyTv)
                    return@runOnUiThread
                }

                for (alias in accounts) {
                    val saldo = prefs.getString("saldo_$alias", "Belum terbaca (Buka OVO untuk cek)")
                    val lastUpdate = prefs.getLong("last_update_$alias", 0L)
                    val timeStr = if (lastUpdate > 0L) {
                        SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(lastUpdate))
                    } else "-"

                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundColor(Color.parseColor("#1E293B"))
                        setPadding(36, 32, 36, 32)
                        val params = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        params.bottomMargin = 24
                        layoutParams = params
                    }

                    val titleTv = TextView(this).apply {
                        text = if (alias == activeAlias) "$alias  [AKTIF]" else alias
                        setTextColor(Color.parseColor("#F8FAFC"))
                        textSize = 16f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                    }

                    val saldoTv = TextView(this).apply {
                        text = "Saldo: $saldo (Update: $timeStr)"
                        setTextColor(Color.parseColor("#34D399"))
                        textSize = 14f
                        setPadding(0, 8, 0, 16)
                    }

                    val btnRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }

                    val btnLogin = Button(this).apply {
                        text = "Login & Buka"
                        setBackgroundColor(Color.parseColor("#2563EB"))
                        setTextColor(Color.WHITE)
                        setOnClickListener { switchAndOpenOvo(alias) }
                    }

                    val btnDelete = Button(this).apply {
                        text = "Hapus"
                        setBackgroundColor(Color.parseColor("#DC2626"))
                        setTextColor(Color.WHITE)
                        val p = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        p.leftMargin = 16
                        layoutParams = p
                        setOnClickListener {
                            executor.execute {
                                AccountBackupManager.deleteAccount(alias)
                                runOnUiThread { refreshAccountList() }
                            }
                        }
                    }

                    btnRow.addView(btnLogin)
                    btnRow.addView(btnDelete)
                    card.addView(titleTv)
                    card.addView(saldoTv)
                    card.addView(btnRow)
                    containerAccounts.addView(card)
                }
            }
        }
    }

    private fun switchAndOpenOvo(alias: String) {
        tvStatus.text = "Status: Memulihkan sesi $alias..."
        executor.execute {
            val (ok, msg) = AccountBackupManager.restoreAccount(alias)
            runOnUiThread {
                tvStatus.text = "Status: $msg"
                if (ok) {
                    getSharedPreferences("shin_ovo_data", Context.MODE_PRIVATE)
                        .edit().putString("current_active_alias", alias).apply()
                    refreshAccountList()
                    val launch = packageManager.getLaunchIntentForPackage("ovo.id")
                    if (launch != null) startActivity(launch)
                }
            }
        }
    }
}