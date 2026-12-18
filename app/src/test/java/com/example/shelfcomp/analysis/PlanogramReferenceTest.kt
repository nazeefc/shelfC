package com.example.shelfcomp.analysis

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanogramReferenceTest {
    private val white = IntArray(32) { 0xffffff }
    private val divider = IntArray(32) { 0x0000ff }
    private val products = IntArray(32) { if (it % 2 == 0) 0xff0000 else 0x00ff00 }

    @Test
    fun fullCanvasIncludesWhiteMarginsWithoutChangingAnyPixels() {
        val image = List(8) { white } + listOf(products, products, divider, divider, products, products, white)
        val original = image.map { it.clone() }
        val hints = PlanogramReference.fromRows(image.size, image::get)

        image.forEachIndexed { index, row -> assertArrayEquals(original[index], row) }
        val allWhite = IntArray(PlanogramReference.COLOUR_GROUPS)
        allWhite[PlanogramReference.colourGroup(0xffffff)] = 1
        assertEquals(9.0 / image.size, hints.appearanceOverlap(allWhite), 1e-6)
        assertEquals(2, hints.estimatedShelves)
    }

    @Test
    fun productPositionsAndOuterLinesDoNotDictateTheShelfLayout() {
        val rows = listOf(divider, products, products, divider, products, products, divider)
        val reference = PlanogramReference.fromRows(rows.size, rows::get)
        val reversed = PlanogramReference.fromRows(rows.size) { rows[it].reversedArray() }
        val sample = IntArray(PlanogramReference.COLOUR_GROUPS)
        sample[PlanogramReference.colourGroup(0xff0000)] = 1
        assertEquals(2, reference.estimatedShelves)
        assertEquals(reference.estimatedShelves, reversed.estimatedShelves)
        assertEquals(reference.appearanceOverlap(sample), reversed.appearanceOverlap(sample), 0.0)
    }

    @Test
    fun noInternalEvidenceLeavesShelfCountUnknown() {
        assertNull(PlanogramReference.fromRows(16) { white }.estimatedShelves)
        assertNull(PlanogramReference.fromRows(16) { products }.estimatedShelves)
    }

    @Test
    fun onlyValidClockwiseAfterImageCornersCanBeConfirmed() {
        val a = NormalizedPoint(0.1f, 0.2f)
        val b = NormalizedPoint(0.9f, 0.1f)
        val c = NormalizedPoint(0.8f, 0.9f)
        val d = NormalizedPoint(0.15f, 0.8f)
        assertTrue(listOf(a, b, c, d).isClockwiseQuad())
        assertFalse(listOf(a, c, b, d).isClockwiseQuad())
        assertFalse(listOf(a, b, c, c).isClockwiseQuad())
        assertFalse(listOf(a, b, c).isClockwiseQuad())
        assertFalse(listOf(a, b, c, d.copy(y = 1.1f)).isClockwiseQuad())
    }
}
