package com.watchlinefix.bridge

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.watchlinefix.diagnostics.CallEventLogger

data class AudioRouteSummary(
    val currentDeviceName: String,
    val hasWatchConnected: Boolean,
    val watchName: String,
    val hasExternalHeadset: Boolean,
    val externalHeadsetName: String
)

/**
 * 負責在手機與手錶／藍牙耳機間切換 Android 通訊音訊（喇叭＋麥克風），並監控外接藍牙耳機連線狀態。
 */
object WatchAudioRouter {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingTasks = mutableListOf<Runnable>()
    private var deviceCallback: AudioDeviceCallback? = null
    private var lastReportedHeadset: Pair<Boolean, String>? = null

    fun scheduleRouteToWatch(context: Context) {
        cancelScheduled()
        val appCtx = context.applicationContext
        val delays = longArrayOf(0L, 500L, 1_200L, 2_500L)
        delays.forEachIndexed { idx, delayMs ->
            val task = Runnable {
                routeToWatchOnce(appCtx, attempt = idx + 1)
            }
            pendingTasks.add(task)
            mainHandler.postDelayed(task, delayMs)
        }
    }

    fun routeToWatchOnce(context: Context, attempt: Int = 1): Boolean {
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return false
        val available = runCatching { audioManager.availableCommunicationDevices }.getOrElse { emptyList() }
        val btDevices = available.filter {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }

        // 若同時連著藍牙耳機與手錶，優先挑名稱含 Watch / Galaxy Watch 的裝置
        val target = btDevices.firstOrNull { dev ->
            val name = dev.productName?.toString().orEmpty()
            name.contains("watch", ignoreCase = true)
        } ?: btDevices.firstOrNull()

        val deviceListSummary = available.joinToString("; ") { "${it.type}:${it.productName}" }
        if (target == null) {
            // 部分三星機型在未啟動 SCO 前 availableCommunicationDevices 尚未列出 SCO，嘗試啟動 SCO
            val legacyStarted = runCatching {
                @Suppress("DEPRECATION")
                audioManager.startBluetoothSco()
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = true
                true
            }.getOrDefault(false)
            CallEventLogger.log(
                source = "AUDIO_ROUTER",
                event = "NO_BT_COMM_DEVICE",
                packageName = context.packageName,
                summary = "第 $attempt 次切手錶音訊：未列出藍牙通訊裝置（已嘗試 legacySco=$legacyStarted）",
                details = "available=[$deviceListSummary]"
            )
            return legacyStarted
        }

        val ok = runCatching {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
            val setOk = audioManager.setCommunicationDevice(target)
            if (target.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                @Suppress("DEPRECATION")
                audioManager.startBluetoothSco()
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = true
            }
            setOk
        }.getOrDefault(false)

        CallEventLogger.log(
            source = "AUDIO_ROUTER",
            event = if (ok) "ROUTED_TO_WATCH" else "ROUTE_FAILED",
            packageName = context.packageName,
            summary = "第 $attempt 次切手錶藍牙音訊：target=${target.productName} (type=${target.type}), ok=$ok",
            details = "available=[$deviceListSummary]"
        )
        return ok
    }

    /**
     * 查詢目前是否連有「非手錶」的藍牙耳機（例如 Galaxy Buds、AirPods、一般藍牙耳機）。
     * 回傳 Pair(hasHeadset, displayName)。
     */
    fun getExternalBtHeadsetInfo(context: Context): Pair<Boolean, String> {
        val dev = findExternalBtHeadset(context) ?: return false to ""
        val name = dev.productName?.toString()?.trim().orEmpty().ifBlank { "藍牙耳機" }
        return true to name
    }

    private fun findExternalBtHeadset(context: Context): AudioDeviceInfo? {
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return null
        val commDevices = runCatching { audioManager.availableCommunicationDevices }.getOrElse { emptyList() }
        val commHeadset = commDevices.firstOrNull { dev ->
            (dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_HEARING_AID) &&
                !isWatchName(dev.productName?.toString().orEmpty())
        }
        if (commHeadset != null) return commHeadset

        val allOutputs = runCatching {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }.getOrElse { emptyList() }
        return allOutputs.firstOrNull { dev ->
            (dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                dev.type == AudioDeviceInfo.TYPE_HEARING_AID) &&
                !isWatchName(dev.productName?.toString().orEmpty())
        }
    }

    private fun isWatchName(name: String): Boolean {
        return name.contains("watch", ignoreCase = true) ||
            name.contains("手錶")
    }

    fun routeToHeadset(context: Context): Pair<Boolean, String?> {
        cancelScheduled()
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return false to null
        val commDevices = runCatching { audioManager.availableCommunicationDevices }.getOrElse { emptyList() }
        val commHeadset = commDevices.firstOrNull { dev ->
            (dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_HEARING_AID) &&
                !isWatchName(dev.productName?.toString().orEmpty())
        }
        val target = commHeadset ?: findExternalBtHeadset(context)
        if (target == null) {
            CallEventLogger.log(
                source = "AUDIO_ROUTER",
                event = "NO_BT_HEADSET",
                packageName = context.packageName,
                summary = "切藍牙耳機失敗：目前未偵測到外接藍牙耳機"
            )
            return false to null
        }

        val name = target.productName?.toString()?.trim().orEmpty().ifBlank { "藍牙耳機" }
        val ok = runCatching {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
            val setOk = if (commHeadset != null) {
                audioManager.setCommunicationDevice(commHeadset)
            } else {
                false
            }
            if (target.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || !setOk) {
                @Suppress("DEPRECATION")
                audioManager.startBluetoothSco()
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = true
            }
            setOk || target.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }.getOrDefault(false)

        CallEventLogger.log(
            source = "AUDIO_ROUTER",
            event = if (ok) "ROUTED_TO_HEADSET" else "ROUTE_HEADSET_FALLBACK",
            packageName = context.packageName,
            summary = "已嘗試將通話音訊切換至藍牙耳機：target=$name (type=${target.type}), ok=$ok"
        )
        return ok to name
    }

