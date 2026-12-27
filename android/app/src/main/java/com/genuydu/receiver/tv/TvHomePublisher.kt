package com.genuydu.receiver.tv

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.tvprovider.media.tv.ChannelLogoUtils
import androidx.tvprovider.media.tv.TvContractCompat
import com.genuydu.receiver.data.Channel

/**
 * Android TV ana ekranina yayinlama (TvProvider, androidx.tvprovider).
 *
 * Eski TvInputService yolu yalnizca OEM'lere ve API 21-25'e ait oldugu icin
 * kullanilmaz; modern yol: TYPE_PREVIEW kanali + PreviewProgram kartlari.
 * Kartlara tiklaninca uygulama `genuydu://kanal/<no>` derin baglantisiyla
 * acilir ve o kanali oynatir. Yazma icin `WRITE_EPG_DATA` izni gerekir
 * (bildirimde tanimlidir, normal izin olarak otomatik verilir).
 *
 * Birinci kanal varsayilan kanal olur (ek onay gerekmeden ana ekranda
 * gorunur); sonrakilerde kullanici onayi (ACTION_REQUEST_CHANNEL_BROWSABLE)
 * istenir.
 */
object TvHomePublisher {

    private const val PREFS = "gen_tv_home"
    private const val KEY_CHANNEL_ID = "channel_id"
    private const val CHANNEL_NAME = "Gen Uydu"
    private const val SCHEME = "genuydu"
    private const val MAX_PROGRAMS = 24

    data class PublishResult(val ok: Boolean, val message: String, val channelId: Long = -1)

    fun storedChannelId(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_CHANNEL_ID, -1)

    fun publish(context: Context, channels: List<Channel>): PublishResult {
        return try {
            val resolver = context.contentResolver
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val builder = TvContractCompat.Channel.Builder()
                .setType(TvContractCompat.Channels.TYPE_PREVIEW)
                .setDisplayName(CHANNEL_NAME)
                .setDescription("Gen Uydu kisisel uydu alicinizin kanallari. Yayinlar ev agindaki yerel sunucudan gelir; internet gerekmez.")
                .setAppLinkIntentUri(Uri.parse("$SCHEME://canli"))
                .setInternalProviderId("gen-uydu-main")

            val existingId = storedChannelId(context)
            var channelId = -1L
            if (existingId > 0) {
                val updated = resolver.update(
                    TvContractCompat.buildChannelUri(existingId),
                    builder.build().toContentValues(), null, null
                )
                if (updated > 0) channelId = existingId
            }
            if (channelId < 0) {
                val uri = resolver.insert(
                    TvContractCompat.Channels.CONTENT_URI,
                    builder.build().toContentValues()
                ) ?: return PublishResult(false, "Ana ekran kanali olusturulamadi.")
                channelId = ContentUris.parseId(uri)
                prefs.edit().putLong(KEY_CHANNEL_ID, channelId).apply()
            }

            runCatching { ChannelLogoUtils.storeChannelLogo(context, channelId, makeLogo()) }

            // Eski program kartlarini temizle (kanal guncel kalsin).
            runCatching {
                resolver.delete(
                    TvContractCompat.PreviewPrograms.CONTENT_URI,
                    TvContractCompat.PreviewPrograms.COLUMN_CHANNEL_ID + "=?",
                    arrayOf(channelId.toString())
                )
            }

            val selected = (channels.filter { it.favorite } + channels)
                .distinctBy { it.id }
                .take(MAX_PROGRAMS)
            var added = 0
            for (ch in selected) {
                val pb = TvContractCompat.PreviewProgram.Builder()
                    .setChannelId(channelId)
                    .setType(TvContractCompat.PreviewPrograms.TYPE_CLIP)
                    .setTitle(ch.name)
                    .setDescription(
                        listOfNotNull(
                            ch.provider.ifBlank { null },
                            "Kanal ${ch.number}"
                        ).joinToString(" · ")
                    )
                    .setIntentUri(Uri.parse("$SCHEME://kanal/${ch.number}"))
                    .setInternalProviderId("ch:${ch.id}")
                val uri = resolver.insert(
                    TvContractCompat.PreviewPrograms.CONTENT_URI,
                    pb.build().toContentValues()
                )
                if (uri != null) added++
            }

            PublishResult(
                true,
                "Ana ekrana yayinlandi: \"$CHANNEL_NAME\" kanali, $added program karti. " +
                    "TV ana ekraninda gorunmeli; gorunmezse kanallar bolumunden bu kanali ekleyin.",
                channelId
            )
        } catch (e: SecurityException) {
            PublishResult(false, "Yayinlama izni yok (WRITE_EPG_DATA): ${e.message}")
        } catch (e: Exception) {
            PublishResult(false, "Yayinlama hatasi: ${e.message}")
        }
    }

    /** Kanali ana ekrana eklemek icin kullanici onay penceresi intent'i. */
    fun browsableIntent(context: Context, channelId: Long): Intent? = runCatching {
        TvContractCompat.requestChannelBrowsable(context, channelId)
    }.getOrNull()

    /** 80x80 opak kanal logosu: koyu mavi zemin, beyaz halka, "GU" yazi. */
    fun makeLogo(): Bitmap {
        val bmp = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.parseColor("#123B7A"))
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawCircle(40f, 40f, 34f, ring)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 26f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("GU", 40f, 49f, text)
        return bmp
    }
}
