package ch.monassistant.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Normal phone media audio engine for Gemini Live API:
 * - Captures 16 kHz 16-bit mono PCM from the microphone (with AcousticEchoCanceler when available).
 * - Plays 24 kHz 16-bit mono PCM using AudioAttributes.USAGE_MEDIA + CONTENT_TYPE_SPEECH
 *   (strictly normal media audio, never VOICE_COMMUNICATION / phone-call speakerphone mode).
 * - Supports live mute gate (immediately silences/flushes AudioTrack and drops incoming audio),
 *   mic pause/resume, barge-in flush, and normalized RMS audio level flow (0f..1f).
 */
class MediaAudioEngine {

    private val _isMutedFlow = MutableStateFlow(false)
    val isMutedFlow: StateFlow<Boolean> = _isMutedFlow.asStateFlow()

    private val _audioLevelFlow = MutableStateFlow(0f)
    val audioLevelFlow: StateFlow<Float> = _audioLevelFlow.asStateFlow()

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val playbackGeneration = AtomicInteger(0)

    private val playbackLock = Any()
    private val playbackQueue = LinkedBlockingQueue<QueuedAudio>()

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var captureThread: Thread? = null

    @Volatile
    private var playbackThread: Thread? = null

    private data class QueuedAudio(
        val generation: Int,
        val pcm24k: ByteArray
    )

