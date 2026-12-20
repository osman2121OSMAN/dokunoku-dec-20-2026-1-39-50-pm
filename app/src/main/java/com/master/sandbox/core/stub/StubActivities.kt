package com.master.sandbox.core.stub

import android.app.Activity
import android.os.Bundle

abstract class BaseStubActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    companion object {
        const val EXTRA_TARGET_PACKAGE = "com.master.sandbox.extra.TARGET_PACKAGE"
        const val EXTRA_SLOT_ID = "com.master.sandbox.extra.SLOT_ID"
        const val EXTRA_TARGET_ACTIVITY = "com.master.sandbox.extra.TARGET_ACTIVITY"
    }
}

class StubActivityP1 : BaseStubActivity()
class StubActivityP2 : BaseStubActivity()
class StubActivityP3 : BaseStubActivity()
class StubActivityP4 : BaseStubActivity()
class StubActivityP5 : BaseStubActivity()
class StubActivityP6 : BaseStubActivity()
class StubActivityP7 : BaseStubActivity()
class StubActivityP8 : BaseStubActivity()
