package app.bingepilot.ui

import android.app.Activity
import android.view.View
import android.view.ViewGroup

/** Silence the system focus-move/click sounds for this activity's views. Call after setContent. */
fun Activity.muteUiSounds() = setUiSounds(false)

/** Turn the system focus/click sounds on or off for this activity, live. */
fun Activity.setUiSounds(on: Boolean) = apply(window.decorView, on)

private fun apply(v: View, on: Boolean) {
    v.isSoundEffectsEnabled = on
    if (v is ViewGroup) for (i in 0 until v.childCount) apply(v.getChildAt(i), on)
}
