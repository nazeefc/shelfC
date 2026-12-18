package com.example.shelfcomp.analysis

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import kotlin.math.hypot
import org.opencv.geometry.Geometry
import kotlin.math.roundToInt
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * Creates a perspective-corrected derivative of the After Image.
 * The source file is only read and is never modified.
 */
object PerspectiveImageCorrector {
    private const val MAX_SOURCE_PIXELS = 24_000_000L
    private const val MAX_OUTPUT_SIDE = 8192

    fun correct(sourceFile: File, corners: List<NormalizedPoint>, outputFile: File): File {
        require(corners.isClockwiseQuad()) { "Four valid clockwise corners are required." }
        check(OpenCVLoader.initLocal()) { "OpenCV could not be initialized." }

        val bitmap = decodeFullResolutionOriented(sourceFile)
            ?: error("After Image could not be decoded.")

        val topWidth = distance(corners[0], corners[1], bitmap)
        val bottomWidth = distance(corners[3], corners[2], bitmap)
        val leftHeight = distance(corners[0], corners[3], bitmap)
        val rightHeight = distance(corners[1], corners[2], bitmap)
        val longestSide = listOf(topWidth, bottomWidth, leftHeight, rightHeight).maxOrNull() ?: 1.0
        val scale = minOf(1.0, MAX_OUTPUT_SIDE / longestSide)
        val outWidth = (maxOf(topWidth, bottomWidth) * scale).roundToInt().coerceAtLeast(2)
        val outHeight = (maxOf(leftHeight, rightHeight) * scale).roundToInt().coerceAtLeast(2)

        val source = Mat()
        val output = Mat()
        val sourcePoints = MatOfPoint2f(
            Point((corners[0].x * bitmap.width).toDouble(), (corners[0].y * bitmap.height).toDouble()),
            Point((corners[1].x * bitmap.width).toDouble(), (corners[1].y * bitmap.height).toDouble()),
            Point((corners[2].x * bitmap.width).toDouble(), (corners[2].y * bitmap.height).toDouble()),
            Point((corners[3].x * bitmap.width).toDouble(), (corners[3].y * bitmap.height).toDouble())
        )
        val destinationPoints = MatOfPoint2f(
            Point(0.0, 0.0),
            Point((outWidth - 1).toDouble(), 0.0),
            Point((outWidth - 1).toDouble(), (outHeight - 1).toDouble()),
            Point(0.0, (outHeight - 1).toDouble())
        )
        val transform = Geometry.getPerspectiveTransform(sourcePoints, destinationPoints)
        try {
            Utils.bitmapToMat(bitmap, source)
            Imgproc.warpPerspective(
                source, output, transform, Size(outWidth.toDouble(), outHeight.toDouble()),
                Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE
            )
            val corrected = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
            try {
                Utils.matToBitmap(output, corrected)
                outputFile.parentFile?.mkdirs()
                FileOutputStream(outputFile).use {
                    check(corrected.compress(Bitmap.CompressFormat.JPEG, 95, it)) {
                        "Corrected preview could not be saved."
                    }
                }
            } finally {
                corrected.recycle()
            }
        } finally {
            bitmap.recycle()
            source.release()
            output.release()
            sourcePoints.release()
            destinationPoints.release()
            transform.release()
        }
        return outputFile
    }

    private fun decodeFullResolutionOriented(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (
            bounds.outWidth.toLong() / sampleSize *
                (bounds.outHeight.toLong() / sampleSize) > MAX_SOURCE_PIXELS
        ) {
            sampleSize *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: return null

        val rotation = runCatching { ExifInterface(file).rotationDegrees }.getOrDefault(0)
        if (rotation == 0) return decoded
        val oriented = Bitmap.createBitmap(
            decoded, 0, 0, decoded.width, decoded.height,
            Matrix().apply { postRotate(rotation.toFloat()) }, true
        )
        if (oriented !== decoded) decoded.recycle()
        return oriented
    }

    private fun distance(
        a: NormalizedPoint,
        b: NormalizedPoint,
        bitmap: Bitmap
    ): Double = hypot(
        ((a.x - b.x) * bitmap.width).toDouble(),
        ((a.y - b.y) * bitmap.height).toDouble()
    )
}
