package local.soundmodem

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import local.soundmodem.ui.SoundModemApp
import local.soundmodem.ui.SoundModemTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            SoundModemTheme {
                SoundModemApp(viewModel)
            }
        }
    }

    // 退到后台后系统会静音麦克风，直接停掉收发。
    override fun onStop() {
        super.onStop()
        viewModel.stopListening()
        viewModel.stopTransmit()
    }
}
