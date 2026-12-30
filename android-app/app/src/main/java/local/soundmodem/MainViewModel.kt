package local.soundmodem

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.soundmodem.audio.playPcm
import local.soundmodem.audio.recordPcm
import local.soundmodem.engine.Backends
import local.soundmodem.engine.Band
import local.soundmodem.engine.DemodStatus
import local.soundmodem.engine.FrameInfo
import local.soundmodem.engine.Json
import local.soundmodem.engine.LoopbackResult
import local.soundmodem.engine.SAMPLE_RATE

const val DEFAULT_TEXT = "HELLO RUST FSK 2026"

data class Telegram(val id: Long, val time: String, val band: Band, val text: String)

class MainViewModel : ViewModel() {
    private val backend = Backends.create()
    val isNative = backend.isNative

    var band by mutableStateOf(Band.AUDIBLE)
        private set
    var text by mutableStateOf(DEFAULT_TEXT)
        private set
    var frame by mutableStateOf<FrameInfo?>(null)
        private set

    var transmitting by mutableStateOf(false)
        private set
    var txProgress by mutableFloatStateOf(0f)
        private set
    var txError by mutableStateOf<String?>(null)
        private set

    var noiseLevel by mutableFloatStateOf(0.15f)
    var loopbackRunning by mutableStateOf(false)
        private set
    var loopback by mutableStateOf<LoopbackResult?>(null)
        private set
    var loopbackError by mutableStateOf<String?>(null)
        private set

    var listening by mutableStateOf(false)
        private set
    var status by mutableStateOf(DemodStatus())
        private set
    var rxError by mutableStateOf<String?>(null)
        private set
    val telegrams = mutableStateListOf<Telegram>()

    private var txJob: Job? = null
    private var rxJob: Job? = null
    private var loopbackJob: Job? = null
    private var nextId = 0L

    init {
        refreshFrame()
    }

    fun updateText(value: String) {
        if (value == text) return
        text = value
        clearLoopback()
        refreshFrame()
    }

    fun selectBand(value: Band) {
        if (value == band) return
        stopTransmit()
        stopListening()
        band = value
        clearLoopback()
        refreshFrame()
    }

    private fun clearLoopback() {
        loopbackJob?.cancel()
        loopbackRunning = false
        loopback = null
        loopbackError = null
    }

    private fun refreshFrame() {
        frame = runCatching { Json.frame(backend.inspectFrame(text, band.mode)) }.getOrNull()
    }

    fun transmit() {
        if (transmitting || text.isEmpty()) return
        val message = text
        val mode = band.mode
        val previous = txJob
        transmitting = true
        txProgress = 0f
        txError = null
        txJob = viewModelScope.launch {
            try {
                previous?.cancelAndJoin()
                withContext(Dispatchers.Default) {
                    val pcm = backend.modulateText(message, mode, SAMPLE_RATE)
                    check(pcm.isNotEmpty()) { "调制结果为空" }
                    withContext(Dispatchers.IO) {
                        playPcm(pcm, SAMPLE_RATE) { txProgress = it }
                    }
                }
                transmitting = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                txError = e.message ?: "发射失败"
                transmitting = false
            }
        }
    }

    fun stopTransmit() {
        txJob?.cancel()
        transmitting = false
        txProgress = 0f
    }

    fun runLoopback() {
        if (loopbackRunning || text.isEmpty()) return
        val message = text
        val mode = band.mode
        val noise = noiseLevel
        loopbackRunning = true
        loopback = null
        loopbackError = null
        loopbackJob = viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching { Json.loopback(backend.loopbackTest(message, mode, SAMPLE_RATE, noise)) }
                    .getOrNull()
            }
            loopback = result
            if (result == null) loopbackError = "环回自检返回异常"
            loopbackRunning = false
        }
    }

    /** 调用方须已确认 RECORD_AUDIO 授权。 */
    fun startListening() {
        if (listening) return
        val current = band
        val previous = rxJob
        listening = true
        rxError = null
        status = DemodStatus()
        rxJob = viewModelScope.launch {
            try {
                previous?.cancelAndJoin()
                backend.resetDemodulator()
                withContext(Dispatchers.IO) {
                    recordPcm(SAMPLE_RATE) { samples ->
                        val next = Json.status(backend.pushAudioFrame(samples, SAMPLE_RATE, current.mode))
                        withContext(Dispatchers.Main) { accept(next, current) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rxError = e.message ?: "监听失败"
                listening = false
                status = DemodStatus()
            }
        }
    }

    fun stopListening() {
        rxJob?.cancel()
        listening = false
        status = DemodStatus(crcErrors = status.crcErrors)
    }

    fun permissionDenied() {
        rxError = "未授予录音权限。若系统不再弹窗，请到 设置 → 应用 → SoundModem → 权限 中开启。"
    }

    private fun accept(next: DemodStatus, from: Band) {
        status = next
        if (next.decodedText.isNotEmpty()) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            telegrams.add(0, Telegram(nextId++, time, from, next.decodedText))
            if (telegrams.size > 100) telegrams.removeAt(telegrams.lastIndex)
        }
    }
}
