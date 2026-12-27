package com.genuydu.receiver.domain

/**
 * GenDL — Gen Uydu Tanimlama Dili ayrıştırıcısı.
 *
 * Uyduları, frekansları ve kanalları düz yazı script ile tanımlama dili.
 * Örnek (samples/ornek.genuz):
 *
 *   # yorum satiri
 *   uydu "Turksat 42E" konum 42E diseqc 1 {
 *     transponder 11794 V 30000 FEC 3/4 "TRT HD Paketi" {
 *       kanal "TRT 1 HD"
 *       kanal "TRT Spor HD" favori
 *     }
 *   }
 *   kaynak satip 192.168.1.50 554
 *
 * Python aynasi: tools/gendl.py — betim: docs/GENUZ-ALTYAPI.md
 */
object GenDlParser {

    data class GdlChannel(val name: String, val favorite: Boolean = false)

    class GdlTransponder(
        val freqMhz: Int,
        val pol: String, // "V" veya "H"
        val sr: Int,
        val fecLabel: String, // "3/4", "5/6", "AUTO" ...
        val name: String
    ) {
        val channels = mutableListOf<GdlChannel>()
    }

    class GdlSatellite(
        val name: String,
        val position: String,
        val diseqc: Int = 0
    ) {
        val transponders = mutableListOf<GdlTransponder>()
    }

    class GenDlScript {
        val satellites = mutableListOf<GdlSatellite>()
        var satipHost: String = ""
            internal set
        var satipPort: Int = 554
            internal set
    }

    class GenDlException(val lineNo: Int, message: String) :
        Exception("satir $lineNo: $message")

    private const val STR = "\"((?:[^\"\\\\]|\\\\.)*)\""

    private val reUydu = Regex("""uydu\s+$STR\s+konum\s+(\S+)(?:\s+diseqc\s+(\d+))?\s*(.*)""")
    private val reTransponder =
        Regex("""transponder\s+(\d+)\s+([VH])\s+(\d+)(?:\s+FEC\s+(\S+))?(?:\s+$STR)?\s*(.*)""")
    private val reKanal = Regex("""kanal\s+$STR\s*(favori)?""")
    private val reKaynak = Regex("""kaynak\s+satip\s+(\S+)(?:\s+(\d+))?\s*(.*)""")

    private fun unquote(s: String): String =
        s.replace("\\\"", "\"").replace("\\\\", "\\")

    fun parse(text: String): GenDlScript {
        val script = GenDlScript()
        var currentSat: GdlSatellite? = null
        var currentTp: GdlTransponder? = null
        val lines = text.lines()
        lines.forEachIndexed { idx, raw ->
            val lineNo = idx + 1
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed

            if (line == "}") {
                when {
                    currentTp != null -> currentTp = null
                    currentSat != null -> currentSat = null
                    else -> throw GenDlException(lineNo, "beklenmeyen '}'")
                }
                return@forEachIndexed
            }

            when {
                line.startsWith("uydu ") -> {
                    val m = reUydu.matchEntire(line)
                        ?: throw GenDlException(lineNo, "bicim: uydu \"Ad\" konum 42E [diseqc 1] {")
                    val sat = GdlSatellite(
                        name = unquote(m.groupValues[1]),
                        position = m.groupValues[2],
                        diseqc = m.groupValues[3].toIntOrNull() ?: 0
                    )
                    script.satellites += sat
                    currentSat = sat
                    currentTp = null
                }
                line.startsWith("transponder ") -> {
                    val sat = currentSat
                        ?: throw GenDlException(lineNo, "transponder uydu blogu icinde olmali")
                    val m = reTransponder.matchEntire(line)
                        ?: throw GenDlException(lineNo, "bicim: transponder 11794 V 30000 FEC 3/4 \"Ad\"")
                    val fec = m.groupValues[4].ifEmpty { "AUTO" }
                    if (fec != "AUTO" && !Regex("""\d+/\d+""").matches(fec)) {
                        throw GenDlException(lineNo, "gecersiz FEC: $fec (orn. 3/4 veya AUTO)")
                    }
                    val tp = GdlTransponder(
                        freqMhz = m.groupValues[1].toInt(),
                        pol = m.groupValues[2],
                        sr = m.groupValues[3].toInt(),
                        fecLabel = fec,
                        name = unquote(m.groupValues[5])
                    )
                    sat.transponders += tp
                    currentTp = if (m.groupValues[6].trim() == "{") tp else null
                }
                line.startsWith("kanal ") -> {
                    val tp = currentTp
                        ?: throw GenDlException(lineNo, "kanal transponder blogu icinde olmali")
                    val m = reKanal.matchEntire(line)
                        ?: throw GenDlException(lineNo, "bicim: kanal \"Ad\" [favori]")
                    tp.channels += GdlChannel(
                        name = unquote(m.groupValues[1]),
                        favorite = m.groupValues[2] == "favori"
                    )
                }
                line.startsWith("kaynak satip") -> {
                    val m = reKaynak.matchEntire(line)
                        ?: throw GenDlException(lineNo, "bicim: kaynak satip <ip> [port]")
                    script.satipHost = m.groupValues[1]
                    script.satipPort = m.groupValues[2].toIntOrNull() ?: 554
                }
                else -> throw GenDlException(lineNo, "bilinmeyen satir: ${line.take(40)}")
            }
        }
        if (currentSat != null) {
            throw GenDlException(lines.size, "kapatilmamis uydu blogu ('}' eksik)")
        }
        return script
    }
}
