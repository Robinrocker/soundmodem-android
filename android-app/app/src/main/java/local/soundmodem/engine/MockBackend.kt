package local.soundmodem.engine

import java.io.ByteArrayOutputStream
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONObject

/**
 * Demo Mode：纯 Kotlin 实现同一帧协议，缺少 .so 时发射/监听/环回仍可用。
 * 与 Rust 一致，CRC 覆盖长度字节和 UTF-8 载荷，不含同步字节。
 */
object Frames {
    /** 按字符边界截断到最多 128 字节。 */
    fun payload(text: String): ByteArray {
        val all = text.toByteArray(Charsets.UTF_8)
        if (all.size <= MAX_PAYLOAD) return all
        var end = MAX_PAYLOAD
        // 10xxxxxx 是 UTF-8 续字节，回退到字符起点。
        while (end > 0 && (all[end].toInt() and 0xC0) == 0x80) end--
        return all.copyOf(end)
    }

    /** CRC-16/CCITT-FALSE：poly 0x1021，init 0xFFFF，不反射，无异或输出。 */
    fun crc16(data: ByteArray): Int {
        var crc = 0xFFFF
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                crc = crc and 0xFFFF
            }
        }
        return crc
    }

    fun build(payload: ByteArray): ByteArray {
        val body = byteArrayOf(payload.size.toByte()) + payload
        val crc = crc16(body)
        return byteArrayOf(0xAA.toByte(), 0xAA.toByte(), 0x7E, 0xA5.toByte()) +
            body + byteArrayOf((crc shr 8).toByte(), crc.toByte())
    }

    fun hex(data: ByteArray): String = data.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    /** 连续相位 BFSK，幅值 0.85，首尾 5ms 淡入淡出。 */
    fun modulate(text: String, band: Band, sampleRate: Int): FloatArray {
        val payload = payload(text)
        if (payload.isEmpty() || sampleRate < band.markHz * 2) return FloatArray(0)
        val frame = build(payload)
        val perBit = sampleRate / band.baud
        val out = FloatArray(frame.size * 8 * perBit)
        var phase = 0.0
        var i = 0
        for (byte in frame) {
            for (bit in 7 downTo 0) {
                val hz = if ((byte.toInt() shr bit) and 1 == 1) band.markHz else band.spaceHz
                val step = 2 * PI * hz / sampleRate
                repeat(perBit) {
                    out[i++] = (0.85 * sin(phase)).toFloat()
                    phase += step
                    if (phase > 2 * PI) phase -= 2 * PI
                }
            }
        }
        val fade = sampleRate / 200
        for (n in 0 until min(fade, out.size / 2)) {
            val g = n.toFloat() / fade
            out[n] *= g
            out[out.size - 1 - n] *= g
        }
        return out
    }
}

/**
 * 流式 Goertzel 解调：以 1/8 比特为步进滑窗，8 路比特相位各自找帧同步字，
 * 任一路 CRC 通过即出结果。非线程安全，由调用方加锁。
 */
class KotlinDemodulator {
    private class Lane {
        var register = 0
        var collecting = false
        var current = 0
        var bitCount = 0
        var silentBits = 0
        val bytes = ByteArrayOutputStream()

        fun reset() {
            register = 0
            collecting = false
            current = 0
            bitCount = 0
            silentBits = 0
            bytes.reset()
        }
    }

    private var sampleRate = 0
    private var band = Band.AUDIBLE
    private var window = FloatArray(0)
    private var writePos = 0
    private var filled = 0
    private var sinceHop = 0
    private var hopIndex = 0
    private val lanes = Array(8) { Lane() }

    private var mark = 0f
    private var space = 0f
    private var lock = false
    private var crcErrors = 0

    fun reset() {
        sampleRate = 0
        window = FloatArray(0)
        crcErrors = 0
        clearStream()
    }

    private fun clearStream() {
        writePos = 0
        filled = 0
        sinceHop = 0
        hopIndex = 0
        mark = 0f
        space = 0f
        lock = false
        lanes.forEach { it.reset() }
    }

    fun push(samples: FloatArray, rate: Int, newBand: Band): DemodStatus {
        if (rate < newBand.markHz * 2) return DemodStatus(crcErrors = crcErrors)
        if (rate != sampleRate || newBand != band) {
            sampleRate = rate
            band = newBand
            window = FloatArray(rate / newBand.baud)
            clearStream()
        }
        val hop = window.size / 8
        var decoded = ""
        for (s in samples) {
            window[writePos] = if (s.isFinite()) s else 0f
            writePos = (writePos + 1) % window.size
            if (filled < window.size) filled++
            if (++sinceHop >= hop) {
                sinceHop = 0
                if (filled == window.size) analyze()?.let { decoded = it }
            }
        }
        val active = lanes.filter { it.collecting }
        val best = active.maxByOrNull { it.bytes.size() }
        val expected = best?.bytes?.toByteArray()?.firstOrNull()?.let { it.toInt() and 0xFF } ?: 0
        val received = ((best?.bytes?.size() ?: 0) - 1).coerceIn(0, expected)
        val strongest = maxOf(mark, space)
        return DemodStatus(
            markEnergy = mark,
            spaceEnergy = space,
            snrDb = if (strongest > 0f) {
                (10 * log10(strongest / maxOf(1f - strongest, 0.001f))).coerceIn(-20f, 30f)
            } else {
                0f
            },
            carrierLock = lock,
            state = when {
                decoded.isNotEmpty() -> RxState.DECODED
                active.isNotEmpty() -> RxState.RECEIVING
                lock -> RxState.SYNCING
                else -> RxState.IDLE
            },
            rxBytes = received,
            expectedBytes = expected,
            decodedText = decoded,
            crcErrors = crcErrors,
        )
    }