    fun startMonitoringHeadset(
        context: Context,
        onChanged: (hasHeadset: Boolean, headsetName: String) -> Unit
    ) {
        stopMonitoringHeadset(context)
        val appCtx = context.applicationContext
        val audioManager = appCtx.getSystemService(AudioManager::class.java) ?: return
        lastReportedHeadset = getExternalBtHeadsetInfo(appCtx)

        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                notifyIfChanged()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                notifyIfChanged()
            }

            private fun notifyIfChanged() {
                val cur = getExternalBtHeadsetInfo(appCtx)
                if (cur != lastReportedHeadset) {
                    lastReportedHeadset = cur
                    onChanged(cur.first, cur.second)
                }
            }
        }
        deviceCallback = callback
        runCatching { audioManager.registerAudioDeviceCallback(callback, mainHandler) }
    }

    fun stopMonitoringHeadset(context: Context) {
        val cb = deviceCallback ?: return
        deviceCallback = null
        lastReportedHeadset = null
        val audioManager = context.applicationContext.getSystemService(AudioManager::class.java) ?: return
        runCatching { audioManager.unregisterAudioDeviceCallback(cb) }
    }

    fun getAudioRouteSummary(context: Context): AudioRouteSummary {
        val audioManager = context.getSystemService(AudioManager::class.java)
        val commDev = runCatching { audioManager?.communicationDevice }.getOrNull()
        val currentName = when (commDev?.type) {
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "手機聽筒"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "手機擴音"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID ->
                commDev.productName?.toString()?.trim().orEmpty().ifBlank { "藍牙裝置" }
            else -> {
                @Suppress("DEPRECATION")
                if (audioManager?.isSpeakerphoneOn == true) "手機擴音"
                else if (audioManager?.isBluetoothScoOn == true) "藍牙語音裝置"
                else "手機預設（聽筒／系統決定）"
            }
        }

        val allOutputs = runCatching {
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.toList().orEmpty()
        }.getOrElse { emptyList() }
        val commDevices = runCatching {
            audioManager?.availableCommunicationDevices.orEmpty()
        }.getOrElse { emptyList() }

        val watchDev = (commDevices + allOutputs).firstOrNull { dev ->
            (dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET) &&
                isWatchName(dev.productName?.toString().orEmpty())
        }
        val (hasExt, extName) = getExternalBtHeadsetInfo(context)

        return AudioRouteSummary(
            currentDeviceName = currentName,
            hasWatchConnected = watchDev != null,
            watchName = watchDev?.productName?.toString()?.trim().orEmpty().ifBlank { "Galaxy Watch" },
            hasExternalHeadset = hasExt,
            externalHeadsetName = extName
        )
    }

    fun routeToSpeaker(context: Context): Boolean {
        cancelScheduled()
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return false
        val available = runCatching { audioManager.availableCommunicationDevices }.getOrElse { emptyList() }
        val speaker = available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        val ok = runCatching {
            @Suppress("DEPRECATION")
            audioManager.isBluetoothScoOn = false
            @Suppress("DEPRECATION")
            audioManager.stopBluetoothSco()
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = true
            if (speaker != null) {
                audioManager.setCommunicationDevice(speaker)
            } else {
                true
            }
        }.getOrDefault(false)
        CallEventLogger.log(
            source = "AUDIO_ROUTER",
            event = "ROUTED_TO_SPEAKER",
            packageName = context.packageName,
            summary = "已嘗試將通話音訊切至手機擴音：ok=$ok"
        )
        return ok
    }

    fun openActiveCallAudioUi(context: Context): Boolean {
        val cached = PendingActionStore.getLatestByOrigin(CallOrigin.LINE)
            ?: PendingActionStore.getLatestByOrigin(CallOrigin.CELLULAR)
        val pi = cached?.contentIntent ?: return false
        return BridgeActionReceiver.sendPendingIntentSafely(context, pi)
    }

    fun routeToPhone(context: Context): Boolean {
        cancelScheduled()
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return false
        val available = runCatching { audioManager.availableCommunicationDevices }.getOrElse { emptyList() }
        val earpiece = available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
            ?: available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        val ok = runCatching {
            @Suppress("DEPRECATION")
            audioManager.isBluetoothScoOn = false
            @Suppress("DEPRECATION")
            audioManager.stopBluetoothSco()
            audioManager.clearCommunicationDevice()
            if (earpiece != null) {
                audioManager.setCommunicationDevice(earpiece)
            } else {
                true
            }
        }.getOrDefault(false)
        CallEventLogger.log(
            source = "AUDIO_ROUTER",
            event = "ROUTED_TO_PHONE",
            packageName = context.packageName,
            summary = "已嘗試將通話音訊切回手機：target=${earpiece?.productName}, ok=$ok"
        )
        return ok
    }

    fun clearWatchAudioRoute(context: Context) {
        cancelScheduled()
        stopMonitoringHeadset(context)
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            audioManager.clearCommunicationDevice()
            @Suppress("DEPRECATION")
            audioManager.isBluetoothScoOn = false
            @Suppress("DEPRECATION")
            audioManager.stopBluetoothSco()
        }
    }

    private fun cancelScheduled() {
        pendingTasks.forEach { mainHandler.removeCallbacks(it) }
        pendingTasks.clear()
    }
}
