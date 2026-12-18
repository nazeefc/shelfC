package com.example.shelfcomp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil.load
import coil.size.Size
import com.example.shelfcomp.analysis.AnalysisStage
import com.example.shelfcomp.analysis.AnalysisUiState
import com.example.shelfcomp.analysis.BoundaryImageView
import com.example.shelfcomp.analysis.PlanogramAnalysisViewModel
import com.example.shelfcomp.analysis.PerspectiveImageCorrector
import com.example.shelfcomp.analysis.RackBoundaryDetection
import com.example.shelfcomp.data.DisplayEntity
import com.example.shelfcomp.data.OfflineDisplayEvidence
import com.example.shelfcomp.data.OfflineImageStore
import com.example.shelfcomp.data.ShelfDatabase
import com.example.shelfcomp.data.SkuEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

class PlanogramDetailActivity : AppCompatActivity() {
    private lateinit var displayId: String
    private lateinit var planogramImage: ImageView
    private lateinit var afterImage: BoundaryImageView
    private lateinit var captureButton: Button
    private lateinit var offlineButton: Button
    private lateinit var skuStatus: TextView
    private lateinit var offlineStatus: TextView
    private lateinit var analysisButton: Button
    private lateinit var cancelAnalysisButton: Button
    private lateinit var analysisProgress: TextView
    private lateinit var analysisResult: TextView
    private var pendingCaptureFile: File? = null
    private var currentDisplay: DisplayEntity? = null
    private var currentSkus: List<SkuEntity> = emptyList()
    private var offlineResolveJob: Job? = null
    private var displayObservationJob: Job? = null
    private var analysisStateJob: Job? = null
    private var perspectiveCorrectionJob: Job? = null
    private var correctingBoundaryKey: String? = null
    private var displayedCorrectionKey: String? = null

    private val database by lazy {
        ShelfDatabase.getInstance(applicationContext)
    }

    private val offlineImageStore by lazy {
        OfflineImageStore(applicationContext)
    }

    private val analysisViewModel by lazy {
        ViewModelProvider(this)[PlanogramAnalysisViewModel::class.java]
    }

    private val takePictureLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            val capturedFile = pendingCaptureFile
            pendingCaptureFile = null

