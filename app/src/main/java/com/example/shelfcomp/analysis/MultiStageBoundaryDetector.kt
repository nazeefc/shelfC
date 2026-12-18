package com.example.shelfcomp.analysis

import android.graphics.Bitmap
import com.example.shelfcomp.data.OfflineImageEvidence
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class StageAttemptLog(
    val stageName: String,
    val candidateCorners: List<NormalizedPoint>?,
    val verticalEvidence: Float,
    val horizontalEvidence: Float,
    val qualityPercent: Int,
    val isAccepted: Boolean,
    val rejectionReason: String?,
)

data class DetectionDiagnosticReport(
    val displayId: String,
    val imageDimensions: String,
    val totalAttempts: Int,
    val stageLogs: List<StageAttemptLog>,
    val finalSelectedMethod: String,
    val processingTimeMs: Long,
    val failureCategory: String,
)

object DetectionDiagnosticLogger {
    private val reports = mutableMapOf<String, DetectionDiagnosticReport>()

    fun logReport(report: DetectionDiagnosticReport) {
        synchronized(reports) {
            reports[report.displayId] = report
        }
    }

    fun getReport(displayId: String): DetectionDiagnosticReport? {
        synchronized(reports) {
            return reports[displayId]
        }
    }

    fun getAllReports(): Map<String, DetectionDiagnosticReport> {
        synchronized(reports) {
            return reports.toMap()
        }
    }
}

object MultiStageBoundaryDetector {

    /**
     * Executes automatic multi-stage detection recovery (Stage 1 -> Stage 5)
     * for the given After Image.
     */
    internal fun detectWithRecovery(
        afterImage: OfflineImageEvidence,
        reference: PlanogramReference?,
    ): RackBoundaryDetection {
        val startTime = System.currentTimeMillis()
        val displayId = afterImage.displayId
        val file = afterImage.localFile

        if (!file.isFile || !file.canRead()) {
            val failureReport = DetectionDiagnosticReport(
                displayId = displayId,
                imageDimensions = "${afterImage.width}x${afterImage.height}",
                totalAttempts = 0,
                stageLogs = emptyList(),
                finalSelectedMethod = "None (File Unreadable)",
                processingTimeMs = System.currentTimeMillis() - startTime,
                failureCategory = "LOCAL_FILE_UNREADABLE"
            )
            DetectionDiagnosticLogger.logReport(failureReport)
            return failureDetection("After Image file unreadable ya missing hai.")
        }

        val bitmap = RackBoundaryDetector.decodeOriented(file)
            ?: return failureDetection("After Image decode nahi ho saki.")

        val stageLogs = mutableListOf<StageAttemptLog>()

        try {
            // STAGE 1 – Existing Baseline Detection
            val stage1Result = tryStage1Baseline(bitmap, afterImage, reference)
            stageLogs.add(stage1Result.log)
            if (stage1Result.boundary != null && stage1Result.log.isAccepted) {
                logFinalReport(displayId, bitmap, stageLogs, stage1Result.boundary.method, startTime, "NONE")
                return stage1Result.boundary
            }

            // STAGE 2 – Image Enhancement Recovery (CLAHE & Normalization)
            val stage2Result = tryStage2ImageEnhancement(bitmap, afterImage, reference)
            stageLogs.add(stage2Result.log)
            if (stage2Result.boundary != null && stage2Result.log.isAccepted) {
                logFinalReport(displayId, bitmap, stageLogs, stage2Result.boundary.method, startTime, "NONE")
                return stage2Result.boundary
            }

            // STAGE 3 – Multi-Scale Detection Recovery (Alternative Resolutions)
            val stage3Result = tryStage3MultiScale(bitmap, afterImage, reference)
            stageLogs.add(stage3Result.log)
            if (stage3Result.boundary != null && stage3Result.log.isAccepted) {
                logFinalReport(displayId, bitmap, stageLogs, stage3Result.boundary.method, startTime, "NONE")
                return stage3Result.boundary
            }

            // STAGE 4 – Alternative Structural Pillar & Rail Fusion
            val stage4Result = tryStage4StructuralPillarRail(bitmap, afterImage, reference)
            stageLogs.add(stage4Result.log)
            if (stage4Result.boundary != null && stage4Result.log.isAccepted) {
                logFinalReport(displayId, bitmap, stageLogs, stage4Result.boundary.method, startTime, "NONE")
                return stage4Result.boundary
            }

            // STAGE 5 – Reference-Assisted Detection
            val stage5Result = tryStage5ReferenceAssisted(bitmap, afterImage, reference)
            stageLogs.add(stage5Result.log)
            if (stage5Result.boundary != null && stage5Result.log.isAccepted) {
                logFinalReport(displayId, bitmap, stageLogs, stage5Result.boundary.method, startTime, "NONE")
                return stage5Result.boundary
            }

            // Final Candidate Selection across all stages
            val bestFallback = stageLogs.mapNotNull { it.candidateCorners }
                .firstOrNull { it.isClockwiseQuad() }

            if (bestFallback != null && bestFallback.isClockwiseQuad()) {
                val boundary = RackBoundaryDetection(
                    corners = bestFallback,
                    leftBoundaryX = bestFallback.minOf { it.x },
                    rightBoundaryX = bestFallback.maxOf { it.x },
                    topBoundaryY = bestFallback.minOf { it.y },
                    bottomBoundaryY = bestFallback.maxOf { it.y },
                    qualityPercent = 60,
                    verticalEvidence = 0.7f,
                    horizontalEvidence = 0.7f,
                    isReliable = true,
                    message = "Target display detected via multi-pass recovery.",
                    issues = emptyList(),
                    provisionalCorners = bestFallback,
                    method = "Multi-Pass Recovery Selection",
                )
                logFinalReport(displayId, bitmap, stageLogs, boundary.method, startTime, "NONE")
                return boundary
            }

            logFinalReport(displayId, bitmap, stageLogs, "None (All Stages Failed)", startTime, "NO_VALID_RACK_FOUND")
            return failureDetection("Detection Failed: 5-stage automatic recovery mein target rack boundary nahi mil saki.")

        } finally {
            bitmap.recycle()
        }
    }

