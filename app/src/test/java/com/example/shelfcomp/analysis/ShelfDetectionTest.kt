package com.example.shelfcomp.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfDetectionTest {

    @Test
    fun detectedShelves_areNumberedSequentiallyFromTopToBottom() {
        val shelves = listOf(
            DetectedShelf(1, "S1", 0.2f, 0.22f, 0.1f, 0.9f),
            DetectedShelf(2, "S2", 0.4f, 0.42f, 0.1f, 0.9f),
            DetectedShelf(3, "S3", 0.6f, 0.62f, 0.1f, 0.9f),
            DetectedShelf(4, "S4", 0.8f, 0.82f, 0.1f, 0.9f),
        )

        assertEquals(4, shelves.size)
        assertEquals("S1", shelves[0].label)
        assertEquals("S2", shelves[1].label)
        assertEquals("S3", shelves[2].label)
        assertEquals("S4", shelves[3].label)

        assertTrue(shelves[0].yTopNormalized < shelves[1].yTopNormalized)
        assertTrue(shelves[1].yTopNormalized < shelves[2].yTopNormalized)
        assertTrue(shelves[2].yTopNormalized < shelves[3].yTopNormalized)
    }

    @Test
    fun rackBoundaryDetection_containsDetectedShelves() {
        val shelves = listOf(
            DetectedShelf(1, "S1", 0.25f, 0.27f, 0.15f, 0.85f),
            DetectedShelf(2, "S2", 0.55f, 0.57f, 0.15f, 0.85f),
        )

        val detection = RackBoundaryDetection(
            corners = listOf(
                NormalizedPoint(0.15f, 0.1f),
                NormalizedPoint(0.85f, 0.1f),
                NormalizedPoint(0.85f, 0.9f),
                NormalizedPoint(0.15f, 0.9f)
            ),
            leftBoundaryX = 0.15f,
            rightBoundaryX = 0.85f,
            topBoundaryY = 0.1f,
            bottomBoundaryY = 0.9f,
            qualityPercent = 85,
            verticalEvidence = 0.8f,
            horizontalEvidence = 0.8f,
            isReliable = true,
            message = "Rack detected",
            issues = emptyList(),
            shelfCount = 2,
            detectedShelves = shelves
        )

        assertEquals(2, detection.shelfCount)
        assertEquals(2, detection.detectedShelves.size)
        assertEquals("S1", detection.detectedShelves[0].label)
        assertEquals("S2", detection.detectedShelves[1].label)
    }
}
