package com.dndbypass.urgentring.screening

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import com.dndbypass.urgentring.data.AppCoroutineScope
import com.dndbypass.urgentring.data.DebugLogger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Plays a loud alert for an urgent call WITHOUT changing the phone's ringer mode or
 * Do Not Disturb state — the Silent/DND toggle stays exactly as the user left it, the
 * same way Google's "Find My Device" ring works.
 *
 * The first version of this class called AudioManager.setRingerMode() and
 * NotificationManager.setInterruptionFilter() to force RINGER_MODE_NORMAL and lift
 * DND system-wide. That worked (confirmed on-device) but visibly took the whole phone
 * out of Silent/DND for the override window, not just this one call — not what was
 * wanted. This version instead plays on the ALARM stream via
 * AudioAttributes.USAGE_ALARM, which the OS exempts from ringer-mode muting (alarms
 * still sound in Silent mode) and, for the common DND levels, from Do Not Disturb
 * filtering too — without touching either setting.
 *
 * Process-wide singleton: Telecom binds a fresh screening service per call, so the
 * "already playing" guard and the user's original alarm volume must not live in a
 * per-service instance. The original volume is also persisted (SharedPreferences, written
 * synchronously) before the volume is raised, and only when no override is already active,
 * so a second overlapping call can never save MAX as the "original". If the process dies
 * mid-alert, [restoreStaleOverride] puts the saved volume back at the next opportunity.
 *
 * Known limit: Android's strictest DND level ("Total Silence" /
 * ZEN_MODE_NO_INTERRUPTIONS) mutes the alarm stream as well, by design, with no
 * exception mechanism available to any app. That one DND level can't be bypassed this
 * way — see the platform-feasibility notes from earlier in this project.
 */
object RingerOverrideManager {
    private const val PREFS_NAME = "ringer_override_state"
    private const val KEY_SAVED_ALARM_VOLUME = "saved_alarm_volume"
    private const val IN_CALL_BEEP_MS = 600
    private const val IN_CALL_BEEP_RELEASE_DELAY_MS = 1_500L

    // Guarded by this object's monitor (@Synchronized).
    private var mediaPlayer: MediaPlayer? = null
    private var fallbackTone: ToneGenerator? = null

