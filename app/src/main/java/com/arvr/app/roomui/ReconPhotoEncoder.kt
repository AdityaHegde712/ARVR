package com.arvr.app.roomui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/**
 * Re-encodes a photo as an upright JPEG with no metadata, so location never leaves the phone.
 *
 * [ImageDecoder] applies the EXIF rotation while decoding. `BitmapFactory` does not, which would
 * upload portrait photos sideways once the tag is stripped.
 */
@Throws(IOException::class)
fun encodePhotoForUpload(resolver: ContentResolver, uri: Uri, maxDimension: Int = 1024): ByteArray {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longest = maxOf(info.size.width, info.size.height)
        if (longest > maxDimension) {
            val scale = maxDimension.toFloat() / longest
            decoder.setTargetSize(
                (info.size.width * scale).roundToInt().coerceAtLeast(1),
                (info.size.height * scale).roundToInt().coerceAtLeast(1),
            )
        }
    }
    try {
        return ByteArrayOutputStream().use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)) throw IOException("Could not encode photo")
            out.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}
