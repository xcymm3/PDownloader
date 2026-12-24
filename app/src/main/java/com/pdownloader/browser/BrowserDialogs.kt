package com.pdownloader.browser

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView

internal fun Context.browserDialog(title: String): AlertDialog.Builder =
    AlertDialog.Builder(this).setCustomTitle(label(title, 18f).apply {
        gravity = Gravity.CENTER
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(dp(20), dp(24), dp(20), dp(10))
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    })

internal fun AlertDialog.Builder.showStyled(): AlertDialog = create().showStyled()

internal fun AlertDialog.showStyled(): AlertDialog = apply {
    show()
    window?.apply {
        setGravity(Gravity.CENTER)
        setBackgroundDrawable(InsetDrawable(context.shape(R.color.dialog_surface, 16), context.dp(12)))
        setDimAmount(.52f)
    }
    findViewById<TextView>(android.R.id.message)?.apply {
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setTextColor(context.color(R.color.muted))
        textSize = 15f
        setLineSpacing(context.dp(2).toFloat(), 1f)
    }
    val buttons = listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE)
        .mapNotNull { getButton(it) }.filter { it.visibility == View.VISIBLE }
    for (button in buttons) {
        val primary = button == getButton(AlertDialog.BUTTON_POSITIVE)
        button.apply {
            isAllCaps = false
            setSingleLine(false)
            gravity = Gravity.CENTER
            textSize = 15f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            minHeight = context.dp(48)
            minWidth = 0
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
            setTextColor(context.color(if (primary) R.color.dialog_action else R.color.ink))
            backgroundTintList = null
            background = context.dialogButtonBackground(primary)
        }
    }
    (buttons.firstOrNull()?.parent as? LinearLayout)?.apply {
        isBaselineAligned = false
        setPadding(context.dp(20), context.dp(20), context.dp(20), context.dp(20))
        // The platform button bar normally reserves the left side for a spacer.
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is Space) child.visibility = View.GONE
        }
        buttons.forEachIndexed { index, button ->
            button.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = context.dp(12)
            }
        }
    }
}

private fun Context.dialogButtonBackground(highlight: Boolean): RippleDrawable {
    val fill = if (highlight) R.color.dialog_action_surface else R.color.dialog_surface
    val background = shape(fill, 5).apply {
        if (!highlight) setStroke(dp(1), color(R.color.dialog_outline))
    }
    val ripple = if (highlight) R.color.dialog_action else R.color.ink
    return RippleDrawable(ColorStateList.valueOf(color(ripple) and 0x22FFFFFF), background, null)
}

internal fun Context.showOptions(
    title: String,
    options: List<String>,
    selected: Int = -1,
    cancelLabel: String = "取消",
    choose: (Int) -> Unit
): AlertDialog {
    val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, options) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? TextView ?: context.label("", 15f).apply {
                gravity = Gravity.CENTER
                minHeight = context.dp(48)
                setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
            }
            val active = position == selected
            row.text = getItem(position)
            row.isActivated = active
            row.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            row.setTextColor(context.color(if (active) R.color.dialog_action else R.color.ink))
            row.background = context.dialogButtonBackground(active)
            return row
        }
    }
    val builder = browserDialog(title).setNegativeButton(cancelLabel, null)
    if (selected in options.indices) {
        builder.setSingleChoiceItems(adapter, selected) { dialog, index ->
            dialog.dismiss()
            choose(index)
        }
    } else {
        builder.setAdapter(adapter) { _, index -> choose(index) }
    }
    val dialog = builder.showStyled()
    dialog.listView.apply {
        setPadding(dp(20), dp(8), dp(20), dp(8))
        divider = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
        dividerHeight = dp(8)
    }
    return dialog
}
