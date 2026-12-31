package dev.zacx.muster.feature.stepup

import android.app.Activity
import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Typeface
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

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

    fun show() {
        dialog.show()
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