            if (success && capturedFile != null && capturedFile.exists()) {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        database.displayDao().updateAfterImagePath(
                            displayId = displayId,
                            afterImagePath = capturedFile.absolutePath,
                            afterImageTime = currentImageTime()
                        )
                    }
                }
            } else {
                capturedFile?.delete()
            }
        }

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                launchCamera()
            } else {
                Toast.makeText(
                    this,
                    "Camera permission is required to capture an image",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        displayId = intent.getStringExtra(EXTRA_DISPLAY_ID) ?: run {
            finish()
            return
        }
        title = displayId

        setContentView(createContent())
        captureButton.setOnClickListener { requestCameraCapture() }
        offlineButton.setOnClickListener { prepareOfflineCopy() }

        analysisButton.setOnClickListener { analyzeSelectedDisplay() }
        cancelAnalysisButton.setOnClickListener { analysisViewModel.cancel() }

        observeSelectedDisplay()
        observeAnalysisState()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newDisplayId = intent.getStringExtra(EXTRA_DISPLAY_ID) ?: return
        if (newDisplayId == displayId) return

        displayId = newDisplayId
        title = displayId
        currentDisplay = null
        currentSkus = emptyList()
        analysisViewModel.onDisplayChanged(displayId)
        observeSelectedDisplay()
    }

    private fun observeSelectedDisplay() {
        displayObservationJob?.cancel()
        displayObservationJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    database.displayDao().observeById(displayId),
                    database.skuDao().observeForDisplay(displayId)
                ) { display, skus ->
                    display to skus
                }.collectLatest { (display, skus) ->
                    if (display == null) {
                        finish()
                    } else {
                        currentDisplay = display
                        currentSkus = skus.filter {
                            it.displayId == display.displayId && it.store == display.store
                        }
                        analysisViewModel.onDisplayUpdated(display)
                        renderSelection(display, currentSkus)
                    }
                }
            }
        }
    }

    private fun observeAnalysisState() {
        analysisStateJob?.cancel()
        analysisStateJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                analysisViewModel.state.collectLatest { state ->
                    if (state.displayId == displayId) {
                        renderAnalysisState(state)
                    }
                }
            }
        }
    }

    private fun createContent(): View {
        val scrollView = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(24))
        }

        skuStatus = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, dp(8))
        }

        val imageRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        planogramImage = AppCompatImageView(this).apply { configureImage("Planogram image") }
        afterImage = BoundaryImageView(this).apply { configureImage("After image") }
        captureButton = Button(this).apply {
            text = "Capture Image"
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val planogramColumn = createImageColumn("Planogram", planogramImage)
        val afterColumn = createImageColumn("After Image", afterImage).apply {
            addView(captureButton)
        }

        imageRow.addView(planogramColumn)
        imageRow.addView(afterColumn)

        offlineStatus = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(8), 0, 0)
        }

        offlineButton = Button(this).apply {
            text = "Prepare / Refresh Offline"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        analysisButton = Button(this).apply {
            text = "Analyze"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
            }
            contentDescription = "Analyze selected display"
        }

        cancelAnalysisButton = Button(this).apply {
            text = "Cancel Analysis"
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        analysisProgress = TextView(this).apply {
            textSize = 14f
            setPadding(0, dp(8), 0, 0)
            text = "Analyze tap karke selected display ko automatically detect karein."
        }

        analysisResult = TextView(this).apply {
            textSize = 14f
            setPadding(0, dp(8), 0, 0)
            text = "Review / result: abhi koi analysis result publish nahi hua."
        }

        root.addView(skuStatus)
        root.addView(imageRow)
        root.addView(analysisButton)
        root.addView(cancelAnalysisButton)
        root.addView(analysisProgress)
        root.addView(analysisResult)
        root.addView(offlineStatus)
        root.addView(offlineButton)
        scrollView.addView(root)
        return scrollView
    }

    private fun renderAnalysisState(state: AnalysisUiState) {
        if (state.displayId != displayId) return

        val isRunning = state is AnalysisUiState.Running
        analysisButton.isEnabled = !isRunning
        cancelAnalysisButton.visibility = if (isRunning) View.VISIBLE else View.GONE
        offlineButton.isEnabled = !isRunning

        when (state) {
            is AnalysisUiState.Idle -> {
                perspectiveCorrectionJob?.cancel()
                correctingBoundaryKey = null
                displayedCorrectionKey = null
                afterImage.clearBoundaryDetection()
                analysisButton.text = "Analyze"
                analysisProgress.text =
                    "Ready. Analyze tap par target display automatically detect kiya jayega."
                analysisResult.text =
                    "Review / result: abhi koi MATCH, MISMATCH ya score publish nahi hua."
            }

            is AnalysisUiState.Running -> {
                perspectiveCorrectionJob?.cancel()
                correctingBoundaryKey = null
                displayedCorrectionKey = null
                afterImage.clearBoundaryDetection()
                analysisButton.text = "Analyzing..."
                analysisProgress.text = when (state.stage) {
                    AnalysisStage.VALIDATING_INPUT ->
                        "Selected display ki local images validate ho rahi hain..."

                    AnalysisStage.ANALYZING_IMAGE_PROPERTIES ->
                        "Image characteristics aur lighting properties evaluate kar rahe hain..."

                    AnalysisStage.DETECTING_PRODUCTS_AND_STRUCTURE ->
                        "Products, shelves aur rack structures automatically detect kar rahe hain..."

                    AnalysisStage.EVALUATING_CANDIDATES ->
                        "Display candidates self-validate karke optimal boundary select kar rahe hain..."
                }
                analysisResult.text =
                    "Review / result: processing ke dauran purana result publish nahi kiya jayega."
            }

            is AnalysisUiState.Ready -> {
                analysisButton.text = "Analyze Again"
                afterImage.setBoundaryDetection(state.boundary)
                renderReadyBoundary(state.boundary)
            }

            is AnalysisUiState.Error -> {
                analysisButton.text = "Retry Analyze"
                afterImage.clearBoundaryDetection()
                analysisProgress.text = "Detection failed."
                analysisResult.text = listOf(state.message, state.fix).joinToString("\n")
            }

            is AnalysisUiState.Cancelled -> {
                afterImage.clearBoundaryDetection()
                analysisButton.text = "Retry Analyze"
                analysisProgress.text = "Analysis cancelled."
                analysisResult.text =
                    "Review / result: koi comparison result publish nahi hua. Retry ke liye Analyze dabayein."
            }
        }
    }

    private fun renderReadyBoundary(boundary: RackBoundaryDetection) {
        analysisProgress.text = "Target display detected. After Image perspective correction is being prepared..."
        createPerspectivePreview(boundary)
        analysisResult.text = buildString {
            append("After Image • Diagnostic score ")
            append(boundary.qualityPercent)
            append("% • Rail continuity ")
            append(boundary.shelfContinuityPercent)
            append("% • Endpoint agreement ")
            append(boundary.endpointConsistencyPercent)
            append("%")
            boundary.referenceShelfCount?.let {
                append("\nPlanogram mein lagbhag $it shelves hain.")
            }
            if (boundary.issues.isNotEmpty()) {
                append("\n")
                append(boundary.issues.joinToString(" • "))
            }
        }
    }

    private fun analyzeSelectedDisplay() {
        currentDisplay?.let(analysisViewModel::analyze)
    }

    private fun createImageColumn(title: String, imageView: ImageView): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginEnd = dp(6)
            }

            addView(TextView(this@PlanogramDetailActivity).apply {
                text = title
                textSize = 16f
                setPadding(0, 0, 0, dp(8))
            })
            addView(imageView)
        }

    private fun ImageView.configureImage(description: String) {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(320)
        )
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(android.graphics.Color.LTGRAY)
        contentDescription = description
    }

    private fun renderSelection(display: DisplayEntity, skus: List<SkuEntity>) {
        val unavailable = skus.count {
            it.articleNo == null || it.skuName.isBlank() || it.skuImage.isBlank()
        }
        skuStatus.text = buildString {
            append("SKU references: ")
            append(skus.size)
            append("/")
            append(display.skuCount)
            if (unavailable > 0) {
                append(" | unavailable: ")
                append(unavailable)
            }
        }

        renderDisplay(display)
    }

    private fun renderDisplay(display: DisplayEntity) {
        planogramImage.setImageResource(android.R.drawable.ic_menu_gallery)
        afterImage.setImageResource(android.R.drawable.ic_menu_gallery)
        captureButton.visibility =
            if (display.afterImagePath.isNullOrBlank()) View.VISIBLE else View.GONE
        offlineStatus.text = "Checking offline image copies..."
        offlineButton.isEnabled = true

        offlineResolveJob?.cancel()
        offlineResolveJob = lifecycleScope.launch {
            val evidence = withContext(Dispatchers.IO) {
                offlineImageStore.resolve(display)
            }
            if (currentDisplay?.displayId != display.displayId) return@launch
            renderEvidence(display, evidence)
        }
    }

    private fun renderEvidence(
        display: DisplayEntity,
        evidence: OfflineDisplayEvidence
    ) {
        analysisViewModel.onEvidenceResolved(display, evidence)
        // Always bind the complete original. Approved Planogram remains completely unchanged.
        planogramImage.load(evidence.planogram?.localFile ?: display.planogramUrl) {
            size(Size.ORIGINAL)
            placeholder(android.R.drawable.ic_menu_gallery)
            error(android.R.drawable.ic_menu_gallery)
            fallback(android.R.drawable.ic_menu_gallery)
        }

        displayedCorrectionKey = null
        val afterSource: Any? = evidence.afterImage?.localFile ?: display.afterImagePath
        val afterPathMissing = display.afterImagePath.isNullOrBlank()
        if (afterPathMissing) {
            afterImage.setImageResource(android.R.drawable.ic_menu_gallery)
            captureButton.visibility = View.VISIBLE
        } else {
            captureButton.visibility = View.GONE
            afterImage.load(afterSource) {
                crossfade(true)
                placeholder(android.R.drawable.ic_menu_gallery)
                error(android.R.drawable.ic_menu_gallery)
                listener(
                    onSuccess = { _, _ -> captureButton.visibility = View.GONE },
                    onError = { _, _ -> captureButton.visibility = View.VISIBLE }
                )
            }
        }

        offlineStatus.text = buildOfflineStatus(evidence)
        (analysisViewModel.state.value as? AnalysisUiState.Ready)?.let {
            if (it.snapshot.displayId == display.displayId) createPerspectivePreview(it.boundary)
        }
    }

    private fun createPerspectivePreview(boundary: RackBoundaryDetection) {
        val state = analysisViewModel.state.value as? AnalysisUiState.Ready ?: return
        val source = state.evidence.afterImage?.localFile ?: return
        val corners = boundary.corners.takeIf { it.size == 4 } ?: return
        if (!source.isFile || !source.canRead()) return
        val keyText = state.snapshot.afterImage.contentHash.orEmpty() + corners.joinToString { "${it.x},${it.y}" }
        val key = java.security.MessageDigest.getInstance("SHA-256")
            .digest(keyText.toByteArray())
            .joinToString("") { "%02x".format(it) }
        if (correctingBoundaryKey == key && displayedCorrectionKey == key) return
        if (correctingBoundaryKey == key && perspectiveCorrectionJob?.isActive == true) return
        correctingBoundaryKey = key
        perspectiveCorrectionJob?.cancel()
        perspectiveCorrectionJob = lifecycleScope.launch {
            try {
                val output = File(cacheDir, "perspective_previews/$key.jpg")
                val corrected = withContext(Dispatchers.Default) {
                    if (output.isFile && output.length() > 0L) output
                    else PerspectiveImageCorrector.correct(source, corners, output)
                }
                if (correctingBoundaryKey != key || currentDisplay?.displayId != state.snapshot.displayId) return@launch
                afterImage.load(corrected) {
                    crossfade(true)
                    error(android.R.drawable.ic_menu_gallery)
                }
                afterImage.showCorrectedImageBoundary()
                displayedCorrectionKey = key
                analysisProgress.text = "After Image ki automatic boundary se perspective corrected preview ready hai. Original image safe hai."
            } catch (error: Exception) {
                if (correctingBoundaryKey == key) {
                    analysisProgress.text = "Perspective correction fail hui: ${error.message ?: "unknown error"}"
                }
            }
        }
    }

    private fun buildOfflineStatus(evidence: OfflineDisplayEvidence): String =
        buildString {
            append("Offline Planogram: ")
            append(if (evidence.planogram != null) "ready" else "not ready")
            append(" | After Image: ")
            append(if (evidence.afterImage != null) "ready" else "not ready")
            evidence.issues.takeIf { it.isNotEmpty() }?.let { issues ->
                append("\n")
                append(issues.distinct().joinToString(" • "))
            }
        }

    private fun prepareOfflineCopy() {
        val display = currentDisplay ?: return
        offlineButton.isEnabled = false
        offlineStatus.text = "Saving original-resolution image copies..."
        lifecycleScope.launch {
            val evidence = withContext(Dispatchers.IO) {
                offlineImageStore.prepare(display, forceRefresh = true)
            }
            if (currentDisplay?.displayId != display.displayId) return@launch
            offlineButton.isEnabled = true
            renderEvidence(display, evidence)
        }
    }

    private fun requestCameraCapture() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            Toast.makeText(this, "No camera is available", Toast.LENGTH_SHORT).show()
            return
        }

        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            launchCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchCamera() {
        val directory = File(filesDir, CAPTURE_DIRECTORY).apply {
            mkdirs()
        }
        val file = File(directory, displayId + "_" + System.currentTimeMillis() + ".jpg")
        pendingCaptureFile = file

        val uri = FileProvider.getUriForFile(
            this,
            packageName + ".fileprovider",
            file
        )
        takePictureLauncher.launch(uri)
    }

    private fun currentImageTime(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    companion object {
        const val EXTRA_DISPLAY_ID = "extra_display_id"
        private const val CAPTURE_DIRECTORY = "captured_after_images"
    }
}
