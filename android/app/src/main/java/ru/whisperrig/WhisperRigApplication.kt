package ru.whisperrig

import android.app.Application

class WhisperRigApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}
