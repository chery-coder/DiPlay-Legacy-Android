package com.shilapi.xcertplay.carlife

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.FileReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Discovers the phone running Baidu CarLife over Wi-Fi / Hotspot LAN.
 *
 * Strategies:
 * 1. Default Wi-Fi Gateway: when the car connects to the phone's personal hotspot,
 *    the phone is the gateway (e.g. 192.168.43.1).
 * 2. Local Hotspot Subnet Probe (Android 11+ resilience): when the car opens an AP hotspot,
 *    /proc/net/arp is blocked by SELinux on Android 11. We detect the car's local AP interface
 *    IPs and concurrently scan high-probability client DHCP ranges (.2..30 and .100..125).
 * 3. ARP Table (/proc/net/arp): fallback for Android <= 10.
 * 4. UDP Port 7999 Beacon: CarLife App broadcasts "CarlifeHost" beacon packets.
 * 5. Emulator Host fallback: 10.0.2.2 on Android QEMU emulators.
 * 6. Quick Port 7240 Probe: verifies that the CarLife CMD server is listening.
 *
 * Fully compatible with Android 4.2+ (API 17).
 */
object CarLifeDiscovery {

    private const val CARLIFE_CMD_PORT = 7240
    private const val CARLIFE_BEACON_PORT = 7999

    /**
     * Resolves the current Wi-Fi gateway IP address (e.g. "192.168.43.1").
     */
    fun getWifiGatewayIp(context: Context): String? {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val dhcp = wifi?.dhcpInfo ?: return null
        val gateway = dhcp.gateway
        if (gateway == 0) return null
        return String.format(
            Locale.US,
            "%d.%d.%d.%d",
            gateway and 0xff,
            (gateway shr 8) and 0xff,
            (gateway shr 16) and 0xff,
            (gateway shr 24) and 0xff,
        )
    }

