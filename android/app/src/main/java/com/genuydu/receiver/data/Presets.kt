package com.genuydu.receiver.data

/**
 * Hazir uydu / transponder on bilgi bankasi.
 *
 * Frekanslar yayinlandigi gundeki kamuya acik listelerden alindi; uydular
 * zaman zaman frekans degistirir. Yanlis/olu bir deger gorurseniz Frekanslar
 * ekranindan duzenleyin ya da gercek tarama (SAT>IP/USB) ile kanal listesini
 * guncelleyin. Hatirlatma: hicbir sey internete cikmadan calisir; bu liste
 * APK'nin icine gomuludur.
 *
 * Turksat 42E ornekleri (2025-2026 listelerinden):
 *  - TRT paketi: 11794 V 30000 3/4 (TRT 1 HD, TRT Spor HD, TRT Belgesel...)
 *  - TRT 4K:    11767 V 15000 3/4
 *  - Eski TRT SD paketi (yedek): 11958 V 27500 5/6
 *  - Sema/otomatik arama: 12380 V 27500 3/4
 *  - ATV HD 12207 H, Star TV HD 12015 H, Kanal D HD 12245 H,
 *    Show TV HD 12303 V, CNN Turk 12034 V, Beyaz TV 11996 V,
 *    NOW HD 11886 V, Halk TV HD 11225 V, Sozcu TV 12111 V
 */
object Presets {

    data class PresetTransponder(
        val freqMhz: Int,
        val polarization: Polarization,
        val symbolRate: Int,
        val fec: Fec,
        val name: String,
        /** Sanal taramada uretilecek ornek kanal adlari */
        val virtualChannels: List<String> = emptyList()
    )

    data class PresetSatellite(
        val name: String,
        val position: String,
        val transponders: List<PresetTransponder>
    )

    val TURKSAT_42E = PresetSatellite(
        name = "Türksat 4A/5B/6A",
        position = "42E",
        transponders = listOf(
            PresetTransponder(
                11794, Polarization.V, 30000, Fec.FEC_3_4, "TRT HD Paketi",
                listOf("TRT 1 HD", "TRT Spor HD", "TRT Belgesel HD", "TRT Çocuk HD", "TRT Genç", "TRT Diyanet Çocuk")
            ),
            PresetTransponder(
                11767, Polarization.V, 15000, Fec.FEC_3_4, "TRT 4K",
                listOf("TRT 4K")
            ),
            PresetTransponder(
                11958, Polarization.V, 27500, Fec.FEC_5_6, "TRT SD Paketi (yedek)",
                listOf("TRT 1", "TRT Haber", "TRT Türk", "TRT Çocuk", "TRT Belgesel", "TRT 2", "TRT Müzik", "TRT Spor Yıldız")
            ),
            PresetTransponder(
                12380, Polarization.V, 27500, Fec.FEC_3_4, "Otomatik Arama / Şebeke",
                listOf()
            ),
            PresetTransponder(
                12207, Polarization.H, 27500, Fec.FEC_3_4, "ATV",
                listOf("ATV HD")
            ),
            PresetTransponder(
                12015, Polarization.H, 27500, Fec.FEC_3_4, "Star TV",
                listOf("Star TV HD", "TLC HD")
            ),
            PresetTransponder(
                12245, Polarization.H, 27500, Fec.FEC_5_6, "Kanal D",
                listOf("Kanal D HD", "CNBC-e HD")
            ),
            PresetTransponder(
                12303, Polarization.V, 27500, Fec.FEC_3_4, "Show TV",
                listOf("Show TV HD", "Habertürk HD")
            ),
            PresetTransponder(
                12034, Polarization.V, 27500, Fec.FEC_3_4, "Haber Paketleri",
                listOf("CNN TÜRK HD", "Haber Global HD")
            ),
            PresetTransponder(
                11996, Polarization.V, 27500, Fec.FEC_3_4, "Beyaz TV",
                listOf("Beyaz TV HD")
            ),
            PresetTransponder(
                11886, Polarization.V, 10833, Fec.FEC_2_3, "NOW",
                listOf("NOW HD")
            ),
            PresetTransponder(
                11225, Polarization.V, 30000, Fec.FEC_3_4, "Halk TV (Türksat 5B)",
                listOf("Halk TV HD")
            ),
            PresetTransponder(
                12111, Polarization.V, 27500, Fec.FEC_3_4, "Sözcü TV (Türksat 6A)",
                listOf("Sözcü TV HD")
            ),
            PresetTransponder(
                12423, Polarization.H, 30000, Fec.FEC_3_4, "Meltem TV",
                listOf("Meltem TV")
            )
        )
    )

    val EUTELSAT_7E = PresetSatellite(
        name = "Eutelsat 7B/7C",
        position = "7E",
        transponders = listOf(
            PresetTransponder(11262, Polarization.H, 27500, Fec.FEC_5_6, "Örnek TP"),
            PresetTransponder(11304, Polarization.H, 29700, Fec.FEC_2_3, "Örnek TP")
        )
    )

    val HOTBIRD_13E = PresetSatellite(
        name = "Hotbird 13F/13G",
        position = "13E",
        transponders = listOf(
            PresetTransponder(10719, Polarization.V, 27500, Fec.FEC_3_4, "Örnek TP"),
            PresetTransponder(10775, Polarization.H, 29900, Fec.FEC_3_4, "Örnek TP")
        )
    )

    val ASTRA_19E = PresetSatellite(
        name = "Astra 1KR/1L",
        position = "19.2E",
        transponders = listOf(
            PresetTransponder(11568, Polarization.V, 22000, Fec.FEC_5_6, "Örnek TP"),
            PresetTransponder(11817, Polarization.V, 29900, Fec.FEC_3_4, "Örnek TP")
        )
    )

    val AZERSPACE_46E = PresetSatellite(
        name = "AzerSpace-1 / Africasat",
        position = "46E",
        transponders = listOf(
            PresetTransponder(11001, Polarization.V, 15000, Fec.FEC_3_4, "Örnek TP"),
            PresetTransponder(11095, Polarization.H, 30000, Fec.FEC_5_6, "Örnek TP")
        )
    )

    val all: List<PresetSatellite> =
        listOf(TURKSAT_42E, EUTELSAT_7E, HOTBIRD_13E, ASTRA_19E, AZERSPACE_46E)

    /** Sanal tarama icin: transponder'a ait ornek kanal adlari. */
    fun virtualChannelsFor(tp: Transponder): List<String> {
        for (sat in all) {
            for (preset in sat.transponders) {
                if (preset.freqMhz == tp.freqMhz &&
                    preset.polarization == tp.polarization &&
                    preset.symbolRate == tp.symbolRate
                ) {
                    return preset.virtualChannels
                }
            }
        }
        return emptyList()
    }
}
