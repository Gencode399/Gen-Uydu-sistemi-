package com.genuydu.receiver.ui

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration

/** Cihaz formu: telefon / tablet / TV. Arayüzler buna göre adapte olur. */
enum class FormFactor { PHONE, TABLET, TV }

fun formFactorOf(context: Context): FormFactor {
    val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    if (uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) {
        return FormFactor.TV
    }
    val smallestWidthDp = context.resources.configuration.smallestScreenWidthDp
    return if (smallestWidthDp >= 600) FormFactor.TABLET else FormFactor.PHONE
}

val FormFactor.isLargeScreen: Boolean
    get() = this != FormFactor.PHONE

/** TV'de kenar taşması (overscan) payı. */
val FormFactor.edgePaddingDp: Int
    get() = if (this == FormFactor.TV) 48 else 16
