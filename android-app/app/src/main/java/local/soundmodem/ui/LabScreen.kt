package local.soundmodem.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import java.util.Locale
import local.soundmodem.MainViewModel
import local.soundmodem.engine.SAMPLE_RATE

@Composable
fun LabScreen(vm: MainViewModel) {
    val frame = vm.frame
    val band = vm.band

    Text("待发文本：${vm.text.ifEmpty { "（空）" }}", color = Dim)

    if (frame == null) {
        Text("帧解析失败", color = Red)
    } else if (frame.payloadBytes == 0) {
        Text("空文本不成帧，请到「声波发射」页输入内容。", color = Amber)
    } else {
        Segment("① 前导同步", frame.preambleHex, "0xAA 0xAA 位同步 + 0x7E 0xA5 帧同步字", Cyan)
        Segment("② 载荷长度", frame.lengthHex, "${frame.payloadBytes} 字节（1..128）", Amber)
        Segment("③ UTF-8 载荷", frame.payloadHex, if (frame.truncated) "已截断至 128 字节内" else "原文完整", Green)
        Segment("④ CRC-16/CCITT-FALSE", frame.crc16Hex, "2 字节，大端", Red)
    }

    PanelCard("比特率 / 频点参数") {
        Param("频段模式", "${band.mode} · ${band.label}")
        Param("Space (0)", "${band.spaceHz} Hz")
        Param("Mark (1)", "${band.markHz} Hz")
        Param("波特率", "${band.baud} bps")
        Param("每比特时长", "${band.bitMs} ms")
        Param("采样率", "$SAMPLE_RATE Hz")
        Param("发送位序", "MSB-first")
        frame?.takeIf { it.payloadBytes > 0 }?.let {
            Param("整帧字节", "${it.totalFrameBytes} B")
            Param("预计时长", String.format(Locale.US, "%.2f s", it.durationSec))
        }
    }
}

@Composable
private fun Segment(title: String, hex: String, note: String, color: Color) {
    PanelCard(title, accent = color) {
        SelectionContainer {
            Text(hex, color = color, style = MaterialTheme.typography.titleMedium)
        }
        Text(note, color = Dim, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Param(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, color = Dim, style = MaterialTheme.typography.bodyMedium)
        Text(value, color = Green, style = MaterialTheme.typography.bodyMedium)
    }
}
