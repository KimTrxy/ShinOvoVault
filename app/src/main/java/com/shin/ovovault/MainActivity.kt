package com.shin.ovovault

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var tvStatus: TextView
    private lateinit var tvActiveAccount: TextView
    private lateinit var etLabel: EditText
    private lateinit var etPhone: EditText
    private lateinit var etOtp: EditText
    private lateinit var etPin: EditText
    private lateinit var containerAccounts: LinearLayout

    private var currentDeviceId: String = UUID.randomUUID().toString()
    private var currentOtpRefId: String = ""

    private val pickQrisLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val activeAcc = VaultStorage.getActiveAccount(this)
            if (activeAcc == null) {
                Toast.makeText(this, "Pilih atau login akun OVO dulu!", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            tvStatus.text = "Status: Membaca kode QRIS dari gambar..."
            executor.execute {
                val parsed = QrisParser.decodeFromUri(this, uri)
                runOnUiThread {
                    if (parsed == null) {
                        tvStatus.text = "Status: Gambar bukan kode QRIS yang valid."
                        Toast.makeText(this, "QRIS tidak terbaca!", Toast.LENGTH_SHORT).show()
                    } else {
                        tvStatus.text = "Status: QRIS terbaca (${parsed.merchantName})"
                        showQrisConfirmDialog(activeAcc, parsed)
                    }
                }
            }
        }
    }

    private val pickBackupFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            tvStatus.text = "Status: Memindai token dari folder backup..."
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvActiveAccount = findViewById(R.id.tvActiveAccount)
        etLabel = findViewById(R.id.etLabel)
        etPhone = findViewById(R.id.etPhone)
        etOtp = findViewById(R.id.etOtp)
        etPin = findViewById(R.id.etPin)
        containerAccounts = findViewById(R.id.containerAccounts)

        findViewById<Button>(R.id.btnApiConfig).setOnClickListener { showApiConfigDialog() }
        findViewById<Button>(R.id.btnManualToken).setOnClickListener { showManualTokenDialog() }

        findViewById<Button>(R.id.btnSendOtp).setOnClickListener {
            val phone = etPhone.text.toString()
            if (phone.isBlank()) {
                Toast.makeText(this, "Masukkan nomor HP OVO dulu!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            currentDeviceId = UUID.randomUUID().toString()
            tvStatus.text = "Status: Mengirim permintaan OTP ke $phone..."
            executor.execute {
                val (ok, result) = OvoApiClient.requestOtp(this, phone, currentDeviceId)
                runOnUiThread {
                    if (ok) {
                        currentOtpRefId = result
                        tvStatus.text = "Status: OTP terkirim! Cek SMS/WA lalu masukkan OTP & PIN."
                        Toast.makeText(this, "OTP Terkirim!", Toast.LENGTH_SHORT).show()
                    } else {
                        tvStatus.text = "Status Gagal OTP: $result"
                    }
                }
            }
        }

        findViewById<Button>(R.id.btnVerifyLogin).setOnClickListener {
            val phone = etPhone.text.toString()
            val otp = etOtp.text.toString()
            val pin = etPin.text.toString()
            val label = etLabel.text.toString().ifBlank { phone }

            if (phone.isBlank() || otp.isBlank() || pin.length < 6) {
                Toast.makeText(this, "Lengkapi Nomor HP, OTP, dan 6 digit PIN!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            tvStatus.text = "Status: Memverifikasi OTP & PIN ke server OVO..."
            executor.execute {
                val (ok, tokenOrErr, refresh) = OvoApiClient.verifyOtpAndPin(
                    this, phone, currentDeviceId, currentOtpRefId, otp, pin
                )
                if (ok) {
                    val newAcc = OvoAccount(
                        id = UUID.randomUUID().toString(),
                        label = label,
                        phone = phone,
                        deviceId = currentDeviceId,
                        authToken = tokenOrErr,
                        refreshToken = refresh
                    )
                    VaultStorage.upsertAccount(this, newAcc)
                    VaultStorage.setActiveAccountId(this, newAcc.id)
                    val (_, cash, pts) = OvoApiClient.fetchBalance(this, newAcc)
                    VaultStorage.upsertAccount(
                        this,
                        newAcc.copy(ovoCash = cash, ovoPoints = pts, lastUpdated = System.currentTimeMillis())
                    )
                }
                runOnUiThread {
                    if (ok) {
                        tvStatus.text = "Status: Login berhasil! Akun '$label' tersimpan."
                        etLabel.text.clear()
                        etPhone.text.clear()
                        etOtp.text.clear()
                        etPin.text.clear()
                        refreshAccountList()
                    } else {
                        tvStatus.text = "Status: $tokenOrErr"
                    }
                }
            }
        }

        findViewById<Button>(R.id.btnImportFolder).setOnClickListener {
            pickBackupFolderLauncher.launch(null)
        }

        findViewById<Button>(R.id.btnPickQris).setOnClickListener {
            pickQrisLauncher.launch("image/*")
        }

        refreshAccountList()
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
                text = "Belum ada akun OVO yang login di APK ini."
                setTextColor(Color.parseColor("#64748B"))
            }
            containerAccounts.addView(emptyTv)
            return
        }

        for (acc in accounts) {
            val isActive = acc.id == activeAcc?.id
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

            val saldoTv = TextView(this).apply {
                text = "Saldo: ${acc.ovoCash}  |  ${acc.ovoPoints}"
                setTextColor(Color.parseColor("#34D399"))
                textSize = 14f
                setPadding(0, 8, 0, 16)
            }

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

            val btnRefresh = Button(this).apply {
                text = "Cek Saldo"
                setBackgroundColor(Color.parseColor("#2563EB"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    tvStatus.text = "Status: Mengambil saldo ${acc.label}..."
                    executor.execute {
                        val (ok, cash, pts) = OvoApiClient.fetchBalance(this@MainActivity, acc)
                        if (ok) {
                            VaultStorage.upsertAccount(
                                this@MainActivity,
                                acc.copy(ovoCash = cash, ovoPoints = pts, lastUpdated = System.currentTimeMillis())
                            )
                        }
                        runOnUiThread {
                            tvStatus.text = if (ok) "Status: Saldo ${acc.label} diperbarui!" else "Status: $cash"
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
        val etManualDeviceId = EditText(this).apply { hint = "Device-Id (UUID dari capture/backup)" }
        val etManualToken = EditText(this).apply { hint = "Authorization / JWT Token (eyJ...)" }

        layout.addView(etManualLabel)
        layout.addView(etManualPhone)
        layout.addView(etManualDeviceId)
        layout.addView(etManualToken)

        AlertDialog.Builder(this)
            .setTitle("Tambah Akun via Token")
            .setView(layout)
            .setPositiveButton("Simpan & Cek Saldo") { _, _ ->
                val token = etManualToken.text.toString().removePrefix("Bearer ").trim()
                if (token.isBlank()) {
                    Toast.makeText(this, "Token wajib diisi!", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val devId = etManualDeviceId.text.toString().trim().ifBlank { UUID.randomUUID().toString() }
                val phone = etManualPhone.text.toString().trim().ifBlank { "-" }
                val label = etManualLabel.text.toString().trim().ifBlank { "Akun_Token" }

                val acc = OvoAccount(
                    id = UUID.randomUUID().toString(),
                    label = label,
                    phone = phone,
                    deviceId = devId,
                    authToken = token
                )
                VaultStorage.upsertAccount(this, acc)
                VaultStorage.setActiveAccountId(this, acc.id)
                refreshAccountList()

                executor.execute {
                    val (ok, cash, pts) = OvoApiClient.fetchBalance(this, acc)
                    if (ok) {
                        VaultStorage.upsertAccount(
                            this,
                            acc.copy(ovoCash = cash, ovoPoints = pts, lastUpdated = System.currentTimeMillis())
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
                            VaultStorage.upsertAccount(
                                this,
                                account.copy(ovoCash = cash, ovoPoints = pts, lastUpdated = System.currentTimeMillis())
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