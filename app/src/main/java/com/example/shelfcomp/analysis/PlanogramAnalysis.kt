package com.example.shelfcomp.analysis

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.shelfcomp.data.DisplayEntity
import com.example.shelfcomp.data.ImageKind
import com.example.shelfcomp.data.ImageSourceType
import com.example.shelfcomp.data.ImageVersioning
import com.example.shelfcomp.data.OfflineDisplayEvidence
import com.example.shelfcomp.data.OfflineImageEvidence
import com.example.shelfcomp.data.OfflineImageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AnalysisImageSnapshot(
    val source: String?,
    val sourceVersion: String?,
    val localPath: String?,
    val contentHash: String?,
    val width: Int?,
    val height: Int?
)

data class AnalysisSnapshot(
    val displayId: String,
    val store: String,
    val team: Int,
    val planogram: AnalysisImageSnapshot,
    val afterImage: AnalysisImageSnapshot
) {
    val displayKey: String
        get() = displayId + "|" + store + "|" + team

    companion object {
        fun from(
            display: DisplayEntity,
            evidence: OfflineDisplayEvidence
        ): AnalysisSnapshot =
            AnalysisSnapshot(
                displayId = display.displayId,
                store = display.store,
                team = display.team,
                planogram = imageSnapshot(
                    evidence = evidence.planogram,
                    fallbackSource = display.planogramUrl,
                    fallbackVersion = fallbackVersion(display.planogramUrl, null)
                ),
                afterImage = imageSnapshot(
                    evidence = evidence.afterImage,
                    fallbackSource = display.afterImagePath,
                    fallbackVersion = fallbackVersion(
                        display.afterImagePath,
                        display.afterImageTime
                    )
                )
            )

        private fun imageSnapshot(
            evidence: OfflineImageEvidence?,
            fallbackSource: String?,
            fallbackVersion: String?
        ): AnalysisImageSnapshot =
            AnalysisImageSnapshot(
                source = evidence?.source ?: fallbackSource,
                sourceVersion = evidence?.sourceVersion ?: fallbackVersion,
                localPath = evidence?.localFile?.absolutePath,
                contentHash = evidence?.contentHash,
                width = evidence?.width,
                height = evidence?.height
            )

        private fun fallbackVersion(source: String?, version: String?): String? =
            when (ImageVersioning.sourceType(source)) {
                ImageSourceType.REMOTE_URL ->
                    ImageVersioning.remoteSourceVersion(source.orEmpty(), version)

                ImageSourceType.CONTENT_URI ->
                    ImageVersioning.contentUriSourceVersion(source.orEmpty(), version)

                ImageSourceType.LOCAL_FILE ->
                    source?.takeIf { it.isNotBlank() }?.let {
                        "local|" + it + "|" + (version ?: "")
                    }

                ImageSourceType.MISSING -> null
            }
    }
}

data class InputValidationResult(
    val isValid: Boolean,
    val problems: List<String>,
    val fix: String
) {
    val message: String
        get() = if (problems.isEmpty()) {
            "Selected display ka offline input ready hai."
        } else {
            problems.distinct().joinToString(" • ")
        }
}

object PlanogramInputValidator {
    fun validate(
        snapshot: AnalysisSnapshot,
        evidence: OfflineDisplayEvidence
    ): InputValidationResult {
        val problems = mutableListOf<String>()

        if (
            evidence.displayId != snapshot.displayId ||
            evidence.store != snapshot.store ||
            evidence.team != snapshot.team
        ) {
            problems += "Display snapshot badal gaya hai; analysis result publish nahi kiya gaya."
        }

        validateImage(
            label = "Approved Planogram",
            expectedKind = ImageKind.PLANOGRAM,
            image = evidence.planogram,
            expectedDisplayId = snapshot.displayId,
            expectedStore = snapshot.store,
            expectedTeam = snapshot.team,
            problems = problems
        )
        validateImage(
            label = "After Image",
            expectedKind = ImageKind.AFTER,
            image = evidence.afterImage,
            expectedDisplayId = snapshot.displayId,
            expectedStore = snapshot.store,
            expectedTeam = snapshot.team,
            problems = problems
        )

        problems += evidence.issues

        val fix = when {
            evidence.afterImage == null ->
                "Isi DisplayID ki After Image capture/import karke Prepare / Refresh Offline dobara dabayein."

            evidence.planogram == null ->
                "Approved Planogram ko Prepare / Refresh Offline se local save karein."

            else ->
                "Prepare / Refresh Offline dobara chalakar dono original images validate karein."
        }

        return InputValidationResult(
            isValid = problems.isEmpty(),
            problems = problems.distinct(),
            fix = fix
        )
    }

