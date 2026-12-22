package com.jarvis.jarvis_device

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * A plain scrolling page. Other apps cannot press its buttons: touches through
 * an overlay are ignored, and automation services cannot see it (Android 14+).
 */
internal fun Activity.showPage(fill: LinearLayout.() -> Unit) {
    val padding = dp(24)
    val page = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(padding, padding, padding, padding)
        fill()
    }
    val scroll = ScrollView(this).apply {
        fitsSystemWindows = true
        filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        }
        addView(page)
    }
    setContentView(scroll)
}

internal fun Activity.dp(size: Int) = (size * resources.displayMetrics.density).toInt()

internal fun LinearLayout.text(content: CharSequence, size: Float = 16f) =
    TextView(context).also {
        it.text = content
        it.textSize = size
        it.setPadding(0, 0, 0, paddingTop / 2)
        addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

internal fun LinearLayout.button(label: CharSequence, onClick: () -> Unit) =
    Button(context).also {
        it.text = label
        it.isAllCaps = false
        it.setOnClickListener { onClick() }
        addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
