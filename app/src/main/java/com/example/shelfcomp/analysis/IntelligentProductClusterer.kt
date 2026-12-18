package com.example.shelfcomp.analysis

import kotlin.math.max

/**
 * Cluster of detected retail products forming a physical display section.
 */
data class ProductCluster(
    val products: List<DetectedProduct>,
    val leftNormalized: Float,
    val topNormalized: Float,
    val rightNormalized: Float,
    val bottomNormalized: Float,
    val densityScore: Float,
    val containsCenter: Boolean,
)

object IntelligentProductClusterer {

    /**
     * Groups detected products into display clusters and identifies the primary
     * central display cluster while excluding neighboring displays on the left or right.
     */
    fun clusterProducts(
        products: List<DetectedProduct>,
        centerXHint: Float = 0.5f,
    ): List<ProductCluster> {
        if (products.isEmpty()) return emptyList()

        // Sort products horizontally by center X
        val sorted = products.sortedBy { it.centerXNormalized }

        // Find vertical gaps/splits in product distribution to separate adjacent displays
        val clusters = mutableListOf<MutableList<DetectedProduct>>()
        var currentCluster = mutableListOf<DetectedProduct>()
        val maxGap = 0.08f // 8% of image width gap separates distinct physical displays

        for (product in sorted) {
            if (currentCluster.isEmpty()) {
                currentCluster.add(product)
            } else {
                val clusterRight = currentCluster.maxOf { it.rightNormalized }
                val gap = max(0f, product.leftNormalized - clusterRight)
                if (gap > maxGap) {
                    clusters.add(currentCluster)
                    currentCluster = mutableListOf(product)
                } else {
                    currentCluster.add(product)
                }
            }
        }
        if (currentCluster.isNotEmpty()) {
            clusters.add(currentCluster)
        }

        // Convert lists of products to ProductCluster objects
        return clusters.map { clusterList ->
            val left = clusterList.minOf { it.leftNormalized }
            val top = clusterList.minOf { it.topNormalized }
            val right = clusterList.maxOf { it.rightNormalized }
            val bottom = clusterList.maxOf { it.bottomNormalized }
            val containsCenter = centerXHint in left..right

            val densityScore = (clusterList.size.toFloat() / max(0.01f, (right - left) * (bottom - top)))
                .coerceIn(0.1f, 10.0f)

            ProductCluster(
                products = clusterList,
                leftNormalized = left,
                topNormalized = top,
                rightNormalized = right,
                bottomNormalized = bottom,
                densityScore = densityScore,
                containsCenter = containsCenter,
            )
        }.sortedByDescending { if (it.containsCenter) 1000f + it.products.size else it.products.size.toFloat() }
    }

    /**
     * Derives a candidate quadrilateral boundary from the central target product cluster.
     */
    fun clusterToQuadrilateral(cluster: ProductCluster): List<NormalizedPoint> {
        val l = cluster.leftNormalized
        val r = cluster.rightNormalized
        val t = cluster.topNormalized
        val b = cluster.bottomNormalized
        return listOf(
            NormalizedPoint(l, t),
            NormalizedPoint(r, t),
            NormalizedPoint(r, b),
            NormalizedPoint(l, b),
        )
    }
}