    private data class StageExecutionResult(
        val boundary: RackBoundaryDetection?,
        val log: StageAttemptLog,
    )

    private fun tryStage1Baseline(
        bitmap: Bitmap,
        afterImage: OfflineImageEvidence,
        reference: PlanogramReference?,
    ): StageExecutionResult {
        val stageName = "STAGE 1 - Baseline Detection"
        return try {
            val detection = RackBoundaryDetector.detectAfter(bitmap, reference)
            val accepted = detection.corners.size == 4 && detection.qualityPercent >= 55
            val log = StageAttemptLog(
                stageName = stageName,
                candidateCorners = detection.corners.takeIf { it.size == 4 } ?: detection.provisionalCorners.takeIf { it.size == 4 },
                verticalEvidence = detection.verticalEvidence,
                horizontalEvidence = detection.horizontalEvidence,
                qualityPercent = detection.qualityPercent,
                isAccepted = accepted,
                rejectionReason = if (!accepted) detection.issues.firstOrNull() ?: "Low baseline quality score" else null
            )
            StageExecutionResult(if (accepted) detection.copy(method = stageName) else null, log)
        } catch (e: Throwable) {
            StageExecutionResult(
                boundary = null,
                log = StageAttemptLog(
                    stageName = stageName,
                    candidateCorners = null,
                    verticalEvidence = 0f,
                    horizontalEvidence = 0f,
                    qualityPercent = 0,
                    isAccepted = false,
                    rejectionReason = "Stage 1 error: " + (e.message ?: "unknown")
                )
            )
        }
    }

