package com.arvr.app.ar

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.tensorflow.lite.Interpreter
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Runs the real depth model. Skipped when the git-ignored model file is not in the build. */
@RunWith(AndroidJUnit4::class)
class MLDepthSourceInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun closingBehindARunningScanLetsItFinish() {
        assumeTrue(context.assets.list("ml").orEmpty().contains("depth_anything_v2_small_float.tflite"))
        val source = MLDepthSource { model -> Interpreter(model, Interpreter.Options().setNumThreads(4)) }
        val executor = Executors.newSingleThreadExecutor()

        assertTrue(executor.submit(Callable { source.load(context) }).get(2, TimeUnit.MINUTES))
        val scan = executor.submit(Callable { source.runInference(ByteArray(480 * 640 * 3) { it.toByte() }, 480, 640) })
        executor.execute { source.close() }
        executor.shutdown()

        val depth = scan.get(3, TimeUnit.MINUTES)
        assertNotNull(depth)
        assertEquals(518 * 518, depth!!.data.size)
        assertTrue(depth.data.all { it.isFinite() })
        assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS))
        assertFalse(source.isAvailable())
    }
}
