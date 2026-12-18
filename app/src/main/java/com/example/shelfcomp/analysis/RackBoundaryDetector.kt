package com.example.shelfcomp.analysis

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.example.shelfcomp.data.ImageKind
import com.example.shelfcomp.data.OfflineImageEvidence
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

data class NormalizedPoint(
    val x: Float,
    val y: Float,
)

// Image Y increases downwards. Four positive turns exclude crossed or collapsed sides.
internal fun List<NormalizedPoint>.isClockwiseQuad(): Boolean {
    if (size != 4 || any { it.x !in 0f..1f || it.y !in 0f..1f }) return false
    return indices.all { index ->
        val a = this[index]
        val b = this[(index + 1) % size]
        val c = this[(index + 2) % size]
        (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x) > 0f
    }
}

data class DetectedShelf(
    val shelfIndex: Int,
    val label: String,
    val yTopNormalized: Float,
    val yBottomNormalized: Float,
    val leftXNormalized: Float,
    val rightXNormalized: Float,
    val isReliable: Boolean = true,
    val issue: String? = null,
)

data class RackBoundaryDetection(
    val corners: List<NormalizedPoint>,
    val leftBoundaryX: Float?,
    val rightBoundaryX: Float?,
    val topBoundaryY: Float?,
    val bottomBoundaryY: Float?,
    val qualityPercent: Int,
    val verticalEvidence: Float,
    val horizontalEvidence: Float,
    val isReliable: Boolean,
    val message: String,
    val issues: List<String>,
    val provisionalCorners: List<NormalizedPoint> = emptyList(),
    val shelfCount: Int = 0,
    val referenceShelfCount: Int? = null,
    val shelfContinuityPercent: Int = 0,
    val endpointConsistencyPercent: Int = 0,
    val methodAgreementPercent: Int = 0,
    val neighbourContaminationPercent: Int = 0,
    val method: String = "OpenCV structural baseline",
    val detectedShelves: List<DetectedShelf> = emptyList(),
) {
    val centerHintX: Float = 0.5f

    val editableCorners: List<NormalizedPoint>
        get() = when {
            corners.size == 4 -> corners
            provisionalCorners.size == 4 -> provisionalCorners
            else -> emptyList()
        }
}

private data class EdgeProfiles(
    val vertical: FloatArray,
    val horizontal: FloatArray,
)

private data class LineSegment(
    val x1: Double,
    val y1: Double,
    val x2: Double,
    val y2: Double,
) {
    val length: Double
        get() = sqrt((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1))

    val midX: Double
        get() = (x1 + x2) / 2.0

    val midY: Double
        get() = (y1 + y2) / 2.0
}

private data class VerticalLine(
    val xTop: Double,
    val xBottom: Double,
    val coverage: Double,
    val houghEvidence: Double,
    val profileEvidence: Double,
) {
    fun xAt(y: Double, height: Double): Double =
        xTop + (xBottom - xTop) * (y / height)

    val combinedEvidence: Double
        get() = (houghEvidence * 0.7 + profileEvidence * 0.3).coerceIn(0.0, 1.0)

    val methodAgreement: Double
        get() = min(houghEvidence, profileEvidence)
}

private data class HorizontalLine(
    val yLeft: Double,
    val yRight: Double,
    val segmentLeft: Double,
    val segmentRight: Double,
    val coverage: Double,
    val houghEvidence: Double,
    val profileEvidence: Double,
) {
    fun yAt(x: Double, width: Double): Double =
        yLeft + (yRight - yLeft) * (x / width)

    val combinedEvidence: Double
        get() = (houghEvidence * 0.7 + profileEvidence * 0.3).coerceIn(0.0, 1.0)

    val methodAgreement: Double
        get() = min(houghEvidence, profileEvidence)
}

private data class BoundaryCandidate(
    val left: VerticalLine,
    val right: VerticalLine,
    val top: HorizontalLine,
    val bottom: HorizontalLine,
    val score: Double,
    val shelfCount: Int,
    val shelfContinuity: Double,
    val endpointConsistency: Double,
    val methodAgreement: Double,
    val neighbourContamination: Double,
    val issues: List<String>,
)

object RackBoundaryDetector {
    private const val MAX_ANALYSIS_SIDE = 960
    private const val MIN_CANDIDATE_SCORE = 0.62
    private const val MIN_VERTICAL_COVERAGE = 0.14
    private const val MIN_SHELF_COVERAGE = 0.32
    private const val MIN_RAIL_COVERAGE = 0.30
    private const val MIN_RAIL_EVIDENCE = 0.18

    private val openCvInitialized = AtomicBoolean(false)

    internal fun detect(
        afterImage: OfflineImageEvidence,
        reference: PlanogramReference?,
    ): RackBoundaryDetection {
        require(afterImage.kind == ImageKind.AFTER)
        val file = afterImage.localFile
        if (!file.isFile || !file.canRead()) {
            return failure("After Image local file readable nahi hai.")
        }

        if (!ensureOpenCv()) {
            return failure("OpenCV runtime initialize nahi hua; automatic boundary accept nahi ki gayi.")
        }

        return try {
            MultiStageBoundaryDetector.detectWithRecovery(afterImage, reference)
        } catch (error: Throwable) {
            failure("After Image detection error: " + (error.message ?: "unknown error"))
        }
    }

