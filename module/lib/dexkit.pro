# 仅裁剪 Kotlin 运行库。DexKit 的 JNI 入口和 FlatBuffers 模型保持完整。
-dontobfuscate
-dontoptimize
-keep class org.luckypray.dexkit.** { *; }
-keep class com.google.flatbuffers.** { *; }
# 编译器生成的调试注解不参与运行时调用。
-dontwarn kotlin.jvm.internal.SourceDebugExtension
-dontwarn org.jetbrains.annotations.**
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
