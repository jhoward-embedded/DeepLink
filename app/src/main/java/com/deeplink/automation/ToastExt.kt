package com.deeplink.automation

import android.content.Context
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * Toast has no public "small icon" API, and OEM skins otherwise pick whatever
 * icon they want. Attach the explicit DeepLink icon to the toast message view
 * so it is always the same one.
 *
 * This still uses a plain text toast (no custom view), which is important
 * because Android 11+ blocks custom toast views from background apps.
 */
fun Context.showAppToast(message: String, duration: Int = Toast.LENGTH_LONG) {
    val toast = Toast.makeText(this, message, duration)
    val icon = ContextCompat.getDrawable(this, R.drawable.ic_stat_deeplink)?.mutate()
    if (icon != null) {
        val density = resources.displayMetrics.density
        val size = (18 * density).toInt()
        icon.setBounds(0, 0, size, size)
        icon.setTint(0xFF22D3EE.toInt())
        toast.view?.findViewById<TextView>(android.R.id.message)?.let { messageView ->
            messageView.compoundDrawablePadding = (6 * density).toInt()
            messageView.setCompoundDrawables(icon, null, null, null)
        }
    }
    toast.show()
}
