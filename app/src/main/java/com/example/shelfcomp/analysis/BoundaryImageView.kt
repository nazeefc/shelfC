package com.example.shelfcomp.analysis

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.max
import kotlin.math.min

class BoundaryImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AppCompatImageView(context, attrs, defStyleAttr) {
    private var detection: RackBoundaryDetection? = null
    private var showCenterHint = true

    fun showCorrectedImageBoundary() {
        showCenterHint = false
        detection = detection?.copy(
            corners = listOf(
                NormalizedPoint(0f, 0f),
                NormalizedPoint(1f, 0f),
                NormalizedPoint(1f, 1f),
                NormalizedPoint(0f, 1f)
            ),
            provisionalCorners = emptyList(),
            detectedShelves = emptyList(),
            isReliable = true,
            issues = emptyList(),
            message = "Perspective-corrected display"
        )
        invalidate()
    }

    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x72000000
        style = Paint.Style.FILL
    }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff22c55e.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffffd54f.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }
    private val shelfLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x9022c55e.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val shelfTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff22c55e.toInt()
        textSize = 28f
        isFakeBoldText = true
    }

    fun setBoundaryDetection(value: RackBoundaryDetection?) {
        detection = value
        invalidate()
    }

    fun clearBoundaryDetection() {
        detection = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val current = detection ?: return
        val content = contentRect()

        if (showCenterHint) drawCenterHint(canvas, content, current)
        val corners = current.corners.takeIf { it.size == 4 }
        if (corners != null && corners.size == 4) {
            val points = corners.map(::mapPoint)
            drawDimOutside(canvas, points)
            drawBoundary(canvas, points, outlinePaint)
            drawShelves(canvas, current.detectedShelves)
        }
    }

    private fun drawCenterHint(
        canvas: Canvas,
        content: RectF,
        current: RackBoundaryDetection,
    ) {
        val center = mapPoint(NormalizedPoint(current.centerHintX, 0.5f))
        val start = mapPoint(NormalizedPoint(current.centerHintX, 0f))
        val end = mapPoint(NormalizedPoint(current.centerHintX, 1f))
        canvas.drawLine(start.x, content.top, end.x, content.bottom, hintPaint)
        canvas.drawCircle(center.x, center.y, 10f, hintPaint)
    }

    private fun drawDimOutside(canvas: Canvas, points: List<PointF>) {
        val boundary = pathFor(points)
        val mask = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            addPath(boundary)
        }
        canvas.drawPath(mask, dimPaint)
    }

    private fun drawBoundary(
        canvas: Canvas,
        points: List<PointF>,
        linePaint: Paint,
    ) {
        canvas.drawPath(pathFor(points), linePaint)
    }

    private fun drawShelves(canvas: Canvas, shelves: List<DetectedShelf>) {
        for (shelf in shelves) {
            val leftPt = mapPoint(NormalizedPoint(shelf.leftXNormalized, shelf.yTopNormalized))
            val rightPt = mapPoint(NormalizedPoint(shelf.rightXNormalized, shelf.yTopNormalized))
            canvas.drawLine(leftPt.x, leftPt.y, rightPt.x, rightPt.y, shelfLinePaint)
            canvas.drawText(shelf.label, leftPt.x + 12f, leftPt.y - 8f, shelfTextPaint)
        }
    }

    private fun pathFor(points: List<PointF>): Path =
        Path().apply {
            moveTo(points.first().x, points.first().y)
            points.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }

    private fun mapPoint(point: NormalizedPoint): PointF {
        val source = drawable
        val sourceWidth = max(1, source?.intrinsicWidth ?: width).toFloat()
        val sourceHeight = max(1, source?.intrinsicHeight ?: height).toFloat()
        val values = floatArrayOf(
            point.x.coerceIn(0f, 1f) * sourceWidth,
            point.y.coerceIn(0f, 1f) * sourceHeight,
        )
        imageMatrix.mapPoints(values)
        return PointF(values[0] + paddingLeft, values[1] + paddingTop)
    }

    private fun contentRect(): RectF {
        val topLeft = mapPoint(NormalizedPoint(0f, 0f))
        val bottomRight = mapPoint(NormalizedPoint(1f, 1f))
        return RectF(
            min(topLeft.x, bottomRight.x),
            min(topLeft.y, bottomRight.y),
            max(topLeft.x, bottomRight.x),
            max(topLeft.y, bottomRight.y),
        )
    }
}
