package com.arvr.app.ui

import com.arvr.app.model.FurnitureModel
import com.arvr.app.model.ModelInstance
import com.arvr.app.model.ModelLoadException
import com.arvr.app.model.ModelProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelSelectionTest {

    private val ready = mutableListOf<String>()

    /** Ignores cancellation, like a blocking download that finishes late. */
    private class FakeProvider(ids: List<String>) : ModelProvider {
        val results = ids.associateWith { CompletableDeferred<Unit>() }

        override val providerName = "Fake"

        override suspend fun listAvailable(): List<FurnitureModel> = results.keys.map(::model)

        override suspend fun fetch(id: String): ModelInstance = withContext(NonCancellable) {
            results.getValue(id).await()
            ModelInstance(model(id), ByteArray(0))
        }

        private fun model(id: String) =
            FurnitureModel(id, id, "models/$id.glb", "seating", 1f, 0f)
    }

    private val provider = FakeProvider(listOf("sofa", "chair"))

    @Test
    fun `should hand over a model only after its fetch succeeds`() = runTest {
        val selection = ModelSelection(provider, this) { ready += it.id }

        selection.select("sofa")
        runCurrent()
        assertEquals("sofa", selection.loadingId)
        assertTrue(ready.isEmpty())

        provider.results.getValue("sofa").complete(Unit)
        runCurrent()
        assertNull(selection.loadingId)
        assertEquals(listOf("sofa"), ready)
    }

    @Test
    fun `should report a failed fetch and clear the error on the next pick`() = runTest {
        val selection = ModelSelection(provider, this) { ready += it.id }

        selection.select("sofa")
        provider.results.getValue("sofa").completeExceptionally(ModelLoadException("offline"))
        runCurrent()
        assertEquals("offline", selection.errorMessage)
        assertNull(selection.loadingId)
        assertTrue(ready.isEmpty())

        selection.select("chair")
        assertNull(selection.errorMessage)
        provider.results.getValue("chair").complete(Unit)
        runCurrent()
        assertEquals(listOf("chair"), ready)
    }

    @Test
    fun `should ignore a late result from a replaced pick`() = runTest {
        val selection = ModelSelection(provider, this) { ready += it.id }

        selection.select("sofa")
        runCurrent()
        selection.select("chair")
        runCurrent()
        provider.results.getValue("sofa").complete(Unit)
        runCurrent()
        assertEquals("chair", selection.loadingId)
        assertTrue(ready.isEmpty())

        provider.results.getValue("chair").complete(Unit)
        runCurrent()
        assertEquals(listOf("chair"), ready)
    }

    @Test
    fun `should ignore a late failure after cancel`() = runTest {
        val selection = ModelSelection(provider, this) { ready += it.id }

        selection.select("sofa")
        runCurrent()
        selection.cancel()
        provider.results.getValue("sofa").completeExceptionally(ModelLoadException("offline"))
        runCurrent()

        assertNull(selection.loadingId)
        assertNull(selection.errorMessage)
        assertTrue(ready.isEmpty())
    }
}