    internal fun detectAfter(
        bitmap: Bitmap,
        reference: PlanogramReference?,
    ): RackBoundaryDetection {
        if (!ensureOpenCv()) {
            return failure(
                "OpenCV runtime initialize nahi hua; automatic boundary accept nahi ki gayi.",
            )
        }

        val edges = createEdges(bitmap)
        return try {
            val profiles = edgeProfiles(edges)
            val segments = houghSegments(edges, bitmap.width, bitmap.height)
            val houghVertical = extractVerticalLines(segments, bitmap.width, bitmap.height)
            val houghHorizontal = extractHorizontalLines(segments, bitmap.width, bitmap.height)
            val verticalLines = mergeVerticalLines(
                hough = houghVertical,
                profile = profileVerticalLines(profiles.vertical, bitmap.width),
                width = bitmap.width,
            )
            val horizontalLines = mergeHorizontalLines(
                hough = houghHorizontal,
                profile = profileHorizontalLines(profiles.horizontal, bitmap.height),
                height = bitmap.height,
            )
            val candidate = chooseCandidate(verticalLines, horizontalLines, bitmap, reference)
            candidate?.toDetection(
                width = bitmap.width,
                height = bitmap.height,
                referenceShelfCount = reference?.estimatedShelves,
                verticalCount = verticalLines.size,
                horizontalCount = horizontalLines.size,
                horizontalLines = horizontalLines,
            ) ?: failure(
                "Center se outward search mein complete rack quadrilateral nahi mila.",
            ).copy(
                method = "OpenCV Canny + HoughLinesP + profile fallback",
            )
        } finally {
            edges.release()
        }
    }

    private fun chooseCandidate(
        verticalLines: List<VerticalLine>,
        horizontalLines: List<HorizontalLine>,
        bitmap: Bitmap,
        reference: PlanogramReference?,
    ): BoundaryCandidate? {
        val width = bitmap.width
        val height = bitmap.height
        val centerX = width / 2.0
        val centerY = height / 2.0
        val vertical = verticalLines.filter {
            it.coverage >= MIN_VERTICAL_COVERAGE &&
                it.xAt(centerY, height.toDouble()) > width * 0.01 &&
                it.xAt(centerY, height.toDouble()) < width * 0.99
        }
        val horizontal = horizontalLines.filter {
            it.coverage >= MIN_SHELF_COVERAGE || (it.houghEvidence == 0.0 && it.profileEvidence >= 0.60)
        }
        if (vertical.size < 2 || horizontal.size < 2) return null

        val candidates = mutableListOf<BoundaryCandidate>()
        for (leftIndex in 0 until vertical.lastIndex) {
            val left = vertical[leftIndex]
            val leftAtCenter = left.xAt(centerY, height.toDouble())
            if (leftAtCenter >= centerX) continue

            for (rightIndex in leftIndex + 1 until vertical.size) {
                val right = vertical[rightIndex]
                val rightAtCenter = right.xAt(centerY, height.toDouble())
                if (rightAtCenter <= centerX) continue
                if (rightAtCenter - leftAtCenter < width * 0.12) continue

                for (topIndex in 0 until horizontal.lastIndex) {
                    val top = horizontal[topIndex]
                    val topAtCenter = top.yAt(centerX, width.toDouble())
                    if (topAtCenter >= centerY) continue

                    for (bottomIndex in topIndex + 1 until horizontal.size) {
                        val bottom = horizontal[bottomIndex]
                        val bottomAtCenter = bottom.yAt(centerX, width.toDouble())
                        if (bottomAtCenter <= centerY) continue
                        if (bottomAtCenter - topAtCenter < height * 0.25) continue

                        candidates += scoreCandidate(
                            left = left,
                            right = right,
                            top = top,
                            bottom = bottom,
                            horizontalLines = horizontal,
                            width = width,
                            height = height,
                        )
                    }
                }
            }
        }
        val strongest = candidates.maxByOrNull { it.score } ?: return null
        if (reference == null) return strongest

        // A reference can only break close structural ties. Never change safety
        // checks, require the same layout or penalise additional visible shelves.
        val contenders = candidates.asSequence()
            .filter { it.score >= strongest.score - 0.02 && it.issues.isEmpty() == strongest.issues.isEmpty() }
            .sortedByDescending { it.score }
            .take(12)
        return contenders.maxByOrNull { candidate ->
            val separators = reference.estimatedShelves?.minus(1)
            val layoutSupport = if (separators == null) 0.0 else {
                min(1.0, candidate.shelfCount.toDouble() / separators)
            }
            candidate.score + 0.01 * layoutSupport +
                0.01 * candidate.appearanceSupport(bitmap, reference)
        }
    }