    @Synchronized
    fun overrideForUrgentCall(context: Context): Boolean {
        if (mediaPlayer != null || fallbackTone != null) return true // already playing for a call in flight

        val appContext = context.applicationContext
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val prefs = prefs(appContext)

        return runCatching {
            // Only save when no override is active (a stale saved value from a process that
            // died mid-alert is the real original and must be kept, not replaced by MAX).
            if (!prefs.contains(KEY_SAVED_ALARM_VOLUME)) {
                prefs.edit()
                    .putInt(KEY_SAVED_ALARM_VOLUME, audioManager.getStreamVolume(AudioManager.STREAM_ALARM))
                    .commit()
            }
            audioManager.setStreamVolume(
                AudioManager.STREAM_ALARM,
                audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM),
                0
            )

            val player = startPlayer(appContext)
            if (player != null) {
                mediaPlayer = player
            } else {
                // No playable ringtone/alarm/notification sound at all — fall back to a
                // generated ring tone on the alarm stream so the alert still sounds.
                fallbackTone = startFallbackTone(appContext)
            }
        }.onSuccess {
            DebugLogger.log(
                appContext,
                "Alarm-stream override playing (ringer mode / DND untouched): " +
                    "alarmVolume=${audioManager.getStreamVolume(AudioManager.STREAM_ALARM)} " +
                    "fallbackTone=${fallbackTone != null}"
            )
        }.onFailure {
            DebugLogger.log(appContext, "Alarm-stream override FAILED (${it.javaClass.simpleName}): ${it.message}")
            restoreSavedVolume(appContext, audioManager, prefs)
        }.isSuccess
    }

    @Synchronized
    fun restore(context: Context) {
        val appContext = context.applicationContext
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val prefs = prefs(appContext)
        val hadOverride = mediaPlayer != null || fallbackTone != null || prefs.contains(KEY_SAVED_ALARM_VOLUME)
        if (!hadOverride) return

        releasePlayers()
        restoreSavedVolume(appContext, audioManager, prefs)
        DebugLogger.log(appContext, "Alarm-stream override stopped, alarm volume restored")
    }

    /**
     * Restores an alarm volume left raised by a process that died mid-alert. Does nothing
     * while an override is playing in this process. Returns true if a stale volume was restored.
     */
    @Synchronized
    fun restoreStaleOverride(context: Context): Boolean {
        if (mediaPlayer != null || fallbackTone != null) return false
        val appContext = context.applicationContext
        val prefs = prefs(appContext)
        if (!prefs.contains(KEY_SAVED_ALARM_VOLUME)) return false
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        restoreSavedVolume(appContext, audioManager, prefs)
        DebugLogger.log(appContext, "Restored alarm volume left raised by an interrupted alert")
        return true
    }

    /**
     * A short, in-call-volume beep used instead of the max-volume alarm when the user is
     * already on a call. Never touches the alarm volume. Returns whether the beep started.
     */
    fun playInCallBeep(context: Context): Boolean {
        val appContext = context.applicationContext
        return runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 80)
            val started = tone.startTone(ToneGenerator.TONE_PROP_BEEP2, IN_CALL_BEEP_MS)
            AppCoroutineScope.io.launch {
                delay(IN_CALL_BEEP_RELEASE_DELAY_MS)
                runCatching { tone.release() }
            }
            started
        }.onFailure {
            DebugLogger.log(appContext, "In-call beep FAILED (${it.javaClass.simpleName}): ${it.message}")
        }.getOrDefault(false)
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun restoreSavedVolume(context: Context, audioManager: AudioManager, prefs: SharedPreferences) {
        if (!prefs.contains(KEY_SAVED_ALARM_VOLUME)) return
        val saved = prefs.getInt(KEY_SAVED_ALARM_VOLUME, -1)
        runCatching {
            if (saved >= 0) audioManager.setStreamVolume(AudioManager.STREAM_ALARM, saved, 0)
        }.onFailure {
            DebugLogger.log(context, "Alarm-stream volume restore FAILED: ${it.message}")
        }
        prefs.edit().remove(KEY_SAVED_ALARM_VOLUME).commit()
    }

    private fun releasePlayers() {
        mediaPlayer?.let { player ->
            runCatching { player.stop() }
            runCatching { player.release() }
        }
        mediaPlayer = null
        fallbackTone?.let { tone ->
            runCatching { tone.stopTone() }
            runCatching { tone.release() }
        }
        fallbackTone = null
    }

    // The default ringtone may be "None" (common for people who keep their phone silent) or
    // point at a deleted file, so try the actual ringtone, then alarm, then notification sound,
    // then any valid ringtone. Each failed player is released before trying the next.
    private fun startPlayer(context: Context): MediaPlayer? {
        for (uri in candidateSoundUris(context)) {
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                player.setDataSource(context, uri)
                player.isLooping = true
                player.prepare()
                player.start()
                return player
            } catch (e: Exception) {
                DebugLogger.log(context, "Alert sound $uri unusable (${e.javaClass.simpleName}) — trying next")
                runCatching { player.release() }
            }
        }
        return null
    }

    private fun candidateSoundUris(context: Context): List<Uri> = listOfNotNull(
        runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE) }.getOrNull(),
        runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM) }.getOrNull(),
        runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_NOTIFICATION) }.getOrNull(),
        runCatching { RingtoneManager.getValidRingtoneUri(context) }.getOrNull()
    ).distinct()

    private fun startFallbackTone(context: Context): ToneGenerator {
        val tone = ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME)
        // TONE_SUP_RINGTONE repeats until stopTone().
        if (!tone.startTone(ToneGenerator.TONE_SUP_RINGTONE)) {
            runCatching { tone.release() }
            error("No alert sound available")
        }
        DebugLogger.log(context, "No playable ringtone/alarm sound — using generated fallback tone")
        return tone
    }
}
