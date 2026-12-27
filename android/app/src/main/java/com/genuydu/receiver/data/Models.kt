package com.genuydu.receiver.data

/** Uydu alici veri modelleri. Tum veriler cihazda (SQLite) saklanir: internetsiz calisir. */

enum class Polarization(val label: String, val code: String) {
    H("Yatay (H)", "h"),
    V("Dikey (V)", "v");

    companion object {
        fun fromCode(code: String): Polarization =
            if (code.equals("v", ignoreCase = true) || code.equals("VERTICAL", ignoreCase = true)) V else H
    }
}

enum class Fec(val label: String, val satIpCode: String) {
    AUTO("Otomatik", "auto"),
    FEC_1_2("1/2", "12"),
    FEC_2_3("2/3", "23"),
    FEC_3_4("3/4", "34"),
    FEC_5_6("5/6", "56"),
    FEC_7_8("7/8", "78");

    companion object {
        fun fromLabel(label: String): Fec = entries.firstOrNull { it.label == label } ?: AUTO
    }
}

/** Kanalin goruntu/ses kaynagi. Tuner yokken VIRTUAL (sanal mod) kullanilir. */
enum class SourceType { VIRTUAL, SATIP, USB, TS_FILE, HTTP }

data class Satellite(
    val id: Long = 0,
    val name: String,
    /** Ornegin "42E", "19.2E" */
    val position: String,
    /** DiSEqC 1.0 baglantisi: 0=yok/tek LNB, 1..4 port numarasi */
    val diseqc: Int = 0
) {
    val displayName: String get() = "$name ($position)"
}

data class Transponder(
    val id: Long = 0,
    val satelliteId: Long,
    /** MHz cinsinden, ornegin 11794 */
    val freqMhz: Int,
    val polarization: Polarization,
    /** Sembol orani (ksym/s), ornegin 30000 */
    val symbolRate: Int,
    val fec: Fec = Fec.AUTO,
    val name: String = ""
) {
    val displayName: String
        get() = "$freqMhz ${polarization.name} $symbolRate" + if (name.isNotBlank()) " · $name" else ""
}

data class Channel(
    val id: Long = 0,
    /** Kumanda numarasi (1..999) */
    val number: Int,
    val name: String,
    val satelliteId: Long = 0,
    val transponderId: Long = 0,
    val serviceId: Int = -1,
    val pmtPid: Int = -1,
    val videoPid: Int = -1,
    val audioPid: Int = -1,
    val provider: String = "",
    val source: SourceType = SourceType.VIRTUAL,
    /** SAT>IP RTSP veya HTTP adresi (varsa) */
    val streamUrl: String? = null,
    /** TS dosya taramasinda kullanilan icerik adresi (content://) */
    val fileUri: String? = null,
    val favorite: Boolean = false,
    val locked: Boolean = false,
    val hidden: Boolean = false,
    val nowEvent: String = "",
    val nextEvent: String = ""
)

object SettingsKeys {
    const val PIN = "pin"
    const val SATIP_HOST = "satip_host"
    const val SATIP_PORT = "satip_port"
    const val LAST_CHANNEL = "last_channel_id"
}
