package com.genuydu.receiver.fm

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * FM radyo destegi (cihazda FM cip + uretici FM uygulamasi varsa).
 *
 * Dunya genelinde telefon/tabletlerdeki FM alicisi yalnizca 88-108 MHz FM
 * bandini alir; kulaklik kablosu anten gorevi gorur. Bu, "baska cihazsiz,
 * kulaklik anteniyle, internetsiz yayin" fikrinin fiziksel olarak gecerli
 * oldugu tek TV/radyo yoludur (uydu TV bandi farklidir; bkz. docs).
 *
 * Android'in resmi Radio API'si OEM'lere gore cok farklidir; bu yuzden
 * guvenilir yol, cihazin kendi FM uygulamasini bulup acmaktir.
 */
object FmRadioHelper {

    private val FEATURES = listOf(
        "android.hardware.radio.fm",
        "android.hardware.fm_tuner"
    )

    private val KNOWN_PACKAGES = listOf(
        "com.mediatek.FMRadio",
        "com.android.fmradio",
        "com.android.fm",
        "org.codeaurora.fmradio",
        "com.huawei.android.fmradio",
        "com.samsung.android.app.fmradio"
    )

    fun hasFmFeature(context: Context): Boolean {
        val pm = context.packageManager
        return FEATURES.any { runCatching { pm.hasSystemFeature(it) }.getOrDefault(false) }
    }

    fun findFmPackage(context: Context): String? {
        val pm = context.packageManager
        for (pkg in KNOWN_PACKAGES) {
            if (runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess) return pkg
        }
        // etiket/paket adinda FM radyo izi ara
        val apps = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        for (app in apps) {
            val pkg = app.packageName.lowercase()
            val label = pm.getApplicationLabel(app).lowercase()
            val looksFm = (pkg.contains("fmradio") || pkg.contains("fm_radio") ||
                pkg == "com.fm.radio" || label == "fm radyo" || label == "fm radio")
            if (looksFm) return app.packageName
        }
        return null
    }

    /** FM ozelligi + uygulama durumu ozeti. */
    fun describe(context: Context): String {
        val feature = hasFmFeature(context)
        val pkg = findFmPackage(context)
        return when {
            pkg != null -> "FM destekli görünüyor (uygulama: $pkg). Kulaklık kablosu anten olarak takılıyken " +
                "FM uygulamasını açın; internet gerekmez."
            feature -> "FM donanım özelliği bildiriliyor ancak FM uygulaması bulunamadı."
            else -> "Bu cihaz FM alıcısı sunmuyor (cihaz modeline bağlıdır). " +
                "Kulaklık jakı tek başına radyo/uydu anteni değildir; FM çipi olmayan cihazda FM çalışmaz."
        }
    }

    /** Cihazin FM uygulamasini acar; sonuc mesajini doner. */
    fun openFmApp(context: Context): String {
        val pkg = findFmPackage(context)
            ?: return "FM uygulaması bulunamadı. Bu cihazda FM alıcısı yok ya da üretici uygulaması yüklü değil."
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return "FM uygulaması ($pkg) başlatılamadı."
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            "FM Radyo açıldı. En iyi çekim için kulaklığı takın (anten görevi görür)."
        } catch (e: Exception) {
            "FM açılamadı: ${e.message}"
        }
    }
}
