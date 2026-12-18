package com.example.shelfcomp.analysis

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max

/**
 * Image characteristics and adaptive preprocessing model.
 */
data class ImageCharacteristics(
    val meanBrightness: Double,
    val contrastStdDev: Double,
    val needsClahe: Boolean,
    val isLowLighting: Boolean,
    val noiseEstimate: Double,
    val estimatedOrientationDegrees: Int = 0,
)

data class PreprocessedImageResult(
    val originalMat: Mat,
    val grayMat: Mat,
    val enhancedGrayMat: Mat,
    val edgeMat: Mat,
    val characteristics: ImageCharacteristics,
) : AutoCloseable {
    override fun close() {
        if (!originalMat.empty()) originalMat.release()
        if (!grayMat.empty()) grayMat.release()
        if (!enhancedGrayMat.empty()) enhancedGrayMat.release()
        if (!edgeMat.empty()) edgeMat.release()
    }
}

object ImageUnderstandingEngine {

    fun analyzeAndPreprocess(bitmap: Bitmap): PreprocessedImageResult {
        val rgba = Mat()
        val gray = Mat()
        val enhanced = Mat()
        val edges = Mat()

        Utils.bitmapToMat(bitmap, rgba)
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)

        // Measure lighting & contrast metrics
        val meanMat = MatOfDouble()
        val stdDevMat = MatOfDouble()
        Core.meanStdDev(gray, meanMat, stdDevMat)
        val meanBrightness = if (meanMat.total() > 0) meanMat.toArray()[0] else 128.0
        val contrastStdDev = if (stdDevMat.total() > 0) stdDevMat.toArray()[0] else 40.0
        meanMat.release()
        stdDevMat.release()

        val isLowLighting = meanBrightness < 80.0
        val needsClahe = contrastStdDev < 45.0 || isLowLighting || meanBrightness > 200.0

        // Apply adaptive preprocessing (CLAHE when contrast/lighting is suboptimal)
        if (needsClahe) {
            val clahe = Imgproc.createCLAHE(2.5, Size(8.0, 8.0))
            clahe.apply(gray, enhanced)
            clahe.collectGarbage()
        } else {
            gray.copyTo(enhanced)
        }

        // Apply Gaussian noise reduction
        val blurred = Mat()
        Imgproc.GaussianBlur(enhanced, blurred, Size(5.0, 5.0), 0.0)

        // Canny edge extraction with adaptive thresholds
        val lowThreshold = max(20.0, meanBrightness * 0.35)
        val highThreshold = max(60.0, lowThreshold * 2.8)
        Imgproc.Canny(blurred, edges, lowThreshold, highThreshold)
        blurred.release()

        val characteristics = ImageCharacteristics(
            meanBrightness = meanBrightness,
            contrastStdDev = contrastStdDev,
            needsClahe = needsClahe,
            isLowLighting = isLowLighting,
            noiseEstimate = 0.0,
        )

        return PreprocessedImageResult(
            originalMat = rgba,
            grayMat = gray,
            enhancedGrayMat = enhanced,
            edgeMat = edges,
            characteristics = characteristics,
        )
    }
}
