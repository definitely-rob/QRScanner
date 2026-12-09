package com.example.qrscanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.camera.core.ImageProxy
import java.io.IOException
import kotlin.math.max
import zxingcpp.BarcodeReader
import zxingcpp.BarcodeReader.Format

/** Reads codes on the phone with zxing-cpp. Use one instance per thread. */
class Decoder {

    private val reader = BarcodeReader(
        BarcodeReader.Options(
            formats = setOf(
                Format.QR_CODE, Format.MICRO_QR_CODE,
                Format.EAN_13, Format.EAN_8, Format.UPC_A, Format.UPC_E,
            ),
            tryHarder = true,
            tryRotate = true,
            tryInvert = true,
            tryDownscale = true,
            textMode = BarcodeReader.TextMode.PLAIN,
        ),
    )

    fun read(image: ImageProxy): List<DetectedCode> = convert(reader.read(image))

    fun read(context: Context, uri: Uri): List<DetectedCode> {
        val bitmap = loadBitmap(context, uri)
        return convert(reader.read(bitmap, Rect(0, 0, bitmap.width, bitmap.height), 0))
    }

    private fun convert(results: List<BarcodeReader.Result>): List<DetectedCode> =
        results.mapNotNull { result ->
            val text = result.text
            when {
                text.isNullOrEmpty() -> null
                result.format in QR_FORMATS -> DetectedCode(CodeKind.QR, text, "QR_CODE")
                // The library reports a 12-digit UPC-A as a 13-digit EAN with a leading zero.
                text.length == 13 && text.startsWith("0") -> DetectedCode(CodeKind.PRODUCT, text.drop(1), "UPC_A")
                text.length == 12 -> DetectedCode(CodeKind.PRODUCT, text, "UPC_A")
                text.length == 8 -> DetectedCode(CodeKind.PRODUCT, text, "EAN_8")
                else -> DetectedCode(CodeKind.PRODUCT, text, "EAN_13")
            }
        }.distinct()

    private fun loadBitmap(context: Context, uri: Uri): Bitmap {
        val source = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = max(info.size.width, info.size.height)
                if (longest > MAX_IMAGE_SIZE) {
                    val scale = MAX_IMAGE_SIZE.toFloat() / longest
                    decoder.setTargetSize(
                        max(1, (info.size.width * scale).toInt()),
                        max(1, (info.size.height * scale).toInt()),
                    )
                }
            }
        } else {
            loadBitmapLegacy(context, uri)
        }
        // Drawn onto white, because a black code on a transparent background would read as all black.
        val flattened = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        flattened.eraseColor(Color.WHITE)
        Canvas(flattened).drawBitmap(source, 0f, 0f, null)
        source.recycle()
        return flattened
    }

    private fun loadBitmapLegacy(context: Context, uri: Uri): Bitmap {
        fun decode(options: BitmapFactory.Options): Bitmap? =
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_IMAGE_SIZE) sample *= 2
        return decode(BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IOException("Could not read image")
    }

    private companion object {
        const val MAX_IMAGE_SIZE = 3072

        val QR_FORMATS = setOf(
            Format.QR_CODE, Format.QR_CODE_MODEL_1, Format.QR_CODE_MODEL_2, Format.MICRO_QR_CODE,
        )
    }
}
