package com.watchlinefix.wear

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject

object WatchPhoneSender {
    private const val TAG = "WatchLineFixWear"

    fun sendAccept(context: Context, token: String, origin: String) {
        val payload = JSONObject().apply {
            put("token", token)
            put("origin", origin)
        }.toString().toByteArray(Charsets.UTF_8)
        sendToPhone(context, WearProtocol.PATH_ACTION_ACCEPT, payload)
    }

    fun sendDecline(context: Context, token: String, origin: String) {
        val payload = JSONObject().apply {
            put("token", token)
            put("origin", origin)
        }.toString().toByteArray(Charsets.UTF_8)
        sendToPhone(context, WearProtocol.PATH_ACTION_DECLINE, payload)
    }

    fun sendRoutePhoneAudio(context: Context) {
        sendToPhone(context, WearProtocol.PATH_ACTION_ROUTE_PHONE, ByteArray(0))
    }

    fun sendRouteHeadsetAudio(context: Context) {
        sendToPhone(context, WearProtocol.PATH_ACTION_ROUTE_HEADSET, ByteArray(0))
    }

    fun sendPing(context: Context) {
        sendToPhone(context, WearProtocol.PATH_PING, "ping".toByteArray(Charsets.UTF_8))
    }

    private fun sendToPhone(context: Context, path: String, payload: ByteArray) {
        val appCtx = context.applicationContext
        Wearable.getNodeClient(appCtx).connectedNodes
            .addOnSuccessListener { nodes ->
                val client = Wearable.getMessageClient(appCtx)
                nodes.forEach { node ->
                    client.sendMessage(node.id, path, payload)
                        .addOnSuccessListener {
                            Log.i(TAG, "Sent $path to ${node.displayName}")
                        }
                        .addOnFailureListener { err ->
                            Log.w(TAG, "Failed $path: ${err.message}")
                        }
                }
            }
            .addOnFailureListener { err ->
                Log.w(TAG, "connectedNodes failed: ${err.message}")
            }
    }
}
