package com.example.shelfcomp.analysis

import com.example.shelfcomp.data.ImageKind
import com.example.shelfcomp.data.OfflineImageEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MultiStageDetectionTest {

    @Test
    fun unreadableFile_returnsFailureCategoryAndReport() {
        val dummyFile = File.createTempFile("shelfcomp-missing-", ".jpg").apply {
            delete() // Ensure file does not exist on disk
        }
        val evidence = OfflineImageEvidence(
            displayId = "D-TEST-MISSING",
            store = "STORE-01",
            team = 1,
            kind = ImageKind.AFTER,
            source = dummyFile.absolutePath,
            localFile = dummyFile,
            sourceVersion = "version-after",
            contentHash = "hash-after",
            width = 100,
            height = 100,
            rotationDegrees = 0,
            isDurable = true
        )

        val result = MultiStageBoundaryDetector.detectWithRecovery(evidence, null)

        assertTrue(result.corners.isEmpty())
        assertTrue(result.message.contains("unreadable ya missing"))

        val report = DetectionDiagnosticLogger.getReport("D-TEST-MISSING")
        assertNotNull(report)
        assertEquals("LOCAL_FILE_UNREADABLE", report?.failureCategory)
    }

    @Test
    fun diagnosticLogger_recordsAndRetrievesReports() {
        val report = DetectionDiagnosticReport(
            displayId = "D-DIAG-01",
            imageDimensions = "1080x1920",
            totalAttempts = 5,
            stageLogs = listOf(
                StageAttemptLog("STAGE 1 - Baseline", null, 0.5f, 0.5f, 40, false, "Low quality"),
                StageAttemptLog("STAGE 2 - Enhancement", null, 0.7f, 0.7f, 65, true, null)
            ),
            finalSelectedMethod = "STAGE 2 - Image Enhancement (CLAHE)",
            processingTimeMs = 120,
            failureCategory = "NONE"
        )

        DetectionDiagnosticLogger.logReport(report)
        val fetched = DetectionDiagnosticLogger.getReport("D-DIAG-01")

        assertNotNull(fetched)
        assertEquals("D-DIAG-01", fetched?.displayId)
        assertEquals(2, fetched?.stageLogs?.size)
        assertEquals("STAGE 2 - Image Enhancement (CLAHE)", fetched?.finalSelectedMethod)
    }
}
