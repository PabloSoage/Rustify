package com.varuna.rustify

import android.content.Context
import android.content.Intent

/**
 * The FM tuner. Android keeps it for system apps (`BROADCAST_RADIO` is a signature permission), so the
 * phone's own FM app is opened. The list is the manifest's `<queries>`: one missing there is not seen.
 */
object FmRadio {
    private val APPS = listOf(
        "com.miui.fm",
        "com.caf.fmradio",
        "com.android.fmradio",
        "com.sec.android.app.fm",
        "com.sonyericsson.fmradio",
        "com.motorola.fmplayer",
        "com.huawei.android.FMRadio",
        "com.lge.fmradio",
        "com.vivo.fmradio",
        "com.coloros.fmradio",
        "com.transsion.fmradio",
        "com.mediatek.FMRadio",
        "com.realme.fmradio",
    )

    fun launcher(context: Context): Intent? =
        APPS.firstNotNullOfOrNull { context.packageManager.getLaunchIntentForPackage(it) }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
