# Keep JNI bridge classes and native methods for com.master.sandbox
-keep class com.master.sandbox.core.jni.NativeSandboxBridge {
    native <methods>;
    public *;
}

# Keep Room generated database classes
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }

# Keep isolated stub process pool components (:p1..:p8)
-keep class com.master.sandbox.core.stub.** { *; }
-keep class com.master.sandbox.core.runtime.** { *; }
-keep class com.master.sandbox.core.hook.** { *; }
-keep class com.master.sandbox.core.ipc.** { *; }
-keep class com.master.sandbox.core.io.** {
    native <methods>;
    public *;
}
-keep class com.master.sandbox.core.storage.** { *; }
-keep class com.master.sandbox.core.process.** { *; }
-keep class com.master.sandbox.core.lifecycle.** { *; }
-keep class com.master.sandbox.core.crash.** { *; }
-keep class com.master.sandbox.core.net.** {
    native <methods>;
    public *;
}
-keep class com.master.sandbox.core.gms.** { *; }
-keep class com.master.sandbox.core.performance.** { *; }
-keep class com.master.sandbox.core.display.** { *; }
-keep class com.master.sandbox.core.backup.** { *; }
-keep class com.master.sandbox.core.security.** { *; }
-keep class com.master.sandbox.core.compat.** { *; }