    private fun BoundaryCandidate.appearanceSupport(
        bitmap: Bitmap,
        reference: PlanogramReference,
    ): Double {
        val samples = IntArray(PlanogramReference.COLOUR_GROUPS)
        val width = bitmap.width.toDouble()
        val height = bitmap.height.toDouble()
        // Sample the proposed After Image region in place. No warp or crop.
        val steps = 16
        for (row in 0 until steps) {
            val y = top.yAt(width / 2, width) +
                (row + 0.5) / steps * (bottom.yAt(width / 2, width) - top.yAt(width / 2, width))
            if (y < 0 || y >= height) continue
            val start = left.xAt(y, height)
            val span = right.xAt(y, height) - start
            for (column in 0 until steps) {
                val x = start + (column + 0.5) / steps * span
                if (x < 0 || x >= width || y < top.yAt(x, width) || y > bottom.yAt(x, width)) continue
                val pixel = bitmap.getPixel(x.toInt(), y.toInt())
                samples[PlanogramReference.colourGroup(pixel)]++
            }
        }
        return reference.appearanceOverlap(samples)
    }

    private fun scoreCandidate(
        left: VerticalLine,
        right: VerticalLine,
        top: HorizontalLine,
        bottom: HorizontalLine,
        horizontalLines: List<HorizontalLine>,
        width: Int,
        height: Int,
    ): BoundaryCandidate {
        val centerX = width / 2.0
        val centerY = height / 2.0
        val leftAtCenter = left.xAt(centerY, height.toDouble())
        val rightAtCenter = right.xAt(centerY, height.toDouble())
        val topAtCenter = top.yAt(centerX, width.toDouble())
        val bottomAtCenter = bottom.yAt(centerX, width.toDouble())
        val candidateWidth = (rightAtCenter - leftAtCenter).coerceAtLeast(1.0)

        val railLines = horizontalLines.filter(::isShelfRail)
        val interiorShelves = railLines.filter { line ->
            val y = line.yAt(centerX, width.toDouble())
            if (y <= topAtCenter + height * 0.03 || y >= bottomAtCenter - height * 0.03) {
                false
            } else {
                val leftAtShelf = left.xAt(y, height.toDouble())
                val rightAtShelf = right.xAt(y, height.toDouble())
                val overlap = horizontalOverlap(
                    lineLeft = line.segmentLeft,
                    lineRight = line.segmentRight,
                    targetLeft = leftAtShelf,
                    targetRight = rightAtShelf,
                )
                overlap >= 0.35
            }
        }
        val shelfCount = countShelfGroups(interiorShelves, height.toDouble())
        val shelfContinuity = if (interiorShelves.isEmpty()) {
            0.0
        } else {
            interiorShelves.map { line ->
                val y = line.yAt(centerX, width.toDouble())
                horizontalOverlap(
                    lineLeft = line.segmentLeft,
                    lineRight = line.segmentRight,
                    targetLeft = left.xAt(y, height.toDouble()),
                    targetRight = right.xAt(y, height.toDouble()),
                )
            }.average()
        }
        // Measure the two ends independently. A good left edge cannot validate
        // a right edge that extends into the adjacent display, or vice versa.
        val tolerance = max(width * 0.035, 12.0)
        var leftSupport = 0.0
        var rightSupport = 0.0
        var outsideRails = 0.0
        var outsideBay = 0.0
        for (line in interiorShelves) {
            val y = line.yAt(centerX, width.toDouble())
            val leftGap = line.segmentLeft - left.xAt(y, height.toDouble())
            val rightGap = right.xAt(y, height.toDouble()) - line.segmentRight
            leftSupport += exp(-abs(leftGap) / tolerance)
            rightSupport += exp(-abs(rightGap) / tolerance)
            outsideRails += max(0.0, leftGap - tolerance) + max(0.0, rightGap - tolerance)
            outsideBay += max(0.0, -leftGap - tolerance) + max(0.0, -rightGap - tolerance)
        }
        val measured = max(1, interiorShelves.size)
        val endpointConsistency = min(leftSupport, rightSupport) / measured
        val neighbourContamination = (outsideRails / (measured * candidateWidth)).coerceAtMost(1.0)
        val clippedRails = (outsideBay / (measured * candidateWidth)).coerceAtMost(1.0)
        val excludedRailCount = railLines.count { line ->
            val y = line.yAt(centerX, width.toDouble())
            val targetLeft = left.xAt(y, height.toDouble())
            val targetRight = right.xAt(y, height.toDouble())
            val overlap = horizontalOverlap(
                lineLeft = line.segmentLeft,
                lineRight = line.segmentRight,
                targetLeft = targetLeft,
                targetRight = targetRight,
            )
            overlap >= 0.45 &&
                (y < topAtCenter - height * 0.03 || y > bottomAtCenter + height * 0.03)
        }
        val railEnclosure = if (railLines.isEmpty()) {
            0.0
        } else {
            (1.0 - excludedRailCount.toDouble() / railLines.size).coerceIn(0.0, 1.0)
        }
        val centerScore = (
            1.0 -
                abs((leftAtCenter + rightAtCenter) / 2.0 - centerX) /
                max(width * 0.35, 1.0)
            ).coerceIn(0.0, 1.0)
        val verticalEvidence = (left.combinedEvidence + right.combinedEvidence) / 2.0
        val horizontalEvidence = (top.combinedEvidence + bottom.combinedEvidence) / 2.0
        val methodAgreement = (
            left.methodAgreement +
                right.methodAgreement +
                top.methodAgreement +
                bottom.methodAgreement
            ) / 4.0
        // Reliability depends on the photographed rack alone.
        val score = (
            verticalEvidence * 0.22 +
                horizontalEvidence * 0.16 +
                shelfContinuity * 0.16 +
                endpointConsistency * 0.12 +
                centerScore * 0.06 +
                methodAgreement * 0.06 +
                railEnclosure * 0.22 -
                neighbourContamination * 0.20 - clippedRails * 0.30
            ).coerceIn(0.0, 1.0)

        val issues = mutableListOf<String>()
        if (left.houghEvidence < 0.20 || right.houghEvidence < 0.20) {
            issues += "Left/right pillar evidence weak hai."
        }
        if (top.houghEvidence < 0.12 || bottom.houghEvidence < 0.12) {
            issues += "Top/bottom structural rail evidence weak hai."
        }
        if (shelfContinuity < 0.45) {
            issues += "Shelf rail continuity target bay ke andar weak hai."
        }
        if (endpointConsistency < 0.30) {
            issues += "Shelf endpoints proposed boundaries se agree nahi karte."
        }
        if (methodAgreement < 0.12) {
            issues += "Independent Hough aur profile evidence agree nahi kar rahe."
        }
        if (neighbourContamination > 0.12) {
            issues += "Paas ka display bhi select ho sakta hai."
        }
        if (clippedRails > 0.06) {
            issues += "Shelf boundary ke baahar tak ja rahi hai."
        }
        if (railEnclosure < 0.70) {
            issues += "Strong shelf rails proposed boundary ke bahar mil rahe hain."
        }
        if (leftAtCenter <= width * 0.01 || rightAtCenter >= width * 0.99) {
            issues += "Candidate image edge par hai; entire image automatic target nahi banegi."
        }
        if (score < MIN_CANDIDATE_SCORE) {
            issues += "Candidate diagnostic score accepted baseline se kam hai."
        }

        return BoundaryCandidate(
            left = left,
            right = right,
            top = top,
            bottom = bottom,
            score = score,
            shelfCount = shelfCount,
            shelfContinuity = shelfContinuity,
            endpointConsistency = endpointConsistency,
            methodAgreement = methodAgreement,
            neighbourContamination = neighbourContamination,
            issues = issues.distinct(),
        )
    }

