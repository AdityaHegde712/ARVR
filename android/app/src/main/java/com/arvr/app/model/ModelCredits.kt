package com.arvr.app.model

/** Who made a model, and where its licence can be read. */
data class ModelCredit(val attribution: String, val licenseUrl: String)

private const val CC_BY_4_URL = "https://creativecommons.org/licenses/by/4.0/legalcode"
private const val CC0_URL = "https://creativecommons.org/publicdomain/zero/1.0/legalcode"

/** Credits for the GLBs in the APK, which are unmodified Khronos glTF Sample Assets. */
private val bundledCredits = mapOf(
    "glam_velvet_sofa" to
        ModelCredit("Glam Velvet Sofa by Eric Chadwick, © 2021 Wayfair, LLC, CC BY 4.0", CC_BY_4_URL),
    "damask_purple_gold_chair" to
        ModelCredit("Chair Damask Purplegold by Eric Chadwick, © 2021 Wayfair, CC BY 4.0", CC_BY_4_URL),
    "sheen_chair" to ModelCredit("Sheen Chair by Eric Chadwick, CC0", CC0_URL),
)

/** Credit by model id for every model the picker can show. */
val modelCredits: Map<String, ModelCredit> =
    bundledCredits + RemoteModelCatalog.sources.associate {
        it.id to ModelCredit(it.attribution, it.licenseUrl)
    }
