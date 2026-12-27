package ru.whisperrig

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import ru.whisperrig.ui.WhisperRigRoot
import ru.whisperrig.ui.theme.WhisperRigTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as WhisperRigApplication).container
        setContent {
            WhisperRigTheme(darkTheme = true) {
                WhisperRigRoot(container)
            }
        }
    }
}
