package org.phoenicx.nova.player

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.phoenicx.nova.data.AnimeRoute

internal class SourcePanel(context: Context) : FrameLayout(context) {
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(10), dp(16), dp(8))
        background = GradientDrawable().apply {
            setColor(0xf0242632.toInt())
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), 0x45ffffff)
        }
    }
    init {
        visibility = GONE
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xfb10344a.toInt(), 0xfb0c1322.toInt(), 0xfb462735.toInt()))
        addView(card, FrameLayout.LayoutParams(dp(310), -2, Gravity.CENTER))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun label(value: String, bright: Boolean) = TextView(context).apply {
        text = value
        textSize = if (bright) 15f else 13f
        setTextColor(if (bright) 0xffffffff.toInt() else 0xffbac3d2.toInt())
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
    }

    fun show(routes: List<AnimeRoute>, track: String) {
        card.removeAllViews()
        card.addView(label("Finding the best source  ·  ${track.uppercase()}", false).apply {
            setTypeface(typeface, Typeface.BOLD)
        }, -1, dp(26))
        routes.take(3).forEachIndexed { index, source ->
            val active = index == 0
            val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            if (active) row.addView(ProgressBar(context, null, android.R.attr.progressBarStyleSmall), dp(20), dp(20))
            else row.addView(label("  •", false), dp(20), dp(20))
            row.addView(label("  " + source.label, active), LinearLayout.LayoutParams(0, -1, 1f))
            if (active) row.addView(label("Checking", false))
            card.addView(row, -1, dp(36))
            if (active && routes.size > 1) card.addView(View(context).apply { setBackgroundColor(0x26ffffff) }, -1, dp(1))
        }
        visibility = VISIBLE
    }
}
