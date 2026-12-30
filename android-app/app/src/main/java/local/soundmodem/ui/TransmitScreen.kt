package local.soundmodem.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import local.soundmodem.MainViewModel

private val presets = listOf(
    "Wi-Fi 密码" to "WIFI:MyHome-5G PWD:example-1234",
    "中文问候" to "你好，来自声波的问候！",
    "SOS" to "SOS SOS SOS 需要支援",
)

private const val VISIBLE_BITS = 40

@Composable
fun TransmitScreen(vm: MainViewModel) {
    val frame = vm.frame

    PanelCard("电报纸条") {
        OutlinedTextField(
            value = vm.text,
            onValueChange = vm::updateText,
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 5,
            placeholder = { Text("输入要隔空发送的文字…") },
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            presets.forEach { (label, value) ->
                Pill(label, Amber, vm.text == value) { vm.updateText(value) }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Stat("字节", frame?.let { "${it.payloadBytes}/128" } ?: "--", modifier = Modifier.weight(1f))
            Stat("CRC-16", frame?.crc16Hex ?: "----", Cyan, Modifier.weight(1f))
            Stat(
                "预计时长",
                frame?.takeIf { it.payloadBytes > 0 }
                    ?.let { String.format(Locale.US, "%.2f s", it.durationSec) } ?: "--",
                Amber,
                Modifier.weight(1f),
            )
        }
        if (frame?.truncated == true) {
            Text("超过 128 字节，超出部分不会发送。", color = Red, style = MaterialTheme.typography.bodySmall)
        }
    }

    PanelCard("BFSK 示波条（比特流示意，非实测波形）", accent = if (vm.transmitting) Amber else Edge) {
        val bits = remember(frame) { frame?.bits().orEmpty() }
        val position = vm.txProgress * bits.size
        val start = (position.toInt() - VISIBLE_BITS / 2)
            .coerceIn(0, (bits.size - VISIBLE_BITS).coerceAtLeast(0))
        Canvas(Modifier.fillMaxWidth().height(72.dp)) {
            val mid = size.height / 2
            drawLine(Edge, Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx())
            if (bits.isEmpty()) return@Canvas
            val cell = size.width / VISIBLE_BITS
            val path = Path()
            path.moveTo(0f, mid)
            var phase = 0.0
            var x = 0f
            for (i in start until minOf(start + VISIBLE_BITS, bits.size)) {
                // Mark 画得更密，视觉区分两个频点。
                val cycles = if (bits[i]) 2.0 else 1.0
                repeat(12) {
                    phase += 2 * PI * cycles / 12
                    x += cell / 12
                    path.lineTo(x, mid - (sin(phase) * mid * 0.8).toFloat())
                }
            }
            drawPath(path, if (vm.transmitting) Amber else Green, style = Stroke(1.5.dp.toPx()))
            if (vm.transmitting) {
                val cursor = (position - start) * cell
                drawLine(Cyan, Offset(cursor, 0f), Offset(cursor, size.height), 2.dp.toPx())
            }
        }
        if (vm.transmitting) {
            LinearProgressIndicator(
                progress = { vm.txProgress },
                modifier = Modifier.fillMaxWidth(),
                color = Amber,
                trackColor = Edge,
            )
        }
    }

    Button(
        onClick = { if (vm.transmitting) vm.stopTransmit() else vm.transmit() },
        enabled = vm.transmitting || vm.text.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().height(64.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (vm.transmitting) Red else Amber),
    ) {
        Text(
            if (vm.transmitting) "■ 停止发射 ${(vm.txProgress * 100).toInt()}%" else "▶ 发射声波",
            style = MaterialTheme.typography.titleLarge,
        )
    }
    vm.txError?.let { Text(it, color = Red) }

    PanelCard("物理层加噪环回自检（无需权限）") {
        Text(
            "噪声水平 ${String.format(Locale.US, "%.2f", vm.noiseLevel)}",
            color = Dim,
            style = MaterialTheme.typography.bodySmall,
        )
        Slider(
            value = vm.noiseLevel,
            onValueChange = { vm.noiseLevel = it },
            valueRange = 0f..0.5f,
            colors = SliderDefaults.colors(thumbColor = Cyan, activeTrackColor = Cyan, inactiveTrackColor = Edge),
        )
        OutlinedButton(
            onClick = vm::runLoopback,
            enabled = !vm.loopbackRunning && vm.text.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (vm.loopbackRunning) "自检中…" else "运行环回自检")
        }
        vm.loopback?.let { result ->
            val color = if (result.ok && result.matched) Green else Red
            Text(if (result.ok && result.matched) "✔ 还原一致" else "✘ 还原失败", color = color)
            Text("还原结果：${result.decodedText.ifEmpty { "（无）" }}", color = color)
            Text(
                String.format(Locale.US, "耗时 %.1f ms · %d 采样点", result.elapsedMs, result.sampleCount),
                color = Dim,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        vm.loopbackError?.let { Text(it, color = Red) }
    }
}
