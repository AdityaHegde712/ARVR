package com.arvr.app.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Source-agnostic catalog of furniture models.
 *
 * [LocalAssetModelProvider] serves models bundled in the APK and
 * [RemoteMarketplaceModelProvider] downloads them. A model's `assetPath` may point at a
 * file that does not exist until [fetch] succeeds, so fetch a model before placing it.
 */
interface ModelProvider {
    /** Human-readable provider name, shown in the picker header. */
    val providerName: String

    /** Lists the models this provider can currently serve. */
    suspend fun listAvailable(): List<FurnitureModel>

    /**
     * Resolves a model id to loadable GLB bytes.
     * @throws ModelLoadException when the model cannot be served.
     */
    suspend fun fetch(id: String): ModelInstance
}

/** Serves models bundled in the APK via the (test-pinned) [ModelRepository]. */
class LocalAssetModelProvider(
    private val repository: ModelRepository,
) : ModelProvider {

    // ModelRepository's caches are not thread-safe, so its reads run one at a time.
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)

    override val providerName: String = "Bundled catalog"

    override suspend fun listAvailable(): List<FurnitureModel> = repository.listModels()

    override suspend fun fetch(id: String): ModelInstance = withContext(dispatcher) {
        try {
            repository.loadModel(id)
        } catch (e: IOException) {
            throw ModelLoadException("Could not read bundled model $id: ${e.message}", e)
        }
    }
}

/**
 * Merges several providers into one catalog, which is what the picker shows.
 */
class CompositeModelProvider(
    private val providers: List<ModelProvider>,
) : ModelProvider {

    override val providerName: String = "All sources"

    override suspend fun listAvailable(): List<FurnitureModel> =
        providers.flatMap { runCatching { it.listAvailable() }.getOrDefault(emptyList()) }

    override suspend fun fetch(id: String): ModelInstance {
        for (provider in providers) {
            val hasIt = runCatching {
                provider.listAvailable().any { it.id == id }
            }.getOrDefault(false)
            if (hasIt) return provider.fetch(id)
        }
        throw ModelLoadException("No provider can serve model: $id")
    }
}
