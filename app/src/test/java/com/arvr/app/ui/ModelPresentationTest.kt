package com.arvr.app.ui

import com.arvr.app.model.RemoteModelCatalog
import com.arvr.app.model.modelCredits
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class ModelPresentationTest {

    // Unit tests run from the app module directory.
    private val bundledIds = File("src/main/assets/models").listFiles { file -> file.extension == "glb" }
        .orEmpty()
        .map { it.nameWithoutExtension }

    private val shownIds = (bundledIds + RemoteModelCatalog.sources.map { it.id }).toSet()

    @Test
    fun `should credit every bundled and remote model`() {
        assertTrue(bundledIds.isNotEmpty())
        assertEquals(shownIds, modelCredits.keys)
        for (source in RemoteModelCatalog.sources) {
            val credit = modelCredits.getValue(source.id)
            assertEquals(source.attribution, credit.attribution)
            assertEquals(source.licenseUrl, credit.licenseUrl)
        }
    }

    @Test
    fun `should have a thumbnail for every bundled and remote model`() {
        assertEquals(shownIds, modelThumbnails.keys)
    }
}
