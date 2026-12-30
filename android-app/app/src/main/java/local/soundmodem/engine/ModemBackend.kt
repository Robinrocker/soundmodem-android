package local.soundmodem.engine

import local.soundmodem.nativebridge.SoundModemNative

/** 与 CONTRACT.md 五个 JNI 方法一一对应。 */
interface ModemBackend {
    val isNative: Boolean
    fun modulateText(text: String, bandMode: Int, sampleRate: Int): FloatArray
    fun pushAudioFrame(samples: FloatArray, sampleRate: Int, bandMode: Int): String
    fun resetDemodulator()
    fun inspectFrame(text: String, bandMode: Int): String
    fun loopbackTest(text: String, bandMode: Int, sampleRate: Int, noiseLevel: Float): String
}

object NativeBackend : ModemBackend {
    override val isNative = true
    override fun modulateText(text: String, bandMode: Int, sampleRate: Int) =
        SoundModemNative.modulateText(text, bandMode, sampleRate)
    override fun pushAudioFrame(samples: FloatArray, sampleRate: Int, bandMode: Int) =
        SoundModemNative.pushAudioFrame(samples, sampleRate, bandMode)
    override fun resetDemodulator() = SoundModemNative.resetDemodulator()
    override fun inspectFrame(text: String, bandMode: Int) = SoundModemNative.inspectFrame(text, bandMode)
    override fun loopbackTest(text: String, bandMode: Int, sampleRate: Int, noiseLevel: Float) =
        SoundModemNative.loopbackTest(text, bandMode, sampleRate, noiseLevel)
}

object Backends {
    /** 库加载成功且能实际调通一次才算 Native，否则降级 Mock。 */
    fun create(): ModemBackend {
        val ok = SoundModemNative.isAvailable && runCatching {
            NativeBackend.resetDemodulator()
            checkNotNull(Json.frame(NativeBackend.inspectFrame("A", 0)))
        }.isSuccess
        return if (ok) NativeBackend else MockBackend()
    }
}
