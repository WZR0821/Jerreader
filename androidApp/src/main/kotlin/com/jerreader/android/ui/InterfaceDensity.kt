package com.jerreader.android.ui

import android.content.Context
import com.jerreader.shared.ui.JerreaderInterfaceScale
import com.jerreader.shared.ui.jerreaderInterfaceDensity

/**
 * 2.10.0 比例归一: the density Compose lays the interface out in (see
 * [jerreaderInterfaceDensity]), for View code that must agree with it: turning
 * a dp from a Compose layout into pixels, or the pixels Compose reports back
 * into dp. WebView CSS pixels are not Compose dp; they stay on
 * `resources.displayMetrics.density`.
 */
val Context.interfaceDensity: Float
    get() {
        val metrics = resources.displayMetrics
        return jerreaderInterfaceDensity(metrics.widthPixels, metrics.heightPixels, metrics.density, JerreaderInterfaceScale.enabled)
    }
