package dev.zacx.muster.feature.stepup

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * The whole of what is about to be answered: each of [texts] in full (the
 * question, with its server when the phone has several, and why it is asked)
 * and the chosen [answer]. It scrolls when it has to, and "Continue" works only once
 * its end has been on the screen, so nothing is confirmed unseen.
 */
internal class StepUpReview(
    activity: Activity,
    texts: List<String>,
    answer: String,
    private val onGo: () -> Unit,
    onCancel: () -> Unit,
) {
    private var answered = false

    private val theme = if (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) {
        android.R.style.Theme_DeviceDefault_Dialog_Alert
    } else {
        android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
    }

    /** The panel's own theme for its texts too: the activity's is dark and see-through, and its letters pale. */
    private val themed = ContextThemeWrapper(activity, theme)
    private val pad = (20 * activity.resources.displayMetrics.density).toInt()

    private val body = LinearLayout(themed).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad / 2, pad, pad / 2)
        texts.forEach { addView(line(it, bold = false)) }
        addView(line(activity.getString(R.string.stepup_review_answer, answer), bold = true))
    }

    internal val scroll = ScrollView(themed).apply {
        addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        isScrollbarFadingEnabled = false
    }

    internal val dialog: AlertDialog =
        AlertDialog.Builder(activity, theme)
            .setTitle(R.string.stepup_review_title)
            .setView(scroll)
            .setPositiveButton(R.string.stepup_review_go) { _, _ -> if (!answered) { answered = true; onGo() } }
            .setNegativeButton(R.string.stepup_cancel) { _, _ -> if (!answered) { answered = true; onCancel() } }
            .setOnCancelListener { if (!answered) { answered = true; onCancel() } }
            .create()

    /**
     * 🔴 What is on this panel must be what the person sees. Android 12 and later
     * take other apps' windows away from over it; before that, a tap that comes
     * while anything lies over the panel does not count, and says why.
     */
    @SuppressLint("ClickableViewAccessibility") // it refuses touches and performs none
    private fun guard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) dialog.window?.setHideOverlayWindows(true)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnTouchListener { v, e ->
            val covered = e.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0
            if (covered && e.actionMasked == MotionEvent.ACTION_UP) Toast.makeText(v.context, R.string.stepup_review_covered, Toast.LENGTH_LONG).show()
            covered
        }
    }

    fun show() {
        dialog.show()
        guard()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        scroll.viewTreeObserver.addOnGlobalLayoutListener { check() }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> check() }
    }

    /** The end is on the screen (it was scrolled to, or it all fits). Once seen, it stays seen. */
    private fun check() {
        if (scroll.height > 0 && body.height > 0 && !scroll.canScrollVertically(1)) {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
        }
    }

    /** Taken away by the flow, not by the user: reports nothing. */
    fun dismiss() {
        answered = true
        dialog.dismiss()
    }

    private fun line(s: String, bold: Boolean) = TextView(themed).apply {
        text = s
        textSize = 16f
        setTextColor(themed.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary)).run { getColorStateList(0).also { recycle() } })
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, pad / 3, 0, pad / 3)
        setTextIsSelectable(false)
    }
}
