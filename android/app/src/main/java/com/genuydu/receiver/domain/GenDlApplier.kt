package com.genuydu.receiver.domain

import com.genuydu.receiver.data.Channel
import com.genuydu.receiver.data.Fec
import com.genuydu.receiver.data.Polarization
import com.genuydu.receiver.data.Satellite
import com.genuydu.receiver.data.SettingsKeys
import com.genuydu.receiver.data.SourceType
import com.genuydu.receiver.data.Transponder
import com.genuydu.receiver.data.UyduDb

/**
 * GenDL scriptini veritabanina uygular (tekrar calistirmada tekrar olusturmaz).
 */
object GenDlApplier {

    data class ApplyResult(
        val satellitesAdded: Int = 0,
        val transpondersAdded: Int = 0,
        val channelsAdded: Int = 0,
        val satipHost: String = ""
    )

    fun apply(db: UyduDb, script: GenDlParser.GenDlScript): ApplyResult {
        var satsAdded = 0
        var tpsAdded = 0
        var chansAdded = 0

        for (gdlSat in script.satellites) {
            val existingSat = db.satellites()
                .firstOrNull { it.name.equals(gdlSat.name, ignoreCase = true) }
            val satId = if (existingSat != null) {
                existingSat.id
            } else {
                satsAdded++
                db.insertSatellite(
                    Satellite(
                        name = gdlSat.name,
                        position = gdlSat.position,
                        diseqc = gdlSat.diseqc
                    )
                )
            }
            for (gdlTp in gdlTpList(gdlSat)) {
                val pol = Polarization.fromCode(gdlTp.pol)
                val existingTp = db.transponders(satId).firstOrNull {
                    it.freqMhz == gdlTp.freqMhz &&
                        it.polarization == pol &&
                        it.symbolRate == gdlTp.sr
                }
                val tpId = if (existingTp != null) {
                    existingTp.id
                } else {
                    tpsAdded++
                    db.insertTransponder(
                        Transponder(
                            satelliteId = satId,
                            freqMhz = gdlTp.freqMhz,
                            polarization = pol,
                            symbolRate = gdlTp.sr,
                            fec = Fec.fromLabel(gdlTp.fecLabel),
                            name = gdlTp.name
                        )
                    )
                }
                for (gdlCh in gdlTp.channels) {
                    val exists = db.channels(includeHidden = true).any {
                        it.transponderId == tpId && it.name.equals(gdlCh.name, ignoreCase = true)
                    }
                    if (!exists) {
                        chansAdded++
                        db.insertChannel(
                            Channel(
                                number = db.maxChannelNumber() + 1,
                                name = gdlCh.name,
                                satelliteId = satId,
                                transponderId = tpId,
                                source = SourceType.VIRTUAL,
                                favorite = gdlCh.favorite
                            )
                        )
                    }
                }
            }
        }

        if (script.satipHost.isNotBlank()) {
            db.setSetting(SettingsKeys.SATIP_HOST, script.satipHost)
            db.setSetting(SettingsKeys.SATIP_PORT, script.satipPort.toString())
        }

        return ApplyResult(satsAdded, tpsAdded, chansAdded, script.satipHost)
    }

    private fun gdlTpList(sat: GenDlParser.GdlSatellite) = sat.transponders
}
