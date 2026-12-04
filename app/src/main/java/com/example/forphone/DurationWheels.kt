package com.example.forphone

import android.content.Context
import kotlin.math.roundToInt

internal fun Context.dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
internal fun Context.dpf(value: Float) = resources.displayMetrics.density * value

/**
 * Main-screen three-column 3D inertial duration wheel picker with tactile notch haptics
 * and smooth animated preset transitions.
 */
internal class DurationWheels(
    context: Context,
    initialSeconds: Int,
    color: Int,
    onChange: (Int) -> Unit
) : TimeWheelGroup(
    ctx = context,
    initialSeconds = initialSeconds,
    drumHeightDp = 96,
    strideDp = 28f,
    centerTextDp = 22f,
    unitTextSp = 11.5f,
    bandHeightDp = 32,
    bandRadiusDp = 10,
    activeColor = color,
    mutedColor = 0xFF8A8699.toInt(),
    onChange = onChange
) {
    val total: Int get() = seconds
}
