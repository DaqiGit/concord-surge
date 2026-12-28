# Keep JNI callback interfaces referenced by libconcord_jni.so
-keep class io.concordsurge.core.jni.** { *; }
-keep interface io.concordsurge.core.jni.** { *; }

# Readable stack traces.
-keepattributes SourceFile,LineNumberTable
