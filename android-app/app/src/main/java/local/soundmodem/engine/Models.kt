package local.soundmodem.engine

import org.json.JSONObject

const val SAMPLE_RATE = 48_000
const val MAX_PAYLOAD = 128
const val PREAMBLE_HEX = "AA AA 7E A5"

enum class Band(val mode: Int, val label: String, val spaceHz: Int, val markHz: Int, val baud: Int) {
    AUDIBLE(0, "复古声波 1.4/2.2k", 1400, 2200, 25),
    ULTRASONIC(1, "高频隐蔽 15.5/16.8k", 15500, 16800, 20);

    val bitMs: Int get() = 1000 / baud

    companion object {
        fun of(mode: Int): Band = if (mode == 1) ULTRASONIC else AUDIBLE
    }
}

enum class RxState(val label: String) {
    IDLE("待机"),
    SYNCING("同步中"),
    RECEIVING("接收中"),
    DECODED("已解码");

    companion object {
        fun of(name: String): RxState = entries.firstOrNull { it.name == name } ?: IDLE
    }
}

data class DemodStatus(
    val markEnergy: Float = 0f,
    val spaceEnergy: Float = 0f,
    val snrDb: Float = 0f,
    val carrierLock: Boolean = false,
    val state: RxState = RxState.IDLE,
    val rxBytes: Int = 0,
    val expectedBytes: Int = 0,
    val decodedText: String = "",
    val crcErrors: Int = 0,
) {
    val progress: Float
        get() = if (expectedBytes > 0) (rxBytes.toFloat() / expectedBytes).coerceIn(0f, 1f) else 0f
}

data class FrameInfo(
    val payloadBytes: Int,
    val totalFrameBytes: Int,
    val durationSec: Double,
    val crc16Hex: String,
    val preambleHex: String,
    val payloadHex: String,
    val truncated: Boolean,
) {
    /** 长度字节；空载荷不构成合法帧。 */
    val lengthHex: String get() = "%02X".format(payloadBytes)

    /** 完整帧按发送顺序（MSB-first）展开的比特。 */
    fun bits(): List<Boolean> {
        if (payloadBytes == 0) return emptyList()
        return "$preambleHex $lengthHex $payloadHex $crc16Hex"
            .filterNot { it.isWhitespace() }
            .chunked(2)
            .mapNotNull { it.toIntOrNull(16) }
            .flatMap { byte -> (7 downTo 0).map { (byte shr it) and 1 == 1 } }
    }
}

data class LoopbackResult(
    val ok: Boolean,
    val decodedText: String,
    val matched: Boolean,
    val sampleCount: Int,
    val elapsedMs: Double,
)

object Json {
    private fun JSONObject.finite(key: String): Double =
        optDouble(key, 0.0).takeIf { it.isFinite() } ?: 0.0

    fun status(json: String): DemodStatus = runCatching {
        val o = JSONObject(json)
        DemodStatus(
            markEnergy = o.finite("markEnergy").toFloat().coerceIn(0f, 1f),
            spaceEnergy = o.finite("spaceEnergy").toFloat().coerceIn(0f, 1f),
            snrDb = o.finite("snrDb").toFloat(),
            carrierLock = o.optBoolean("carrierLock"),
            state = RxState.of(o.optString("state")),
            rxBytes = o.optInt("rxBytes"),
            expectedBytes = o.optInt("expectedBytes"),
            decodedText = o.optString("decodedText"),
            crcErrors = o.optInt("crcErrors"),
        )
    }.getOrDefault(DemodStatus())

    fun frame(json: String): FrameInfo? = runCatching {
        val o = JSONObject(json)
        FrameInfo(
            payloadBytes = o.getInt("payloadBytes"),
            totalFrameBytes = o.getInt("totalFrameBytes"),
            durationSec = o.finite("durationSec"),
            crc16Hex = o.getString("crc16Hex"),
            preambleHex = o.optString("preambleHex", PREAMBLE_HEX),
            payloadHex = o.optString("payloadHex"),
            truncated = o.optBoolean("truncated"),
        )
    }.getOrNull()

    fun loopback(json: String): LoopbackResult? = runCatching {
        val o = JSONObject(json)
        LoopbackResult(
            ok = o.getBoolean("ok"),
            decodedText = o.optString("decodedText"),
            matched = o.optBoolean("matched"),
            sampleCount = o.optInt("sampleCount"),
            elapsedMs = o.finite("elapsedMs"),
        )
    }.getOrNull()
}
