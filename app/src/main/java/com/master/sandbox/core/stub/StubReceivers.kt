package com.master.sandbox.core.stub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

abstract class BaseStubBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        // Dispatched inside isolated sandbox process when active runtime attaches.
    }
}

class StubBroadcastReceiverP1 : BaseStubBroadcastReceiver()
class StubBroadcastReceiverP2 : BaseStubBroadcastReceiver()
class StubBroadcastReceiverP3 : BaseStubBroadcastReceiver()
class StubBroadcastReceiverP4 : BaseStubBroadcastReceiver()
class StubBroadcastReceiverP5 : BaseStubBroadcastReceiver()
class StubBroadcastReceiverP6 : BaseStubBroadcastReceiver()
class StubBroadcastReceiverP7 : BaseStubBroadcastReceiver()
class StubBroadcastReceiverP8 : BaseStubBroadcastReceiver()
