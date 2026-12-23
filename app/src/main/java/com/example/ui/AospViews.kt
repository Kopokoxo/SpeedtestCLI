package com.example.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.example.data.model.CliFormatter
import com.example.data.model.TestPhase
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin

class SpeedGaugeView(context: Context) : View(context) {

  private var palette: AospPalette = buildAospPalette(context, false)
  private var phase: TestPhase = TestPhase.IDLE
  private var speedMbps: Double = 0.0
  private var pingMs: Double = 0.0
  private var progress: Float = 0f

  private var animatedFraction: Float = 0f
  private var animator: ValueAnimator? = null

  private val arcRect = RectF()
  private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
  }
  private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
  }
  private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
  }
  private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    fontFeatureSettings = "tnum"
  }
  private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
    typeface = AOSP_SANS_MEDIUM
  }
  private val phasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
    typeface = AOSP_MONO
  }
  private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
    typeface = AOSP_MONO
  }

  fun setPalette(p: AospPalette) {
    palette = p
    invalidate()
  }

  fun updateState(newPhase: TestPhase, newSpeed: Double, newProgress: Float, newPing: Double) {
    phase = newPhase
    speedMbps = newSpeed
    progress = newProgress.coerceIn(0f, 1f)
    pingMs = newPing

    val target =
      when (phase) {
        TestPhase.PING, TestPhase.DISCOVERING -> progress
        TestPhase.DOWNLOAD, TestPhase.UPLOAD, TestPhase.DONE -> speedToFraction(speedMbps)
        else -> 0f
      }

    animator?.cancel()
    animator =
      ValueAnimator.ofFloat(animatedFraction, target).apply {
        duration = 200L
        interpolator = DecelerateInterpolator()
        addUpdateListener {
          this@SpeedGaugeView.animatedFraction = it.animatedValue as Float
          invalidate()
        }
        start()
      }

    contentDescription = "Kecepatan: ${phaseLabel()} ${displayValue()} ${unitLabel()}"
    invalidate()
  }

  override fun onDetachedFromWindow() {
    animator?.cancel()
    super.onDetachedFromWindow()
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val maxW = MeasureSpec.getSize(widthMeasureSpec)
    val size = min(maxW, context.dp(268f))
    setMeasuredDimension(size, (size * 0.90f).toInt())
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val w = width.toFloat()
    val h = height.toFloat()
    val cx = w / 2f
    val cy = h * 0.53f
    val radius = (min(w, h) * 0.41f)
    val strokeW = radius * 0.145f

    val accent =
      when (phase) {
        TestPhase.UPLOAD -> palette.secondary
        TestPhase.PING, TestPhase.DISCOVERING -> palette.tertiary
        TestPhase.ERROR -> palette.error
        TestPhase.CANCELLED -> palette.onSurfaceVariant
        else -> palette.primary
      }

    arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

    // Track arc
    trackPaint.color = palette.surfaceVariant
    trackPaint.strokeWidth = strokeW
    canvas.drawArc(arcRect, 135f, 270f, false, trackPaint)

    // Subtle outer ticks
    val tickRadius = radius + strokeW * 0.85f
    val ticks = 24
    for (i in 0..ticks) {
      val f = i.toFloat() / ticks
      val rad = (135.0 + f * 270.0) * PI / 180.0
      val major = i % 4 == 0
      val len = if (major) context.dpF(5.5f) else context.dpF(2.5f)
      tickPaint.strokeWidth = if (major) context.dpF(1.6f) else context.dpF(1f)
      tickPaint.color =
        if (f <= animatedFraction && animatedFraction > 0.01f) accent else palette.outline
      val sx = cx + (tickRadius * cos(rad)).toFloat()
      val sy = cy + (tickRadius * sin(rad)).toFloat()
      val ex = cx + ((tickRadius + len) * cos(rad)).toFloat()
      val ey = cy + ((tickRadius + len) * sin(rad)).toFloat()
      canvas.drawLine(sx, sy, ex, ey, tickPaint)
    }

    // Active progress arc
    val sweep = (270f * animatedFraction).coerceIn(0f, 270f)
    if (sweep > 1f) {
      activePaint.color = accent
      activePaint.strokeWidth = strokeW
      canvas.drawArc(arcRect, 135f, sweep, false, activePaint)

      val tipRad = (135.0 + sweep) * PI / 180.0
      val tx = cx + (radius * cos(tipRad)).toFloat()
      val ty = cy + (radius * sin(tipRad)).toFloat()
      dotPaint.color = palette.surface
      canvas.drawCircle(tx, ty, strokeW * 0.34f, dotPaint)
      dotPaint.color = accent
      canvas.drawCircle(tx, ty, strokeW * 0.18f, dotPaint)
    }

    // Phase pill badge
    val label = phaseLabel()
    phasePaint.textSize = context.dpF(10.5f)
    phasePaint.color = accent
    val pillW = phasePaint.measureText(label) + context.dpF(18f)
    val pillH = context.dpF(22f)
    val pillTop = cy - radius * 0.48f
    pillPaint.color = Color.argb(34, Color.red(accent), Color.green(accent), Color.blue(accent))
    canvas.drawRoundRect(
      cx - pillW / 2f,
      pillTop,
      cx + pillW / 2f,
      pillTop + pillH,
      pillH / 2f,
      pillH / 2f,
      pillPaint,
    )
    canvas.drawText(label, cx, pillTop + pillH * 0.68f, phasePaint)

    // Primary numeric value
    val numText = displayValue()
    valuePaint.textSize = context.dpF(if (numText.length >= 6) 36f else 44f)
    valuePaint.color = palette.onSurface
    canvas.drawText(numText, cx, cy + context.dpF(16f), valuePaint)

    // Unit
    unitPaint.textSize = context.dpF(12.5f)
    unitPaint.color = palette.onSurfaceVariant
    canvas.drawText(unitLabel(), cx, cy + context.dpF(36f), unitPaint)

    // Bottom hint / progress %
    subPaint.textSize = context.dpF(10.5f)
    val bottomText =
      if (
        phase == TestPhase.PING ||
          phase == TestPhase.DISCOVERING ||
          phase == TestPhase.DOWNLOAD ||
          phase == TestPhase.UPLOAD
      ) {
        subPaint.color = accent
        "${(progress * 100).toInt().coerceIn(0, 100)}%"
      } else {
        subPaint.color = palette.onSurfaceVariant
        "0 · 50 · 250 · 1000"
      }
    canvas.drawText(bottomText, cx, cy + radius * 0.72f, subPaint)
  }

  private fun displayValue(): String =
    when (phase) {
      TestPhase.PING -> if (pingMs > 0.0) CliFormatter.formatMs(pingMs) else "--"
      TestPhase.DISCOVERING -> "..."
      else -> CliFormatter.formatSpeed(speedMbps)
    }

  private fun unitLabel(): String = if (phase == TestPhase.PING) "ms" else "Mbps"

  private fun phaseLabel(): String =
    when (phase) {
      TestPhase.IDLE -> "SIAP"
      TestPhase.DISCOVERING -> "INFO ISP"
      TestPhase.PING -> "PING"
      TestPhase.DOWNLOAD -> "UNDUH"
      TestPhase.UPLOAD -> "UNGGAH"
      TestPhase.DONE -> "SELESAI"
      TestPhase.CANCELLED -> "BATAL"
      TestPhase.ERROR -> "GAGAL"
    }

  private fun speedToFraction(mbps: Double): Float {
    if (mbps <= 0.0) return 0f
    val c = mbps.coerceIn(0.0, 1000.0)
    return (ln(1.0 + c / 8.0) / ln(1.0 + 1000.0 / 8.0)).toFloat().coerceIn(0f, 1f)
  }
}

