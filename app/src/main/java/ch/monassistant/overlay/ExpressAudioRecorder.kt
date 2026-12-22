package ch.monassistant.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Captures 16 kHz, 16-bit mono PCM audio via [AudioRecord] with RMS silence detection
 * (~1.8 s of silence after speech stops automatically, max 60 s) and clean cancellation.
 */
class ExpressAudioRecorder(
    private val context: Context
) {
    sealed interface CaptureResult {
        data class Success(val pcm16kBytes: ByteArray, val hadSpeech: Boolean) : CaptureResult
        data object Canceled : CaptureResult
        data object PermissionMissing : CaptureResult
        data class Error(val message: String) : CaptureResult
    }

    enum class SilenceDecision {
        CONTINUE,
        STOP_SILENCE_AFTER_SPEECH,
        STOP_NO_SPEECH_TIMEOUT,
        STOP_MAX_DURATION
    }

    class SilenceDetector(
        private val speechRmsThreshold: Double = SPEECH_RMS_THRESHOLD,
        private val silenceAfterSpeechMs: Long = SILENCE_AFTER_SPEECH_MS,
        private val noSpeechTimeoutMs: Long = NO_SPEECH_TIMEOUT_MS,
        private val maxDurationMs: Long = MAX_DURATION_MS,
        private val minSpeechDurationMs: Long = MIN_SPEECH_DURATION_MS
    ) {
        var hasDetectedSpeech: Boolean = false
            private set
        private var firstSpeechMs: Long = -1L
        private var lastSpeechMs: Long = -1L

        /** Niveau moyen de sa voix : un moteur ou une radio derrière lui reste bien en dessous. */
        private var voiceLevel: Double = speechRmsThreshold

        fun onFrame(rms: Double, elapsedMs: Long): SilenceDecision {
            if (elapsedMs >= maxDurationMs) {
                return SilenceDecision.STOP_MAX_DURATION
            }

            if (rms >= maxOf(speechRmsThreshold, voiceLevel * BACKGROUND_NOISE_RATIO)) {
                voiceLevel += (rms - voiceLevel) * VOICE_LEVEL_SMOOTHING
                if (!hasDetectedSpeech) {
                    hasDetectedSpeech = true
                    firstSpeechMs = elapsedMs
                }
                lastSpeechMs = elapsedMs
            }

            if (hasDetectedSpeech) {
                val speechSpan = lastSpeechMs - firstSpeechMs
                val silenceSpan = elapsedMs - lastSpeechMs
                if (elapsedMs >= minSpeechDurationMs &&
                    speechSpan >= 0L &&
                    silenceSpan >= silenceAfterSpeechMs
                ) {
                    return SilenceDecision.STOP_SILENCE_AFTER_SPEECH
                }
            } else if (elapsedMs >= noSpeechTimeoutMs) {
                return SilenceDecision.STOP_NO_SPEECH_TIMEOUT
            }

            return SilenceDecision.CONTINUE
        }
    }

    private val stopRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    fun stopAndFinish() {
        stopRequested.set(true)
    }

    fun cancel() {
        cancelRequested.set(true)
        stopRequested.set(true)
    }

    @SuppressLint("MissingPermission")
    suspend fun record(
        onAudioLevel: (Float) -> Unit = {}
    ): CaptureResult = withContext(Dispatchers.IO) {
        stopRequested.set(false)
        cancelRequested.set(false)

        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return@withContext CaptureResult.PermissionMissing
        }

        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) {
            return@withContext CaptureResult.Error("AudioRecord buffer unavailable")
        }

        val bufferBytes = maxOf(minBufBytes * 2, FRAME_SHORTS * 2 * 4)
        val audioRecord = createAudioRecord(bufferBytes)
            ?: return@withContext CaptureResult.Error("AudioRecord init failed")

        val pcmOut = ByteArrayOutputStream(SAMPLE_RATE_HZ * 2 * 6)
        val readBuffer = ShortArray(FRAME_SHORTS)
        val silenceDetector = SilenceDetector()
        val startedAtMs = SystemClock.uptimeMillis()

        try {
            audioRecord.startRecording()
            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                return@withContext CaptureResult.Error("AudioRecord failed to start")
            }

            while (isActive && !stopRequested.get() && !cancelRequested.get()) {
                val readCount = audioRecord.read(readBuffer, 0, readBuffer.size)
                if (readCount < 0) {
                    return@withContext CaptureResult.Error("AudioRecord read error ($readCount)")
                }
                if (readCount == 0) continue

                for (i in 0 until readCount) {
                    val sample = readBuffer[i].toInt()
                    pcmOut.write(sample and 0xFF)
                    pcmOut.write((sample shr 8) and 0xFF)
                }

                val rms = computeRms(readBuffer, readCount)
                val level = ((rms - 120.0) / 3200.0).toFloat().coerceIn(0f, 1f)
                onAudioLevel(level)

                val elapsedMs = SystemClock.uptimeMillis() - startedAtMs
                when (silenceDetector.onFrame(rms, elapsedMs)) {
                    SilenceDecision.CONTINUE -> Unit
                    SilenceDecision.STOP_SILENCE_AFTER_SPEECH,
                    SilenceDecision.STOP_NO_SPEECH_TIMEOUT,
                    SilenceDecision.STOP_MAX_DURATION -> break
                }
            }

            if (cancelRequested.get() || !isActive) {
                return@withContext CaptureResult.Canceled
            }

            return@withContext CaptureResult.Success(
                pcm16kBytes = pcmOut.toByteArray(),
                hadSpeech = silenceDetector.hasDetectedSpeech || stopRequested.get()
            )
        } catch (t: Throwable) {
            if (cancelRequested.get()) {
                return@withContext CaptureResult.Canceled
            }
            return@withContext CaptureResult.Error(t.message ?: "Recording error")
        } finally {
            try {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            } catch (_: IllegalStateException) {
            }
            try {
                audioRecord.release()
            } catch (_: Throwable) {
            }
            onAudioLevel(0f)
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val candidate = try {
                AudioRecord(
                    source,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
            } catch (_: Throwable) {
                null
            }
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            candidate?.release()
        }
        return null
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        private const val FRAME_SHORTS = 640 // 40 ms @ 16 kHz
        const val SPEECH_RMS_THRESHOLD = 420.0
        private const val BACKGROUND_NOISE_RATIO = 0.3
        private const val VOICE_LEVEL_SMOOTHING = 0.05
        const val SILENCE_AFTER_SPEECH_MS = 1_800L
        const val NO_SPEECH_TIMEOUT_MS = 8_000L
        const val MAX_DURATION_MS = 60_000L
        const val MIN_SPEECH_DURATION_MS = 450L

        fun computeRms(samples: ShortArray, count: Int): Double {
            if (count <= 0) return 0.0
            var sumSq = 0.0
            for (i in 0 until count) {
                val v = samples[i].toDouble()
                sumSq += v * v
            }
            return sqrt(sumSq / count)
        }
    }
}