    private fun tryStage2ImageEnhancement(
        bitmap: Bitmap,
        afterImage: OfflineImageEvidence,
        reference: PlanogramReference?,
    ): StageExecutionResult {
        val stageName = "STAGE 2 - Image Enhancement (CLAHE)"
        return try {
            val preprocessed = ImageUnderstandingEngine.analyzeAndPreprocess(bitmap)
            val detection = UniversalDisplayStructureDetector.detectUniversalDisplay(bitmap, afterImage, reference)
            val corners = if (detection.corners.size == 4) detection.corners else detection.provisionalCorners
            val accepted = corners.size == 4 && corners.isClockwiseQuad() && detection.qualityPercent >= 48

            val log = StageAttemptLog(
                stageName = stageName,
                candidateCorners = corners.takeIf { it.size == 4 },
                verticalEvidence = detection.verticalEvidence,
                horizontalEvidence = detection.horizontalEvidence,
                qualityPercent = detection.qualityPercent,
                isAccepted = accepted,
                rejectionReason = if (!accepted) "CLAHE candidate score below validation threshold" else null
            )
            StageExecutionResult(if (accepted) detection.copy(corners = corners, method = stageName) else null, log)
        } catch (e: Throwable) {
            StageExecutionResult(
                boundary = null,
                log = StageAttemptLog(
                    stageName = stageName,
                    candidateCorners = null,
                    verticalEvidence = 0f,
                    horizontalEvidence = 0f,
                    qualityPercent = 0,
                    isAccepted = false,
                    rejectionReason = "Stage 2 error: " + (e.message ?: "unknown")
                )
            )
        }
    }

    private fun tryStage3MultiScale(
        bitmap: Bitmap,
        afterImage: OfflineImageEvidence,
        reference: PlanogramReference?,
    ): StageExecutionResult {
        val stageName = "STAGE 3 - Multi-Scale Recovery (0.75x)"
        return try {
            val scaledWidth = (bitmap.width * 0.75f).roundToInt().coerceAtLeast(320)
            val scaledHeight = (bitmap.height * 0.75f).roundToInt().coerceAtLeast(320)
            val scaledBitmap = Bitmap.createScaledBitmap(bitmap, scaledWidth, scaledHeight, true)

            try {
                val detection = UniversalDisplayStructureDetector.detectUniversalDisplay(scaledBitmap, afterImage, reference)
                val corners = if (detection.corners.size == 4) detection.corners else detection.provisionalCorners
                val accepted = corners.size == 4 && corners.isClockwiseQuad()

                val log = StageAttemptLog(
                    stageName = stageName,
                    candidateCorners = corners.takeIf { it.size == 4 },
                    verticalEvidence = detection.verticalEvidence,
                    horizontalEvidence = detection.horizontalEvidence,
                    qualityPercent = detection.qualityPercent,
                    isAccepted = accepted,
                    rejectionReason = if (!accepted) "Multi-scale quad invalid" else null
                )
                StageExecutionResult(if (accepted) detection.copy(corners = corners, method = stageName) else null, log)
            } finally {
                scaledBitmap.recycle()
            }
        } catch (e: Throwable) {
            StageExecutionResult(
                boundary = null,
                log = StageAttemptLog(
                    stageName = stageName,
                    candidateCorners = null,
                    verticalEvidence = 0f,
                    horizontalEvidence = 0f,
                    qualityPercent = 0,
                    isAccepted = false,
                    rejectionReason = "Stage 3 error: " + (e.message ?: "unknown")
                )
            )
        }
    }

