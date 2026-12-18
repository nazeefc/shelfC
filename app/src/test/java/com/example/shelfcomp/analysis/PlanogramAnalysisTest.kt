package com.example.shelfcomp.analysis

import com.example.shelfcomp.data.DisplayEntity
import com.example.shelfcomp.data.ImageKind
import com.example.shelfcomp.data.OfflineDisplayEvidence
import com.example.shelfcomp.data.OfflineImageEvidence
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlanogramAnalysisTest {
    @Test
    fun validLocalPair_isReadyWithoutFabricatedResult() {
        val display = display()
        val evidence = evidence(display.displayId, display.store, display.team)

        val snapshot = AnalysisSnapshot.from(display, evidence)
        val result = PlanogramInputValidator.validate(snapshot, evidence)

        assertTrue(result.isValid)
        assertTrue(result.problems.isEmpty())
        assertTrue(snapshot.displayKey.contains(display.displayId))
    }

    @Test
    fun missingAfterImage_returnsActionableFix() {
        val display = display()
        val evidence = OfflineDisplayEvidence(
            displayId = display.displayId,
            store = display.store,
            team = display.team,
            planogram = imageEvidence(display.displayId, display.store, display.team, ImageKind.PLANOGRAM),
            afterImage = null,
            issues = listOf("After Image is missing")
        )

        val result = PlanogramInputValidator.validate(
            snapshot = AnalysisSnapshot.from(display, evidence),
            evidence = evidence
        )

        assertFalse(result.isValid)
        assertTrue(result.message.contains("After Image"))
        assertTrue(result.fix.contains("capture/import"))
    }

    @Test
    fun evidenceFromAnotherDisplay_isRejected() {
        val display = display()
        val evidence = evidence(
            displayId = "OTHER_DISPLAY",
            store = display.store,
            team = display.team
        )

        val result = PlanogramInputValidator.validate(
            snapshot = AnalysisSnapshot.from(display, evidence),
            evidence = evidence
        )

        assertFalse(result.isValid)
        assertTrue(result.message.contains("doosre display"))
    }

    @Test
    fun reversedImageRoles_areRejectedBeforeDetection() {
        val display = display()
        val original = evidence(display.displayId, display.store, display.team)
        val swapped = original.copy(planogram = original.afterImage, afterImage = original.planogram)
        val result = PlanogramInputValidator.validate(AnalysisSnapshot.from(display, swapped), swapped)

        assertFalse(result.isValid)
        assertTrue(result.problems.any { it.contains("Approved Planogram") })
        assertTrue(result.problems.any { it.contains("After Image") })
    }

    @Test
    fun nonDurableLocalImage_requiresOfflinePreparation() {
        val display = display()
        val planogram = imageEvidence(
            displayId = display.displayId,
            store = display.store,
            team = display.team,
            kind = ImageKind.PLANOGRAM,
            durable = false
        )
        val after = imageEvidence(
            displayId = display.displayId,
            store = display.store,
            team = display.team,
            kind = ImageKind.AFTER,
            durable = true
        )
        val evidence = OfflineDisplayEvidence(
            displayId = display.displayId,
            store = display.store,
            team = display.team,
            planogram = planogram,
            afterImage = after,
            issues = emptyList()
        )

        val result = PlanogramInputValidator.validate(
            snapshot = AnalysisSnapshot.from(display, evidence),
            evidence = evidence
        )

        assertFalse(result.isValid)
        assertTrue(result.message.contains("durable copy"))
        assertTrue(result.fix.contains("Prepare / Refresh Offline"))
    }

    private fun display(): DisplayEntity =
        DisplayEntity(
            displayId = "D-01",
            displayOrder = 1,
            store = "STORE-01",
            column1 = 1,
            team = 3,
            merchandiser = "Team 3",
            completion = 100,
            planogramUrl = "https://example.test/planogram.jpg",
            afterImagePath = "/tmp/after.jpg",
            afterImageTime = "2026-12-17T00:00:00.000Z",
            skuCount = 2
        )

    private fun evidence(
        displayId: String,
        store: String,
        team: Int
    ): OfflineDisplayEvidence =
        OfflineDisplayEvidence(
            displayId = displayId,
            store = store,
            team = team,
            planogram = imageEvidence(displayId, store, team, ImageKind.PLANOGRAM),
            afterImage = imageEvidence(displayId, store, team, ImageKind.AFTER),
            issues = emptyList()
        )

    private fun imageEvidence(
        displayId: String,
        store: String,
        team: Int,
        kind: ImageKind,
        durable: Boolean = true
    ): OfflineImageEvidence {
        val file = File.createTempFile("shelfcomp-", "-${kind.name.lowercase()}.jpg").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
            deleteOnExit()
        }
        return OfflineImageEvidence(
            displayId = displayId,
            store = store,
            team = team,
            kind = kind,
            source = file.absolutePath,
            localFile = file,
            sourceVersion = "version-${kind.name}",
            contentHash = "hash-${kind.name}",
            width = 100,
            height = 100,
            rotationDegrees = 0,
            isDurable = durable
        )
    }
}
