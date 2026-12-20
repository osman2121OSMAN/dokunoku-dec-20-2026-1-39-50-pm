package com.master.sandbox.core.stub

import android.app.Service
import android.content.Intent
import android.os.IBinder

abstract class BaseStubService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_NOT_STICKY
    }
}

class StubServiceP1 : BaseStubService()
class StubServiceP2 : BaseStubService()
class StubServiceP3 : BaseStubService()
class StubServiceP4 : BaseStubService()
class StubServiceP5 : BaseStubService()
class StubServiceP6 : BaseStubService()
class StubServiceP7 : BaseStubService()
class StubServiceP8 : BaseStubService()
