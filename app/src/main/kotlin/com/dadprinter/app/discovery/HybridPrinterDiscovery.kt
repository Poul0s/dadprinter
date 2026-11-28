package com.dadprinter.app.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.dadprinter.core.ipp.IppPrinterClient
import com.dadprinter.core.model.DiscoveredPrinter
import com.dadprinter.core.model.DiscoverySource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceListener

/**
 * Hybrid LAN printer discovery designed for French home routers (Freebox, Livebox, Bbox, SFR)
 * and OEM Android devices (including Xiaomi/Redmi MIUI & HyperOS):
 * 1. JmDNS over Wi-Fi MulticastLock (_ipps._tcp and _ipp._tcp)
 * 2. Android native NsdManager in parallel
 * 3. Fast local /24 subnet TCP port-631 probe fallback (works even if multicast is filtered)
 */
class HybridPrinterDiscovery(
    private val context: Context,
    private val ippClient: IppPrinterClient
) {

    fun discoverPrinters(includeSubnetScan: Boolean = true): Flow<List<DiscoveredPrinter>> = callbackFlow {
        val discovered = ConcurrentHashMap<String, DiscoveredPrinter>()

        fun emitSnapshot() {
            val sorted = discovered.values
                .sortedWith(compareBy<DiscoveredPrinter> { it.displayName.lowercase() }.thenBy { it.host })
            trySend(sorted)
        }

        fun registerPrinter(printer: DiscoveredPrinter) {
            val key = "${printer.host}:${printer.port}${printer.path}"
            val existing = discovered[key]
            // Prefer ipps over ipp if same host/path, or richer metadata
            if (existing == null ||
                (printer.scheme == "ipps" && existing.scheme != "ipps") ||
                (existing.makeAndModel.isNullOrBlank() && !printer.makeAndModel.isNullOrBlank())
            ) {
                discovered[key] = if (printer.uuid == null && existing?.uuid != null) printer.copy(uuid = existing.uuid) else printer
                emitSnapshot()
            } else if (existing.uuid == null && printer.uuid != null) {
                discovered[key] = existing.copy(uuid = printer.uuid)
                emitSnapshot()
            }
        }

        // Acquire Wi-Fi MulticastLock for JmDNS
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = runCatching {
            wifiManager?.createMulticastLock("dadprinter_mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        val jmdnsInstances = mutableListOf<JmDNS>()
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        val nsdListeners = mutableListOf<NsdManager.DiscoveryListener>()

        // 1. JmDNS listener
        launch(Dispatchers.IO) {
            val localIpv4 = findLocalWifiIpv4()
            if (localIpv4 != null) {
                runCatching {
                    val jmdns = JmDNS.create(localIpv4, "dadprinter")
                    jmdnsInstances.add(jmdns)
                    val listener = object : ServiceListener {
                        override fun serviceAdded(event: ServiceEvent) {
                            jmdns.requestServiceInfo(event.type, event.name, 4000)
                        }

                        override fun serviceRemoved(event: ServiceEvent) = Unit

                        override fun serviceResolved(event: ServiceEvent) {
                            val info = event.info ?: return
                            val addr = info.inet4Addresses.firstOrNull()?.hostAddress
                                ?: info.hostAddresses.firstOrNull()
                                ?: return
                            val isTls = event.type.contains("_ipps", ignoreCase = true)
                            val scheme = if (isTls) "ipps" else "ipp"
                            val port = if (info.port > 0) info.port else 631
                            val rpRaw = info.getPropertyString("rp")?.trim().orEmpty()
                            val path = if (rpRaw.isEmpty()) "/ipp/print" else "/${rpRaw.removePrefix("/")}"
                            val ty = info.getPropertyString("ty")?.takeIf { it.isNotBlank() }
                            val color = info.getPropertyString("Color")?.equals("T", ignoreCase = true) ?: true
                            val duplex = info.getPropertyString("Duplex")?.equals("T", ignoreCase = true) ?: false
                            val displayName = cleanPrinterDisplayName(ty ?: info.name)
                            val uriHost = uriHostOrNull(addr) ?: return
                            val uri = "$scheme://$uriHost:$port$path"

                            registerPrinter(
                                DiscoveredPrinter(
                                    id = "$addr:$port$path",
                                    name = info.name,
                                    displayName = displayName,
                                    uri = uri,
                                    host = addr,
                                    port = port,
                                    scheme = scheme,
                                    path = path,
                                    makeAndModel = ty,
                                    colorSupported = color,
                                    duplexSupported = duplex,
                                    discoverySource = DiscoverySource.JMDNS,
                                    uuid = info.getPropertyString("UUID")?.takeIf { it.isNotBlank() }
                                )
                            )
                        }
                    }
                    jmdns.addServiceListener("_ipps._tcp.local.", listener)
                    jmdns.addServiceListener("_ipp._tcp.local.", listener)
                }
            }
        }

        // 2. Android NsdManager listener
        if (nsdManager != null) {
            for (serviceType in listOf("_ipps._tcp.", "_ipp._tcp.")) {
                val discoveryListener = object : NsdManager.DiscoveryListener {
                    override fun onStartDiscoveryFailed(type: String, errorCode: Int) = Unit
                    override fun onStopDiscoveryFailed(type: String, errorCode: Int) = Unit
                    override fun onDiscoveryStarted(type: String) = Unit
                    override fun onDiscoveryStopped(type: String) = Unit
                    override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

                    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                        resolveNsdService(nsdManager, serviceInfo) { resolved ->
                            val host = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                resolved.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress
                                    ?: resolved.hostAddresses.firstOrNull()?.hostAddress
                            } else {
                                @Suppress("DEPRECATION")
                                resolved.host?.hostAddress
                            } ?: return@resolveNsdService
                            val port = if (resolved.port > 0) resolved.port else 631
                            val isTls = serviceType.contains("ipps", ignoreCase = true)
                            val scheme = if (isTls) "ipps" else "ipp"
                            val attrs = resolved.attributes
                            val rp = attrs["rp"]?.let { String(it, Charsets.UTF_8) }?.trim().orEmpty()
                            val path = if (rp.isEmpty()) "/ipp/print" else "/${rp.removePrefix("/")}"
                            val ty = attrs["ty"]?.let { String(it, Charsets.UTF_8) }?.takeIf { it.isNotBlank() }
                            val color = attrs["Color"]?.let { String(it, Charsets.UTF_8).equals("T", true) } ?: true
                            val duplex = attrs["Duplex"]?.let { String(it, Charsets.UTF_8).equals("T", true) } ?: false
                            val displayName = cleanPrinterDisplayName(ty ?: resolved.serviceName)
                            val uriHost = uriHostOrNull(host) ?: return@resolveNsdService

                            registerPrinter(
                                DiscoveredPrinter(
                                    id = "$host:$port$path",
                                    name = resolved.serviceName,
                                    displayName = displayName,
                                    uri = "$scheme://$uriHost:$port$path",
                                    host = host,
                                    port = port,
                                    scheme = scheme,
                                    path = path,
                                    makeAndModel = ty,
                                    colorSupported = color,
                                    duplexSupported = duplex,
                                    discoverySource = DiscoverySource.NSD,
                                    uuid = attrs["UUID"]?.let { String(it, Charsets.UTF_8) }?.takeIf { it.isNotBlank() }
                                )
                            )
                        }
                    }
                }
                runCatching {
                    nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
                    nsdListeners.add(discoveryListener)
                }
            }
        }

        // 3. Fast parallel /24 subnet scan on port 631 (rescues routers/repeaters blocking multicast)
        if (includeSubnetScan) {
            launch(Dispatchers.IO) {
                val localIpv4 = findLocalWifiIpv4() ?: return@launch
                val octets = localIpv4.address
                val prefix = "${octets[0].toInt() and 0xFF}.${octets[1].toInt() and 0xFF}.${octets[2].toInt() and 0xFF}"
                val selfLastOctet = octets[3].toInt() and 0xFF
                val semaphore = Semaphore(32)

                coroutineScope {
                    (1..254).filter { it != selfLastOctet }.map { lastOctet ->
                        async {
                            semaphore.withPermit {
                                val ip = "$prefix.$lastOctet"
                                if (isTcpPortOpen(ip, 631, timeoutMs = 300)) {
                                    probeIpAddress(ip, DiscoverySource.SUBNET_SCAN)?.let { registerPrinter(it) }
                                }
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        awaitClose {
            nsdListeners.forEach { listener ->
                runCatching { nsdManager?.stopServiceDiscovery(listener) }
            }
            jmdnsInstances.forEach { jmdns ->
                runCatching { jmdns.close() }
            }
            runCatching {
                if (multicastLock?.isHeld == true) multicastLock.release()
            }
        }
    }

    /**
     * Probes a manually entered IP address, host:port, or full ipp(s):// URI.
     */
    suspend fun probeManualAddress(rawInput: String): DiscoveredPrinter? = withContext(Dispatchers.IO) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return@withContext null

        // If user entered a full URI (ipp://... or ipps://...)
        if (trimmed.startsWith("ipp://", ignoreCase = true) || trimmed.startsWith("ipps://", ignoreCase = true)) {
            return@withContext runCatching {
                val uri = URI.create(trimmed)
                val caps = ippClient.getCapabilities(trimmed)
                val port = if (uri.port > 0) uri.port else 631
                val path = uri.path?.takeIf { it.isNotBlank() } ?: "/ipp/print"
                DiscoveredPrinter(
                    id = "${uri.host}:$port$path",
                    name = caps.printerName,
                    displayName = cleanPrinterDisplayName(caps.makeAndModel),
                    uri = trimmed,
                    host = uri.host ?: trimmed,
                    port = port,
                    scheme = uri.scheme.lowercase(),
                    path = path,
                    makeAndModel = caps.makeAndModel,
                    colorSupported = caps.colorSupported,
                    duplexSupported = caps.supportsDuplex,
                    discoverySource = DiscoverySource.MANUAL_IP,
                    uuid = caps.uuid
                )
            }.getOrNull()
        }

        val hostPart = trimmed.substringBefore(":").substringBefore("/")
        val portPart = trimmed.substringAfter(":", "").substringBefore("/").toIntOrNull() ?: 631
        probeIpAddress(hostPart, DiscoverySource.MANUAL_IP, portPart)
    }

    private fun probeIpAddress(
        host: String,
        source: DiscoverySource,
        port: Int = 631
    ): DiscoveredPrinter? {
        val candidatePaths = listOf("/ipp/print", "/ipp/printer", "/ipp", "/")
        val candidateSchemes = listOf("ipp", "ipps")

        for (scheme in candidateSchemes) {
            for (path in candidatePaths) {
                val uri = "$scheme://$host:$port$path"
                val caps = runCatching { ippClient.getCapabilities(uri) }.getOrNull()
                if (caps != null) {
                    return DiscoveredPrinter(
                        id = "$host:$port$path",
                        name = caps.printerName,
                        displayName = cleanPrinterDisplayName(caps.makeAndModel),
                        uri = uri,
                        host = host,
                        port = port,
                        scheme = scheme,
                        path = path,
                        makeAndModel = caps.makeAndModel,
                        colorSupported = caps.colorSupported,
                        duplexSupported = caps.supportsDuplex,
                        discoverySource = source,
                        uuid = caps.uuid
                    )
                }
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun resolveNsdService(
        nsdManager: NsdManager,
        serviceInfo: NsdServiceInfo,
        onResolved: (NsdServiceInfo) -> Unit
    ) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                nsdManager.registerServiceInfoCallback(
                    serviceInfo,
                    context.mainExecutor,
                    object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
                        override fun onServiceUpdated(updated: NsdServiceInfo) {
                            onResolved(updated)
                            runCatching { nsdManager.unregisterServiceInfoCallback(this) }
                        }
                        override fun onServiceLost() = Unit
                        override fun onServiceInfoCallbackUnregistered() = Unit
                    }
                )
            } else {
                nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                    override fun onServiceResolved(resolved: NsdServiceInfo) = onResolved(resolved)
                })
            }
        }
    }

    private fun isTcpPortOpen(host: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun findLocalWifiIpv4(): Inet4Address? {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull() ?: return null
        // Prefer wlan/wifi/eth interfaces over loopback/docker/cellular
        val sorted = interfaces
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .sortedByDescending { iface ->
                val n = iface.name.lowercase()
                when {
                    n.startsWith("wlan") || n.startsWith("wifi") -> 3
                    n.startsWith("eth") || n.startsWith("en") -> 2
                    else -> 1
                }
            }
        for (iface in sorted) {
            val addr = iface.inetAddresses.toList().filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            if (addr != null) return addr
        }
        return null
    }

    companion object {
        /**
         * Host part for an ipp:// URI: IPv6 literals need brackets, and link-local IPv6 (fe80::, which
         * needs an interface zone) cannot be used in a URI, so the caller should wait for an IPv4 answer.
         */
        fun uriHostOrNull(host: String): String? = when {
            !host.contains(':') -> host
            host.startsWith("fe80", ignoreCase = true) -> null
            else -> "[${host.substringBefore('%')}]"
        }

        fun cleanPrinterDisplayName(raw: String): String {
            return raw
                .replace(Regex("\\s*\\[[0-9A-Fa-f]{4,}\\]"), "") // remove HP MAC suffix like [ACA497]
                .replace(Regex("\\s+@.*$"), "")
                .trim()
                .ifEmpty { "Imprimante Wi-Fi" }
        }
    }
}
