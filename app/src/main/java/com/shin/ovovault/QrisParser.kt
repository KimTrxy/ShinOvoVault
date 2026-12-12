package com.shin.ovovault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer

data class ParsedQris(
    val rawPayload: String,
    val merchantName: String,
    val merchantCity: String,
    val embeddedAmount: Long?
)

object QrisParser {

    fun decodeFromUri(context: Context, uri: Uri): ParsedQris? {
        val rawBmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it)
        } ?: return null

        val bmp = if (rawBmp.width > 1200 || rawBmp.height > 1200) {
            val ratio = minOf(1200f / rawBmp.width, 1200f / rawBmp.height)
            Bitmap.createScaledBitmap(
                rawBmp,
                (rawBmp.width * ratio).toInt(),
                (rawBmp.height * ratio).toInt(),
                true
            )
        } else rawBmp

        val width = bmp.width
        val height = bmp.height
        val pixels = IntArray(width * height)
        bmp.getPixels(pixels, 0, width, 0, 0, width, height)

        val source = RGBLuminanceSource(width, height, pixels)
        val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
        val payload = try {
            MultiFormatReader().decode(binaryBitmap).text
        } catch (e: Exception) {
            return null
        }

        if (!payload.startsWith("000201")) return null

        val tags = parseEmvTags(payload)
        val merchantName = tags["59"] ?: "Merchant QRIS"
        val merchantCity = tags["60"] ?: "-"
        val amount = tags["54"]?.toDoubleOrNull()?.toLong()

        return ParsedQris(
            rawPayload = payload,
            merchantName = merchantName,
            merchantCity = merchantCity,
            embeddedAmount = amount
        )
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