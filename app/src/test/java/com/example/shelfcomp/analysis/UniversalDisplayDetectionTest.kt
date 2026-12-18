package com.example.shelfcomp.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalDisplayDetectionTest {

    @Test
    fun intelligentProductClusterer_groupsCenterDisplaySeparatelyFromNeighbors() {
        // Create synthetic products representing a central display and a neighboring right display
        val centralProducts = listOf(
            DetectedProduct(0.25f, 0.1f, 0.35f, 0.3f, 0.30f, 0.2f, 0.3f, 0.9f),
            DetectedProduct(0.33f, 0.1f, 0.45f, 0.3f, 0.39f, 0.2f, 0.3f, 0.9f),
            DetectedProduct(0.42f, 0.35f, 0.55f, 0.6f, 0.48f, 0.475f, 0.6f, 0.95f),
        )

        val neighborProducts = listOf(
            DetectedProduct(0.75f, 0.1f, 0.9f, 0.3f, 0.825f, 0.2f, 0.3f, 0.85f),
            DetectedProduct(0.78f, 0.35f, 0.92f, 0.6f, 0.85f, 0.475f, 0.6f, 0.85f),
        )

        val allProducts = centralProducts + neighborProducts
        val clusters = IntelligentProductClusterer.clusterProducts(allProducts, centerXHint = 0.5f)

        assertEquals(2, clusters.size)

        val primaryCluster = clusters.first()
        assertTrue(primaryCluster.containsCenter)
        assertEquals(3, primaryCluster.products.size)

        val quad = IntelligentProductClusterer.clusterToQuadrilateral(primaryCluster)
        assertEquals(4, quad.size)
        assertTrue(quad.isClockwiseQuad())
    }

    @Test
    fun normalizedPointClockwiseQuad_validatesGeometryCorrectly() {
        val validQuad = listOf(
            NormalizedPoint(0.1f, 0.1f),
            NormalizedPoint(0.9f, 0.1f),
            NormalizedPoint(0.9f, 0.9f),
            NormalizedPoint(0.1f, 0.9f),
        )
        assertTrue(validQuad.isClockwiseQuad())

        val crossedQuad = listOf(
            NormalizedPoint(0.1f, 0.1f),
            NormalizedPoint(0.1f, 0.9f),
            NormalizedPoint(0.9f, 0.1f),
            NormalizedPoint(0.9f, 0.9f),
        )
        org.junit.Assert.assertFalse(crossedQuad.isClockwiseQuad())
    }
}
