package com.genuydu.receiver.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.genuydu.receiver.data.UyduDb

/**
 * Uygulama kurulunca Android TV ana ekraninin gonderdigi INITIALIZE_PROGRAMS
 * yayinini yakalar ve "Gen Uydu" kanalini ilk kanallarla yayinlar. Boylece
 * kullanici hicbir sey yapmadan ana ekranda kanal kartlarini gorur.
 */
class RunOnInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != "android.media.tv.action.INITIALIZE_PROGRAMS") return
        Thread {
            runCatching {
                val db = UyduDb(context)
                db.seedIfEmpty()
                val channels = db.channels()
                if (channels.isNotEmpty()) {
                    TvHomePublisher.publish(context, channels)
                }
                runCatching { db.close() }
            }
        }.apply { isDaemon = true; name = "tv-initial-publish" }.start()
    }
}
