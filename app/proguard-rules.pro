# Keep Android component entrypoints and Wear Data Layer classes
-keep class com.watchlinefix.WatchLineFixApp { *; }
-keep class com.watchlinefix.MainActivity { *; }
-keep class com.watchlinefix.service.** { *; }
-keep class com.watchlinefix.bridge.BridgeActionReceiver { *; }
-keep class com.watchlinefix.wear.** { *; }

# Keep libadb-android & Conscrypt (TLSv1.3 / SPAKE2 JNI for built-in watch wireless installer)
-keep class io.github.muntashirakon.adb.** { *; }
-dontwarn io.github.muntashirakon.adb.**
-keep class com.github.MuntashirAkon.adb.** { *; }
-dontwarn com.github.MuntashirAkon.adb.**
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
-keep class sun.misc.Unsafe { *; }
-dontwarn sun.misc.Unsafe
