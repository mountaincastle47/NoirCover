# AndroidSVG (vector Parental Advisory badge rendering)
-keep class com.caverock.androidsvg.** { *; }
-dontwarn com.caverock.androidsvg.**

# ONNX Runtime Android (RMBG-1.4 & SlimSAM-77 JNI)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Preserve source lines for readable crash traces
-keepattributes SourceFile,LineNumberTable