    private fun BoundaryCandidate.toDetection(
        width: Int,
        height: Int,
        referenceShelfCount: Int?,
        verticalCount: Int,
        horizontalCount: Int,
        horizontalLines: List<HorizontalLine>,
    ): RackBoundaryDetection {
        // Intersect the two sloping lines in source space without warping the image.
        fun intersection(pillar: VerticalLine, rail: HorizontalLine): NormalizedPoint {
            val dx = (pillar.xBottom - pillar.xTop) / height
            val dy = (rail.yRight - rail.yLeft) / width
            val y = (rail.yLeft + dy * pillar.xTop) / (1.0 - dx * dy)
            val x = pillar.xTop + y * dx
            return NormalizedPoint(
                (x / width).toFloat().coerceIn(0f, 1f),
                (y / height).toFloat().coerceIn(0f, 1f)
            )
        }

        val provisional = listOf(
            intersection(left, top), intersection(right, top),
            intersection(right, bottom), intersection(left, bottom)
        )
        if (!provisional.isClockwiseQuad()) return failure("After Image mein chaar valid corners nahi mile.")
        val reliable = issues.isEmpty()
        val quality = (score * 100.0).roundToInt().coerceIn(0, 100)
        val message = if (reliable) {
            "Complete center rack candidate selected. Diagnostic coverage score $quality%."
        } else {
            "REVIEW REQUIRED: complete rack boundary uncertain (diagnostic score $quality%)."
        }

        val detectedShelves = extractDetectedShelves(width, height, horizontalLines, referenceShelfCount)

        return RackBoundaryDetection(
            corners = if (reliable) provisional else emptyList(),
            leftBoundaryX = (left.xAt(height / 2.0, height.toDouble()) / width)
                .toFloat().coerceIn(0f, 1f),
            rightBoundaryX = (right.xAt(height / 2.0, height.toDouble()) / width)
                .toFloat().coerceIn(0f, 1f),
            topBoundaryY = (top.yAt(width / 2.0, width.toDouble()) / height)
                .toFloat().coerceIn(0f, 1f),
            bottomBoundaryY = (bottom.yAt(width / 2.0, width.toDouble()) / height)
                .toFloat().coerceIn(0f, 1f),
            qualityPercent = quality,
            verticalEvidence = ((left.combinedEvidence + right.combinedEvidence) / 2.0)
                .toFloat(),
            horizontalEvidence = ((top.combinedEvidence + bottom.combinedEvidence) / 2.0)
                .toFloat(),
            isReliable = reliable,
            message = message,
            issues = issues,
            provisionalCorners = provisional,
            shelfCount = detectedShelves.size,
            shelfContinuityPercent = (shelfContinuity * 100.0).roundToInt(),
            endpointConsistencyPercent = (endpointConsistency * 100.0).roundToInt(),
            methodAgreementPercent = (methodAgreement * 100.0).roundToInt(),
            neighbourContaminationPercent = (neighbourContamination * 100.0).roundToInt(),
            referenceShelfCount = referenceShelfCount,
            method = "OpenCV Canny + HoughLinesP + profile fusion (V=$verticalCount H=$horizontalCount)",
            detectedShelves = detectedShelves,
        )
    }