class SparklineView(context: Context) : View(context) {
  private var samples: List<Double> = emptyList()
  private var accentColor: Int = Color.BLUE
  private var baselineColor: Int = Color.LTGRAY

  private val linePath = Path()
  private val fillPath = Path()
  private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
  }
  private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
  }

  fun update(newSamples: List<Double>, accent: Int, baseline: Int) {
    samples = newSamples
    accentColor = accent
    baselineColor = baseline
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val w = width.toFloat()
    val h = height.toFloat()
    if (w <= 0f || h <= 0f) return

    if (samples.size < 2) {
      basePaint.color = baselineColor
      basePaint.strokeWidth = context.dpF(1f)
      val y = h - context.dpF(2f)
      canvas.drawLine(0f, y, w, y, basePaint)
      return
    }

    val maxVal = (samples.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
    val stepX = w / (samples.size - 1).coerceAtLeast(1)

    linePath.reset()
    fillPath.reset()
    samples.forEachIndexed { idx, v ->
      val x = idx * stepX
      val norm = (v / maxVal).toFloat().coerceIn(0f, 1f)
      val y = h - context.dpF(2f) - norm * (h - context.dpF(5f))
      if (idx == 0) {
        linePath.moveTo(x, y)
        fillPath.moveTo(x, h)
        fillPath.lineTo(x, y)
      } else {
        linePath.lineTo(x, y)
        fillPath.lineTo(x, y)
      }
    }
    fillPath.lineTo(w, h)
    fillPath.close()

    fillPaint.shader =
      LinearGradient(
        0f,
        0f,
        0f,
        h,
        Color.argb(60, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
        Color.TRANSPARENT,
        Shader.TileMode.CLAMP,
      )
    canvas.drawPath(fillPath, fillPaint)

    linePaint.color = accentColor
    linePaint.strokeWidth = context.dpF(1.8f)
    canvas.drawPath(linePath, linePaint)
  }
}
