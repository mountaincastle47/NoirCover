# AndroidSVG (vector Parental Advisory badge rendering)
-keep class com.caverock.androidsvg.** { *; }
-dontwarn com.caverock.androidsvg.**

# MediaPipe Tasks Vision (InteractiveSegmenter / JNI)
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.protobuf.**

# ML Kit Subject Segmentation
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# Preserve source lines for readable crash traces
-keepattributes SourceFile,LineNumberTable
