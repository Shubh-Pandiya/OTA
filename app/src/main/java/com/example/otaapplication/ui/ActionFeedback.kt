package com.example.otaapplication.ui

import android.os.Build
import android.os.VibrationAttributes
import android.os.vibrator.HapticFeedbackRequest
import android.view.HapticFeedbackConstants
import android.view.View

internal fun View.actionFeedback() {
    val effect = HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
    if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
        performHapticFeedback(HapticFeedbackRequest.Builder(effect).setUsage(VibrationAttributes.USAGE_TOUCH).build())
    } else {
        performHapticFeedback(effect)
    }
}