    private fun BoundaryCandidate.extractDetectedShelves(
        width: Int,
        height: Int,
        horizontalLines: List<HorizontalLine>,
        referenceShelfCount: Int?,
    ): List<DetectedShelf> {
        val centerX = width / 2.0
        val topAtCenter = top.yAt(centerX, width.toDouble())
        val bottomAtCenter = bottom.yAt(centerX, width.toDouble())
        val candidateHeight = max(1.0, bottomAtCenter - topAtCenter)

        val railLines = horizontalLines.filter { isShelfRail(it) }
        val interiorLines = railLines.filter { line ->
            val y = line.yAt(centerX, width.toDouble())
            y >= topAtCenter + candidateHeight * 0.02 && y <= bottomAtCenter - candidateHeight * 0.02
        }.map { it.yAt(centerX, width.toDouble()) }

        val shelfTolerance = candidateHeight * 0.08
        val rawPositions = groupPositions(interiorLines, shelfTolerance)

        val finalYPositions = if (referenceShelfCount != null && referenceShelfCount in 2..10) {
            if (abs(rawPositions.size - referenceShelfCount) <= 2 && rawPositions.size > referenceShelfCount) {
                refineToTargetCount(rawPositions, referenceShelfCount, candidateHeight)
            } else {
                rawPositions
            }
        } else {
            rawPositions
        }

        val targetCount = if (finalYPositions.isNotEmpty()) finalYPositions.size else (referenceShelfCount?.coerceIn(2, 10) ?: shelfCount.coerceIn(2, 10))
        val yList = if (finalYPositions.isNotEmpty()) {
            finalYPositions.sorted()
        } else {
            (0 until targetCount).map { topAtCenter + (it + 0.5) / targetCount * candidateHeight }
        }

        return yList.mapIndexed { index, yAtCenter ->
            val yNorm = (yAtCenter / height).toFloat().coerceIn(0f, 1f)
            val leftX = (left.xAt(yAtCenter, height.toDouble()) / width).toFloat().coerceIn(0f, 1f)
            val rightX = (right.xAt(yAtCenter, height.toDouble()) / width).toFloat().coerceIn(0f, 1f)
            val shelfNum = index + 1

            DetectedShelf(
                shelfIndex = shelfNum,
                label = "S$shelfNum",
                yTopNormalized = yNorm,
                yBottomNormalized = (yNorm + 0.02f).coerceAtMost(1f),
                leftXNormalized = leftX,
                rightXNormalized = rightX,
                isReliable = true,
                issue = null,
            )
        }
    }

    private fun refineToTargetCount(
        positions: List<Double>,
        targetCount: Int,
        candidateHeight: Double,
    ): List<Double> {
        val current = positions.toMutableList()
        while (current.size > targetCount) {
            var minDiff = Double.MAX_VALUE
            var mergeIdx = 0
            for (i in 0 until current.lastIndex) {
                val diff = current[i + 1] - current[i]
                if (diff < minDiff) {
                    minDiff = diff
                    mergeIdx = i
                }
            }
            if (minDiff > candidateHeight * 0.15) break
            val merged = (current[mergeIdx] + current[mergeIdx + 1]) / 2.0
            current.removeAt(mergeIdx + 1)
            current[mergeIdx] = merged
        }
        return current
    }

    private fun extractVerticalLines(
        lines: List<LineSegment>,
        width: Int,
        height: Int,
    ): List<VerticalLine> {
        val segments = lines.filter {
            val dx = abs(it.x2 - it.x1)
            val dy = abs(it.y2 - it.y1)
            dy >= height * 0.06 && dx <= dy * 0.42
        }
        return clusterVerticalSegments(segments, width, height)
    }

    private fun extractHorizontalLines(
        lines: List<LineSegment>,
        width: Int,
        height: Int,
    ): List<HorizontalLine> {
        val segments = lines.filter {
            val dx = abs(it.x2 - it.x1)
            val dy = abs(it.y2 - it.y1)
            dx >= width * 0.12 && dy <= dx * 0.42
        }
        return clusterHorizontalSegments(segments, width, height)
    }

