package com.watchlinefix.wear

import android.content.Context
import android.graphics.Bitmap
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import com.watchlinefix.bridge.CallOrigin
import com.watchlinefix.diagnostics.CallEventLogger
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

data class WatchInstallStatus(
    val connectedWatchNames: List<String> = emptyList(),
    val installedWatchNames: List<String> = emptyList(),
    val missingAppNodeIds: List<String> = emptyList()
)

object WearBridgeClient {
    private const val CAPABILITY_WEAR_APP = "watchlinefix_wear_app"
    private val executor = Executors.newSingleThreadExecutor()

    private data class CachedNode(val id: String, val displayName: String)

    @Volatile
    private var cachedNodes: List<CachedNode> = emptyList()

    /**
     * 預熱已連線手錶節點快取，避免第一通來電時才查詢 GMS NodeClient 造成延遲。
     */
    fun warmUp(context: Context) {
        refreshConnectedNodes(context.applicationContext)
    }

    /**
     * 在背景執行緒非同步載入、縮放並推送頭像，避免阻塞來電通知主執行緒。
     */
    fun sendAvatarAsync(context: Context, loadBitmap: () -> Bitmap?) {
        val appCtx = context.applicationContext
        executor.execute {
            val bmp = runCatching { loadBitmap() }.getOrNull() ?: return@execute
            val bytes = encodeAvatar(bmp)
            if (bytes != null && bytes.isNotEmpty()) {
                broadcastToWatches(appCtx, WearProtocol.PATH_CALL_AVATAR, bytes, "WEAR_AVATAR", "bytes=${bytes.size}")
            }
        }
    }

    fun sendIncomingCall(
        context: Context,
        token: String,
        origin: CallOrigin,
        callerName: String,
        subtitle: String?,
        isVideo: Boolean,
        canAccept: Boolean,
        canDecline: Boolean,
        avatar: Bitmap? = null
    ) {
        val payload = JSONObject().apply {
            put("token", token)
            put("origin", origin.name)
            put("callerName", callerName)
            put("subtitle", subtitle.orEmpty())
            put("isVideo", isVideo)
            put("canAccept", canAccept)
            put("canDecline", canDecline)
            put("timestampMs", System.currentTimeMillis())
        }.toString().toByteArray(Charsets.UTF_8)

        broadcastToWatches(context, WearProtocol.PATH_CALL_INCOMING, payload, "WEAR_INCOMING", "caller=$callerName, origin=${origin.name}")

        if (avatar != null) {
            executor.execute {
                val bytes = encodeAvatar(avatar)
                if (bytes != null && bytes.isNotEmpty()) {
                    broadcastToWatches(context, WearProtocol.PATH_CALL_AVATAR, bytes, "WEAR_AVATAR", "bytes=${bytes.size}")
                }
            }
        }
    }

    fun sendOngoingCall(
        context: Context,
        token: String,
        origin: CallOrigin,
        callerName: String,
        canHangup: Boolean,
        avatar: Bitmap? = null,
        hasBtHeadset: Boolean = false,
        btHeadsetName: String = ""
    ) {
        val payload = JSONObject().apply {
            put("token", token)
            put("origin", origin.name)
            put("callerName", callerName)
            put("canHangup", canHangup)
            put("startedAtMs", System.currentTimeMillis())
            put("hasBtHeadset", hasBtHeadset)
            put("btHeadsetName", btHeadsetName)
        }.toString().toByteArray(Charsets.UTF_8)

        broadcastToWatches(
            context,
            WearProtocol.PATH_CALL_ONGOING,
            payload,
            "WEAR_ONGOING",
            "caller=$callerName, btHeadset=$hasBtHeadset($btHeadsetName)"
        )

        if (avatar != null) {
            executor.execute {
                val bytes = encodeAvatar(avatar)
                if (bytes != null && bytes.isNotEmpty()) {
                    broadcastToWatches(context, WearProtocol.PATH_CALL_AVATAR, bytes, "WEAR_AVATAR", "bytes=${bytes.size}")
                }
            }
        }
    }

    fun sendAudioState(
        context: Context,
        hasBtHeadset: Boolean,
        btHeadsetName: String
    ) {
        val payload = JSONObject().apply {
            put("hasBtHeadset", hasBtHeadset)
            put("btHeadsetName", btHeadsetName)
        }.toString().toByteArray(Charsets.UTF_8)
        broadcastToWatches(
            context,
            WearProtocol.PATH_CALL_AUDIO_STATE,
            payload,
            "WEAR_AUDIO_STATE",
            "btHeadset=$hasBtHeadset($btHeadsetName)"
        )
    }

    fun sendCallEnded(
        context: Context,
        origin: CallOrigin
    ) {
        val payload = JSONObject().apply {
            put("origin", origin.name)
            put("endedAtMs", System.currentTimeMillis())
        }.toString().toByteArray(Charsets.UTF_8)

        broadcastToWatches(context, WearProtocol.PATH_CALL_ENDED, payload, "WEAR_ENDED", "origin=${origin.name}")
    }

    fun sendPong(context: Context, nodeId: String) {
        val appCtx = context.applicationContext
        Wearable.getMessageClient(appCtx)
            .sendMessage(nodeId, WearProtocol.PATH_PONG, "ok".toByteArray(Charsets.UTF_8))
    }

