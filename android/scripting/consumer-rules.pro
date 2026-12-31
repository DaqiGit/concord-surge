# Keep JNI entry points and callback interfaces called from libconcord_scripting.so
-keep class io.concordsurge.scripting.jni.ScriptingNative { *; }
-keep interface io.concordsurge.scripting.jni.ScriptingHostCallback { *; }
-keep class * implements io.concordsurge.scripting.jni.ScriptingHostCallback {
    public java.lang.String invoke(java.lang.String, java.lang.String);
}
