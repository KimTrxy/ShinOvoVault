package com.shin.ovovault

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var tvStatus: TextView
    private lateinit var tvActiveAccount: TextView
    private lateinit var containerAccounts: LinearLayout

    private val pickQrisLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val activeAcc = VaultStorage.getActiveAccount(this)
            if (activeAcc == null) {
                Toast.makeText(this, "Pilih akun OVO dulu!", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            tvStatus.text = "Status: Membaca kode QRIS dari gambar..."
            executor.execute {
                val scanResult = QrisParser.decodeFromUri(this, uri)
                runOnUiThread {
                    val parsed = scanResult.qris
                    if (parsed == null) {
                        val err = scanResult.errorMessage ?: "QRIS tidak terbaca!"
                        tvStatus.text = "Status: $err"
                        Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                    } else {
                        tvStatus.text = "Status: QRIS terbaca (${parsed.merchantName})"
                        showQrisConfirmDialog(activeAcc, parsed)
                    }
                }
            }
        }
    }

    private val inspectFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            tvStatus.text = "Status: Menganalisis struktur & kunci folder backup..."
            executor.execute {
                val report = VaultStorage.inspectSingleBackupFolder(uri)
                runOnUiThread {
                    tvStatus.text = "Status: Analisis folder selesai."
                    val scroll = ScrollView(this)
                    val tv = TextView(this).apply {
                        text = report
                        setPadding(40, 24, 40, 24)
                        textSize = 12f
                    }
                    scroll.addView(tv)
                    AlertDialog.Builder(this)
                        .setTitle("Struktur & Kunci Backup")
                        .setView(scroll)
                        .setPositiveButton("Salin Laporan") { _, _ ->
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("OVO Backup Report", report))
                            Toast.makeText(this, "Laporan disalin ke clipboard!", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Tutup", null)
                        .show()
                }
            }
        }
    }

    private val restoreSingleFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            tvStatus.text = "Status: Memulihkan folder backup ke ovo.id..."
            executor.execute {
                val (_, msg) = VaultStorage.restoreFolderToOfficialOvo(this, uri)
                runOnUiThread {
                    tvStatus.text = "Status: $msg"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val pickBackupFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            tvStatus.text = "Status: Memindai arsip & token secara rekursif..."
            executor.execute {
                val summary = VaultStorage.importTokensFromBackupFolder(this, uri)
                runOnUiThread {
                    tvStatus.text = "Status: $summary"
                    Toast.makeText(this, summary, Toast.LENGTH_LONG).show()
                    refreshAccountList()
                }
            }
        }
    }

    private val exportJsonLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(VaultStorage.exportAccountsJson(this).toByteArray(Charsets.UTF_8))
                }
                tvStatus.text = "Status: Backup token JSON berhasil disimpan!"
                Toast.makeText(this, "Backup JSON tersimpan!", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                tvStatus.text = "Status: Gagal simpan JSON (${e.message})"
            }
        }
    }

    private val importJsonLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: "[]"
                val count = VaultStorage.importAccountsJson(this, text)
                tvStatus.text = "Status: $count akun berhasil dipulihkan dari JSON!"
                refreshAccountList()
            } catch (e: Exception) {
                tvStatus.text = "Status: Gagal baca JSON (${e.message})"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        scheduleKeepAliveWorker()

        tvStatus = findViewById(R.id.tvStatus)
        tvActiveAccount = findViewById(R.id.tvActiveAccount)
        containerAccounts = findViewById(R.id.containerAccounts)

        findViewById<Button>(R.id.btnApiConfig).setOnClickListener { showApiConfigDialog() }

        findViewById<Button>(R.id.btnImportFolder).setOnClickListener {
            try {
                pickBackupFolderLauncher.launch(null)
            } catch (e: Exception) {
                tvStatus.text = "Status: Gagal buka pemilih folder (${e.message})"
            }
        }

        findViewById<Button>(R.id.btnRestoreToOfficial).setOnClickListener {
            try {
                restoreSingleFolderLauncher.launch(null)
            } catch (e: Exception) {
                tvStatus.text = "Status: Gagal buka pemilih folder (${e.message})"
            }
        }

        findViewById<Button>(R.id.btnHarvestOfficial).setOnClickListener {
            showHarvestOfficialDialog()
        }

        findViewById<Button>(R.id.btnInspectFolder).setOnClickListener {
            try {
                inspectFolderLauncher.launch(null)
            } catch (e: Exception) {
                tvStatus.text = "Status: Gagal buka pemilih folder (${e.message})"
            }
        }

        findViewById<Button>(R.id.btnManualToken).setOnClickListener { showManualTokenDialog() }
        findViewById<Button>(R.id.btnExportJson).setOnClickListener { exportJsonLauncher.launch("shin_ovo_tokens.json") }
        findViewById<Button>(R.id.btnImportJson).setOnClickListener { importJsonLauncher.launch("application/json") }
        findViewById<Button>(R.id.btnPickQris).setOnClickListener { pickQrisLauncher.launch("image/*") }

        findViewById<Button>(R.id.btnClearExpired).setOnClickListener {
            val removed = VaultStorage.deleteExpiredAccounts(this)
            tvStatus.text = "Status: $removed akun kedaluwarsa dihapus dari daftar."
            refreshAccountList()
        }

        findViewById<Button>(R.id.btnCheckAllBalances).setOnClickListener {
            val accounts = VaultStorage.getAccounts(this)
            if (accounts.isEmpty()) return@setOnClickListener
            executor.execute {
                var okCount = 0
                var failCount = 0
                accounts.forEachIndexed { idx, acc ->
                    runOnUiThread { tvStatus.text = "Status: Refresh & cek saldo (${idx + 1}/${accounts.size}) ${acc.label}..." }
                    val (ok, cash, pts) = OvoApiClient.fetchBalance(this, acc)
                    if (ok) {
                        okCount++
                        val latest = VaultStorage.getAccounts(this).find { it.id == acc.id } ?: acc
                        VaultStorage.upsertAccount(
                            this,
                            latest.copy(ovoCash = cash, ovoPoints = pts, lastUpdated = System.currentTimeMillis())
                        )
                    } else {
                        failCount++
                    }
                }
                runOnUiThread {
                    tvStatus.text = "Status: Selesai — Aktif: $okCount | Gagal/Expired: $failCount"
                    refreshAccountList()
                }
            }
        }

        refreshAccountList()
    }

    private fun scheduleKeepAliveWorker() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val workReq = PeriodicWorkRequestBuilder<TokenKeepAliveWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "shin_ovo_token_keepalive",
            ExistingPeriodicWorkPolicy.KEEP,
            workReq
        )
    }

    private fun showHarvestOfficialDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val info = TextView(this).apply {
            text = "Pastikan aplikasi OVO resmi sudah terbuka sampai halaman beranda, lalu tekan Tarik Sesi di bawah ini."
            setPadding(0, 0, 0, 16)
        }
        val etLabel = EditText(this).apply {
            hint = "Label akun (cth: 001 atau kosongkan otomatis)"
        }
        val cbReset = CheckBox(this).apply {
            text = "Reset data APK OVO resmi setelah tarik token (siap akun berikutnya)"
            isChecked = true
        }
        layout.addView(info)
        layout.addView(etLabel)
        layout.addView(cbReset)

        AlertDialog.Builder(this)
            .setTitle("Tarik Sesi dari APK OVO Resmi")
            .setView(layout)
            .setPositiveButton("Tarik Sesi Sekarang") { _, _ ->
                tvStatus.text = "Status: Menyedot token aktif dari /data/data/ovo.id..."
                val lbl = etLabel.text.toString()
                val doReset = cbReset.isChecked
                executor.execute {
                    val (ok, msg) = VaultStorage.harvestFromOfficialOvoApp(this, lbl, doReset)
                    if (ok) {
                        VaultStorage.getActiveAccount(this)?.let { active ->
                            val (balOk, cash, pts) = OvoApiClient.fetchBalance(this, active)
                            if (balOk) {
                                VaultStorage.upsertAccount(
                                    this,
                                    active.copy(ovoCash = cash, ovoPoints = pts, lastUpdated = System.currentTimeMillis())
                                )
                            }
                        }
                    }
                    runOnUiThread {
                        tvStatus.text = "Status: $msg"
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        refreshAccountList()
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun refreshAccountList() {
        val accounts = VaultStorage.getAccounts(this)
        val activeAcc = VaultStorage.getActiveAccount(this)
        tvActiveAccount.text = if (activeAcc != null) {
            "Akun aktif untuk bayar: ${activeAcc.label} (${activeAcc.ovoCash})"
        } else {
            "Akun aktif untuk bayar: Belum ada akun"
        }

        containerAccounts.removeAllViews()
        if (accounts.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Belum ada akun OVO tersimpan."
                setTextColor(Color.parseColor("#64748B"))
            }
            containerAccounts.addView(emptyTv)
            return
        }

        for (acc in accounts) {
            val isActive = acc.id == activeAcc?.id
            val (isExpired, expStatus) = VaultStorage.getTokenExpiryStatus(acc.authToken)
            val hasRefresh = acc.refreshToken.isNotBlank()

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#1E293B"))
                setPadding(36, 32, 36, 32)
                val p = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                p.bottomMargin = 24
                layoutParams = p
            }

            val titleTv = TextView(this).apply {
                text = if (isActive) "${acc.label} (${acc.phone})  [AKTIF]" else "${acc.label} (${acc.phone})"
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }

            val tokenInfoTv = TextView(this).apply {
                val refTag = if (hasRefresh) " | Auto-Refresh: Siap" else " | Tanpa RefreshToken"
                text = "Sesi: $expStatus$refTag"
                setTextColor(if (isExpired) Color.parseColor("#F87171") else Color.parseColor("#94A3B8"))
                textSize = 12f
                setPadding(0, 4, 0, 4)
            }

            val saldoTv = TextView(this).apply {
                text = "Saldo: ${acc.ovoCash}  |  ${acc.ovoPoints}"
                setTextColor(Color.parseColor("#34D399"))
                textSize = 14f
                setPadding(0, 4, 0, 16)
            }

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

            val btnRefresh = Button(this).apply {
                text = "Cek Saldo"
                setBackgroundColor(Color.parseColor("#2563EB"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    tvStatus.text = "Status: Memperbarui sesi & saldo ${acc.label}..."
                    executor.execute {
                        val (ok, cash, pts) = OvoApiClient.fetchBalance(this@MainActivity, acc)
                        if (ok) {
                            val latest = VaultStorage.getAccounts(this@MainActivity).find { it.id == acc.id } ?: acc
                            VaultStorage.upsertAccount(
                                this@MainActivity,
                                latest.copy(ovoCash = cash, ovoPoints = pts, lastUpdated = System.currentTimeMillis())
                            )
                        }
                        runOnUiThread {
                            tvStatus.text = if (ok) "Status: Saldo ${acc.label} diperbarui ($cash)!" else "Status: $cash"
                            refreshAccountList()
                        }
                    }
                }
            }

            val btnSelect = Button(this).apply {
                text = if (isActive) "Terpilih" else "Pilih"
                setBackgroundColor(Color.parseColor("#0D9488"))
                setTextColor(Color.WHITE)
                val p = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                p.leftMargin = 14
                layoutParams = p
                setOnClickListener {
                    VaultStorage.setActiveAccountId(this@MainActivity, acc.id)
                    refreshAccountList()
                }
            }

            val btnDelete = Button(this).apply {
                text = "Hapus"
                setBackgroundColor(Color.parseColor("#DC2626"))
                setTextColor(Color.WHITE)
                val p = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                p.leftMargin = 14
                layoutParams = p
                setOnClickListener {
                    VaultStorage.deleteAccount(this@MainActivity, acc.id)
                    refreshAccountList()
                }
            }

            btnRow.addView(btnRefresh)
            btnRow.addView(btnSelect)
            btnRow.addView(btnDelete)
            card.addView(titleTv)
            card.addView(tokenInfoTv)
            card.addView(saldoTv)
            card.addView(btnRow)
            containerAccounts.addView(card)
        }
    }

    private fun showManualTokenDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etManualLabel = EditText(this).apply { hint = "Label akun (cth: akun_utama)" }
        val etManualPhone = EditText(this).apply { hint = "Nomor HP (opsional)" }
        val etManualDeviceId = EditText(this).apply { hint = "Device-Id (kosongkan jika otomatis dari JWT)" }
        val etManualToken = EditText(this).apply { hint = "Auth Token (eyJ...)" }
        val etManualRefresh = EditText(this).apply { hint = "Refresh Token (opsional, agar tidak kedaluwarsa)" }

        layout.addView(etManualLabel)
        layout.addView(etManualPhone)
        layout.addView(etManualDeviceId)
        layout.addView(etManualToken)
        layout.addView(etManualRefresh)

        AlertDialog.Builder(this)
            .setTitle("Tambah Akun via Token")
            .setView(layout)
            .setPositiveButton("Simpan & Cek Saldo") { _, _ ->
                val token = etManualToken.text.toString().removePrefix("Bearer ").trim()
                if (token.isBlank()) {
                    Toast.makeText(this, "Auth Token wajib diisi!", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val devId = etManualDeviceId.text.toString().trim()
                    .ifBlank { VaultStorage.extractDeviceIdFromJwt(token) ?: UUID.randomUUID().toString() }
                val phone = etManualPhone.text.toString().trim().ifBlank { "-" }
                val label = etManualLabel.text.toString().trim().ifBlank { "Akun_Token" }
                val refTok = etManualRefresh.text.toString().removePrefix("Bearer ").trim()

                val acc = OvoAccount(
                    id = UUID.randomUUID().toString(),
                    label = label,
                    phone = phone,
                    deviceId = devId,
                    authToken = token,
                    refreshToken = refTok
                )
                VaultStorage.upsertAccount(this, acc)
                VaultStorage.setActiveAccountId(this, acc.id)
                refreshAccountList()

                executor.execute {
                    val (ok, cash, pts) = OvoApiClient.fetchBalance(this, acc)
                    if (ok) {
                        val latest = VaultStorage.getAccounts(this).find { it.id == acc.id } ?: acc
                        VaultStorage.upsertAccount(
                            this,
                            latest.copy(ovoCash = cash, ovoPoints = pts, lastUpdated = System.currentTimeMillis())
                        )
                    }
                    runOnUiThread {
                        tvStatus.text = if (ok) "Status: Akun '$label' valid ($cash)" else "Status: $cash"
                        refreshAccountList()
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showQrisConfirmDialog(account: OvoAccount, qris: ParsedQris) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }

        val infoTv = TextView(this).apply {
            text = "Akun Pembayar: ${account.label}\nMerchant: ${qris.merchantName}\nKota: ${qris.merchantCity}"
            setPadding(0, 0, 0, 24)
        }

        val etAmount = EditText(this).apply {
            hint = "Nominal Bayar (Rp)"
            inputType = InputType.TYPE_CLASS_NUMBER
            if (qris.embeddedAmount != null && qris.embeddedAmount > 0) {
                setText(qris.embeddedAmount.toString())
            }
        }

        val etConfirmPin = EditText(this).apply {
            hint = "Masukkan 6 digit PIN OVO"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }

        layout.addView(infoTv)
        layout.addView(etAmount)
        layout.addView(etConfirmPin)

        AlertDialog.Builder(this)
            .setTitle("Konfirmasi Bayar QRIS")
            .setView(layout)
            .setPositiveButton("Bayar Sekarang") { _, _ ->
                val amount = etAmount.text.toString().toLongOrNull() ?: 0L
                val pin = etConfirmPin.text.toString()
                if (amount < 1000L || pin.length < 6) {
                    Toast.makeText(this, "Nominal minimal Rp 1.000 & PIN 6 digit!", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                tvStatus.text = "Status: Memproses pembayaran QRIS Rp $amount..."
                executor.execute {
                    val (ok, msg) = OvoApiClient.payQris(this, account, qris.rawPayload, amount, pin)
                    if (ok) {
                        val (balOk, cash, pts) = OvoApiClient.fetchBalance(this, account)
                        if (balOk) {
                            val latest = VaultStorage.getAccounts(this).find { it.id == account.id } ?: account
                            VaultStorage.upsertAccount(
                                this,
                                latest.copy(ovoCash = cash, ovoPoints = pts, lastUpdated = System.currentTimeMillis())
                            )
                        }
                    }
                    runOnUiThread {
                        tvStatus.text = "Status: $msg"
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        refreshAccountList()
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showApiConfigDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etUrl = EditText(this).apply {
            hint = "Base URL (cth: https://api.ovo.id)"
            setText(VaultStorage.getBaseUrl(this@MainActivity))
        }
        val etVer = EditText(this).apply {
            hint = "App-Version Header (cth: 3.128.0)"
            setText(VaultStorage.getAppVersion(this@MainActivity))
        }
        layout.addView(etUrl)
        layout.addView(etVer)

        AlertDialog.Builder(this)
            .setTitle("Pengaturan Header API OVO")
            .setView(layout)
            .setPositiveButton("Simpan") { _, _ ->
                VaultStorage.saveApiConfig(this, etUrl.text.toString(), etVer.text.toString())
                Toast.makeText(this, "Konfigurasi API disimpan", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}