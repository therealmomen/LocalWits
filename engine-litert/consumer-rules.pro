# The native part of LiteRT-LM looks these up by name.
-keep class com.google.ai.edge.litertlm.** { *; }
-keepclasseswithmembernames class com.localmind.engine.litert.GpuShare { native <methods>; }
