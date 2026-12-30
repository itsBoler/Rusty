# R8 keep rules for Rusty release builds.

# JNI bridge: native method names must match librusty_graphics.so.
-keep class org.rusty.app.graphics.GraphicsHost { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

# Termux terminal emulator/view use JNI (libtermux.so) and reflection-like callbacks.
-keep class com.termux.** { *; }
-keep interface com.termux.** { *; }

# Manifest-declared components and services are kept by the Android Gradle plugin;
# keep their runtime callback interfaces/companions used by reflection-free JNI glue.
-keep class org.rusty.app.RustyApp { *; }
-keep class org.rusty.app.MainActivity { *; }
-keep class org.rusty.app.GraphicsActivity { *; }
-keep class org.rusty.app.HeadlessGraphicsService { *; }
-keep class org.rusty.app.BuildService { *; }
-keep class org.rusty.app.graphics.GraphicsSessionService { *; }
-keep class org.rusty.app.mcp.McpService { *; }
