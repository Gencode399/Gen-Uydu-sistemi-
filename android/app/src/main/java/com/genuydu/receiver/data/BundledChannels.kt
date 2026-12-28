package com.genuydu.receiver.data

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * APK icine gomulu dahili yayinlar (assets/yayinlar altindaki TS dosyalari).
 *
 * "Her sey tabletin icinde": baska cihaz ya da internet olmadan calisan
 * ornek (model) kanallar. Dosyalar uygulama ozel alanina kopyalanir ve
 * TS_FILE kaynakli kanallar olarak eklenir; oynatma PlayerController
 * uzerinden ayni boru hattiyla yapilir. Gercek uydu yayini icin FM
 * (Radyo sekmesi) ve SAT>IP (Wi-Fi) yollari ayrica vardir.
 */
object BundledChannels {

    private val FILES = listOf(
        Triple("trt1-model.ts", "TRT 1", "TRT"),
        Triple("atv-model.ts", "ATV", "ATV"),
        Triple("kanald-model.ts", "Kanal D", "Kanal D")
    )

    fun ensure(context: Context, db: UyduDb) {
        val dir = File(context.filesDir, "yayinlar").apply { mkdirs() }
        val existing = db.channels(includeHidden = true)
        val existingNames = existing.map { it.name }.toSet()
        var nextNumber = (existing.maxOfOrNull { it.number } ?: 0) + 1
        for ((asset, name, provider) in FILES) {
            if (name in existingNames) continue
            val out = File(dir, asset)
            runCatching {
                context.assets.open("yayinlar/$asset").use { input ->
                    out.outputStream().use { input.copyTo(it) }
                }
            }.onFailure { continue }
            db.insertChannel(
                Channel(
                    number = nextNumber++,
                    name = name,
                    provider = provider,
                    source = SourceType.TS_FILE,
                    fileUri = Uri.fromFile(out).toString()
                )
            )
        }
    }
}
