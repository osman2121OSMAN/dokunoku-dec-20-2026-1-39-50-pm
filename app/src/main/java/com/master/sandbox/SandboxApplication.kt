package com.master.sandbox

import android.app.Application

class SandboxApplication : Application() {

    lateinit var container: SandboxContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = SandboxContainer(this)
    }
}
