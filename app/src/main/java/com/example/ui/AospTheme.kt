package com.example.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.View

data class AospPalette(
  val isDark: Boolean,
  val background: Int,
  val surface: Int,
  val surfaceVariant: Int,
  val outline: Int,
  val onBackground: Int,
  val onSurface: Int,
  val onSurfaceVariant: Int,
  val primary: Int,
  val onPrimary: Int,
  val primaryContainer: Int,
  val onPrimaryContainer: Int,
  val secondary: Int,
  val secondaryContainer: Int,
  val tertiary: Int,
  val error: Int,
  val errorContainer: Int,
  val ripple: Int,
)

fun buildAospPalette(context: Context, dark: Boolean): AospPalette {
  val hasDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
  fun sys(resId: Int, fallback: Int): Int =
    if (hasDynamic) runCatching { context.getColor(resId) }.getOrDefault(fallback) else fallback

  return if (dark) {
    val bg = sys(android.R.color.system_neutral1_900, Color.parseColor("#111318"))
    val surface = sys(android.R.color.system_neutral1_800, Color.parseColor("#1C1F26"))
    val surfaceVar = sys(android.R.color.system_neutral2_800, Color.parseColor("#252932"))
    val primary = sys(android.R.color.system_accent1_200, Color.parseColor("#8AB4F8"))
    val primaryCont = sys(android.R.color.system_accent1_700, Color.parseColor("#1A3A64"))
    val onPrimaryCont = sys(android.R.color.system_accent1_100, Color.parseColor("#D2E3FC"))
    val onPrimary = sys(android.R.color.system_accent1_900, Color.parseColor("#0B2545"))
    val onSurf = sys(android.R.color.system_neutral1_100, Color.parseColor("#E3E6EC"))
    val onSurfVar = sys(android.R.color.system_neutral2_300, Color.parseColor("#9AA3B2"))
    val secondary = Color.parseColor("#81C995")
    val secondaryCont = Color.parseColor("#1B3B28")
    AospPalette(
      isDark = true,
      background = bg,
      surface = surface,
      surfaceVariant = surfaceVar,
      outline = Color.parseColor("#303642"),
      onBackground = onSurf,
      onSurface = onSurf,
      onSurfaceVariant = onSurfVar,
      primary = primary,
      onPrimary = onPrimary,
      primaryContainer = primaryCont,
      onPrimaryContainer = onPrimaryCont,
      secondary = secondary,
      secondaryContainer = secondaryCont,
      tertiary = Color.parseColor("#FDD663"),
      error = Color.parseColor("#F28B82"),
      errorContainer = Color.parseColor("#472020"),
      ripple = Color.argb(38, 255, 255, 255),
    )
  } else {
    val bg = sys(android.R.color.system_neutral1_10, Color.parseColor("#F6F7F9"))
    val surface = Color.WHITE
    val surfaceVar = sys(android.R.color.system_neutral2_100, Color.parseColor("#E9EDF3"))
    val primary = sys(android.R.color.system_accent1_600, Color.parseColor("#1A73E8"))
    val primaryCont = sys(android.R.color.system_accent1_100, Color.parseColor("#D3E3FD"))
    val onPrimaryCont = sys(android.R.color.system_accent1_900, Color.parseColor("#041E49"))
    val onSurf = sys(android.R.color.system_neutral1_900, Color.parseColor("#191C20"))
    val onSurfVar = sys(android.R.color.system_neutral2_600, Color.parseColor("#57606F"))
    val secondary = Color.parseColor("#137333")
    val secondaryCont = Color.parseColor("#CEEAD6")
    AospPalette(
      isDark = false,
      background = bg,
      surface = surface,
      surfaceVariant = surfaceVar,
      outline = Color.parseColor("#D8DEE8"),
      onBackground = onSurf,
      onSurface = onSurf,
      onSurfaceVariant = onSurfVar,
      primary = primary,
      onPrimary = Color.WHITE,
      primaryContainer = primaryCont,
      onPrimaryContainer = onPrimaryCont,
      secondary = secondary,
      secondaryContainer = secondaryCont,
      tertiary = Color.parseColor("#B06000"),
      error = Color.parseColor("#C5221F"),
      errorContainer = Color.parseColor("#FADBD8"),
      ripple = Color.argb(28, 0, 0, 0),
    )
  }
}

fun Context.dp(value: Float): Int =
  TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()

fun Context.dpF(value: Float): Float =
  TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

fun roundedCard(
  context: Context,
  fillColor: Int,
  radiusDp: Float = 20f,
  strokeColor: Int = Color.TRANSPARENT,
  strokeWidthDp: Float = 0f,
): GradientDrawable =
  GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = context.dpF(radiusDp)
    setColor(fillColor)
    if (strokeWidthDp > 0f) {
      setStroke(context.dp(strokeWidthDp), strokeColor)
    }
  }

fun rippleRounded(
  context: Context,
  fillColor: Int,
  rippleColor: Int,
  radiusDp: Float = 20f,
  strokeColor: Int = Color.TRANSPARENT,
  strokeWidthDp: Float = 0f,
): RippleDrawable {
  val content = roundedCard(context, fillColor, radiusDp, strokeColor, strokeWidthDp)
  val mask = roundedCard(context, Color.WHITE, radiusDp)
  return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
}

fun View.applyMinTouchTarget(minDp: Float = 48f) {
  minimumWidth = context.dp(minDp)
  minimumHeight = context.dp(minDp)
}

val AOSP_SANS: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
val AOSP_SANS_MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
val AOSP_MONO: Typeface = Typeface.MONOSPACE
