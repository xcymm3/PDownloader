package com.pdownloader.browser

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView

internal fun AlertDialog.Builder.showStyled(): AlertDialog = create().showStyled()

internal fun AlertDialog.showStyled(): AlertDialog = apply {
    show()
    window?.apply {
        setBackgroundDrawable(InsetDrawable(context.shape(R.color.dialog_surface, 24), context.dp(12)))
        setDimAmount(.52f)
    }
    findViewById<TextView>(android.R.id.message)?.apply {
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
            minWidth = context.dp(96)
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
            setTextColor(context.color(if (primary) R.color.on_accent else R.color.ink))
            backgroundTintList = null
            background = context.dialogPill(primary)
            (layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                params.setMargins(context.dp(5), context.dp(4), context.dp(5), context.dp(4))
                layoutParams = params
            }
        }
    }
    (buttons.firstOrNull()?.parent as? LinearLayout)?.apply {
        isBaselineAligned = false
        clipToPadding = false
        setPadding(context.dp(15), context.dp(16), context.dp(15), context.dp(16))
    }
}

private fun Context.dialogPill(highlight: Boolean): RippleDrawable {
    val fill = if (highlight) R.color.accent else R.color.home_search
    val ripple = if (highlight) R.color.on_accent else R.color.ink
    return RippleDrawable(ColorStateList.valueOf(color(ripple) and 0x22FFFFFF), shape(fill, 48), null)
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
            row.setTextColor(context.color(if (active) R.color.on_accent else R.color.ink))
            row.background = context.dialogPill(active)
            return row
        }
    }
    val builder = AlertDialog.Builder(this).setTitle(title).setNegativeButton(cancelLabel, null)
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
