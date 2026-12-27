# Looked up by name to run a command.
-keepclassmembers class rikka.shizuku.Shizuku { *** newProcess(...); }

# Leaves out code that is never used, which makes the app smaller, but keeps all names: the source is open, and anyone may compare
# the app with it. Errors stay readable as well.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Debug messages do not belong into the log of someone's phone.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Its native code finds these classes and their fields by name.
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
