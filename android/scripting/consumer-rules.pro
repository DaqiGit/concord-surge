# Keep JNI entry points and callback interfaces called from libconcord_scripting.so
-keep class io.concordsurge.scripting.jni.** { *; }
-keep interface io.concordsurge.scripting.jni.** { *; }
-keep class * implements io.concordsurge.scripting.jni.ScriptingHostCallback {
    public java.lang.String invoke(java.lang.String, java.lang.String);
}

# Keep AppWidgetProvider, Config Activity, and WorkManager CoroutineWorker (instantiated via reflection)
-keep class io.concordsurge.scripting.widget.ScriptWidgetProvider { *; }
-keep class io.concordsurge.scripting.widget.ScriptWidgetConfigActivity { *; }
-keep class io.concordsurge.scripting.widget.ScriptWidgetWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep kotlinx.serialization generated serializers for scripting models
-keep,includedescriptorclasses class io.concordsurge.scripting.**$$serializer { *; }
-keepclassmembers class io.concordsurge.scripting.** {
    *** Companion;
}
-keepclasseswithmembers class io.concordsurge.scripting.** {
    kotlinx.serialization.KSerializer serializer(...);
}
