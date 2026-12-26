# 只做“删掉没用到的代码”来缩小安装包；不改名字、不做代码优化，降低出问题的风险。
-dontobfuscate
-dontoptimize
-dontwarn **

# 自己的代码全部保留（里面有被 Python、系统和 JNI 按名字调用的类）
-keep class app.fds.** { *; }

# 会被原生库（C++）按名字回调的 Java 类：整包保留
-keep class com.chaquo.python.** { *; }
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class org.nehuatl.** { *; }
-keep class com.rnllama.** { *; }
-keep class rikka.** { *; }
-keep class moe.shizuku.** { *; }
-keep class com.google.mlkit.** { *; }

-keepclasseswithmembernames class * { native <methods>; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations

# 1.9.191：JSON 序列化、网络库按名字反射的部分
-keep class kotlinx.serialization.** { *; }
-keepclassmembers class ** { *** Companion; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
# Python 里可能按名字用到的 androidx 工具类
-keep class androidx.core.content.** { *; }

-dontwarn com.google.errorprone.annotations.**

# code.lua
-keep class org.luaj.vm2.** { *; }
-dontwarn org.luaj.**

# 1.9.268 内嵌隔离 Python：JNI 和隔离服务的类名不能被混淆
-keep class app.fds.core.isolation.** { *; }
-keepclasseswithmembernames class * { native <methods>; }

# WebRTC JNI calls Java observers by name.
-keep class org.webrtc.** { *; }
