package com.example.audio

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Hafif kısa "tık" sesi ve tek dokunuş onay titreşimi yöneticisi.
 */
class HapticAndAudioCueManager(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val toneGenerator: ToneGenerator? = runCatching {
        ToneGenerator(AudioManager.STREAM_SYSTEM, 28)
    }.getOrNull()

    fun playTapHaptic() {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(14L, 75))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(14L)
            }
        }
    }

    fun playFocusTick() {
        runCatching {
            audioManager?.playSoundEffect(AudioManager.FX_KEY_CLICK, 0.35f)
        }.onFailure {
            runCatching { toneGenerator?.startTone(ToneGenerator.TONE_PROP_ACK, 18) }
        }
    }

    fun release() {
        runCatching { toneGenerator?.release() }
    }
}
