package com.arvr.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.arvr.app.model.FurnitureModel
import com.arvr.app.model.ModelLoadException
import com.arvr.app.model.ModelProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Fetches the picked model and hands it over only once its file is ready to render.
 * A newer pick, or [cancel], discards any fetch still running.
 */
class ModelSelection(
    private val provider: ModelProvider,
    private val scope: CoroutineScope,
    private val onReady: (FurnitureModel) -> Unit,
) {
    var loadingId: String? by mutableStateOf(null)
        private set
    var errorMessage: String? by mutableStateOf(null)
        private set

    private var job: Job? = null

    fun select(id: String) {
        cancel()
        loadingId = id
        job = scope.launch {
            try {
                val model = provider.fetch(id).model
                // A provider may finish without noticing it was cancelled.
                ensureActive()
                loadingId = null
                onReady(model)
            } catch (e: ModelLoadException) {
                ensureActive()
                loadingId = null
                errorMessage = e.message
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        loadingId = null
        errorMessage = null
    }
}
