package local.soundmodem.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private const val CHUNK = 2048

/** 48kHz MONO PCM_FLOAT 播放；取消协程即停止。须在后台线程调用。 */
suspend fun playPcm(samples: FloatArray, sampleRate: Int, onProgress: (Float) -> Unit) {
    val minBytes = AudioTrack.getMinBufferSize(
        sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT,
    )
    check(minBytes > 0) { "设备不支持 ${sampleRate}Hz float 播放" }
    val bufferBytes = max(minBytes, CHUNK * Float.SIZE_BYTES * 2)
    val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setBufferSizeInBytes(bufferBytes)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
    try {
        check(track.state == AudioTrack.STATE_INITIALIZED) { "AudioTrack 初始化失败" }
        track.play()
        // 尾部静音垫满一个缓冲区，保证短波形也能开播并完整放完。
        val data = samples.copyOf(samples.size + bufferBytes / Float.SIZE_BYTES)
        var offset = 0
        while (offset < data.size) {
            coroutineContext.ensureActive()
            val n = track.write(data, offset, minOf(CHUNK, data.size - offset), AudioTrack.WRITE_BLOCKING)
            check(n >= 0) { "AudioTrack 写入失败：$n" }
            offset += n
            onProgress((track.playbackHeadPosition.toFloat() / samples.size).coerceIn(0f, 1f))
        }
        var waitedMs = 0
        while (track.playbackHeadPosition < samples.size && waitedMs < 2000) {
            delay(20)
            waitedMs += 20
            onProgress((track.playbackHeadPosition.toFloat() / samples.size).coerceIn(0f, 1f))
        }
    } finally {
        runCatching {
            track.pause()
            track.flush()
        }
        track.release()
    }
}

/**
 * 48kHz MONO PCM_FLOAT 录音，每次读 2048 采样；取消协程即停止。
 * 调用前必须已获得 RECORD_AUDIO。
 */
@SuppressLint("MissingPermission")
suspend fun recordPcm(sampleRate: Int, onFrame: suspend (FloatArray) -> Unit) {
    val minBytes = AudioRecord.getMinBufferSize(
        sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT,
    )
    check(minBytes > 0) { "设备不支持 ${sampleRate}Hz float 录音" }
    val format = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
        .setSampleRate(sampleRate)
        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
        .build()
    // VOICE_RECOGNITION 通常不做降噪/AGC，避免单音载波被当噪声压掉。
    val record = AudioRecord.Builder()
        .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        .setAudioFormat(format)
        .setBufferSizeInBytes(max(minBytes, CHUNK * Float.SIZE_BYTES * 4))
        .build()
    try {
        check(record.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord 初始化失败" }
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "麦克风被占用" }
        val buffer = FloatArray(CHUNK)
        while (true) {
            coroutineContext.ensureActive()
            val n = record.read(buffer, 0, CHUNK, AudioRecord.READ_BLOCKING)
            check(n >= 0) { "录音读取失败：$n" }
            if (n > 0) onFrame(buffer.copyOf(n))
        }
    } finally {
        runCatching { record.stop() }
        record.release()
    }
}
