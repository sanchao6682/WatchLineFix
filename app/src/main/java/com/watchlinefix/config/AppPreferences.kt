package com.watchlinefix.config

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class BridgeMode {
    /** 穩定預設：配合關閉 Galaxy Wearable 原生「電話」通知，由本 App 橋接真實電信來電與未接提醒 */
    MODE_A_SMART_BRIDGE,

    /** 實驗模式：將 LINE 來電注入 Android Telecom ConnectionService */
    MODE_B_TELECOM_PROXY
}

enum class TelecomAccountType {
    /** 系統自管 VoIP 通話帳戶（免進電話設定手動啟用，但部分三星版本未必送 HFP） */
    SELF_MANAGED,

    /** 標準通話供應商帳戶（會走系統 Telecom/HFP，需於「通話帳戶」手動啟用） */
    CALL_PROVIDER
}

data class AppSettings(
    val enabled: Boolean = true,
    val mode: BridgeMode = BridgeMode.MODE_A_SMART_BRIDGE,
    val useWearCompanionApp: Boolean = true,
    val autoRouteAudioToWatch: Boolean = true,
    val bridgeCellularCalls: Boolean = false,
    val bridgeMissedCellularCalls: Boolean = false,
    val enhanceLineNotifications: Boolean = false,
    val useNativeCallStyleUi: Boolean = false,
    val telecomAccountType: TelecomAccountType = TelecomAccountType.SELF_MANAGED,
    val releaseTelecomImmediatelyOnAnswer: Boolean = true,
    val verboseDiagnostics: Boolean = false
)

object AppPreferences {
    private const val PREF_NAME = "watch_line_fix_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_MODE = "mode"
    private const val KEY_WEAR_COMPANION = "use_wear_companion_app"
    private const val KEY_AUTO_ROUTE_WATCH_AUDIO = "auto_route_audio_to_watch"
    private const val KEY_BRIDGE_CELLULAR = "bridge_cellular_calls"
    private const val KEY_BRIDGE_MISSED = "bridge_missed_cellular_calls"
    private const val KEY_ENHANCE_LINE = "enhance_line_notifications"
    private const val KEY_NATIVE_CALL_STYLE = "use_native_call_style_ui"
    private const val KEY_TELECOM_TYPE = "telecom_account_type"
    private const val KEY_RELEASE_TELECOM_ON_ANSWER = "release_telecom_on_answer"
    private const val KEY_VERBOSE_DIAGNOSTICS = "verbose_diagnostics"

    private lateinit var prefs: SharedPreferences
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        _settings.value = loadFromPrefs()
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        if (::prefs.isInitialized) {
            prefs.edit()
                .putBoolean(KEY_ENABLED, next.enabled)
                .putString(KEY_MODE, next.mode.name)
                .putBoolean(KEY_WEAR_COMPANION, next.useWearCompanionApp)
                .putBoolean(KEY_AUTO_ROUTE_WATCH_AUDIO, next.autoRouteAudioToWatch)
                .putBoolean(KEY_BRIDGE_CELLULAR, next.bridgeCellularCalls)
                .putBoolean(KEY_BRIDGE_MISSED, next.bridgeMissedCellularCalls)
                .putBoolean(KEY_ENHANCE_LINE, next.enhanceLineNotifications)
                .putBoolean(KEY_NATIVE_CALL_STYLE, next.useNativeCallStyleUi)
                .putString(KEY_TELECOM_TYPE, next.telecomAccountType.name)
                .putBoolean(KEY_RELEASE_TELECOM_ON_ANSWER, next.releaseTelecomImmediatelyOnAnswer)
                .putBoolean(KEY_VERBOSE_DIAGNOSTICS, next.verboseDiagnostics)
                .apply()
        }
    }

    private fun loadFromPrefs(): AppSettings {
        val mode = prefs.getString(KEY_MODE, null)
            ?.let { runCatching { BridgeMode.valueOf(it) }.getOrNull() }
            ?: BridgeMode.MODE_A_SMART_BRIDGE

        val telecomType = prefs.getString(KEY_TELECOM_TYPE, null)
            ?.let { runCatching { TelecomAccountType.valueOf(it) }.getOrNull() }
            ?: TelecomAccountType.SELF_MANAGED

        return AppSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            mode = mode,
            useWearCompanionApp = prefs.getBoolean(KEY_WEAR_COMPANION, true),
            autoRouteAudioToWatch = prefs.getBoolean(KEY_AUTO_ROUTE_WATCH_AUDIO, true),
            bridgeCellularCalls = prefs.getBoolean(KEY_BRIDGE_CELLULAR, false),
            bridgeMissedCellularCalls = prefs.getBoolean(KEY_BRIDGE_MISSED, false),
            enhanceLineNotifications = prefs.getBoolean(KEY_ENHANCE_LINE, false),
            useNativeCallStyleUi = prefs.getBoolean(KEY_NATIVE_CALL_STYLE, false),
            telecomAccountType = telecomType,
            releaseTelecomImmediatelyOnAnswer = prefs.getBoolean(KEY_RELEASE_TELECOM_ON_ANSWER, true),
            verboseDiagnostics = prefs.getBoolean(KEY_VERBOSE_DIAGNOSTICS, false)
        )
    }
}
