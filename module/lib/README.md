# 编译期依赖

`api-102.jar` 原样取自 Maven Central 发布的 `io.github.libxposed:api:102.0.0` AAR 内的 `classes.jar`。构建脚本仅将其用于 javac 的 classpath 和 d8 的 `--lib`，不将 API 类打入模块 dex。

- 上游项目：https://github.com/libxposed/api
- 原始制品：https://repo.maven.apache.org/maven2/io/github/libxposed/api/102.0.0/api-102.0.0.aar
- SHA-256：`a515dd7a53cd7a47c05e101dff77d61acb3091a97b20a885b9ea3494412db985`
- 许可证：Apache License 2.0（发布 POM 的声明）；全文见 [LICENSE-libxposed.txt](LICENSE-libxposed.txt)。本项目的 MIT 许可证不覆盖该依赖。

2026-10-01 从 Maven Central 重新下载 AAR 比对，`classes.jar` 与本地编译桩的 SHA-256 一致。

## 运行时依赖

三个构建入口共用 [PrepareDexKit.java](PrepareDexKit.java)。它从本机 Maven 仓库、Gradle 缓存或 Maven Central 按顺序查找以下制品，校验值固定在脚本中。下载内容只写入构建目录。

| 依赖 | 版本 | 打包内容 |
|---|---|---|
| [DexKit](https://repo.maven.apache.org/maven2/org/luckypray/dexkit/2.3.0/) | 2.3.0 | classes.jar 和 arm64-v8a、armeabi-v7a、x86、x86_64 的 libdexkit.so |
| [Kotlin 标准库](https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/1.5.0/) | 1.5.0 | JVM 类 |
| [FlatBuffers Java](https://repo.maven.apache.org/maven2/com/google/flatbuffers/flatbuffers-java/23.5.26/) | 23.5.26 | JVM 类 |

DexKit 的 POM 列出 LGPL-3.0 和 Apache-2.0，Kotlin 标准库与 FlatBuffers Java 的 POM 列出 Apache-2.0。依赖各自保留其上游许可。

构建脚本使用 Build Tools 的 R8 按 [dexkit.pro](dexkit.pro) 仅裁剪 Kotlin 运行库，保留 DexKit、FlatBuffers 和泛型签名。模块源码仍通过 javac 和 D8 构建。原生库以未压缩形式写入 APK，签名后检查 16 KB 对齐。

## 查找和缓存

WakeUp 的开屏判断与光影边框的首页轮播在主进程按需查找。WakeUp 的旧版入口可用时直接挂载。酷安的业务类在运行时按完整方法签名识别，不扫描加固包的基础 DEX。

缓存文件位于目标应用的代码缓存目录，按 DexKit 版本、规则版本、应用版本和基础 APK 的路径、大小与修改时间区分。首次未命中时延迟发起后台扫描，下一次进程启动时校验并读取结果。同一文件的扫描任务合并，扫描异常时允许下次重试。

首次启动或扫描没有唯一结果时，WakeUp 6.8.2 和光影边框 4.0.2、4.0.10 使用通过签名校验的内置映射，未知版本保留原界面。没有唯一结果也会写入缓存，避免反复扫描。
