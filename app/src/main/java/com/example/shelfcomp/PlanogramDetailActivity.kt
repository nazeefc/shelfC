package com.example.shelfcomp

import android.Manifest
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
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil.load
import com.example.shelfcomp.data.DisplayEntity
import com.example.shelfcomp.data.ShelfDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class PlanogramDetailActivity : AppCompatActivity() {
    private lateinit var displayId: String
    private lateinit var planogramImage: ImageView
    private lateinit var afterImage: ImageView
    private lateinit var captureButton: Button
    private var pendingCaptureFile: File? = null

    private val database by lazy {
        ShelfDatabase.getInstance(applicationContext)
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
                            afterImagePath = capturedFile.absolutePath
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

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                database.displayDao().observeById(displayId).collectLatest { display ->
                    if (display == null) {
                        finish()
                    } else {
                        renderDisplay(display)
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

        val imageRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        planogramImage = createImageView("Planogram image")
        afterImage = createImageView("After image")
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

        val analysisButton = Button(this).apply {
            text = "Analysis"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
            }
        }

        root.addView(imageRow)
        root.addView(analysisButton)
        scrollView.addView(root)
        return scrollView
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

    private fun createImageView(description: String): ImageView =
        AppCompatImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(320)
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(android.graphics.Color.LTGRAY)
            contentDescription = description
        }

    private fun renderDisplay(display: DisplayEntity) {
        loadImage(planogramImage, display.planogramUrl)

        val afterImagePath = display.afterImagePath?.takeIf { it.isNotBlank() }
        if (afterImagePath == null) {
            afterImage.setImageResource(android.R.drawable.ic_menu_gallery)
            captureButton.visibility = View.VISIBLE
        } else {
            captureButton.visibility = View.GONE
            loadImage(
                imageView = afterImage,
                source = afterImagePath,
                showCaptureButtonOnError = true
            )
        }
    }

    private fun loadImage(
        imageView: ImageView,
        source: String?,
        showCaptureButtonOnError: Boolean = false
    ) {
        if (source.isNullOrBlank()) {
            imageView.setImageResource(android.R.drawable.ic_menu_gallery)
            if (showCaptureButtonOnError) {
                captureButton.visibility = View.VISIBLE
            }
            return
        }

        val imageData: Any = if (
            source.startsWith("http://") ||
            source.startsWith("https://") ||
            source.startsWith("content://") ||
            source.startsWith("file://")
        ) {
            source
        } else {
            File(source)
        }

        imageView.load(imageData) {
            crossfade(true)
            placeholder(android.R.drawable.ic_menu_gallery)
            error(android.R.drawable.ic_menu_gallery)
            if (showCaptureButtonOnError) {
                listener(
                    onSuccess = { _, _ -> captureButton.visibility = View.GONE },
                    onError = { _, _ -> captureButton.visibility = View.VISIBLE }
                )
            }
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

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    companion object {
        const val EXTRA_DISPLAY_ID = "extra_display_id"
        private const val CAPTURE_DIRECTORY = "captured_after_images"
    }
}
