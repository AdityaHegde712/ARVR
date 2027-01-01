package com.arvr.app.roomui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class ReconPhotoEncoderInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** A phone held upright stores a sideways image plus a "rotate 90 degrees" tag. */
    @Test
    fun portraitPhotoIsUploadedUprightWithoutLocation() {
        val source = File(context.cacheDir, "portrait.jpg")
        val sensor = Bitmap.createBitmap(2000, 1000, Bitmap.Config.ARGB_8888).apply {
            for (x in 0 until width) for (y in 0 until height) setPixel(x, y, if (x < width / 2) Color.RED else Color.BLUE)
        }
        source.outputStream().use { sensor.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(source.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "37/1,20/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            saveAttributes()
        }

        val encoded = encodePhotoForUpload(context.contentResolver, Uri.fromFile(source))

        val result = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)
        assertEquals(512, result.width)
        assertEquals(1024, result.height)
        // Rotating clockwise moves the sensor's left half to the top.
        val top = result.getPixel(256, 200)
        val bottom = result.getPixel(256, 824)
        assertTrue("top should be red", Color.red(top) > 200 && Color.blue(top) < 60)
        assertTrue("bottom should be blue", Color.blue(bottom) > 200 && Color.red(bottom) < 60)
        val exif = ExifInterface(ByteArrayInputStream(encoded))
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        source.delete()
    }
}
