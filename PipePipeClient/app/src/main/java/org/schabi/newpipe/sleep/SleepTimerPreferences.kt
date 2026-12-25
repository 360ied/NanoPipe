package org.schabi.newpipe.sleep

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R
import java.util.Calendar
import java.util.concurrent.TimeUnit

/** The settings of the sleep timer. They are remembered between uses and edited in its dialog. */
class SleepTimerPreferences(context: Context) {

    private val context = context.applicationContext
    private val prefs = PreferenceManager.getDefaultSharedPreferences(this.context)

    var mode: SleepTimerMode
        get() = SleepTimerMode.entries
            .firstOrNull { it.name == prefs.getString(key(R.string.sleep_timer_mode_key), null) }
            ?: SleepTimerMode.TIME
        set(value) = prefs.edit { putString(key(R.string.sleep_timer_mode_key), value.name) }

    /** Minutes. Stored as a string, as it always was since this used to be a list preference. */
    private var minutes: Int
        get() = prefs.getString(key(R.string.sleep_timer_length_key), null)
            ?.toIntOrNull()?.takeIf { it in 1..MAX_AMOUNT } ?: DEFAULT_MINUTES
        set(value) = prefs.edit {
            putString(key(R.string.sleep_timer_length_key), value.toString())
        }

    private var videos: Int
        get() = prefs.getInt(key(R.string.sleep_timer_videos_key), DEFAULT_VIDEOS)
            .coerceIn(1, MAX_AMOUNT)
        set(value) = prefs.edit { putInt(key(R.string.sleep_timer_videos_key), value) }

    /** The last used amount of the current [mode], in minutes or videos. */
    var amount: Int
        get() = if (mode == SleepTimerMode.TIME) minutes else videos
        set(value) = if (mode == SleepTimerMode.TIME) minutes = value else videos = value

    var shakeToReset by BooleanPreference(R.string.sleep_timer_shake_to_reset_key, true)
    var vibrate by BooleanPreference(R.string.sleep_timer_vibrate_key, false)
    var autoEnable by BooleanPreference(R.string.sleep_timer_auto_enable_key, false)

    /** Minutes of the day. */
    var autoEnableFrom by MinuteOfDayPreference(R.string.sleep_timer_auto_enable_from_key, 22 * 60)
    var autoEnableTo by MinuteOfDayPreference(R.string.sleep_timer_auto_enable_to_key, 6 * 60)

    fun shouldAutoEnableNow(): Boolean {
        if (!autoEnable) {
            return false
        }
        val now = Calendar.getInstance()
        return SleepTimer.isInTimeRange(
            autoEnableFrom, autoEnableTo,
            now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        )
    }

    private fun key(keyRes: Int) = context.getString(keyRes)

    private inner class BooleanPreference(private val keyRes: Int, private val default: Boolean) {
        operator fun getValue(thisRef: Any?, property: Any?) =
            prefs.getBoolean(key(keyRes), default)

        operator fun setValue(thisRef: Any?, property: Any?, value: Boolean) =
            prefs.edit { putBoolean(key(keyRes), value) }
    }

    private inner class MinuteOfDayPreference(private val keyRes: Int, private val default: Int) {
        operator fun getValue(thisRef: Any?, property: Any?) =
            prefs.getInt(key(keyRes), default)

        operator fun setValue(thisRef: Any?, property: Any?, value: Int) =
            prefs.edit { putInt(key(keyRes), value) }
    }

    companion object {
        const val MAX_AMOUNT = 999
        private const val DEFAULT_MINUTES = 15
        private const val DEFAULT_VIDEOS = 1

        /** Converts minutes or videos, as shown to the user, to the unit of [SleepTimer]. */
        fun toTimerAmount(mode: SleepTimerMode, amount: Int): Long = when (mode) {
            SleepTimerMode.TIME -> TimeUnit.MINUTES.toMillis(amount.toLong())
            SleepTimerMode.VIDEOS -> amount.toLong()
        }
    }
}