    private fun houghSegments(
        edges: Mat,
        width: Int,
        height: Int,
    ): List<LineSegment> {
        val lines = Mat()
        return try {
            Imgproc.HoughLinesP(
                edges,
                lines,
                1.0,
                Math.PI / 180.0,
                24,
                max(18.0, min(width, height) * 0.07),
                max(10.0, min(width, height) * 0.045),
            )
            // HoughLinesP can return either an N×1 or a 1×N matrix of (x1, y1, x2, y2).
            if (lines.empty()) return emptyList()
            val values = IntArray((lines.total() * lines.channels()).toInt())
            lines.get(0, 0, values)
            buildList {
                for (i in 0..values.size - 4 step 4) {
                    val segment = LineSegment(
                        values[i].toDouble(), values[i + 1].toDouble(),
                        values[i + 2].toDouble(), values[i + 3].toDouble()
                    )
                    if (segment.length >= min(width, height) * 0.05) {
                        add(segment)
                    }
                }
            }
        } finally {
            lines.release()
        }
    }

    private fun clusterVerticalSegments(
        segments: List<LineSegment>,
        width: Int,
        height: Int,
    ): List<VerticalLine> {
        val tolerance = max(8.0, width * 0.025)
        val groups = mutableListOf<MutableList<LineSegment>>()
        segments.sortedBy { it.midX }.forEach { segment ->
            val group = groups.lastOrNull()
            if (group == null || abs(group.map { it.midX }.average() - segment.midX) > tolerance) {
                groups += mutableListOf(segment)
            } else {
                group += segment
            }
        }
        return groups.map { fitVertical(it, width, height) }
    }

    private fun clusterHorizontalSegments(
        segments: List<LineSegment>,
        width: Int,
        height: Int,
    ): List<HorizontalLine> {
        val tolerance = max(8.0, height * 0.025)
        val groups = mutableListOf<MutableList<LineSegment>>()
        segments.sortedBy { it.midY }.forEach { segment ->
            val group = groups.lastOrNull()
            if (group == null || abs(group.map { it.midY }.average() - segment.midY) > tolerance) {
                groups += mutableListOf(segment)
            } else {
                group += segment
            }
        }
        return groups.map { fitHorizontal(it, width, height) }
    }

    private fun fitVertical(
        segments: List<LineSegment>,
        width: Int,
        height: Int,
    ): VerticalLine {
        val points = segments.flatMap {
            listOf(it.x1 to it.y1, it.x2 to it.y2)
        }
        val meanX = points.map { it.first }.average()
        val meanY = points.map { it.second }.average()
        val variance = points.sumOf { (it.second - meanY) * (it.second - meanY) }
        val covariance = points.sumOf { (it.second - meanY) * (it.first - meanX) }
        val slope = if (variance <= 0.0) 0.0 else covariance / variance
        val xTop = (meanX + slope * (0.0 - meanY)).coerceIn(-width * 0.1, width * 1.1)
        val xBottom = (meanX + slope * (height - meanY)).coerceIn(-width * 0.1, width * 1.1)
        val coverage = unionCoverage(
            segments.map {
                min(it.y1, it.y2)..max(it.y1, it.y2)
            },
            height.toDouble(),
        )
        val angleEvidence = segments.map {
            val dx = abs(it.x2 - it.x1)
            val dy = abs(it.y2 - it.y1)
            (1.0 - dx / max(dy, 1.0)).coerceIn(0.0, 1.0)
        }.average()
        val density = (segments.sumOf { it.length } / height).coerceIn(0.0, 1.5) / 1.5
        return VerticalLine(
            xTop = xTop,
            xBottom = xBottom,
            coverage = coverage,
            houghEvidence = (
                coverage * 0.55 + angleEvidence * 0.25 + density * 0.20
            ).coerceIn(0.0, 1.0),
            profileEvidence = 0.0,
        )
    }

    private fun fitHorizontal(
        segments: List<LineSegment>,
        width: Int,
        height: Int,
    ): HorizontalLine {
        val points = segments.flatMap {
            listOf(it.x1 to it.y1, it.x2 to it.y2)
        }
        val meanX = points.map { it.first }.average()
        val meanY = points.map { it.second }.average()
        val variance = points.sumOf { (it.first - meanX) * (it.first - meanX) }
        val covariance = points.sumOf { (it.first - meanX) * (it.second - meanY) }
        val slope = if (variance <= 0.0) 0.0 else covariance / variance
        val yLeft = (meanY + slope * (0.0 - meanX)).coerceIn(-height * 0.1, height * 1.1)
        val yRight = (meanY + slope * (width - meanX)).coerceIn(-height * 0.1, height * 1.1)
        val segmentLeft = points.minOf { it.first }
        val segmentRight = points.maxOf { it.first }
        val coverage = unionCoverage(
            segments.map {
                min(it.x1, it.x2)..max(it.x1, it.x2)
            },
            width.toDouble(),
        )
        val angleEvidence = segments.map {
            val dx = abs(it.x2 - it.x1)
            val dy = abs(it.y2 - it.y1)
            (1.0 - dy / max(dx, 1.0)).coerceIn(0.0, 1.0)
        }.average()
        val density = (segments.sumOf { it.length } / width).coerceIn(0.0, 1.5) / 1.5
        return HorizontalLine(
            yLeft = yLeft,
            yRight = yRight,
            segmentLeft = segmentLeft,
            segmentRight = segmentRight,
            coverage = coverage,
            houghEvidence = (
                coverage * 0.55 + angleEvidence * 0.25 + density * 0.20
            ).coerceIn(0.0, 1.0),
            profileEvidence = 0.0,
        )
    }