    private fun validateImage(
        label: String,
        expectedKind: ImageKind,
        image: OfflineImageEvidence?,
        expectedDisplayId: String,
        expectedStore: String,
        expectedTeam: Int,
        problems: MutableList<String>
    ) {
        if (image == null) {
            problems += label + " ka durable local evidence available nahi hai."
            return
        }

        if (
            image.displayId != expectedDisplayId ||
            image.store != expectedStore ||
            image.team != expectedTeam
        ) {
            problems += label + " kisi doosre display se belong karta hai."
        }
        if (image.kind != expectedKind) {
            problems += "$label ki jagah galat image mili hai."
        }
        if (!image.isDurable) {
            problems += label + " app-private durable copy mein save nahi hai."
        }
        if (!image.localFile.isFile || !image.localFile.canRead()) {
            problems += label + " local file unreadable hai."
        }
        if (image.width <= 0 || image.height <= 0) {
            problems += label + " valid image dimensions nahi de raha."
        }
        if (image.sourceVersion.isBlank()) {
            problems += label + " ka source version missing hai."
        }
        if (image.contentHash.isBlank()) {
            problems += label + " ka content hash missing hai."
        }
    }
}

enum class AnalysisStage {
    VALIDATING_INPUT,
    ANALYZING_IMAGE_PROPERTIES,
    DETECTING_PRODUCTS_AND_STRUCTURE,
    EVALUATING_CANDIDATES
}

sealed interface AnalysisUiState {
    val displayId: String

    data class Idle(
        override val displayId: String
    ) : AnalysisUiState

    data class Running(
        override val displayId: String,
        val stage: AnalysisStage
    ) : AnalysisUiState

    data class Ready(
        val snapshot: AnalysisSnapshot,
        val evidence: OfflineDisplayEvidence,
        val boundary: RackBoundaryDetection
    ) : AnalysisUiState {
        override val displayId: String
            get() = snapshot.displayId
    }

    data class Error(
        val snapshot: AnalysisSnapshot,
        val message: String,
        val fix: String,
        val boundary: RackBoundaryDetection? = null
    ) : AnalysisUiState {
        override val displayId: String
            get() = snapshot.displayId
    }

    data class Cancelled(
        override val displayId: String
    ) : AnalysisUiState
}

class PlanogramAnalysisViewModel(application: Application) : AndroidViewModel(application) {
    private val offlineImageStore = OfflineImageStore(application.applicationContext)
    private val _state = MutableStateFlow<AnalysisUiState>(AnalysisUiState.Idle(""))
    val state: StateFlow<AnalysisUiState> = _state.asStateFlow()

    private var activeDisplayId: String? = null
    private var observedInputKey: String? = null
    private var requestSequence = 0L
    private var analysisJob: Job? = null

    fun onDisplayUpdated(display: DisplayEntity) {
        val inputKey = display.inputKey()
        if (activeDisplayId != display.displayId) {
            analysisJob?.cancel()
            requestSequence++
            activeDisplayId = display.displayId
            observedInputKey = inputKey
            _state.value = AnalysisUiState.Idle(display.displayId)
        } else if (observedInputKey != inputKey) {
            analysisJob?.cancel()
            requestSequence++
            observedInputKey = inputKey
            _state.value = AnalysisUiState.Idle(display.displayId)
        }
    }

    fun onDisplayChanged(displayId: String) {
        if (activeDisplayId == displayId) return
        analysisJob?.cancel()
        requestSequence++
        activeDisplayId = displayId
        observedInputKey = null
        _state.value = AnalysisUiState.Idle(displayId)
    }

