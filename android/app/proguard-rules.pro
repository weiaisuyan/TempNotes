# 随记 release 混淆规则。
# Compose / OkHttp / org.json 都不需要额外 keep；这里只保 BuildConfig 与崩溃可读性。

-keep class com.weiai.suiji.BuildConfig { *; }

# 保留行号，崩溃栈才有意义
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# OkHttp 4.x 在 R8 下需要（官方推荐，缺了会在 TLS/反射路径上出问题）
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