    private fun mergeVerticalLines(
        hough: List<VerticalLine>,
        profile: List<VerticalLine>,
        width: Int,
    ): List<VerticalLine> {
        val tolerance = max(10.0, width * 0.03)
        val groups = mutableListOf<MutableList<VerticalLine>>()
        (hough + profile).sortedBy {
            (it.xTop + it.xBottom) / 2.0
        }.forEach { line ->
            val group = groups.lastOrNull()
            val lineX = (line.xTop + line.xBottom) / 2.0
            val groupX = group?.map { (it.xTop + it.xBottom) / 2.0 }?.average()
            if (group == null || abs(groupX!! - lineX) > tolerance) {
                groups += mutableListOf(line)
            } else {
                group += line
            }
        }
        return groups.map { group ->
            val pillar = group.maxBy { it.houghEvidence }
            pillar.copy(profileEvidence = group.maxOf { it.profileEvidence })
        }
    }

    private fun mergeHorizontalLines(
        hough: List<HorizontalLine>,
        profile: List<HorizontalLine>,
        height: Int,
    ): List<HorizontalLine> {
        val tolerance = max(10.0, height * 0.03)
        val groups = mutableListOf<MutableList<HorizontalLine>>()
        (hough + profile).sortedBy {
            (it.yLeft + it.yRight) / 2.0
        }.forEach { line ->
            val lineY = (line.yLeft + line.yRight) / 2.0
            val group = groups.lastOrNull()
            val groupY = group?.map { (it.yLeft + it.yRight) / 2.0 }?.average()
            if (group == null || abs(groupY!! - lineY) > tolerance) {
                groups += mutableListOf(line)
            } else {
                group += line
            }
        }
        return groups.map { group ->
            // The projection supplies a row and strength only. Keep the observed
            // endpoints and slope of the best measured rail in this group.
            val rail = group.maxBy { it.houghEvidence }
            rail.copy(profileEvidence = group.maxOf { it.profileEvidence })
        }
    }

    private fun profileVerticalLines(
        profile: FloatArray,
        width: Int,
    ): List<VerticalLine> =
        findProfilePeaks(profile, minDistance = max(10, width / 24))
            .map { peak ->
                VerticalLine(
                    xTop = peak.first.toDouble(),
                    xBottom = peak.first.toDouble(),
                    coverage = 0.20,
                    houghEvidence = 0.0,
                    profileEvidence = peak.second.toDouble(),
                )
            }

    private fun profileHorizontalLines(
        profile: FloatArray,
        height: Int,
    ): List<HorizontalLine> =
        findProfilePeaks(profile, minDistance = max(10, height / 28))
            .map { peak ->
                HorizontalLine(
                    yLeft = peak.first.toDouble(),
                    yRight = peak.first.toDouble(),
                    segmentLeft = 0.0,
                    segmentRight = 0.0,
                    coverage = 0.0,
                    houghEvidence = 0.0,
                    profileEvidence = peak.second.toDouble(),
                )
            }

    private fun findProfilePeaks(
        profile: FloatArray,
        minDistance: Int,
    ): List<Pair<Int, Float>> {
        val smoothed = smooth(profile, max(2, profile.size / 180))
        val maximum = smoothed.maxOrNull() ?: 0f
        if (maximum <= 0f) return emptyList()
        val threshold = maximum * 0.38f
        val candidates = smoothed.indices.filter { index ->
            index > 1 &&
                index < smoothed.lastIndex - 1 &&
                smoothed[index] >= threshold &&
                smoothed[index] >= smoothed[index - 1] &&
                smoothed[index] >= smoothed[index + 1]
        }
        val selected = mutableListOf<Pair<Int, Float>>()
        candidates.sortedByDescending { smoothed[it] }.forEach { index ->
            if (selected.none { abs(it.first - index) < minDistance }) {
                selected += index to (smoothed[index] / maximum).coerceIn(0f, 1f)
            }
        }
        return selected.sortedBy { it.first }
    }

    private fun countShelfGroups(
        horizontalLines: List<HorizontalLine>,
        height: Double,
    ): Int {
        val positions = horizontalLines
            .map { (it.yLeft + it.yRight) / 2.0 }
            .sorted()
        return groupPositions(positions, height * 0.075).size
    }

