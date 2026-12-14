# ZXing Core 3.5.3

用途：车机同步二维码的本机离线解码，不依赖 Google Play Services，不上传相机图像。

- 编译、D8 输入：仅 `core-3.5.3.jar`。全量 class major=52（Java 8）。
- 原版源码：`core-3.5.3-sources.jar`，用于审查与复现，不作为 D8 输入。
- 原版 POM：`core-3.5.3.pom`。Core 没有运行时第三方依赖。
- 授权：Apache-2.0；原版 `LICENSE`、`NOTICE` 已保留，分发 APK 时应将二者随应用提供。
- 每个 Maven 文件已通过 Maven Central 公布的 SHA-1 校验。另记录 SHA-256 供交付校验；见 `PROVENANCE.json` 和 `SHA256SUMS.txt`。

官方来源：

- https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/
- https://github.com/zxing/zxing/releases/tag/zxing-3.5.3
- https://github.com/zxing/zxing/tree/zxing-3.5.3

构建时将 JAR 加入 javac classpath，并将同一 JAR 的 classes 交给 D8；只加 javac classpath 不会把解码器打进 APK。
