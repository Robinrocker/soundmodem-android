package local.soundmodem.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import local.soundmodem.MainViewModel
import local.soundmodem.R
import local.soundmodem.engine.Band

private val tabs = listOf(
    "声波发射" to R.drawable.ic_transmit,
    "声波监听" to R.drawable.ic_receive,
    "帧协议透视" to R.drawable.ic_frame,
)

@Composable
fun SoundModemApp(vm: MainViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }

    // 收发期间保持亮屏，长电报可能超过熄屏时间。
    val view = LocalView.current
    val busy = vm.transmitting || vm.listening
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    Scaffold(
        topBar = { Header(vm) },
        bottomBar = {
            NavigationBar(containerColor = Panel) {
                tabs.forEachIndexed { index, (label, icon) ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = { Icon(painterResource(icon), contentDescription = null) },
                        label = { Text(label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Black,
                            selectedTextColor = Green,
                            indicatorColor = Green,
                            unselectedIconColor = Dim,
                            unselectedTextColor = Dim,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        // 每个页签独立滚动位置。
        key(tab) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (tab) {
                    0 -> TransmitScreen(vm)
                    1 -> ReceiveScreen(vm)
                    else -> LabScreen(vm)
                }
            }
        }
    }
}

@Composable
private fun Header(vm: MainViewModel) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Black)
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "SOUNDMODEM",
                Modifier.weight(1f),
                color = Green,
                style = MaterialTheme.typography.titleLarge,
            )
            val color = if (vm.isNative) Cyan else Amber
            Text(
                if (vm.isNative) "Native FSK" else "Demo Mode",
                Modifier
                    .border(1.dp, color, RoundedCornerShape(4.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                color = color,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Band.entries.forEach { band ->
                Pill(band.label, Green, vm.band == band, Modifier.weight(1f)) { vm.selectBand(band) }
            }
        }
    }
}