    private fun groupPositions(
        positions: List<Double>,
        tolerance: Double,
    ): List<Double> {
        if (positions.isEmpty()) return emptyList()
        val groups = mutableListOf<MutableList<Double>>()
        positions.forEach { position ->
            val group = groups.lastOrNull()
            if (group == null || abs(group.average() - position) > tolerance) {
                groups += mutableListOf(position)
            } else {
                group += position
            }
        }
        return groups.map { it.average() }
    }

    private fun isShelfRail(line: HorizontalLine): Boolean =
        line.coverage >= MIN_RAIL_COVERAGE && line.houghEvidence >= MIN_RAIL_EVIDENCE

    private fun horizontalOverlap(
        lineLeft: Double,
        lineRight: Double,
        targetLeft: Double,
        targetRight: Double,
    ): Double {
        val left = max(lineLeft, targetLeft)
        val right = min(lineRight, targetRight)
        return ((right - left) / max(targetRight - targetLeft, 1.0))
            .coerceIn(0.0, 1.0)
    }

    private fun unionCoverage(
        intervals: List<ClosedFloatingPointRange<Double>>,
        total: Double,
    ): Double {
        if (intervals.isEmpty()) return 0.0
        val sorted = intervals.sortedBy { it.start }
        var coveredStart = sorted.first().start
        var coveredEnd = sorted.first().endInclusive
        var covered = 0.0
        sorted.drop(1).forEach { interval ->
            if (interval.start <= coveredEnd) {
                coveredEnd = max(coveredEnd, interval.endInclusive)
            } else {
                covered += coveredEnd - coveredStart
                coveredStart = interval.start
                coveredEnd = interval.endInclusive
            }
        }
        covered += coveredEnd - coveredStart
        return (covered / total).coerceIn(0.0, 1.0)
    }

    private fun createEdges(bitmap: Bitmap): Mat {
        check(ensureOpenCv()) { "OpenCV runtime initialize nahi hua." }
        val rgba = Mat()
        val gray = Mat()
        val blurred = Mat()
        val edges = Mat()
        Utils.bitmapToMat(bitmap, rgba)
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)
        Imgproc.Canny(blurred, edges, 45.0, 135.0)
        rgba.release()
        gray.release()
        blurred.release()
        return edges
    }

    private fun edgeProfiles(edges: Mat): EdgeProfiles {
        val width = edges.cols()
        val height = edges.rows()
        val bytes = ByteArray((edges.total() * edges.channels()).toInt())
        edges.get(0, 0, bytes)
        val vertical = FloatArray(width)
        val horizontal = FloatArray(height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if ((bytes[y * width + x].toInt() and 0xff) > 0) {
                    vertical[x] += 1f
                    horizontal[y] += 1f
                }
            }
        }
        val verticalMax = vertical.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val horizontalMax = horizontal.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        vertical.indices.forEach { vertical[it] /= verticalMax }
        horizontal.indices.forEach { horizontal[it] /= horizontalMax }
        return EdgeProfiles(vertical, horizontal)
    }

    private fun ensureOpenCv(): Boolean {
        if (openCvInitialized.get()) return true
        synchronized(openCvInitialized) {
            if (openCvInitialized.get()) return true
            val loaded = try {
                OpenCVLoader.initLocal()
            } catch (_: Throwable) {
                false
            }
            if (loaded) openCvInitialized.set(true)
            return loaded
        }
    }

    internal fun decodeOriented(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (
            max(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) >
            MAX_ANALYSIS_SIDE
        ) {
            sampleSize *= 2
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
        val rotation = try {
            ExifInterface(file).rotationDegrees
        } catch (_: Exception) {
            0
        }
        if (rotation == 0) return decoded

        val matrix = Matrix().apply {
            postRotate(rotation.toFloat())
        }
        val oriented = Bitmap.createBitmap(
            decoded,
            0,
            0,
            decoded.width,
            decoded.height,
            matrix,
            true,
        )
        if (oriented !== decoded) decoded.recycle()
        return oriented
    }

    private fun smooth(profile: FloatArray, radius: Int): FloatArray {
        if (profile.isEmpty() || radius <= 0) return profile
        val prefix = FloatArray(profile.size + 1)
        profile.forEachIndexed { index, value ->
            prefix[index + 1] = prefix[index] + value
        }
        return FloatArray(profile.size) { index ->
            val start = max(0, index - radius)
            val end = min(profile.lastIndex, index + radius)
            (prefix[end + 1] - prefix[start]) / (end - start + 1)
        }
    }

    private fun failure(message: String): RackBoundaryDetection =
        RackBoundaryDetection(
            corners = emptyList(),
            leftBoundaryX = null,
            rightBoundaryX = null,
            topBoundaryY = null,
            bottomBoundaryY = null,
            qualityPercent = 0,
            verticalEvidence = 0f,
            horizontalEvidence = 0f,
            isReliable = false,
            message = message,
            issues = listOf(message),
            method = "No accepted boundary",
        )

}
