package com.telgame.mathbattle.ui

import android.content.Context
import com.telgame.mathbattle.core.Decision
import com.telgame.mathbattle.core.DecisionReason
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground-app gate: which packages count as "Telegram".
 * Official builds: org.telegram.messenger, webk.telegram.messenger.
 * In practice users also run forks/clients whose package ids differ
 * (e.g. org.telegram.plus, Telegram X builds, messenger.web builds),
 * so any package id containing "telegram" is accepted. The gate is
 * still meaningful: the user must explicitly enable our accessibility
 * service, and we only ever act while such a client is in front.
 */
object TelegramPackages {
    val IDS = setOf(
        "org.telegram.messenger",     // Telegram (official Android)
        "webk.telegram.messenger"     // Telegram WebK-based client build
    )

    fun isTelegram(pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        if (pkg in IDS) return true
        return pkg.lowercase().contains("telegram")
    }
}

/** SharedPreferences-backed settings. Defaults are the SAFE ones. */
object SettingsStore {
    private const val PREFS = "mathbattle_settings"
    private const val KEY_AUTO_TAP = "auto_tap"
    private const val KEY_OVERLAY = "overlay_enabled"
    private const val KEY_RECORD_VIDEO = "record_video"

    @Volatile
    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** Factory default OFF = dry-run (report only, never tap). */
    var autoTap: Boolean
        get() = prefs?.getBoolean(KEY_AUTO_TAP, false) ?: false
        set(v) { prefs?.edit()?.putBoolean(KEY_AUTO_TAP, v)?.apply() }

    /** Optional floating HUD. Default OFF (no overlay permission requested). */
    var overlayEnabled: Boolean
        get() = prefs?.getBoolean(KEY_OVERLAY, false) ?: false
        set(v) { prefs?.edit()?.putBoolean(KEY_OVERLAY, v)?.apply() }

    /** Optional in-app screen-video recording (MP4 next to the capture).
     *  Default OFF. When ON, capture also records a video file so the user
     *  does not need the system screen recorder (which would fight over
     *  the single MediaProjection session and stop our capture). */
    var recordVideo: Boolean
        get() = prefs?.getBoolean(KEY_RECORD_VIDEO, false) ?: false
        set(v) { prefs?.edit()?.putBoolean(KEY_RECORD_VIDEO, v)?.apply() }
}

data class LogEntry(val time: String, val message: String)

/**
 * Tiny volatile UI state (no coroutines/StateFlow, to keep the APK small).
 * Written from the capture/accessibility threads, read by the UI polling
 * loop in MainActivity. All fields are @Volatile for cross-thread visibility.
 */
object AppState {
    @Volatile var capturing: Boolean = false
    @Volatile var foregroundPackage: String? = null
    @Volatile var lastDecision: Decision? = null
    @Volatile var lastOcrText: String = ""

    private val entries = mutableListOf<LogEntry>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(message: String) {
        val entry = synchronized(timeFormat) {
            LogEntry(timeFormat.format(Date()), message)
        }
        synchronized(entries) {
            entries.add(entry)
            while (entries.size > 200) entries.removeAt(0)
        }
    }

    fun logEntries(): List<LogEntry> = synchronized(entries) { entries.toList() }

    fun clearLogs() {
        synchronized(entries) { entries.clear() }
    }
}

fun DecisionReason.faLabel(): String = when (this) {
    DecisionReason.OK_CONFIRMED -> "تأیید شد — تپ انجام می‌شود"
    DecisionReason.FOREGROUND_NOT_TELEGRAM -> "تلگرام در پیش‌زمینه نیست"
    DecisionReason.AMBIGUOUS_EQUATION -> "چند معادله/علامت مساوی — نامطمئن"
    DecisionReason.NO_EQUATION -> "معادله‌ای پیدا نشد"
    DecisionReason.ALREADY_ANSWERED -> "این سؤال قبلاً پاسخ داده شده"
    DecisionReason.LOW_OCR_CONFIDENCE -> "اطمینان تشخیص پایین است"
    DecisionReason.BUTTONS_NOT_FOUND -> "هر دو دکمه پیدا نشدند"
    DecisionReason.BUTTON_IDENTITY_CONFLICT -> "هویت دکمه‌ها متناقض است"
    DecisionReason.LOW_BUTTON_CONFIDENCE -> "اطمینان تشخیص دکمه پایین است"
    DecisionReason.BUTTONS_TOO_CLOSE -> "دکمه‌ها بیش از حد نزدیک‌اند"
    DecisionReason.COOLDOWN -> "دوران خنک‌سازی پس از تپ قبلی"
    DecisionReason.WAITING_STABLE_FRAMES -> "در انتظار فریم پایدار دوم…"
    DecisionReason.AUTO_TAP_DISABLED_DRY_RUN -> "حالت آزمایشی (بدون تپ): فقط گزارش"
}