    private fun analyze(): String? {
        var total = 0.0
        for (s in window) total += s * s
        val audible = sqrt(total / window.size) > 0.002
        mark = if (audible) toneFraction(band.markHz, total) else 0f
        space = if (audible) toneFraction(band.spaceHz, total) else 0f
        lock = audible && maxOf(mark, space) > 0.2f
        val bit = if (mark > space) 1 else 0

        val lane = lanes[hopIndex]
        hopIndex = (hopIndex + 1) % lanes.size

        if (!lane.collecting) {
            lane.register = ((lane.register shl 1) or bit) and 0xFFFF
            if (lock && lane.register == 0x7EA5) lane.collecting = true
            return null
        }
        lane.silentBits = if (lock) 0 else lane.silentBits + 1
        if (lane.silentBits > 16) {
            lane.reset()
            return null
        }
        lane.current = (lane.current shl 1) or bit
        if (++lane.bitCount < 8) return null
        lane.bytes.write(lane.current and 0xFF)
        lane.current = 0
        lane.bitCount = 0

        val data = lane.bytes.toByteArray()
        val length = data[0].toInt() and 0xFF
        if (length !in 1..MAX_PAYLOAD) {
            lane.reset()
            return null
        }
        if (data.size < length + 3) return null

        val payload = data.copyOfRange(1, 1 + length)
        val crc = ((data[length + 1].toInt() and 0xFF) shl 8) or (data[length + 2].toInt() and 0xFF)
        if (crc == Frames.crc16(data.copyOf(length + 1))) {
            lanes.forEach { it.reset() }
            return String(payload, Charsets.UTF_8)
        }
        lane.reset()
        // 其他相位仍在收同一帧时不计错，避免一帧记多次。
        if (lanes.none { it.collecting }) crcErrors++
        return null
    }

    /** 该频点能量占整窗能量的比例 0..1。 */
    private fun toneFraction(hz: Int, total: Double): Float {
        val coeff = 2 * cos(2 * PI * hz / sampleRate)
        var s1 = 0.0
        var s2 = 0.0
        for (i in window.indices) {
            val s0 = window[(writePos + i) % window.size] + coeff * s1 - s2
            s2 = s1
            s1 = s0
        }
        val power = s1 * s1 + s2 * s2 - coeff * s1 * s2
        return (2 * power / (window.size * total)).toFloat().coerceIn(0f, 1f)
    }
}

class MockBackend : ModemBackend {
    override val isNative = false
    private val demodulator = KotlinDemodulator()

    override fun modulateText(text: String, bandMode: Int, sampleRate: Int) =
        Frames.modulate(text, Band.of(bandMode), sampleRate)

    @Synchronized
    override fun pushAudioFrame(samples: FloatArray, sampleRate: Int, bandMode: Int): String {
        val s = demodulator.push(samples, sampleRate, Band.of(bandMode))
        return JSONObject()
            .put("markEnergy", s.markEnergy.toDouble())
            .put("spaceEnergy", s.spaceEnergy.toDouble())
            .put("snrDb", s.snrDb.toDouble())
            .put("carrierLock", s.carrierLock)
            .put("state", s.state.name)
            .put("rxBytes", s.rxBytes)
            .put("expectedBytes", s.expectedBytes)
            .put("decodedText", s.decodedText)
            .put("crcErrors", s.crcErrors)
            .toString()
    }

    @Synchronized
    override fun resetDemodulator() = demodulator.reset()

    override fun inspectFrame(text: String, bandMode: Int): String {
        val payload = Frames.payload(text)
        val frame = if (payload.isEmpty()) byteArrayOf() else Frames.build(payload)
        val total = frame.size
        return JSONObject()
            .put("payloadBytes", payload.size)
            .put("totalFrameBytes", total)
            .put("durationSec", total * 8.0 / Band.of(bandMode).baud)
            .put("crc16Hex", Frames.hex(frame.takeLast(2).toByteArray()).replace(" ", ""))
            .put("preambleHex", PREAMBLE_HEX)
            .put("payloadHex", Frames.hex(payload))
            .put("truncated", text.toByteArray(Charsets.UTF_8).size > MAX_PAYLOAD)
            .toString()
    }

    override fun loopbackTest(text: String, bandMode: Int, sampleRate: Int, noiseLevel: Float): String {
        val start = System.nanoTime()
        val band = Band.of(bandMode)
        val clean = Frames.modulate(text, band, sampleRate)
        val level = if (noiseLevel.isFinite()) noiseLevel.coerceIn(0f, 0.5f) else 0f
        var decoded = ""
        if (clean.isNotEmpty()) {
            val random = Random(2026)
            // 尾部补一个比特的静音，让最后一比特的滑窗走完。
            val noisy = FloatArray(clean.size + sampleRate / band.baud) {
                (if (it < clean.size) clean[it] else 0f) + (random.nextGaussian() * level).toFloat()
            }
            decoded = KotlinDemodulator().push(noisy, sampleRate, band).decodedText
        }
        val matched = decoded.isNotEmpty() && decoded == String(Frames.payload(text), Charsets.UTF_8)
        return JSONObject()
            .put("ok", matched)
            .put("decodedText", decoded)
            .put("matched", matched)
            .put("sampleCount", clean.size)
            .put("elapsedMs", (System.nanoTime() - start) / 1e6)
            .toString()
    }
}
