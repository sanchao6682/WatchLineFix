package com.watchlinefix.wear

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.ArrayDeque
import java.util.concurrent.Executors

data class DiscoveredWatchEndpoint(
    val serviceName: String,
    val host: String,
    val port: Int,
    val serviceType: String
) {
    val hostPort: String get() = "$host:$port"
}

data class WatchMdnsState(
    val isScanning: Boolean = false,
    val connectEndpoints: List<DiscoveredWatchEndpoint> = emptyList(),
    val pairingEndpoints: List<DiscoveredWatchEndpoint> = emptyList(),
    val lastError: String? = null
) {
    val primaryConnect: DiscoveredWatchEndpoint? get() = connectEndpoints.firstOrNull()
    val primaryPairing: DiscoveredWatchEndpoint? get() = pairingEndpoints.firstOrNull()
}

/**
 * 自動透過區域網路 mDNS（NsdManager）偵測同 Wi-Fi 下開啟「無線偵錯」的 Galaxy Watch：
 * - `_adb-tls-connect._tcp.`：手錶無線偵錯連線埠
 * - `_adb-tls-pairing._tcp.`：手錶「使用配對碼配對裝置」配對埠
 * 自動過濾本機手機 IP，避免誤抓手機自己的無線偵錯。
 */
class WatchMdnsScanner(context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    private val _state = MutableStateFlow(WatchMdnsState())
    val state: StateFlow<WatchMdnsState> = _state.asStateFlow()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var connectListener: NsdManager.DiscoveryListener? = null
    private var pairingListener: NsdManager.DiscoveryListener? = null
    private val activeInfoCallbacks = mutableMapOf<String, NsdManager.ServiceInfoCallback>()

    // API 31-33 resolveService 不可併發，需排隊解析
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    @Synchronized
    fun start() {
        if (_state.value.isScanning) return

        _state.value = WatchMdnsState(isScanning = true)
        acquireMulticastLock()

        connectListener = createDiscoveryListener(SERVICE_TLS_CONNECT).also { listener ->
            runCatching {
                nsdManager.discoverServices(SERVICE_TLS_CONNECT, NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure { e ->
                Log.w(TAG, "Failed to start connect mDNS discovery", e)
                _state.update { it.copy(lastError = "無法啟動區域網路搜尋：${e.message}") }
            }
        }

        pairingListener = createDiscoveryListener(SERVICE_TLS_PAIRING).also { listener ->
            runCatching {
                nsdManager.discoverServices(SERVICE_TLS_PAIRING, NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure { e ->
                Log.w(TAG, "Failed to start pairing mDNS discovery", e)
            }
        }
    }

    @Synchronized
    fun stop() {
        connectListener?.let { listener ->
            runCatching { nsdManager.stopServiceDiscovery(listener) }
        }
        pairingListener?.let { listener ->
            runCatching { nsdManager.stopServiceDiscovery(listener) }
        }
        connectListener = null
        pairingListener = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activeInfoCallbacks.values.forEach { cb ->
                runCatching { nsdManager.unregisterServiceInfoCallback(cb) }
            }
            activeInfoCallbacks.clear()
        }

        resolveQueue.clear()
        resolving = false
        releaseMulticastLock()
        _state.update { it.copy(isScanning = false) }
    }

    fun restart() {
        stop()
        start()
    }

    private fun createDiscoveryListener(canonicalType: String): NsdManager.DiscoveryListener {
        return object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                Log.d(TAG, "mDNS started: $regType")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                Log.d(TAG, "mDNS found: ${serviceInfo.serviceName} (${serviceInfo.serviceType})")
                resolveEndpoint(serviceInfo, canonicalType)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                Log.d(TAG, "mDNS lost: ${serviceInfo.serviceName} ($canonicalType)")
                removeEndpoint(serviceInfo.serviceName, canonicalType)
            }

            override fun onDiscoveryStopped(serviceType: String) {
                Log.d(TAG, "mDNS stopped: $serviceType")
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS start failed: $serviceType code=$errorCode")
                _state.update { it.copy(lastError = "區域網路掃描啟動失敗（代碼 $errorCode）") }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS stop failed: $serviceType code=$errorCode")
            }
        }
    }

    @Synchronized
    private fun resolveEndpoint(serviceInfo: NsdServiceInfo, canonicalType: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val key = "$canonicalType:${serviceInfo.serviceName}"
            activeInfoCallbacks.remove(key)?.let { old ->
                runCatching { nsdManager.unregisterServiceInfoCallback(old) }
            }
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    Log.w(TAG, "ServiceInfoCallback failed: $errorCode")
                }

                override fun onServiceUpdated(updated: NsdServiceInfo) {
                    val ipv4 = updated.hostAddresses
                        .filterIsInstance<Inet4Address>()
                        .mapNotNull { it.hostAddress }
                        .firstOrNull { WatchAdbInstaller.isPrivateLanHost(it) }
                    if (ipv4 != null && updated.port > 0) {
                        handleResolved(updated.serviceName, ipv4, updated.port, canonicalType)
                    }
                }

                override fun onServiceLost() {
                    removeEndpoint(serviceInfo.serviceName, canonicalType)
                }

                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            activeInfoCallbacks[key] = cb
            runCatching {
                nsdManager.registerServiceInfoCallback(serviceInfo, callbackExecutor, cb)
            }.onFailure { e ->
                Log.w(TAG, "registerServiceInfoCallback error", e)
            }
        } else {
            resolveQueue.addLast(serviceInfo)
            drainLegacyResolveQueue(canonicalType)
        }
    }

    @Suppress("DEPRECATION")
    @Synchronized
    private fun drainLegacyResolveQueue(defaultType: String) {
        if (resolving || resolveQueue.isEmpty()) return
        val next = resolveQueue.removeFirst()
        resolving = true
        val canonicalType = if (next.serviceType.contains("pairing")) SERVICE_TLS_PAIRING else defaultType
        runCatching {
            nsdManager.resolveService(
                next,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        synchronized(this@WatchMdnsScanner) {
                            resolving = false
                            drainLegacyResolveQueue(defaultType)
                        }
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val host = (serviceInfo.host as? Inet4Address)?.hostAddress
                        if (host != null && serviceInfo.port > 0) {
                            handleResolved(serviceInfo.serviceName, host, serviceInfo.port, canonicalType)
                        }
                        synchronized(this@WatchMdnsScanner) {
                            resolving = false
                            drainLegacyResolveQueue(defaultType)
                        }
                    }
                }
            )
        }.onFailure {
            resolving = false
        }
    }

    private fun handleResolved(serviceName: String, host: String, port: Int, canonicalType: String) {
        if (!WatchAdbInstaller.isPrivateLanHost(host)) return
        val localIps = getPhoneLocalIpv4Addresses()
        if (host in localIps) {
            Log.d(TAG, "Ignoring phone self mDNS endpoint: $host:$port")
            return
        }

        val ep = DiscoveredWatchEndpoint(
            serviceName = serviceName,
            host = host,
            port = port,
            serviceType = canonicalType
        )
        Log.i(TAG, "Discovered Watch endpoint ($canonicalType): ${ep.hostPort}")
        _state.update { cur ->
            if (canonicalType == SERVICE_TLS_PAIRING) {
                val updated = (cur.pairingEndpoints.filterNot { it.serviceName == serviceName } + ep)
                    .distinctBy { it.hostPort }
                cur.copy(pairingEndpoints = updated, lastError = null)
            } else {
                val updated = (cur.connectEndpoints.filterNot { it.serviceName == serviceName } + ep)
                    .distinctBy { it.hostPort }
                cur.copy(connectEndpoints = updated, lastError = null)
            }
        }
    }

    private fun removeEndpoint(serviceName: String, canonicalType: String) {
        _state.update { cur ->
            if (canonicalType == SERVICE_TLS_PAIRING) {
                cur.copy(pairingEndpoints = cur.pairingEndpoints.filterNot { it.serviceName == serviceName })
            } else {
                cur.copy(connectEndpoints = cur.connectEndpoints.filterNot { it.serviceName == serviceName })
            }
        }
    }

    private fun getPhoneLocalIpv4Addresses(): Set<String> {
        val result = mutableSetOf<String>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return result
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { result.add(it) }
                    }
                }
            }
        }
        return result
    }

    private fun acquireMulticastLock() {
        runCatching {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("WatchLineFixMdns")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
    }

    companion object {
        private const val TAG = "WatchMdnsScanner"
        const val SERVICE_TLS_CONNECT = "_adb-tls-connect._tcp."
        const val SERVICE_TLS_PAIRING = "_adb-tls-pairing._tcp."
    }
}
