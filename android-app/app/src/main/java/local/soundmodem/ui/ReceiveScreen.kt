package local.soundmodem.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import java.util.Locale
import local.soundmodem.MainViewModel
import local.soundmodem.Telegram

private const val SEGMENTS = 24

@Composable
fun ReceiveScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startListening() else vm.permissionDenied()
    }
    val status = vm.status

    Button(
        onClick = {
            when {
                vm.listening -> vm.stopListening()
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED -> vm.startListening()
                else -> launcher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        modifier = Modifier.fillMaxWidth().height(64.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (vm.listening) Red else Green),
    ) {
        Text(if (vm.listening) "■ 停止监听" else "● 开始监听", style = MaterialTheme.typography.titleLarge)
    }
    vm.rxError?.let { Text(it, color = Red) }

    PanelCard("双频 Goertzel 能量表", accent = if (status.carrierLock) Cyan else Edge) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Led("CARRIER LOCK", status.carrierLock, Cyan)
            Led(status.state.label, vm.listening, if (status.carrierLock) Amber else Green)
        }
        Meter("MARK 1 · ${vm.band.markHz} Hz", status.markEnergy, Amber)
        Meter("SPACE 0 · ${vm.band.spaceHz} Hz", status.spaceEnergy, Green)
        Row(Modifier.fillMaxWidth()) {
            Stat("SNR", String.format(Locale.US, "%.1f dB", status.snrDb), Cyan, Modifier.weight(1f))
            Stat("接收进度", "${status.rxBytes} / ${status.expectedBytes}", Green, Modifier.weight(1f))
            Stat(
                "CRC 错误",
                status.crcErrors.toString(),
                if (status.crcErrors > 0) Red else Green,
                Modifier.weight(1f),
            )
        }
        LinearProgressIndicator(
            progress = { status.progress },
            modifier = Modifier.fillMaxWidth(),
            color = Cyan,
            trackColor = Edge,
        )
    }

    PanelCard("解码电报日志") {
        if (vm.telegrams.isEmpty()) {
            Text("尚无电报。两台设备选同一频段，一台监听、一台发射。", color = Dim)
        }
        vm.telegrams.forEach { key(it.id) { TelegramRow(it) } }
    }
}

@Composable
private fun Meter(label: String, value: Float, color: Color) {
    val level by animateFloatAsState(value, label = "energy")
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = color, style = MaterialTheme.typography.labelMedium)
            Text(String.format(Locale.US, "%.2f", value), color = color, style = MaterialTheme.typography.labelMedium)
        }
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            val cell = size.width / SEGMENTS
            for (i in 0 until SEGMENTS) {
                val lit = (i + 0.5f) / SEGMENTS <= level
                drawRect(
                    color.copy(alpha = if (lit) 1f else 0.12f),
                    topLeft = Offset(i * cell, 0f),
                    size = Size(cell * 0.75f, size.height),
                )
            }
        }
    }
}

@Composable
private fun TelegramRow(telegram: Telegram) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(telegram.time, color = Dim, style = MaterialTheme.typography.labelSmall)
            // 契约保证 decodedText 仅在 CRC-16 通过时非空。
            Text("✔ CRC-16", color = Green, style = MaterialTheme.typography.labelSmall)
            Text(
                "${telegram.band.markHz} Hz",
                Modifier.weight(1f),
                color = Dim,
                style = MaterialTheme.typography.labelSmall,
            )
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(telegram.text))
                copied = true
            }) {
                Text(if (copied) "已复制" else "复制")
            }
        }
        Text(telegram.text, color = Green, style = MaterialTheme.typography.bodyLarge)
    }
}