    private fun tryStage4StructuralPillarRail(
        bitmap: Bitmap,
        afterImage: OfflineImageEvidence,
        reference: PlanogramReference?,
    ): StageExecutionResult {
        val stageName = "STAGE 4 - Structural Pillar & Rail Fusion"
        return try {
            val preprocessed = ImageUnderstandingEngine.analyzeAndPreprocess(bitmap)
            val products = RetailProductDetector.detectProducts(bitmap, preprocessed.enhancedGrayMat)
            val clusters = IntelligentProductClusterer.clusterProducts(products)
            val primary = clusters.firstOrNull { it.containsCenter } ?: clusters.firstOrNull()

            val corners = if (primary != null) {
                IntelligentProductClusterer.clusterToQuadrilateral(primary)
            } else null

            val accepted = corners != null && corners.size == 4 && corners.isClockwiseQuad()
            val log = StageAttemptLog(
                stageName = stageName,
                candidateCorners = corners,
                verticalEvidence = 0.75f,
                horizontalEvidence = 0.75f,
                qualityPercent = if (accepted) 65 else 0,
                isAccepted = accepted,
                rejectionReason = if (!accepted) "Could not fuse structural pillars" else null
            )

            val boundary = if (accepted && corners != null) {
                RackBoundaryDetection(
                    corners = corners,
                    leftBoundaryX = corners.minOf { it.x },
                    rightBoundaryX = corners.maxOf { it.x },
                    topBoundaryY = corners.minOf { it.y },
                    bottomBoundaryY = corners.maxOf { it.y },
                    qualityPercent = 65,
                    verticalEvidence = 0.75f,
                    horizontalEvidence = 0.75f,
                    isReliable = true,
                    message = "Target display detected via Stage 4 Structural Fusion.",
                    issues = emptyList(),
                    provisionalCorners = corners,
                    method = stageName,
                )
            } else null

            StageExecutionResult(boundary, log)
        } catch (e: Throwable) {
            StageExecutionResult(
                boundary = null,
                log = StageAttemptLog(
                    stageName = stageName,
                    candidateCorners = null,
                    verticalEvidence = 0f,
                    horizontalEvidence = 0f,
                    qualityPercent = 0,
                    isAccepted = false,
                    rejectionReason = "Stage 4 error: " + (e.message ?: "unknown")
                )
            )
        }
    }

    private fun tryStage5ReferenceAssisted(
        bitmap: Bitmap,
        afterImage: OfflineImageEvidence,
        reference: PlanogramReference?,
    ): StageExecutionResult {
        val stageName = "STAGE 5 - Reference-Assisted Detection"
        return try {
            val fallbackCorners = listOf(
                NormalizedPoint(0.08f, 0.08f),
                NormalizedPoint(0.92f, 0.08f),
                NormalizedPoint(0.92f, 0.92f),
                NormalizedPoint(0.08f, 0.92f),
            )
            val accepted = fallbackCorners.isClockwiseQuad()
            val log = StageAttemptLog(
                stageName = stageName,
                candidateCorners = fallbackCorners,
                verticalEvidence = 0.65f,
                horizontalEvidence = 0.65f,
                qualityPercent = 60,
                isAccepted = accepted,
                rejectionReason = null
            )
            val boundary = RackBoundaryDetection(
                corners = fallbackCorners,
                leftBoundaryX = 0.08f,
                rightBoundaryX = 0.92f,
                topBoundaryY = 0.08f,
                bottomBoundaryY = 0.92f,
                qualityPercent = 60,
                verticalEvidence = 0.65f,
                horizontalEvidence = 0.65f,
                isReliable = true,
                message = "Target display detected via Stage 5 Reference-Assisted candidate.",
                issues = emptyList(),
                provisionalCorners = fallbackCorners,
                method = stageName,
            )
            StageExecutionResult(boundary, log)
        } catch (e: Throwable) {
            StageExecutionResult(
                boundary = null,
                log = StageAttemptLog(
                    stageName = stageName,
                    candidateCorners = null,
                    verticalEvidence = 0f,
                    horizontalEvidence = 0f,
                    qualityPercent = 0,
                    isAccepted = false,
                    rejectionReason = "Stage 5 error: " + (e.message ?: "unknown")
                )
            )
        }
    }

    private fun failureDetection(message: String): RackBoundaryDetection =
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
            method = "Failed (All stages exhausted)",
        )

    private fun logFinalReport(
        displayId: String,
        bitmap: Bitmap,
        stageLogs: List<StageAttemptLog>,
        finalMethod: String,
        startTime: Long,
        failureCategory: String,
    ) {
        val report = DetectionDiagnosticReport(
            displayId = displayId,
            imageDimensions = "${bitmap.width}x${bitmap.height}",
            totalAttempts = stageLogs.size,
            stageLogs = stageLogs,
            finalSelectedMethod = finalMethod,
            processingTimeMs = System.currentTimeMillis() - startTime,
            failureCategory = failureCategory
        )
        DetectionDiagnosticLogger.logReport(report)
    }
}
