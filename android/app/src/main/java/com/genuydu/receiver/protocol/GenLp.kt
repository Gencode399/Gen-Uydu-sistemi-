package com.genuydu.receiver.protocol

/**
 * GenLP — Gen Yerel Protokolu (tablet <-> TV, LAN uzerinde, internetsiz).
 *
 * Bu sistem icin ozel tasarlanmis binary cerceve formati:
 *
 *  +--------+---------+--------+------------+----------------+---------+
 *  | "GU"   | versiyon| tip    | payloadLen | sira (seq)     | payload |
 *  | 2 bayt | 1 bayt  | 1 bayt | u32 BE     | u32 BE         | N bayt  |
 *  +--------+---------+--------+------------+----------------+---------+
 *  ... ardindan CRC16-CCITT (poly 0x1021, init 0xFFFF) 2 bayt BE
 *
 * Tipler: 1 HELLO, 2 HELLO_ACK, 3 CHANNEL_LIST_REQ, 4 CHANNEL_LIST (JSON),
 * 5 STREAM_OPEN, 6 STREAM_DATA, 7 STREAM_END, 8 ERROR, 9 PLAY_URL.
 *
 * Protokol betimi: docs/GENUZ-ALTYAPI.md — Python aynasi: tools/genlp.py
 */
object GenLp {

    const val VERSION = 1
    const val HEADER_LEN = 12
    private const val CRC_LEN = 2

    const val T_HELLO = 1
    const val T_HELLO_ACK = 2
    const val T_CHANNEL_LIST_REQ = 3
    const val T_CHANNEL_LIST = 4
    const val T_STREAM_OPEN = 5
    const val T_STREAM_DATA = 6
    const val T_STREAM_END = 7
    const val T_ERROR = 8
    const val T_PLAY_URL = 9

    class Frame(val msgType: Int, val seq: Int, val payload: ByteArray)

    class GenLpException(message: String) : Exception(message)

    fun crc16Ccitt(data: ByteArray, offset: Int = 0, length: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x1021) else (crc shl 1)
                crc = crc and 0xFFFF
            }
        }
        return crc
    }

    fun encode(msgType: Int, seq: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(HEADER_LEN + payload.size + CRC_LEN)
        out[0] = 'G'.code.toByte()
        out[1] = 'U'.code.toByte()
        out[2] = VERSION.toByte()
        out[3] = msgType.toByte()
        putU32(out, 4, payload.size)
        putU32(out, 8, seq)
        System.arraycopy(payload, 0, out, HEADER_LEN, payload.size)
        val crc = crc16Ccitt(out, 0, HEADER_LEN + payload.size)
        out[out.size - 2] = (crc shr 8).toByte()
        out[out.size - 1] = crc.toByte()
        return out
    }

    private fun putU32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v shr 24).toByte()
        b[off + 1] = (v shr 16).toByte()
        b[off + 2] = (v shr 8).toByte()
        b[off + 3] = v.toByte()
    }

    fun u32be(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)

    /** Akis halinde parcalanmis veriden cerceveler cikarir (TCP parcalanmasina dayanikli). */
    class Decoder {
        private var buf = ByteArray(8192)
        private var len = 0

        fun feed(data: ByteArray): List<Frame> {
            ensure(len + data.size)
            System.arraycopy(data, 0, buf, len, data.size)
            len += data.size
            val frames = mutableListOf<Frame>()
            while (true) {
                if (len < HEADER_LEN) break
                if (buf[0] != 'G'.code.toByte() || buf[1] != 'U'.code.toByte()) {
                    throw GenLpException("magic uyumsuz (GU bekleniyor)")
                }
                val ver = buf[2].toInt() and 0xFF
                if (ver != VERSION) throw GenLpException("surum uyumsuz: $ver")
                val msgType = buf[3].toInt() and 0xFF
                val plen = u32be(buf, 4)
                val seq = u32be(buf, 8)
                val total = HEADER_LEN + plen + CRC_LEN
                if (len < total) break
                val raw = buf.copyOfRange(0, total)
                consume(total)
                val gotCrc = ((raw[raw.size - 2].toInt() and 0xFF) shl 8) or
                    (raw[raw.size - 1].toInt() and 0xFF)
                val wantCrc = crc16Ccitt(raw, 0, raw.size - CRC_LEN)
                if (gotCrc != wantCrc) throw GenLpException("CRC hatasi (veri bozulmus)")
                frames += Frame(
                    msgType, seq,
                    raw.copyOfRange(HEADER_LEN, HEADER_LEN + plen)
                )
            }
            return frames
        }

        private fun ensure(capacity: Int) {
            if (capacity <= buf.size) return
            var newSize = buf.size
            while (newSize < capacity) newSize *= 2
            buf = buf.copyOf(newSize)
        }

        private fun consume(n: Int) {
            if (n >= len) {
                len = 0
                return
            }
            System.arraycopy(buf, n, buf, 0, len - n)
            len -= n
        }
    }
}
