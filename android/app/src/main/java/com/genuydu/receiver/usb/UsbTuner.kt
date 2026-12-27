package com.genuydu.receiver.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * USB DVB-S2 tuner yonetimi (Android USB Host API).
 *
 * Onemli sinirlar (durustluk ilkesi):
 *  - Her USB tuner Android'de calismaz; cogu uretici Linux surucusu ister.
 *    TS akisini bulk-transfer ile veren tunerler (bazi MiniSat/USB DVB-S2
 *    cihazlar) bu sinifla okunabilir. "Stream modu" (cihaz TS'i kendi uretir)
 *    varsayilir; frekans ayar komutlari cihaza gore degisir (bunu gizlemiyoruz).
 *  - Bu yuzden gercek kullanicilar icin oncelikli yol SAT>IP'dir (standart),
 *    USB yolu desteklenen cihazlarda bonus ozelliktir.
 */
object UsbTunerManager {

    const val ACTION_USB_PERMISSION = "com.genuydu.receiver.USB_PERMISSION"
    private const val TAG = "UsbTuner"

    fun usbManager(context: Context): UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    /** Bulk IN ucu olan cihazlari aday tuner sayar. */
    fun listCandidateDevices(context: Context): List<UsbDevice> {
        val mgr = usbManager(context)
        return mgr.deviceList.values.filter { dev ->
            (0 until dev.interfaceCount).any { ifaceIdx ->
                val iface = dev.getInterface(ifaceIdx)
                (0 until iface.endpointCount).any { epIdx ->
                    val ep = iface.getEndpoint(epIdx)
                    ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                        ep.direction == UsbConstants.USB_DIR_IN
                }
            }
        }
    }

    fun bulkInEndpoint(device: UsbDevice): Pair<Int, UsbEndpoint>? {
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            for (j in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(j)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                    ep.direction == UsbConstants.USB_DIR_IN
                ) {
                    return i to ep
                }
            }
        }
        return null
    }

    fun hasPermission(context: Context, device: UsbDevice): Boolean =
        usbManager(context).hasPermission(device)

    /** Izin ister; sonuc [callback] ile bildirilir. */
    fun requestPermission(
        context: Context,
        device: UsbDevice,
        callback: (granted: Boolean) -> Unit
    ) {
        if (hasPermission(context, device)) {
            callback(true)
            return
        }
        val mgr = usbManager(context)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else 0
        val pi = PendingIntent.getBroadcast(
            context, 0,
            Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
            flags
        )
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                runCatching { context.unregisterReceiver(this) }
                callback(granted)
            }
        }
        val filter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        mgr.requestPermission(device, pi)
    }

    fun describe(device: UsbDevice): String {
        val vid = String.format("%04X", device.vendorId)
        val pid = String.format("%04X", device.productId)
        val name = device.productName ?: "USB cihaz"
        return "$name · VID:$vid PID:$pid"
    }
}

/**
 * Acik bir USB tuner baglantisi uzerinden TS baytlarini kuyruga (canli
 * oynatma) ve istege bagli yakalama arabelligine (tarama) akar.
 */
class UsbTsStream(private val context: Context, val device: UsbDevice) {

    val queue = LinkedBlockingQueue<ByteArray>()
    val finished = AtomicBoolean(false)

    @Volatile
    var capturing: Boolean = false

    private val captureBuffer = ByteArrayOutputStream()
    private var connection: UsbDeviceConnection? = null
    private var thread: Thread? = null
    private var claimedInterfaceIndex: Int = -1

    /** Kuyruktaki baytlar ExoPlayer'in QueueDataSource'una beslenir. */
    fun start() {
        if (thread != null) return
        finished.set(false)
        thread = Thread {
            var conn: UsbDeviceConnection? = null
            try {
                val found = UsbTunerManager.bulkInEndpoint(device) ?: return@Thread
                val (ifaceIdx, endpoint) = found
                val mgr = UsbTunerManager.usbManager(context)
                conn = mgr.openDevice(device) ?: return@Thread
                connection = conn
                val iface = device.getInterface(ifaceIdx)
                claimedInterfaceIndex = ifaceIdx
                if (!conn.claimInterface(iface, true)) return@Thread
                val buf = ByteArray(188 * 14)
                while (!finished.get()) {
                    val n = conn.bulkTransfer(endpoint, buf, buf.size, 400)
                    if (n > 0) {
                        val chunk = buf.copyOfRange(0, n)
                        queue.offer(chunk)
                        if (capturing) {
                            synchronized(captureBuffer) { captureBuffer.write(chunk) }
                        }
                    }
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                android.util.Log.w("UsbTsStream", "okuma bitti: ${e.message}")
            } finally {
                runCatching { conn?.releaseInterface(device.getInterface(claimedInterfaceIndex)) }
                runCatching { conn?.close() }
                connection = null
                try {
                    thread = null
                } catch (e: Exception) {
                    // yoksay
                }
                finished.set(true)
            }
        }.apply { isDaemon = true; name = "usb-ts" }
        thread?.start()
    }

    fun stop() {
        finished.set(true)
        thread?.interrupt()
        thread = null
    }

    fun beginCapture() {
        synchronized(captureBuffer) { captureBuffer.reset() }
        capturing = true
    }

    fun endCapture(): ByteArray {
        capturing = false
        synchronized(captureBuffer) { return captureBuffer.toByteArray() }
    }
}

/** ExoPlayer icin canli kuyruk tabanli DataSource (USB TS akisi). */
class QueueDataSource(
    private val queue: LinkedBlockingQueue<ByteArray>,
    private val finished: AtomicBoolean
) : BaseDataSource(false) {

    private var leftover: ByteArray = ByteArray(0)
    private var leftoverPos = 0
    private var closed = false

    override fun openInternal(dataSpec: DataSpec): Long {
        closed = false
        return C.LENGTH_UNSET.toLong()
    }

    override fun readInternal(buffer: ByteArray, offset: Int, length: Int): Int {
        if (closed) return -1
        while (leftoverPos >= leftover.size) {
            val chunk = queue.poll(400, TimeUnit.MILLISECONDS)
            if (chunk == null) {
                if (finished.get() && queue.isEmpty()) return -1
                continue
            }
            leftover = chunk
            leftoverPos = 0
        }
        val available = leftover.size - leftoverPos
        val toCopy = minOf(length, available)
        System.arraycopy(leftover, leftoverPos, buffer, offset, toCopy)
        leftoverPos += toCopy
        return toCopy
    }

    override fun closeInternal() {
        closed = true
    }
}
