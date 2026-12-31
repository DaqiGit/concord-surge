# Keep JNI callback interfaces referenced by libconcord_jni.so and libconcord_scripting.so
-keep class io.concordsurge.core.jni.** { *; }
-keep interface io.concordsurge.core.jni.** { *; }
-keep class io.concordsurge.scripting.jni.** { *; }
-keep interface io.concordsurge.scripting.jni.** { *; }
-keep class io.concordsurge.scripting.widget.ScriptWidgetWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep AIDL Parcelables and generated IPC stubs intact under R8
-keep class io.concordsurge.shared.ipc.** { *; }
-keep interface io.concordsurge.shared.ipc.** { *; }

# Keep kotlinx.serialization generated serializers for app/shared models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class io.concordsurge.**$$serializer { *; }
-keepclassmembers class io.concordsurge.** {
    *** Companion;
}
-keepclasseswithmembers class io.concordsurge.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Readable stack traces.
-keepattributes SourceFile,LineNumberTable
