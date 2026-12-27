package com.arvr.app.model

/** One downloadable GLB, pinned by size and checksum, with the credit its licence requires. */
data class RemoteModelSource(
    val id: String,
    val name: String,
    val category: String,
    val url: String,
    val sizeBytes: Int,
    val sha256: String,
    val license: String,
    val licenseUrl: String,
    /** Credit line to show wherever the model is presented to users. */
    val attribution: String,
) {
    init {
        // The id becomes a file name in the cache, so it must not contain path characters.
        require(ID_PATTERN.matches(id)) { "id must be lowercase letters, digits and hyphens: $id" }
        require(url.startsWith("https://")) { "url must use https: $url" }
        require(sizeBytes > 0) { "sizeBytes must be > 0" }
        require(SHA256_PATTERN.matches(sha256)) { "sha256 must be 64 lowercase hex digits" }
        require(license.isNotBlank()) { "license must not be blank" }
        require(attribution.isNotBlank()) { "attribution must not be blank" }
    }

    private companion object {
        val ID_PATTERN = Regex("[a-z0-9]+(-[a-z0-9]+)*")
        val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    }
}

/**
 * Fixed Phase 1 sources: Khronos glTF Sample Assets, pinned to one commit so the files
 * cannot change underneath the checksums. Models are authored in metres and used unmodified.
 * Licences were read from each model's LICENSE.md and metadata.json at that commit; see
 * THIRD_PARTY_MODELS.md.
 */
object RemoteModelCatalog {

    private const val BASE_URL =
        "https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/" +
            "6927e3f720516e33929f0361d564a2c075f4b3d2/Models"
    private const val CC_BY_4 = "CC-BY-4.0"
    private const val CC_BY_4_URL = "https://creativecommons.org/licenses/by/4.0/legalcode"
    private const val CC0 = "CC0-1.0"
    private const val CC0_URL = "https://creativecommons.org/publicdomain/zero/1.0/legalcode"

    val sources: List<RemoteModelSource> = listOf(
        RemoteModelSource(
            id = "specular-silk-pouf",
            name = "Silk Pouf",
            category = "seating",
            url = "$BASE_URL/SpecularSilkPouf/glTF-Binary/SpecularSilkPouf.glb",
            sizeBytes = 4_632_512,
            sha256 = "a028bc6a7ac8981044fba414c1de633ac775b53602ad386f8ece74aec81d1006",
            license = CC_BY_4,
            licenseUrl = CC_BY_4_URL,
            attribution = "Specular Silk Pouf by Eric Chadwick, © 2023 Wayfair, LLC, CC BY 4.0",
        ),
        RemoteModelSource(
            id = "punctual-floor-lamp",
            name = "Floor Lamp",
            category = "lighting",
            url = "$BASE_URL/LightsPunctualLamp/glTF-Binary/LightsPunctualLamp.glb",
            sizeBytes = 4_341_320,
            sha256 = "b9a95cd0e17dea5284117e54807b49b746960038457a31a0011b9344acc11104",
            license = CC_BY_4,
            licenseUrl = CC_BY_4_URL,
            attribution = "Lamp with Punctual Lights by DGG, © 2021 DGG, CC BY 4.0",
        ),
        RemoteModelSource(
            id = "iridescence-table-lamp",
            name = "Iridescent Table Lamp",
            category = "lighting",
            url = "$BASE_URL/IridescenceLamp/glTF-Binary/IridescenceLamp.glb",
            sizeBytes = 4_083_912,
            sha256 = "17cfdc79ec9e38fadb28db159734c5f9592ca423977b546e5057e350ba29ff13",
            license = CC_BY_4,
            licenseUrl = CC_BY_4_URL,
            attribution = "Iridescence Lamp by Eric Chadwick, © 2022 Wayfair, LLC, CC BY 4.0",
        ),
        RemoteModelSource(
            id = "diffuse-transmission-plant",
            name = "Potted Plant",
            category = "decor",
            url = "$BASE_URL/DiffuseTransmissionPlant/glTF-Binary/DiffuseTransmissionPlant.glb",
            sizeBytes = 5_759_100,
            sha256 = "1748be8847e24bdd5cb6c5ac2bfd0afe8f11efc4f85091148550555e47c7ee83",
            license = "$CC_BY_4 AND $CC0",
            licenseUrl = CC_BY_4_URL,
            attribution = "Diffuse Transmission Plant by Eric Chadwick, © 2024 Darmstadt Graphics " +
                "Group GmbH, CC BY 4.0; original model by Rico Cilliers (Poly Haven), CC0",
        ),
        RemoteModelSource(
            id = "glass-vase-flowers",
            name = "Glass Vase with Flowers",
            category = "decor",
            url = "$BASE_URL/GlassVaseFlowers/glTF-Binary/GlassVaseFlowers.glb",
            sizeBytes = 1_819_824,
            sha256 = "faa2e19329961652b585cc62132ef50b1d95dca8a6a2fd63409158e680563761",
            license = CC0,
            licenseUrl = CC0_URL,
            attribution = "Glass Vase with Flowers by Eric Chadwick and Rico Cilliers, CC0",
        ),
    )

    /** Credit line and licence link by model id, for display next to each model. */
    val credits: Map<String, String> =
        sources.associate { it.id to "${it.attribution} (${it.licenseUrl})" }
}
