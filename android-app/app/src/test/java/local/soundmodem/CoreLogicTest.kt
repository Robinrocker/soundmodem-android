package local.soundmodem

import local.soundmodem.engine.Band
import local.soundmodem.engine.Frames
import local.soundmodem.engine.Json
import local.soundmodem.engine.MockBackend
import local.soundmodem.engine.RxState
import local.soundmodem.engine.SAMPLE_RATE
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {
    @Test
    fun parsesContractStatusJson() {
        val s = Json.status(
            """{"markEnergy":0.72,"spaceEnergy":0.14,"snrDb":14.2,"carrierLock":true,
                "state":"RECEIVING","rxBytes":12,"expectedBytes":24,"decodedText":"","crcErrors":0}""",
        )
        assertEquals(0.72f, s.markEnergy, 1e-4f)
        assertEquals(RxState.RECEIVING, s.state)
        assertTrue(s.carrierLock)
        assertEquals(0.5f, s.progress, 1e-4f)
    }

    @Test
    fun badInputMapsToSafeDefaults() {
        assertEquals(RxState.IDLE, Json.status("not json").state)
        assertEquals(RxState.IDLE, Json.status("""{"state":"WHAT"}""").state)
        assertEquals(Band.AUDIBLE, Band.of(7))
        assertNull(Json.frame("{}"))
        assertNull(Json.loopback(""))
    }

    @Test
    fun framePartsMatchContract() {
        assertEquals(0x29B1, Frames.crc16("123456789".toByteArray()))
        val inspection = MockBackend().inspectFrame("Hello Rust!", 0)
        assertEquals("F634", org.json.JSONObject(inspection).getString("crc16Hex"))
        // 04 E4 B8 AD 41 includes the UTF-8 byte length, excluding the sync prefix.
        assertEquals("AA AA 7E A5 04 E4 B8 AD 41 B2 88", Frames.hex(Frames.build(Frames.payload("中A"))))
        val frame = Json.frame(inspection)!!
        assertEquals(11, frame.payloadBytes)
        assertEquals(18, frame.totalFrameBytes)
        assertEquals(5.76, frame.durationSec, 1e-9)
        assertEquals(18 * 8, frame.bits().size)
    }

    @Test
    fun truncatesOnCharacterBoundary() {
        val payload = Frames.payload("中".repeat(60))
        assertEquals(126, payload.size)
        assertArrayEquals("中".repeat(42).toByteArray(), payload)
    }

    @Test
    fun mockLoopbackBothBands() {
        for (band in Band.entries) {
            val json = MockBackend().loopbackTest("你好 FSK", band.mode, SAMPLE_RATE, 0.15f)
            val result = Json.loopback(json)!!
            assertTrue(band.name, result.matched)
            assertEquals("你好 FSK", result.decodedText)
        }
    }

    @Test
    fun mockDecodesUnalignedChunks() {
        val backend = MockBackend()
        // 前置半个多比特的静音，使比特边界与分析步进错开。
        val pcm = FloatArray(1234) + backend.modulateText("SOS", 0, SAMPLE_RATE) + FloatArray(4000)
        val decoded = StringBuilder()
        pcm.asList().chunked(1777).forEach {
            decoded.append(Json.status(backend.pushAudioFrame(it.toFloatArray(), SAMPLE_RATE, 0)).decodedText)
        }
        assertEquals("SOS", decoded.toString())
    }
}