    fun queryConnectedWatches(context: Context, onResult: (List<String>) -> Unit) {
        val appCtx = context.applicationContext
        Wearable.getNodeClient(appCtx).connectedNodes
            .addOnSuccessListener { nodes ->
                onResult(nodes.map { it.displayName.ifBlank { it.id } })
            }
            .addOnFailureListener {
                onResult(emptyList())
            }
    }

    /**
     * 同時查詢已藍牙連線的 Galaxy Watch 與是否已安裝手錶端 WatchLineFix（透過 Wear CapabilityClient）。
     */
    fun queryWatchInstallStatus(context: Context, onResult: (WatchInstallStatus) -> Unit) {
        val appCtx = context.applicationContext
        Wearable.getNodeClient(appCtx).connectedNodes
            .addOnSuccessListener { nodes ->
                val connectedNames = nodes.map { it.displayName.ifBlank { it.id } }
                if (nodes.isEmpty()) {
                    onResult(WatchInstallStatus())
                    return@addOnSuccessListener
                }
                Wearable.getCapabilityClient(appCtx)
                    .getCapability(CAPABILITY_WEAR_APP, CapabilityClient.FILTER_REACHABLE)
                    .addOnSuccessListener { capInfo ->
                        val installedIds = capInfo.nodes.map { it.id }.toSet()
                        val installedNames = nodes.filter { it.id in installedIds }
                            .map { it.displayName.ifBlank { it.id } }
                        val missingIds = nodes.filter { it.id !in installedIds }.map { it.id }
                        onResult(
                            WatchInstallStatus(
                                connectedWatchNames = connectedNames,
                                installedWatchNames = installedNames,
                                missingAppNodeIds = missingIds
                            )
                        )
                    }
                    .addOnFailureListener {
                        onResult(
                            WatchInstallStatus(
                                connectedWatchNames = connectedNames,
                                missingAppNodeIds = nodes.map { it.id }
                            )
                        )
                    }
            }
            .addOnFailureListener {
                onResult(WatchInstallStatus())
            }
    }

    fun sendPreviewCallToWatch(context: Context) {
        sendIncomingCall(
            context = context,
            token = "preview_${System.currentTimeMillis()}",
            origin = CallOrigin.LINE,
            callerName = "WatchLineFix 預覽",
            subtitle = "LINE 語音來電測試",
            isVideo = false,
            canAccept = true,
            canDecline = true,
            avatar = null
        )
    }

    private fun broadcastToWatches(
        context: Context,
        path: String,
        payload: ByteArray,
        logEvent: String,
        detail: String
    ) {
        val appCtx = context.applicationContext
        val snapshot = cachedNodes
        if (snapshot.isNotEmpty()) {
            // 使用快取節點零延遲直發，同時在背景刷新節點清單
            sendToNodes(appCtx, snapshot, path, payload, logEvent, detail)
            refreshConnectedNodes(appCtx)
            return
        }

        Wearable.getNodeClient(appCtx).connectedNodes
            .addOnSuccessListener { nodes ->
                val mapped = nodes.map { CachedNode(it.id, it.displayName.ifBlank { it.id }) }
                cachedNodes = mapped
                if (mapped.isEmpty()) {
                    CallEventLogger.log(
                        source = "WEAR_BRIDGE",
                        event = "${logEvent}_NO_NODE",
                        packageName = appCtx.packageName,
                        summary = "未偵測到已連線的 Wear OS 手錶節點（$path）",
                        details = detail
                    )
                    return@addOnSuccessListener
                }
                sendToNodes(appCtx, mapped, path, payload, logEvent, detail)
            }
            .addOnFailureListener { err ->
                CallEventLogger.log(
                    source = "WEAR_BRIDGE",
                    event = "NODE_QUERY_ERROR",
                    packageName = appCtx.packageName,
                    summary = "查詢 Wear 節點失敗",
                    details = err.message.orEmpty()
                )
            }
    }

    private fun sendToNodes(
        appCtx: Context,
        nodes: List<CachedNode>,
        path: String,
        payload: ByteArray,
        logEvent: String,
        detail: String
    ) {
        val messageClient = Wearable.getMessageClient(appCtx)
        nodes.forEach { node ->
            messageClient.sendMessage(node.id, path, payload)
                .addOnSuccessListener {
                    CallEventLogger.log(
                        source = "WEAR_BRIDGE",
                        event = logEvent,
                        packageName = appCtx.packageName,
                        summary = "已推送至手錶 ${node.displayName}：$path",
                        details = detail
                    )
                }
                .addOnFailureListener { err ->
                    cachedNodes = emptyList()
                    CallEventLogger.log(
                        source = "WEAR_BRIDGE",
                        event = "${logEvent}_ERROR",
                        packageName = appCtx.packageName,
                        summary = "推送至手錶失敗：$path",
                        details = err.message.orEmpty()
                    )
                }
        }
    }

    private fun refreshConnectedNodes(appCtx: Context) {
        Wearable.getNodeClient(appCtx).connectedNodes
            .addOnSuccessListener { nodes ->
                cachedNodes = nodes.map { CachedNode(it.id, it.displayName.ifBlank { it.id }) }
            }
    }

    private fun encodeAvatar(source: Bitmap): ByteArray? {
        return runCatching {
            val scaled = Bitmap.createScaledBitmap(source, 96, 96, true)
            val stream = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 68, stream)
            if (scaled !== source) scaled.recycle()
            stream.toByteArray()
        }.getOrNull()
    }
}
