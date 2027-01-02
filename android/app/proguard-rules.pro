# Keep JNI callback interfaces referenced by libconcord_jni.so
-keep class io.concordsurge.core.jni.** { *; }
-keep interface io.concordsurge.core.jni.** { *; }

# Keep AIDL Parcelables and generated IPC stubs intact under R8
-keep class io.concordsurge.shared.ipc.** { *; }
-keep interface io.concordsurge.shared.ipc.** { *; }

# kotlinx-serialization-core ships bundled consumer ProGuard rules covering @Serializable models
# and generated $$serializer classes; suppress harmless annotation note.
-dontnote kotlinx.serialization.AnnotationsKt

# Strip Kotlin null-check assertion strings and verbose/debug Log calls in Release builds.
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
}
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Readable stack traces.
-keepattributes SourceFile,LineNumberTable
