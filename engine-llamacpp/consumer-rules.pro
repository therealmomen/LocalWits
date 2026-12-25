# Used from bridge.cpp by name.
-keep class com.localmind.engine.llamacpp.NativeException { <init>(byte[]); }
-keep class com.localmind.engine.llamacpp.LlamaNative { native <methods>; }
-keep interface com.localmind.engine.llamacpp.LlamaNative$* { *; }
-keepclassmembers class * implements com.localmind.engine.llamacpp.LlamaNative$GenerateCallback { void onUpdate(byte[], byte[], byte[], long[]); }
-keepclassmembers class * implements com.localmind.engine.llamacpp.LlamaNative$LoadCallback { boolean onProgress(float); }
