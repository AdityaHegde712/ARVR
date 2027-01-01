package com.arvr.app.model

/**
 * Serves the fixed [RemoteModelCatalog] through a verified disk cache.
 *
 * Listing never touches the network. Each model's `assetPath` is a `file:` URI into the
 * cache, which only exists after [fetch] succeeds, so callers must fetch before rendering.
 *
 * The renderer must load that path with SceneView's `fileLocation` overload of
 * `rememberModelInstance`; the `assetFileLocation` overload reads APK assets only.
 */
class RemoteMarketplaceModelProvider(
    private val cache: GlbDiskCache,
    private val sources: List<RemoteModelSource> = RemoteModelCatalog.sources,
) : ModelProvider {

    init {
        require(sources.distinctBy { it.id }.size == sources.size) { "model ids must be unique" }
    }

    override val providerName: String = "Online catalog"

    override suspend fun listAvailable(): List<FurnitureModel> = sources.map(::toModel)

    override suspend fun fetch(id: String): ModelInstance {
        val source = sources.find { it.id == id }
            ?: throw ModelLoadException("Model not found: $id")
        return ModelInstance(toModel(source), cache.load(source))
    }

    private fun toModel(source: RemoteModelSource) = FurnitureModel(
        id = source.id,
        name = source.name,
        assetPath = cache.fileFor(source).toURI().toString(),
        category = source.category,
        defaultScale = 1.0f,
        defaultYawDegrees = 0f,
    )
}
