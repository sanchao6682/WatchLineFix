package com.watchlinefix.wear

object WearProtocol {
    const val PATH_CALL_INCOMING = "/watchlinefix/call/incoming"
    const val PATH_CALL_ONGOING = "/watchlinefix/call/ongoing"
    const val PATH_CALL_ENDED = "/watchlinefix/call/ended"
    const val PATH_CALL_AVATAR = "/watchlinefix/call/avatar"
    const val PATH_CALL_AUDIO_STATE = "/watchlinefix/call/audio_state"

    const val PATH_ACTION_ACCEPT = "/watchlinefix/action/accept"
    const val PATH_ACTION_DECLINE = "/watchlinefix/action/decline"
    const val PATH_ACTION_ROUTE_PHONE = "/watchlinefix/action/route_phone"
    const val PATH_ACTION_ROUTE_HEADSET = "/watchlinefix/action/route_headset"

    const val PATH_PING = "/watchlinefix/ping"
    const val PATH_PONG = "/watchlinefix/pong"
}
