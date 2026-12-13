# 仅裁剪 Kotlin 运行库。DexKit 的 JNI 入口和 FlatBuffers 模型保持完整。
-dontobfuscate
-dontoptimize
-keep class org.luckypray.dexkit.** { *; }
-keep class com.google.flatbuffers.** { *; }
# 编译器生成的调试注解不参与运行时调用。
-dontwarn kotlin.jvm.internal.SourceDebugExtension
-dontwarn org.jetbrains.annotations.**
# android.jar 缺少这两个 invokedynamic 引导类。后续 D8 会转换 lambda 和字符串拼接。
-dontwarn java.lang.invoke.LambdaMetafactory
-dontwarn java.lang.invoke.StringConcatFactory
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