    /**
     * Enumerates all local active non-loopback IPv4 addresses (covers AP softap, wlan, eth).
     */
    fun getLocalIpv4Addresses(): List<String> {
        val ips = mutableListOf<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress
                        if (host != null && host != "0.0.0.0" && !host.startsWith("127.")) {
                            ips.add(host)
                        }
                    }
                }
            }
        }
        return ips
    }

    /**
     * Reads /proc/net/arp to find connected Wi-Fi clients when running as AP Hotspot (Android <= 10).
     */
    fun getArpClients(): List<String> {
        val file = File("/proc/net/arp")
        if (!file.exists() || !file.canRead()) return emptyList()
        val clients = mutableListOf<String>()
        runCatching {
            BufferedReader(FileReader(file)).use { reader ->
                var line = reader.readLine() // skip header line
                while (reader.readLine().also { line = it } != null) {
                    val tokens = line?.split("\\s+".toRegex()) ?: continue
                    if (tokens.size >= 4 && tokens[0] != "IP" && tokens[2] != "0x0") {
                        val ip = tokens[0]
                        if (ip.matches(Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$")) && ip != "0.0.0.0") {
                            clients.add(ip)
                        }
                    }
                }
            }
        }
        return clients
    }

    /**
     * Returns true if running inside an Android emulator (QEMU / goldfish / ranchu).
     */
    fun isEmulator(): Boolean {
        val finger = Build.FINGERPRINT.lowercase(Locale.US)
        val hardware = Build.HARDWARE.lowercase(Locale.US)
        val model = Build.MODEL.lowercase(Locale.US)
        return finger.startsWith("generic") || finger.contains("vbox") ||
            hardware.contains("goldfish") || hardware.contains("ranchu") ||
            model.contains("google_sdk") || model.contains("emulator")
    }

    /**
     * Checks if the CarLife CMD port (7240) is listening on [host].
     */
    fun probePort(host: String, port: Int = CARLIFE_CMD_PORT, timeoutMs: Int = 220): Boolean {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { socket.close() }
        }
    }

    /**
     * Starts listening for UDP broadcast beacons on port 7999.
     */
    fun listenForBeacon(timeoutMillis: Long, onBeaconFound: (String) -> Unit): Closeable {
        val closed = AtomicBoolean(false)
        val socket = runCatching {
            DatagramSocket(CARLIFE_BEACON_PORT).apply {
                soTimeout = timeoutMillis.toInt().coerceAtLeast(1000)
                broadcast = true
            }
        }.getOrNull()

        val thread = if (socket != null) {
            Thread({
                val buffer = ByteArray(512)
                val packet = DatagramPacket(buffer, buffer.size)
                while (!closed.get()) {
                    try {
                        socket.receive(packet)
                        val senderIp = packet.address?.hostAddress
                        val content = String(packet.data, 0, packet.length)
                        if (senderIp != null && !senderIp.startsWith("127.")) {
                            if (content.contains("Carlife", ignoreCase = true) ||
                                content.contains("Samsung", ignoreCase = true) ||
                                content.contains("CarLink", ignoreCase = true) ||
                                content.isNotEmpty()
                            ) {
                                onBeaconFound(senderIp)
                                break
                            }
                        }
                    } catch (_: Exception) {
                        break
                    }
                }
            }, "carlife-beacon-listener").apply { start() }
        } else null

        return Closeable {
            closed.set(true)
            runCatching { socket?.close() }
            thread?.interrupt()
        }
    }

    /**
     * Discovers a CarLife phone on the local network asynchronously.
     */
    fun autoDiscover(
        context: Context,
        candidateHosts: List<String> = emptyList(),
        timeoutMs: Long = 6_000,
        onFound: (String) -> Unit,
    ): Closeable {
        val stopped = AtomicBoolean(false)
        val executor = Executors.newCachedThreadPool { r -> Thread(r, "carlife-discovery") }

        // Start UDP beacon listener
        val beaconCloser = listenForBeacon(timeoutMs) { ip ->
            if (!stopped.getAndSet(true)) {
                onFound(ip)
            }
        }

        executor.execute {
            val candidates = LinkedHashSet<String>()
            candidates.addAll(candidateHosts.filter { it.isNotBlank() })
            if (isEmulator()) {
                candidates.add("10.0.2.2")
            }
            getWifiGatewayIp(context)?.let { candidates.add(it) }
            candidates.addAll(getArpClients())

            // Try fast probe on known candidates first
            for (candidate in candidates) {
                if (stopped.get()) break
                if (probePort(candidate, CARLIFE_CMD_PORT, timeoutMs = 220)) {
                    if (!stopped.getAndSet(true)) {
                        onFound(candidate)
                        break
                    }
                }
            }

            // Subnet concurrent scan (essential for Android 11+ car hotspot and Xiaomi devices)
            if (!stopped.get()) {
                val subnets = LinkedHashSet<String>()
                val localIps = LinkedHashSet<String>()

                getWifiGatewayIp(context)?.let { gw ->
                    localIps.add(gw)
                    if (gw.contains(".")) subnets.add(gw.substringBeforeLast("."))
                }

                for (lip in getLocalIpv4Addresses()) {
                    localIps.add(lip)
                    if (lip.contains(".")) subnets.add(lip.substringBeforeLast("."))
                }

                // Default hotspot subnets if nothing discovered (covers Android/Samsung SoftAP, Wi-Fi Direct)
                subnets.add("192.168.43")
                subnets.add("192.168.49")
                subnets.add("192.168.50")
                subnets.add("192.168.137")

                for (prefix in subnets) {
                    if (stopped.get()) break
                    // Scan low addresses (.2..30) and high DHCP pool (.100..125)
                    val targets = (2..30) + (100..125)
                    for (i in targets) {
                        if (stopped.get()) break
                        val testIp = "$prefix.$i"
                        if (localIps.contains(testIp)) continue

                        executor.execute {
                            if (!stopped.get() && probePort(testIp, CARLIFE_CMD_PORT, timeoutMs = 180)) {
                                if (!stopped.getAndSet(true)) {
                                    onFound(testIp)
                                }
                            }
                        }
                    }
                }
            }
        }

        return Closeable {
            stopped.set(true)
            beaconCloser.close()
            executor.shutdownNow()
        }
    }
}
