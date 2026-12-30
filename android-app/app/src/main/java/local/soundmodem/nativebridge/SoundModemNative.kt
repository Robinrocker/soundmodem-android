package local.soundmodem.nativebridge

/** 与 CONTRACT.md 严格对齐；类名/方法名/签名不可改。 */
object SoundModemNative {
    val isAvailable: Boolean = runCatching { System.loadLibrary("soundmodem_core") }.isSuccess

    external fun modulateText(text: String, bandMode: Int, sampleRate: Int): FloatArray

    external fun pushAudioFrame(samples: FloatArray, sampleRate: Int, bandMode: Int): String

    external fun resetDemodulator()

    external fun inspectFrame(text: String, bandMode: Int): String

    external fun loopbackTest(text: String, bandMode: Int, sampleRate: Int, noiseLevel: Float): String
}