    @SuppressLint("MissingPermission")
    fun start(
        onAudioCaptured: (ByteArray) -> Unit,
        onError: (String) -> Unit = {}
    ): Boolean {
        if (running.getAndSet(true)) return true

        playbackQueue.clear()
        playbackGeneration.incrementAndGet()

        val minRecordBuffer = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).let { if (it > 0) it else DEFAULT_CAPTURE_READ_BYTES * 4 }
        val recordBufferSize = maxOf(minRecordBuffer * 2, DEFAULT_CAPTURE_READ_BYTES * 6)

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recordBufferSize
            )
        } catch (se: SecurityException) {
            running.set(false)
            onError("Permission microphone requise pour écouter.")
            return false
        } catch (t: Throwable) {
            running.set(false)
            onError("Impossible d'ouvrir le microphone.")
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            running.set(false)
            onError("Microphone indisponible sur cet appareil.")
            return false
        }

        audioRecord = record
        attachEchoCanceler(record.audioSessionId)

        val track = createMediaAudioTrack()
        if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track?.release() }
            stopRecordOnly()
            runCatching { record.release() }
            audioRecord = null
            running.set(false)
            onError("Sortie audio indisponible.")
            return false
        }
        synchronized(playbackLock) {
            audioTrack = track
            if (!muted.get()) {
                runCatching { track.play() }
            }
        }

        captureThread = thread(start = true, isDaemon = true, name = "MonAssistant-MicCapture") {
            captureLoop(record, onAudioCaptured, onError)
        }

        playbackThread = thread(start = true, isDaemon = true, name = "MonAssistant-MediaPlay") {
            playbackLoop()
        }
        return true
    }

    fun enqueueOutputAudio(pcm24kBytes: ByteArray) {
        if (!running.get() || muted.get() || pcm24kBytes.isEmpty()) return
        playbackQueue.offer(
            QueuedAudio(
                generation = playbackGeneration.get(),
                pcm24k = pcm24kBytes
            )
        )
    }

    fun setMuted(mute: Boolean) {
        muted.set(mute)
        _isMutedFlow.value = mute
        if (mute) {
            flushPlayback()
        } else {
            synchronized(playbackLock) {
                val track = audioTrack ?: return@synchronized
                if (running.get() && track.state == AudioTrack.STATE_INITIALIZED) {
                    runCatching {
                        track.setVolume(1f)
                        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            track.play()
                        }
                    }
                }
            }
        }
    }

    fun setPaused(pause: Boolean) {
        paused.set(pause)
        if (pause) {
            _audioLevelFlow.value = 0f
        }
    }

    fun flushPlayback() {
        playbackGeneration.incrementAndGet()
        playbackQueue.clear()
        synchronized(playbackLock) {
            val track = audioTrack ?: return@synchronized
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                runCatching {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                    }
                    track.flush()
                }
            }
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) {
            _audioLevelFlow.value = 0f
            return
        }

        playbackGeneration.incrementAndGet()
        playbackQueue.clear()
        _audioLevelFlow.value = 0f

        // Stop AudioRecord cleanly; actual release happens in captureLoop's finally block
        // so read() never races with native release().
        stopRecordOnly()
        captureThread?.interrupt()
        playbackThread?.interrupt()
        captureThread = null
        playbackThread = null

        // AudioTrack release runs after playbackLoop exits (or immediately if no loop).
        releaseTrack()
    }

    private fun attachEchoCanceler(audioSessionId: Int) {
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                val aec = AcousticEchoCanceler.create(audioSessionId)
                if (aec != null) {
                    aec.enabled = true
                    echoCanceler = aec
                }
            }
        }
    }

    private fun createMediaAudioTrack(): AudioTrack? {
        return runCatching {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(OUTPUT_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val minTrackBuffer = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).let { if (it > 0) it else OUTPUT_SAMPLE_RATE / 5 * 2 }

            val bufferBytes = maxOf(minTrackBuffer * 2, OUTPUT_SAMPLE_RATE / 5 * 2)

            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull()
    }

    private fun captureLoop(
        record: AudioRecord,
        onAudioCaptured: (ByteArray) -> Unit,
        onError: (String) -> Unit
    ) {
        val readBuffer = ByteArray(DEFAULT_CAPTURE_READ_BYTES)
        try {
            record.startRecording()
            while (running.get() && !Thread.currentThread().isInterrupted) {
                val readCount = record.read(readBuffer, 0, readBuffer.size)
                if (readCount > 0) {
                    if (paused.get()) {
                        _audioLevelFlow.value = 0f
                    } else {
                        val level = computeNormalizedRms(readBuffer, readCount)
                        _audioLevelFlow.value = level
                        onAudioCaptured(readBuffer.copyOf(readCount))
                    }
                } else if (readCount == AudioRecord.ERROR_INVALID_OPERATION ||
                    readCount == AudioRecord.ERROR_DEAD_OBJECT
                ) {
                    if (running.get()) {
                        onError("La capture micro a été interrompue.")
                    }
                    break
                }
            }
        } catch (_: InterruptedException) {
            // Normal shutdown
        } catch (_: Throwable) {
            if (running.get()) {
                onError("Erreur audio pendant l'écoute.")
            }
        } finally {
            _audioLevelFlow.value = 0f
            runCatching {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop()
                }
            }
            runCatching { record.release() }
            if (audioRecord === record) {
                audioRecord = null
            }
        }
    }

    private fun playbackLoop() {
        while (running.get() && !Thread.currentThread().isInterrupted) {
            val item = try {
                playbackQueue.poll(120, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            } ?: continue

            if (!running.get() || muted.get() || item.generation != playbackGeneration.get()) {
                continue
            }

            writeChunkSafely(item)
        }
    }

    private fun writeChunkSafely(item: QueuedAudio) {
        val pcm = item.pcm24k
        var offset = 0
        while (offset < pcm.size &&
            running.get() &&
            !muted.get() &&
            item.generation == playbackGeneration.get()
        ) {
            val chunkLen = minOf(PLAYBACK_SLICE_BYTES, pcm.size - offset)
            synchronized(playbackLock) {
                if (!running.get() || muted.get() || item.generation != playbackGeneration.get()) {
                    return
                }
                val track = audioTrack ?: return
                if (track.state != AudioTrack.STATE_INITIALIZED) return
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching {
                        track.setVolume(1f)
                        track.play()
                    }
                }
                val written = runCatching {
                    track.write(pcm, offset, chunkLen, AudioTrack.WRITE_NON_BLOCKING)
                }.getOrDefault(-1)
                if (written < 0) {
                    return
                }
                if (written == 0) {
                    // Track buffer full; release lock and yield briefly so flushPlayback()/stop() never block UI thread.
                    try {
                        Thread.sleep(10L)
                    } catch (_: InterruptedException) {
                        return
                    }
                } else {
                    offset += written
                }
            }
        }
    }

    private fun stopRecordOnly() {
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        val record = audioRecord
        if (record != null) {
            runCatching {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop()
                }
            }
        }
    }

    private fun releaseTrack() {
        synchronized(playbackLock) {
            val track = audioTrack
            audioTrack = null
            if (track != null) {
                runCatching {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                    }
                    track.flush()
                }
                runCatching { track.release() }
            }
        }
    }

    companion object {
        const val INPUT_SAMPLE_RATE = 16_000
        const val OUTPUT_SAMPLE_RATE = 24_000
        private const val DEFAULT_CAPTURE_READ_BYTES = 1280 // 40 ms @ 16 kHz 16-bit mono
        private const val PLAYBACK_SLICE_BYTES = 2400 // 50 ms @ 24 kHz 16-bit mono

        /**
         * Computes a normalized RMS level in [0f..1f] from little-endian signed 16-bit PCM bytes.
         */
        fun computeNormalizedRms(pcm16LeBytes: ByteArray, length: Int = pcm16LeBytes.size): Float {
            val usableBytes = minOf(length, pcm16LeBytes.size) and 0x7FFFFFFE
            if (usableBytes < 2) return 0f

            var sumSquares = 0.0
            var i = 0
            while (i < usableBytes) {
                val low = pcm16LeBytes[i].toInt() and 0xFF
                val high = pcm16LeBytes[i + 1].toInt()
                val sample = ((high shl 8) or low).toDouble()
                sumSquares += sample * sample
                i += 2
            }

            val sampleCount = usableBytes / 2
            val rms = sqrt(sumSquares / sampleCount)
            if (rms < 80.0) return 0f

            val db = 20.0 * log10(rms / 32768.0)
            // Map [-54 dB .. -10 dB] to [0f .. 1f]
            return ((db + 54.0) / 44.0).toFloat().coerceIn(0f, 1f)
        }
    }
}
