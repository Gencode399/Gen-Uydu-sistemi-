package com.genuydu.receiver.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cihaz ici SQLite veritabani. Internet gerekmez; uydu, frekans ve kanal
 * listeleri burada kalici olarak saklanir (gercek uydu alicilarindaki gibi).
 */
class UyduDb(context: Context) : SQLiteOpenHelper(context.applicationContext, "gen_uydu.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE satellites(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                position TEXT NOT NULL,
                diseqc INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL(
            """CREATE TABLE transponders(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                satellite_id INTEGER NOT NULL,
                freq_mhz INTEGER NOT NULL,
                polarization TEXT NOT NULL,
                symbol_rate INTEGER NOT NULL,
                fec TEXT NOT NULL DEFAULT 'AUTO',
                name TEXT NOT NULL DEFAULT '')"""
        )
        db.execSQL(
            """CREATE TABLE channels(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                number INTEGER NOT NULL,
                name TEXT NOT NULL,
                satellite_id INTEGER NOT NULL DEFAULT 0,
                transponder_id INTEGER NOT NULL DEFAULT 0,
                service_id INTEGER NOT NULL DEFAULT -1,
                pmt_pid INTEGER NOT NULL DEFAULT -1,
                video_pid INTEGER NOT NULL DEFAULT -1,
                audio_pid INTEGER NOT NULL DEFAULT -1,
                provider TEXT NOT NULL DEFAULT '',
                source TEXT NOT NULL DEFAULT 'VIRTUAL',
                stream_url TEXT,
                file_uri TEXT,
                favorite INTEGER NOT NULL DEFAULT 0,
                locked INTEGER NOT NULL DEFAULT 0,
                hidden INTEGER NOT NULL DEFAULT 0,
                now_event TEXT NOT NULL DEFAULT '',
                next_event TEXT NOT NULL DEFAULT '')"""
        )
        db.execSQL(
            """CREATE TABLE settings(
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL)"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 ilk surumdur; ileride tablo degisirse burada migration yapilir.
    }

    // ------------------------------------------------------------------ uydular
    fun satellites(): List<Satellite> {
        val out = mutableListOf<Satellite>()
        readableDatabase.query("satellites", null, null, null, null, null, "name ASC").use { c ->
            while (c.moveToNext()) {
                out += Satellite(
                    id = c.getLong(0), name = c.getString(1),
                    position = c.getString(2), diseqc = c.getInt(3)
                )
            }
        }
        return out
    }

    fun insertSatellite(s: Satellite): Long =
        writableDatabase.insert("satellites", null, ContentValues().apply {
            put("name", s.name); put("position", s.position); put("diseqc", s.diseqc)
        })

    fun deleteSatellite(id: Long) {
        writableDatabase.delete("transponders", "satellite_id=?", arrayOf(id.toString()))
        writableDatabase.delete("satellites", "id=?", arrayOf(id.toString()))
    }

    // ------------------------------------------------------------------ transponderlar
    fun transponders(satelliteId: Long): List<Transponder> {
        val out = mutableListOf<Transponder>()
        readableDatabase.query(
            "transponders", null, "satellite_id=?", arrayOf(satelliteId.toString()),
            null, null, "freq_mhz ASC"
        ).use { c ->
            while (c.moveToNext()) out += c.toTransponder()
        }
        return out
    }

    fun transponderById(id: Long): Transponder? {
        readableDatabase.query(
            "transponders", null, "id=?", arrayOf(id.toString()), null, null, null
        ).use { c ->
            if (c.moveToFirst()) return c.toTransponder()
        }
        return null
    }

    fun insertTransponder(t: Transponder): Long =
        writableDatabase.insert("transponders", null, t.toValues())

    fun updateTransponder(t: Transponder) {
        writableDatabase.update(
            "transponders", t.toValues(), "id=?", arrayOf(t.id.toString())
        )
    }

    fun deleteTransponder(id: Long) {
        writableDatabase.delete("transponders", "id=?", arrayOf(id.toString()))
    }

    private fun Transponder.toValues() = ContentValues().apply {
        put("satellite_id", satelliteId)
        put("freq_mhz", freqMhz)
        put("polarization", polarization.name)
        put("symbol_rate", symbolRate)
        put("fec", fec.name)
        put("name", name)
    }

    private fun android.database.Cursor.toTransponder() = Transponder(
        id = getLong(0),
        satelliteId = getLong(1),
        freqMhz = getInt(2),
        polarization = Polarization.fromCode(getString(3)),
        symbolRate = getInt(4),
        fec = runCatching { Fec.valueOf(getString(5)) }.getOrDefault(Fec.AUTO),
        name = getString(6) ?: ""
    )

    // ------------------------------------------------------------------ kanallar
    fun channels(includeHidden: Boolean = false): List<Channel> {
        val out = mutableListOf<Channel>()
        val selection = if (includeHidden) null else "hidden=0"
        readableDatabase.query("channels", null, selection, null, null, null, "number ASC").use { c ->
            while (c.moveToNext()) out += c.toChannel()
        }
        return out
    }

    fun channelById(id: Long): Channel? {
        readableDatabase.query(
            "channels", null, "id=?", arrayOf(id.toString()), null, null, null
        ).use { c ->
            if (c.moveToFirst()) return c.toChannel()
        }
        return null
    }

    fun maxChannelNumber(): Int {
        readableDatabase.rawQuery("SELECT COALESCE(MAX(number),0) FROM channels", null).use { c ->
            if (c.moveToFirst()) return c.getInt(0)
        }
        return 0
    }

    fun insertChannel(ch: Channel): Long =
        writableDatabase.insert("channels", null, ch.toValues())

    fun updateChannel(ch: Channel) {
        writableDatabase.update("channels", ch.toValues(), "id=?", arrayOf(ch.id.toString()))
    }

    fun deleteChannel(id: Long) {
        writableDatabase.delete("channels", "id=?", arrayOf(id.toString()))
    }

    /** Ayni uydu+transponder+serviste daha once bulunan kanali gunceller; yoksa yeni ekler. */
    fun upsertScannedChannel(ch: Channel): Long {
        readableDatabase.query(
            "channels", arrayOf("id", "number", "favorite", "locked"),
            "satellite_id=? AND transponder_id=? AND service_id=? AND service_id>0",
            arrayOf(ch.satelliteId.toString(), ch.transponderId.toString(), ch.serviceId.toString()),
            null, null, null
        ).use { c ->
            if (c.moveToFirst()) {
                val keepId = c.getLong(0)
                val keepNumber = c.getInt(1)
                val keepFav = c.getInt(2) == 1
                val keepLock = c.getInt(3) == 1
                updateChannel(ch.copy(id = keepId, number = keepNumber, favorite = keepFav, locked = keepLock))
                return keepId
            }
        }
        return insertChannel(ch)
    }

    private fun Channel.toValues() = ContentValues().apply {
        put("number", number)
        put("name", name)
        put("satellite_id", satelliteId)
        put("transponder_id", transponderId)
        put("service_id", serviceId)
        put("pmt_pid", pmtPid)
        put("video_pid", videoPid)
        put("audio_pid", audioPid)
        put("provider", provider)
        put("source", source.name)
        put("stream_url", streamUrl)
        put("file_uri", fileUri)
        put("favorite", if (favorite) 1 else 0)
        put("locked", if (locked) 1 else 0)
        put("hidden", if (hidden) 1 else 0)
        put("now_event", nowEvent)
        put("next_event", nextEvent)
    }

    private fun android.database.Cursor.toChannel() = Channel(
        id = getLong(0),
        number = getInt(1),
        name = getString(2),
        satelliteId = getLong(3),
        transponderId = getLong(4),
        serviceId = getInt(5),
        pmtPid = getInt(6),
        videoPid = getInt(7),
        audioPid = getInt(8),
        provider = getString(9) ?: "",
        source = runCatching { SourceType.valueOf(getString(10)) }.getOrDefault(SourceType.VIRTUAL),
        streamUrl = getString(11),
        fileUri = getString(12),
        favorite = getInt(13) == 1,
        locked = getInt(14) == 1,
        hidden = getInt(15) == 1,
        nowEvent = getString(16) ?: "",
        nextEvent = getString(17) ?: ""
    )

    // ------------------------------------------------------------------ ayarlar
    fun getSetting(key: String, default: String = ""): String {
        readableDatabase.query(
            "settings", arrayOf("value"), "key=?", arrayOf(key), null, null, null
        ).use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: default
        }
        return default
    }

    fun setSetting(key: String, value: String) {
        writableDatabase.insertWithOnConflict(
            "settings", null, ContentValues().apply {
                put("key", key); put("value", value)
            }, SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    // ------------------------------------------------------------------ hazir liste kurulumu
    /**
     * Ilk acilista hazir uydu/frekanslari ve sanal kanal listesini yukler.
     * needsReset=true donerse kullaniciya "hazir liste yuklendi" bilgisi verilebilir.
     */
    fun seedIfEmpty(): Boolean {
        if (satellites().isNotEmpty()) return false
        seedPresets()
        return true
    }

    /** Hazir listeyi var olanlarin uzerine (tekrarlamadan) ekler. */
    fun seedPresets() {
        val existingSatNames = satellites().map { it.name }.toSet()
        for (presetSat in Presets.all) {
            val satId = if (presetSat.name in existingSatNames) {
                satellites().first { it.name == presetSat.name }.id
            } else {
                insertSatellite(Satellite(name = presetSat.name, position = presetSat.position))
            }
            val existingTpKeys = transponders(satId)
                .map { Triple(it.freqMhz, it.polarization, it.symbolRate) }.toSet()
            for (pt in presetSat.transponders) {
                if (Triple(pt.freqMhz, pt.polarization, pt.symbolRate) !in existingTpKeys) {
                    insertTransponder(
                        Transponder(
                            satelliteId = satId, freqMhz = pt.freqMhz,
                            polarization = pt.polarization, symbolRate = pt.symbolRate,
                            fec = pt.fec, name = pt.name
                        )
                    )
                }
            }
        }
        // Ilk kurulumda TurkSat sanal kanallarini da ekle ki uygulama hemen acilsin.
        if (channels(includeHidden = true).isEmpty()) {
            var nextNumber = 1
            for (sat in satellites()) {
                for (tp in transponders(sat.id)) {
                    for (name in Presets.virtualChannelsFor(tp)) {
                        insertChannel(
                            Channel(
                                number = nextNumber++, name = name,
                                satelliteId = sat.id, transponderId = tp.id,
                                source = SourceType.VIRTUAL
                            )
                        )
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ yedek / geri yukleme
    fun exportJson(): String {
        val root = JSONObject()
        root.put("app", "GenUydu")
        root.put("version", 1)

        val sats = JSONArray()
        for (s in satellites()) {
            val o = JSONObject()
            o.put("id", s.id); o.put("name", s.name); o.put("position", s.position); o.put("diseqc", s.diseqc)
            val tps = JSONArray()
            for (t in transponders(s.id)) {
                val to = JSONObject()
                to.put("id", t.id); to.put("freq_mhz", t.freqMhz)
                to.put("polarization", t.polarization.name)
                to.put("symbol_rate", t.symbolRate); to.put("fec", t.fec.name); to.put("name", t.name)
                tps.put(to)
            }
            o.put("transponders", tps)
            sats.put(o)
        }
        root.put("satellites", sats)

        val chs = JSONArray()
        for (c in channels(includeHidden = true)) {
            val o = JSONObject()
            o.put("number", c.number); o.put("name", c.name)
            o.put("satellite_id", c.satelliteId); o.put("transponder_id", c.transponderId)
            o.put("service_id", c.serviceId)
            o.put("pmt_pid", c.pmtPid); o.put("video_pid", c.videoPid); o.put("audio_pid", c.audioPid)
            o.put("provider", c.provider); o.put("source", c.source.name)
            o.put("stream_url", c.streamUrl ?: JSONObject.NULL)
            o.put("file_uri", c.fileUri ?: JSONObject.NULL)
            o.put("favorite", c.favorite); o.put("locked", c.locked); o.put("hidden", c.hidden)
            chs.put(o)
        }
        root.put("channels", chs)
        return root.toString(2)
    }

    fun importJson(text: String): Int {
        val root = JSONObject(text)
        val sats = root.optJSONArray("satellites") ?: JSONArray()
        var count = 0
        val idMapSat = HashMap<Long, Long>()
        val idMapTp = HashMap<Long, Long>()
        for (i in 0 until sats.length()) {
            val so = sats.getJSONObject(i)
            val newSatId = insertSatellite(
                Satellite(
                    name = so.optString("name", "Uydu"),
                    position = so.optString("position", ""),
                    diseqc = so.optInt("diseqc", 0)
                )
            )
            idMapSat[so.optLong("id", -1)] = newSatId
            val tps = so.optJSONArray("transponders") ?: JSONArray()
            for (j in 0 until tps.length()) {
                val to = tps.getJSONObject(j)
                val newTpId = insertTransponder(
                    Transponder(
                        satelliteId = newSatId,
                        freqMhz = to.optInt("freq_mhz", 0),
                        polarization = Polarization.fromCode(to.optString("polarization", "V")),
                        symbolRate = to.optInt("symbol_rate", 27500),
                        fec = runCatching { Fec.valueOf(to.optString("fec", "AUTO")) }.getOrDefault(Fec.AUTO),
                        name = to.optString("name", "")
                    )
                )
                idMapTp[to.optLong("id", -1)] = newTpId
            }
        }
        val chs = root.optJSONArray("channels") ?: JSONArray()
        var nextNumber = maxChannelNumber() + 1
        for (i in 0 until chs.length()) {
            val co = chs.getJSONObject(i)
            val number = co.optInt("number", 0).takeIf { it > 0 } ?: nextNumber.also { nextNumber++ }
            insertChannel(
                Channel(
                    number = number,
                    name = co.optString("name", "Kanal"),
                    satelliteId = idMapSat[co.optLong("satellite_id", -1)] ?: 0,
                    transponderId = idMapTp[co.optLong("transponder_id", -1)] ?: 0,
                    serviceId = co.optInt("service_id", -1),
                    pmtPid = co.optInt("pmt_pid", -1),
                    videoPid = co.optInt("video_pid", -1),
                    audioPid = co.optInt("audio_pid", -1),
                    provider = co.optString("provider", ""),
                    source = runCatching { SourceType.valueOf(co.optString("source", "VIRTUAL")) }
                        .getOrDefault(SourceType.VIRTUAL),
                    streamUrl = co.optString("stream_url").ifBlank { null },
                    fileUri = co.optString("file_uri").ifBlank { null },
                    favorite = co.optBoolean("favorite", false),
                    locked = co.optBoolean("locked", false),
                    hidden = co.optBoolean("hidden", false)
                )
            )
            count++
        }
        return count
    }
}
