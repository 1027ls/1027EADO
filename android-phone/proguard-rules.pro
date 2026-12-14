# Android component entry points are generated from the manifest by aapt2.
# No production reflection, JavaScript-to-native interface, JNI or field-name serializer is used.
-allowaccessmodification
-repackageclasses p
-keepattributes Exceptions

# Release diagnostics must not write account or vehicle information to logcat.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
}