    fun onEvidenceResolved(display: DisplayEntity, evidence: OfflineDisplayEvidence) {
        // A refresh can replace local bytes without changing the URL in Room.
        val previous = when (val state = _state.value) {
            is AnalysisUiState.Ready -> state.snapshot
            is AnalysisUiState.Error -> state.snapshot
            else -> return
        }
        if (activeDisplayId == display.displayId && previous != AnalysisSnapshot.from(display, evidence)) {
            _state.value = AnalysisUiState.Idle(display.displayId)
        }
    }

    fun analyze(display: DisplayEntity) {
        if (analysisJob?.isActive == true) return

        val requestId = ++requestSequence
        val requestedDisplayId = display.displayId
        activeDisplayId = requestedDisplayId
        observedInputKey = display.inputKey()

        analysisJob = viewModelScope.launch {
            _state.value = AnalysisUiState.Running(
                displayId = requestedDisplayId,
                stage = AnalysisStage.VALIDATING_INPUT
            )
            try {
                val evidence = withContext(Dispatchers.IO) {
                    offlineImageStore.resolve(display)
                }
                ensureActive()
                if (!isCurrent(requestId, requestedDisplayId)) return@launch

                val snapshot = AnalysisSnapshot.from(display, evidence)
                val validation = withContext(Dispatchers.Default) {
                    PlanogramInputValidator.validate(snapshot, evidence)
                }
                ensureActive()
                if (!isCurrent(requestId, requestedDisplayId)) return@launch

                if (!validation.isValid) {
                    _state.value = AnalysisUiState.Error(
                        snapshot = snapshot,
                        message = validation.message,
                        fix = validation.fix
                    )
                    return@launch
                }

                val planogram = requireNotNull(evidence.planogram)
                val afterImage = requireNotNull(evidence.afterImage)
                _state.value = AnalysisUiState.Running(
                    displayId = requestedDisplayId,
                    stage = AnalysisStage.DETECTING_PRODUCTS_AND_STRUCTURE
                )
                val boundary = withContext(Dispatchers.Default) {
                    val reference = PlanogramReference.read(planogram)
                    ensureActive()
                    RackBoundaryDetector.detect(afterImage, reference)
                }
                ensureActive()
                if (!isCurrent(requestId, requestedDisplayId)) return@launch

                val detectedBoundary = when {
                    boundary.corners.size == 4 -> boundary
                    boundary.provisionalCorners.size == 4 -> boundary.copy(corners = boundary.provisionalCorners)
                    else -> null
                }

                _state.value = if (detectedBoundary != null) {
                    AnalysisUiState.Ready(snapshot, evidence, detectedBoundary)
                } else {
                    AnalysisUiState.Error(
                        snapshot = snapshot,
                        message = boundary.message.ifBlank { "Center se outward search mein complete rack quadrilateral nahi mila." },
                        fix = "Target display automatic detection failed. Prepare / Refresh Offline dobara chalakar local images check karein.",
                        boundary = null
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                if (isCurrent(requestId, requestedDisplayId)) {
                    val snapshot = AnalysisSnapshot.from(
                        display = display,
                        evidence = OfflineDisplayEvidence(
                            displayId = display.displayId,
                            store = display.store,
                            team = display.team,
                            planogram = null,
                            afterImage = null,
                            issues = emptyList()
                        )
                    )
                    _state.value = AnalysisUiState.Error(
                        snapshot = snapshot,
                        message = "Analysis input fail hui: " +
                            (error.message ?: "unknown error"),
                        fix = "Prepare / Refresh Offline dobara chalakar local images check karein."
                    )
                }
            } finally {
                if (requestSequence == requestId) {
                    analysisJob = null
                }
            }
        }
    }

    fun cancel() {
        val displayId = activeDisplayId ?: return
        requestSequence++
        analysisJob?.cancel()
        analysisJob = null
        _state.value = AnalysisUiState.Cancelled(displayId)
    }

    override fun onCleared() {
        analysisJob?.cancel()
        analysisJob = null
        super.onCleared()
    }

    private fun isCurrent(requestId: Long, displayId: String): Boolean =
        requestSequence == requestId && activeDisplayId == displayId

    private fun DisplayEntity.inputKey(): String =
        displayId + "|" + store + "|" + team + "|" +
            (planogramUrl ?: "") + "|" +
            (afterImagePath ?: "") + "|" +
            (afterImageTime ?: "")
}
