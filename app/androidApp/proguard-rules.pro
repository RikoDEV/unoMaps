# The Rust core is reached through JNA, which finds classes, fields and methods by their names.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.** { *; }
# JNA's desktop helpers name classes Android does not have.
-dontwarn java.awt.**
