package com.example

import android.app.Application

class ImouClipSyncApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}
