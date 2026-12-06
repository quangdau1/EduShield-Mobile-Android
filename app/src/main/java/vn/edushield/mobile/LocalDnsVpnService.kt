package vn.edushield.mobile

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.Executors

class LocalDnsVpnService : VpnService() {

    companion object {
        const val ACTION_START = "vn.edushield.mobile.VPN_START"
        const val ACTION_STOP = "vn.edushield.mobile.VPN_STOP"
        private const val BLOCK_CHANNEL_ID = "edushield_web_block_channel"
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    @Volatile private var running = false
    private val workerExecutor = Executors.newCachedThreadPool()
    private lateinit var prefs: PrefsManager
    private var lastAlertDomain = ""
    private var lastAlertTime = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        createBlockChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopVpn()
            else -> startVpn()
        }
        return START_STICKY
    }

    private fun startVpn() {
        if (running && vpnInterface != null) return
        try {
            val builder = Builder()
                .setSession("EduShield Web Filter")
                .addAddress("10.111.222.1", 32)
                .addDnsServer("10.111.222.2")
                .addRoute("10.111.222.2", 32)
                .setBlocking(true)

            val bypassPkgs = listOf(
                packageName,
                "com.vnid", "com.VCB", "vn.com.techcombank.bb.app", "com.mbmobile",
                "com.vnpay.bidv", "com.vietinbank.ipay", "com.vnpay.Agribank3g",
                "com.vnpay.vpbankonline", "com.tpb.mb.gprsandroid", "mobile.acb.com.vn",
                "src.com.sacombank", "com.vib.myvib2", "com.vnpay.hdbank",
                "vn.shb.mbanking", "com.ocb.omni", "vn.com.msb.smartBanking",
                "vn.com.lpb.lienviet24h", "com.mservice.momotransfer",
                "vn.com.vng.zalopay", "com.bplus.vtpay", "com.bhxhapp", "com.etax.icanhan"
            )
            for (pkg in bypassPkgs) {
                try {
                    builder.addDisallowedApplication(pkg)
                } catch (_: Exception) {
                }
            }

            vpnInterface = builder.establish()
            if (vpnInterface == null) return
            running = true

            workerExecutor.execute { runPacketLoop() }
        } catch (_: Exception) {
            stopVpn()
        }
    }

    private fun stopVpn() {
        running = false
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        }
        vpnInterface = null
        stopSelf()
    }

    private fun runPacketLoop() {
        val pfd = vpnInterface ?: return
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val packet = ByteArray(32767)

        while (running) {
            val length = try {
                input.read(packet)
            } catch (_: Exception) {
                break
            }
            if (length <= 0) continue

            val copy = packet.copyOf(length)
            workerExecutor.execute {
                handleIpv4Packet(copy, output)
            }
        }
    }

    private fun handleIpv4Packet(ipPacket: ByteArray, output: FileOutputStream) {
        if (ipPacket.size < 28) return
        val version = (ipPacket[0].toInt() ushr 4) and 0xF
        if (version != 4) return

        val ihl = (ipPacket[0].toInt() and 0xF) * 4
        val protocol = ipPacket[9].toInt() and 0xFF
        if (ipPacket.size < ihl + 8) return

        val dstPort = ((ipPacket[ihl + 2].toInt() and 0xFF) shl 8) or (ipPacket[ihl + 3].toInt() and 0xFF)
        // Chặn cổng 853 (DNS-over-TLS) để ngăn lách bộ lọc DNS
        if (dstPort == 853) return

        if (protocol != 17 || dstPort != 53) return

        val srcIp = ipPacket.copyOfRange(12, 16)
        val dstIp = ipPacket.copyOfRange(16, 20)
        val srcPort = ((ipPacket[ihl].toInt() and 0xFF) shl 8) or (ipPacket[ihl + 1].toInt() and 0xFF)

        val dnsPayload = ipPacket.copyOfRange(ihl + 8, ipPacket.size)
        val queriedDomain = extractDnsDomain(dnsPayload)
        val policy = PolicyManager.computeEffectivePolicy(prefs)

        val allowed = !policy.isEnforcing ||
            (!policy.isScreenLocked && PolicyManager.isDomainAllowed(queriedDomain, policy.allowedDomains))

        val dnsResponse = if (allowed) {
            forwardDnsToUpstream(dnsPayload)
        } else {
            notifyBlockedWebsite(queriedDomain)
            buildNxDomainResponse(dnsPayload)
        } ?: return

        val responsePacket = buildIpv4UdpPacket(dstIp, srcIp, dstPort, srcPort, dnsResponse)
        synchronized(output) {
            try {
                output.write(responsePacket)
            } catch (_: Exception) {
            }
        }
    }

    private fun extractDnsDomain(dns: ByteArray): String {
        if (dns.size < 13) return ""
        val sb = StringBuilder()
        var idx = 12
        while (idx < dns.size) {
            val len = dns[idx].toInt() and 0xFF
            if (len == 0) break
            if (idx + 1 + len > dns.size) break
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(dns, idx + 1, len, Charsets.UTF_8))
            idx += 1 + len
        }
        return sb.toString().lowercase()
    }

    private fun forwardDnsToUpstream(query: ByteArray): ByteArray? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            protect(socket)
            socket.soTimeout = 3000
            val upstream = InetAddress.getByName("8.8.8.8")
            socket.send(DatagramPacket(query, query.size, upstream, 53))
            val buf = ByteArray(2048)
            val resp = DatagramPacket(buf, buf.size)
            socket.receive(resp)
            buf.copyOf(resp.length)
        } catch (_: Exception) {
            null
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun buildNxDomainResponse(query: ByteArray): ByteArray {
        val resp = query.copyOf()
        if (resp.size >= 4) {
            resp[2] = (0x81).toByte()
            resp[3] = (0x83).toByte()
        }
        return resp
    }

    private fun buildIpv4UdpPacket(
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        payload: ByteArray
    ): ByteArray {
        val udpLen = 8 + payload.size
        val totalLen = 20 + udpLen
        val buf = ByteBuffer.allocate(totalLen)

        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(totalLen.toShort())
        buf.putShort(0)
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(17.toByte())
        buf.putShort(0)
        buf.put(srcIp)
        buf.put(dstIp)

        val arr = buf.array()
        var sum = 0
        for (i in 0 until 20 step 2) {
            sum += ((arr[i].toInt() and 0xFF) shl 8) or (arr[i + 1].toInt() and 0xFF)
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        val ipChecksum = sum.inv() and 0xFFFF
        arr[10] = (ipChecksum ushr 8).toByte()
        arr[11] = (ipChecksum and 0xFF).toByte()

        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putShort(udpLen.toShort())
        buf.putShort(0)
        buf.put(payload)

        return arr
    }

    private fun notifyBlockedWebsite(domain: String) {
        val clean = domain.removePrefix("www.")
        if (clean.isBlank()) return
        val now = System.currentTimeMillis()
        if (clean == lastAlertDomain && now - lastAlertTime < 8000L) return
        lastAlertDomain = clean
        lastAlertTime = now
        prefs.lastBlockedDomain = clean

        val askIntent = PendingIntent.getActivity(
            this, 2002,
            Intent(this, LockOverlayActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("LOCK_TITLE", "🌐 TRANG WEB CHƯA ĐƯỢC PHÉP")
                putExtra("LOCK_MSG", "Trang web này chưa có trong danh sách học tập. Con có thể bấm nút bên dưới để gửi xin phép bố/mẹ.")
                putExtra("BLOCKED_DOMAIN", clean)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, BLOCK_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_launcher)
            .setContentTitle("Đã chặn trang web: $clean")
            .setContentText("Chạm vào đây để gửi yêu cầu xin phép bố/mẹ mở trang này")
            .setContentIntent(askIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(2002, notif)
    }

    private fun createBlockChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                BLOCK_CHANNEL_ID,
                "Thông báo chặn trang web",
                NotificationManager.IMPORTANCE_HIGH
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        running = false
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        }
        workerExecutor.shutdownNow()
        super.onDestroy()
    }
}
