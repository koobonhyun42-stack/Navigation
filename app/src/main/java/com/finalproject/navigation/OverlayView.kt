package com.finalproject.navigation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class OverlayView @JvmOverloads constructor (context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) : View(context, attrs) {

    private var results: List<BoundingBox> = emptyList()
    private var labels = emptyArray<String>()

    private var frameWidth: Int = 640
    private var frameHeight: Int = 640

    private val density = resources.displayMetrics.density

    private val accentColor = ContextCompat.getColor(context, R.color.detection_green)

    private val cornerRadius = 4f * density

    // 라벨 여백: 거리 정보가 추가되어 길어지는 만큼 여백을 줄여 영상을 덜 가리도록 한다.
    private val primaryTagPaddingH = 6f * density
    private val primaryTagPaddingV = 3f * density
    private val secondaryTagPaddingH = 5f * density
    private val secondaryTagPaddingV = 2f * density

    // 라벨 글자 크기. 라벨이 화면 너비의 일정 비율을 넘으면 최소 크기까지 줄여서 맞춘다.
    private val primaryTextSize = sp(12f)
    private val secondaryTextSize = sp(10f)
    private val minTextSize = sp(9f)
    private val maxTagWidthRatio = 0.55f

    // 대표 객체(가장 가까운 객체): 조금 더 두껍고 선명한 테두리
    private val primaryBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }

    // 그 외 객체: 얇고 반투명한 테두리
    private val secondaryBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        alpha = 190
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }

    private val primaryTagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.FILL
    }

    private val primaryTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.detection_tag_text)
        textSize = primaryTextSize
        typeface = Typeface.DEFAULT_BOLD
    }

    private val secondaryTagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val secondaryTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        textSize = secondaryTextSize
    }

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private val boxRect = RectF()
    private val tagRect = RectF()

    // 대표 객체 라벨이 올라갈 수 있는 가장 위 위치(이 뷰 좌표, px).
    // 상단 상태 패널 아래 경계로 설정해 라벨이 패널에 가려지지 않게 한다. 0이면 제한 없음.
    private var labelTopLimit = 0f

    /** 대표 객체 라벨의 최소 top 위치를 설정한다. 표시 위치만 바뀌며 박스 좌표에는 영향이 없다. */
    fun setLabelTopLimit(px: Float) {
        val value = px.coerceAtLeast(0f)
        if (value == labelTopLimit) return
        labelTopLimit = value
        postInvalidate()
    }

    /** 화면에 그려진 박스와 라벨을 모두 지운다. (일시정지 등 표시 초기화용) */
    fun clear() {
        results = emptyList()
        postInvalidate()
    }

    fun setResults(
        boundingBoxes: List<BoundingBox>,
        labelArray: Array<String> = emptyArray(),
        imgWidth: Int = 640,
        imgHeight: Int = 640
    ) {
        this.results = boundingBoxes
        this.labels = labelArray
        this.frameWidth = if (imgWidth > 0) imgWidth else 640
        this.frameHeight = if (imgHeight > 0) imgHeight else 640
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (results.isEmpty() || width == 0 || height == 0) return

        // PreviewView 기본 scaleType(FILL_CENTER)과 동일한 변환:
        // 프레임 비율을 유지한 채 화면을 가득 채우도록 확대하고, 넘치는 부분은 가운데 기준으로 잘린다.
        val scale = max(width.toFloat() / frameWidth, height.toFloat() / frameHeight)
        val offsetX = (width - frameWidth * scale) / 2f
        val offsetY = (height - frameHeight * scale) / 2f

        val primary = DetectionDisplay.nearest(results) ?: results.maxByOrNull { it.cnf }

        // 대표 객체가 다른 박스에 가려지지 않도록 마지막에 그린다.
        for (box in results) {
            if (box !== primary) drawBox(canvas, box, scale, offsetX, offsetY, isPrimary = false)
        }
        primary?.let { drawBox(canvas, it, scale, offsetX, offsetY, isPrimary = true) }
    }

    private fun drawBox(
        canvas: Canvas,
        box: BoundingBox,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        isPrimary: Boolean
    ) {
        boxRect.set(
            box.x1 * scale + offsetX,
            box.y1 * scale + offsetY,
            box.x2 * scale + offsetX,
            box.y2 * scale + offsetY
        )

        // 프리뷰에서 잘려 보이지 않는 영역의 객체는 그리지 않는다. (인식·안내 대상에서는 제외되지 않음)
        if (boxRect.right <= 0f || boxRect.left >= width || boxRect.bottom <= 0f || boxRect.top >= height) return

        val boxPaint = if (isPrimary) primaryBoxPaint else secondaryBoxPaint
        canvas.drawRoundRect(boxRect, cornerRadius, cornerRadius, boxPaint)

        val text = labelText(box)

        val textPaint = if (isPrimary) primaryTextPaint else secondaryTextPaint
        val tagPaint = if (isPrimary) primaryTagPaint else secondaryTagPaint
        val tagPaddingH = if (isPrimary) primaryTagPaddingH else secondaryTagPaddingH
        val tagPaddingV = if (isPrimary) primaryTagPaddingV else secondaryTagPaddingV

        // 라벨이 화면 너비의 maxTagWidthRatio를 넘으면 글자 크기를 줄인다(최소 minTextSize).
        val baseTextSize = if (isPrimary) primaryTextSize else secondaryTextSize
        textPaint.textSize = baseTextSize
        val maxTextWidth = width * maxTagWidthRatio - tagPaddingH * 2
        val measured = textPaint.measureText(text)
        if (measured > maxTextWidth && maxTextWidth > 0f) {
            textPaint.textSize = (baseTextSize * maxTextWidth / measured).coerceAtLeast(minTextSize)
        }

        val metrics = textPaint.fontMetrics
        val tagWidth = textPaint.measureText(text) + tagPaddingH * 2
        val tagHeight = (metrics.descent - metrics.ascent) + tagPaddingV * 2

        // 라벨은 박스 왼쪽 위 모서리 안쪽에 붙이고, 화면 밖으로 나가지 않도록 보정한다.
        // 대표 객체 라벨은 상단 상태 패널 아래(labelTopLimit)보다 위로 올라가지 않게 한다.
        val minTop = if (isPrimary) labelTopLimit else 0f
        val left = min(max(boxRect.left, 0f), max(width - tagWidth, 0f))
        val top = min(max(boxRect.top, minTop), max(height - tagHeight, 0f))
        tagRect.set(left, top, left + tagWidth, top + tagHeight)

        canvas.drawRect(tagRect, tagPaint)
        canvas.drawText(
            text,
            tagRect.left + tagPaddingH,
            tagRect.top + tagPaddingV - metrics.ascent,
            textPaint
        )
    }

    /**
     * 라벨 문구: "객체명 · 인식률%" 뒤에 YoloDetector가 계산한 distanceMeter를 붙인다.
     * 거리값이 유효하지 않으면(0 이하, 측정 불가) 거리 부분만 생략한다.
     */
    private fun labelText(box: BoundingBox): String {
        val name = DetectionDisplay.displayName(box, labels)
        val confidence = (box.cnf * 100).toInt()
        val distance = box.distanceMeter
        return if (distance > 0f && distance.isFinite()) {
            String.format(Locale.ROOT, "%s · %d%% · %.1fm", name, confidence, distance)
        } else {
            String.format(Locale.ROOT, "%s · %d%%", name, confidence)
        }
    }
}
