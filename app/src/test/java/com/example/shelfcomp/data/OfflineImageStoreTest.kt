package com.example.shelfcomp.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineImageStoreTest {
    @Test
    fun sourceTypes_areClassifiedWithoutNetwork() {
        assertEquals(ImageSourceType.MISSING, ImageVersioning.sourceType(null))
        assertEquals(ImageSourceType.MISSING, ImageVersioning.sourceType(""))
        assertEquals(
            ImageSourceType.REMOTE_URL,
            ImageVersioning.sourceType("https://example.com/planogram.jpg")
        )
        assertEquals(
            ImageSourceType.CONTENT_URI,
            ImageVersioning.sourceType("content://media/external/images/1")
        )
        assertEquals(
            ImageSourceType.LOCAL_FILE,
            ImageVersioning.sourceType("/data/data/com.example.shelfcomp/files/after.jpg")
        )
    }

    @Test
    fun replacingSamePathChangesSourceVersionAndHash() {
        val file = File.createTempFile("shelfcomp", ".jpg")
        try {
            file.writeText("first-image-bytes")
            val firstVersion = ImageVersioning.localSourceVersion(file)
            val firstHash = ImageVersioning.contentHash(file)

            file.writeText("second-image-bytes")
            val secondVersion = ImageVersioning.localSourceVersion(file)
            val secondHash = ImageVersioning.contentHash(file)

            assertNotEquals(firstHash, secondHash)
            assertNotEquals(firstVersion, secondVersion)
        } finally {
            file.delete()
        }
    }

    @Test
    fun cacheKeyIsolatedByDisplayAndImageKind() {
        val displayA = ImageVersioning.cacheKey("ACH129", ImageKind.PLANOGRAM)
        val displayB = ImageVersioning.cacheKey("ACH130", ImageKind.PLANOGRAM)
        val afterA = ImageVersioning.cacheKey("ACH129", ImageKind.AFTER)

        assertNotEquals(displayA, displayB)
        assertNotEquals(displayA, afterA)
        assertTrue(displayA.contains("ACH129"))
    }
}
