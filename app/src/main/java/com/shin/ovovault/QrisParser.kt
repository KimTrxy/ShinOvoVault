package com.shin.ovovault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer

data class ParsedQris(
    val rawPayload: String,
    val merchantName: String,
    val merchantCity: String,
    val embeddedAmount: Long?
)

data class QrisScanResult(
    val qris: ParsedQris?,
    val errorMessage: String? = null
)

object QrisParser {

    fun decodeFromUri(context: Context, uri: Uri): QrisScanResult {
        val payload = tryMlKit(context, uri) ?: tryZxingMultiPass(context, uri)
            ?: return QrisScanResult(
                qris = null,
                errorMessage = "Pola QR tidak terdeteksi di gambar. Pastikan kotak QRIS terlihat utuh."
            )

        val clean = payload.trim()
        if (!clean.startsWith("000201")) {
            return QrisScanResult(
                qris = null,
                errorMessage = "QR terbaca tapi bukan format QRIS: ${clean.take(50)}"
            )
        }

        val tags = parseEmvTags(clean)
        val merchantName = tags["59"] ?: "Merchant QRIS"
        val merchantCity = tags["60"] ?: "-"
        val amount = tags["54"]?.toDoubleOrNull()?.toLong()

        return QrisScanResult(
            qris = ParsedQris(
                rawPayload = clean,
                merchantName = merchantName,
                merchantCity = merchantCity,
                embeddedAmount = amount
            ),
            errorMessage = null
        )
    }

    private fun tryMlKit(context: Context, uri: Uri): String? {
        return try {
            val options = BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build()
            val scanner = BarcodeScanning.getClient(options)
            val image = InputImage.fromFilePath(context, uri)
            val barcodes = Tasks.await(scanner.process(image))
            scanner.close()
            barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue?.trim()
        } catch (_: Exception) {
            null
        }
    }

    private fun tryZxingMultiPass(context: Context, uri: Uri): String? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val rawBmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null

        val maxDim = maxOf(rawBmp.width, rawBmp.height)
        val baseBmp = if (maxDim > 2400) {
            val ratio = 2400f / maxDim.toFloat()
            Bitmap.createScaledBitmap(
                rawBmp,
                (rawBmp.width * ratio).toInt(),
                (rawBmp.height * ratio).toInt(),
                true
            )
        } else {
            rawBmp
        }

        val crops = mutableListOf<Bitmap>()
        crops.add(baseBmp)

        val w = baseBmp.width
        val h = baseBmp.height
        if (w >= 300 && h >= 300) {
            // Crop 75% tengah (untuk foto standee / poster QRIS)
            crops.add(
                Bitmap.createBitmap(
                    baseBmp,
                    (w * 0.125f).toInt(),
                    (h * 0.125f).toInt(),
                    (w * 0.75f).toInt(),
                    (h * 0.75f).toInt()
                )
            )
            // Crop 55% tengah (untuk screenshot layar penuh dengan QR kecil di tengah)
            crops.add(
                Bitmap.createBitmap(
                    baseBmp,
                    (w * 0.225f).toInt(),
                    (h * 0.225f).toInt(),
                    (w * 0.55f).toInt(),
                    (h * 0.55f).toInt()
                )
            )
        }

        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
        )
        val reader = MultiFormatReader()

        for (bmp in crops) {
            val cw = bmp.width
            val ch = bmp.height
            val pixels = IntArray(cw * ch)
            bmp.getPixels(pixels, 0, cw, 0, 0, cw, ch)
            val source = RGBLuminanceSource(cw, ch, pixels)

            val bitmaps = listOf(
                BinaryBitmap(HybridBinarizer(source)),
                BinaryBitmap(GlobalHistogramBinarizer(source)),
                BinaryBitmap(HybridBinarizer(source.invert()))
            )

            for (bin in bitmaps) {
                try {
                    val res = reader.decode(bin, hints)
                    if (!res.text.isNullOrBlank()) return res.text.trim()
                } catch (_: Exception) {
                } finally {
                    reader.reset()
                }
            }
        }
        return null
    }

    private fun parseEmvTags(data: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var i = 0
        while (i + 4 <= data.length) {
            val tag = data.substring(i, i + 2)
            val len = data.substring(i + 2, i + 4).toIntOrNull() ?: break
            if (i + 4 + len > data.length) break
            val value = data.substring(i + 4, i + 4 + len)
            result[tag] = value
            i += 4 + len
        }
        return result
    }
}