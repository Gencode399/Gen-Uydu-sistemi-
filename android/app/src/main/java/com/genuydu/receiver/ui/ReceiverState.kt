package com.genuydu.receiver.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.genuydu.receiver.data.Channel
import com.genuydu.receiver.data.Satellite
import com.genuydu.receiver.data.SettingsKeys
import com.genuydu.receiver.data.Transponder
import com.genuydu.receiver.data.UyduDb
import com.genuydu.receiver.player.PlayerController
import com.genuydu.receiver.server.GenLpServer
import com.genuydu.receiver.server.LocalTvServer
import com.genuydu.receiver.usb.UsbTsStream

/**
 * Uygulamanin tek durum kumesi. Ekranlar bu nesneyi dinler; veritabani
 * degisikligi sonrasi [refresh] cagrilir. Oynatici da burada yasar; boylece
 * sekmeler arasi gecislerde akis kesilmez.
 */
class ReceiverState(
    val context: Context,
    val db: UyduDb
) {
    val player = PlayerController(context)

    /** Tek kablo TV sunucusu (LAN uzerinden TV'ye kanal/yayin servisi). */
    val tvServer = LocalTvServer(context, db)

    /** GenLP ozel protokol sunucusu (TCP 9090, TV istemcisi icin). */
    val genLpServer = GenLpServer(context, db)

    var satellites by mutableStateOf<List<Satellite>>(emptyList())
    var transponders by mutableStateOf<List<Transponder>>(emptyList())
    var channels by mutableStateOf<List<Channel>>(emptyList())
    var currentChannel by mutableStateOf<Channel?>(null)
    var hasRealMedia by mutableStateOf(false)

    /** PIN sorulmasi gereken bekleyen kanal (varsa diyalog gosterilir). */
    var pendingChannel by mutableStateOf<Channel?>(null)

    /** Bu oturumda PIN'i dogrulanmis kanallar. */
    var unlockedIds by mutableStateOf<Set<Long>>(emptySet())

    /** USB taramasi/oynatmasi icin acik akis (Scanner ekranindan atanir). */
    var usbStream: UsbTsStream? = null

    fun hasPin(): Boolean = db.getSetting(SettingsKeys.PIN).isNotBlank()

    fun refresh() {
        satellites = db.satellites()
        transponders = satellites.flatMap { db.transponders(it.id) }
        channels = db.channels()
        val lastId = db.getSetting(SettingsKeys.LAST_CHANNEL).toLongOrNull()
        val current = currentChannel
        currentChannel = when {
            current != null -> channels.firstOrNull { it.id == current.id } ?: channels.firstOrNull()
            lastId != null -> channels.firstOrNull { it.id == lastId } ?: channels.firstOrNull()
            else -> channels.firstOrNull()
        }
        // oynatma durumunu guncelle (metadatayi tazeleyip gerekiyorsa yeniden baslatma)
        val ch = currentChannel
        if (ch != null && ch.id == current?.id) {
            // ayni kanal: sadece guncelle, akisi kesme
        } else if (ch != null) {
            applyChannel(ch)
        }
    }

    fun transponderOf(channel: Channel): Transponder? =
        transponders.firstOrNull { it.id == channel.transponderId }

    fun satelliteOf(channel: Channel): Satellite? =
        satellites.firstOrNull { it.id == channel.satelliteId }

    private fun applyChannel(channel: Channel) {
        currentChannel = channel
        db.setSetting(SettingsKeys.LAST_CHANNEL, channel.id.toString())
        player.playChannel(channel)
        hasRealMedia = player.hasRealMedia
    }

    /** Kanal secimi; kilitliyse PIN diyalo gu icin bekletir. Diger durumda oynatir. */
    fun selectChannel(channel: Channel) {
        if (channel.locked && hasPin() && channel.id !in unlockedIds) {
            pendingChannel = channel
            return
        }
        applyChannel(channel)
    }

    fun unlockAndPlay(pinEntered: String): Boolean {
        val ch = pendingChannel ?: return false
        if (pinEntered == db.getSetting(SettingsKeys.PIN)) {
            unlockedIds = unlockedIds + ch.id
            pendingChannel = null
            applyChannel(ch)
            return true
        }
        return false
    }

    fun cancelPin() {
        pendingChannel = null
    }

    fun selectByNumber(number: Int) {
        val ch = channels.firstOrNull { it.number == number } ?: return
        selectChannel(ch)
    }

    fun channelUp() {
        val ordered = channels
        if (ordered.isEmpty()) return
        val idx = ordered.indexOfFirst { it.id == currentChannel?.id }
        val next = ordered[(idx + 1).mod(ordered.size)]
        selectChannel(next)
    }

    fun channelDown() {
        val ordered = channels
        if (ordered.isEmpty()) return
        val idx = ordered.indexOfFirst { it.id == currentChannel?.id }
        val prev = if (idx <= 0) ordered.last() else ordered[idx - 1]
        selectChannel(prev)
    }

    fun toggleFavorite(channel: Channel) {
        val updated = channel.copy(favorite = !channel.favorite)
        db.updateChannel(updated)
        refresh()
    }

    fun toggleLocked(channel: Channel) {
        val updated = channel.copy(locked = !channel.locked)
        db.updateChannel(updated)
        refresh()
    }

    fun deleteChannel(channel: Channel) {
        db.deleteChannel(channel.id)
        refresh()
    }

    fun playUsbNow() {
        val stream = usbStream ?: return
        player.playUsbStream(stream)
        hasRealMedia = player.hasRealMedia
    }

    fun release() {
        tvServer.stop()
        genLpServer.stop()
        player.release()
    }
}
