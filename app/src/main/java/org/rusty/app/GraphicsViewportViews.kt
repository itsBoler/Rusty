package org.rusty.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Builds the view hierarchy for [GraphicsActivity].
 *
 * Export mode deliberately creates only the [SurfaceView] (no status text, Stop, or
 * Restart controls); Run inside Rusty's editor uses the normal layout with status and
 * controls. Kept as a small factory so the export-mode contract is directly testable.
 */
internal object GraphicsViewportViews {
    data class Built(val root: View, val status: TextView?)

    fun build(
        context: Context,
        surfaceView: SurfaceView,
        exportMode: Boolean,
        onStop: () -> Unit,
        onRestart: () -> Unit,
    ): Built {
        if (exportMode) return Built(surfaceView, null)
        val status = TextView(context).apply {
            setTextColor(Color.parseColor("#C9CFD9"))
            setTypeface(Typeface.MONOSPACE)
            textSize = 13f
            val pad = dp(context, 16)
            setPadding(pad, dp(context, 10), pad, dp(context, 4))
            text = "Idle"
        }
        val stop = controlButton(context, "Stop", primary = false).apply { setOnClickListener { onStop() } }
        val restart = controlButton(context, "Restart", primary = true).apply { setOnClickListener { onRestart() } }
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 16))
            addView(
                stop,
                LinearLayout.LayoutParams(0, dp(context, 48), 1f).apply { marginEnd = dp(context, 8) },
            )
            addView(restart, LinearLayout.LayoutParams(0, dp(context, 48), 1f))
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0D10"))
            addView(
                surfaceView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
            )
            addView(status)
            addView(controls)
        }
        return Built(root, status)
    }

    private fun controlButton(context: Context, text: String, primary: Boolean): Button =
        Button(context).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            setTextColor(if (primary) Color.parseColor("#1B0F09") else Color.parseColor("#ECEEF2"))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 24).toFloat()
                if (primary) {
                    setColor(Color.parseColor("#E58A5E"))
                } else {
                    setColor(Color.parseColor("#1E232A"))
                    setStroke(2, Color.parseColor("#303744"))
                }
            }
            stateListAnimator = null
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(context, 10), 0, dp(context, 10), 0)
        }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
