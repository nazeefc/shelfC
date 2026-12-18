package com.example.shelfcomp.analysis

import android.graphics.BitmapFactory
import com.example.shelfcomp.data.ImageKind
import com.example.shelfcomp.data.OfflineImageEvidence
import kotlin.math.abs

/**
 * Read-only, full-canvas statistics. Never generate a display outline, crop or
 * substitute image for the approved artwork. Only internal dividers are counted.
 */
internal class PlanogramReference private constructor(
    val estimatedShelves: Int?,
    private val colours: DoubleArray,
) {
    // Unordered colour groups keep this independent of individual product positions.
    fun appearanceOverlap(samples: IntArray): Double {
        val total = samples.sum()
        if (total == 0) return 0.0
        return colours.indices.sumOf { minOf(colours[it], samples[it].toDouble() / total) }
    }

    companion object {
        const val COLOUR_GROUPS = 9

        fun read(image: OfflineImageEvidence): PlanogramReference? {
            require(image.kind == ImageKind.PLANOGRAM)
            val bitmap = BitmapFactory.decodeFile(image.localFile.absolutePath) ?: return null
            return try {
                // Read along the displayed rows even for EXIF-rotated sources, without
                // rotating, scaling or writing the original bitmap.
                val sideways = image.rotationDegrees % 180 != 0
                val width = if (sideways) bitmap.height else bitmap.width
                val height = if (sideways) bitmap.width else bitmap.height
                val row = IntArray(width)
                fromRows(height) { y ->
                    if (sideways) {
                        bitmap.getPixels(row, 0, 1, y, 0, 1, width)
                    } else {
                        bitmap.getPixels(row, 0, width, 0, y, width, 1)
                    }
                    row
                }
            } finally {
                bitmap.recycle()
            }
        }

        internal fun fromRows(height: Int, readRow: (Int) -> IntArray): PlanogramReference {
            val counts = IntArray(COLOUR_GROUPS)
            var sections = 0
            var texturedRows = 0
            for (y in 0 until height) {
                val row = readRow(y)
                val middle = row[row.size / 2]
                var similar = 0
                var changes = 0
                var previous = -1
                var samples = 0
                for (x in row.indices step maxOf(1, row.size / 256)) {
                    val pixel = row[x]
                    val group = colourGroup(pixel)
                    counts[group]++
                    samples++
                    if (previous >= 0 && previous != group) changes++
                    if (similarColour(pixel, middle)) similar++
                    previous = group
                }

                // Count a divider only between textured rows. Multiple strokes of
                // the same rail and empty space above or below cannot add shelves.
                if (similar * 5 >= samples * 4 && colourGroup(middle) != WHITE) {
                    if (texturedRows >= 2) sections++
                    texturedRows = 0
                } else if (changes >= maxOf(2, samples / 24)) {
                    texturedRows++
                }
            }
            if (texturedRows >= 2) sections++
            val total = counts.sum().coerceAtLeast(1)
            return PlanogramReference(
                estimatedShelves = sections.takeIf { it > 1 },
                colours = DoubleArray(COLOUR_GROUPS) { counts[it].toDouble() / total }
            )
        }

        private const val WHITE = 8

        // Six broad hue groups plus dark, grey and light neutrals.
        fun colourGroup(pixel: Int): Int {
            val r = pixel shr 16 and 255
            val g = pixel shr 8 and 255
            val b = pixel and 255
            val hi = maxOf(r, g, b)
            val lo = minOf(r, g, b)
            if (hi < 48) return 0
            if (hi - lo < 32) return if (hi > 210) WHITE else 7
            val mid = (hi + lo) / 2
            return (if (r > mid) 4 else 0) + (if (g > mid) 2 else 0) + (if (b > mid) 1 else 0)
        }

        private fun similarColour(a: Int, b: Int): Boolean =
            abs((a shr 16 and 255) - (b shr 16 and 255)) <= 24 &&
                abs((a shr 8 and 255) - (b shr 8 and 255)) <= 24 &&
                abs((a and 255) - (b and 255)) <= 24
    }
}
