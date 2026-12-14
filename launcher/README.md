# 1027EADO 车机桌面

个人开发，面向 2023 款长安逸动 PLUS 的 1920 × 720 横屏车机。桌面内置行程轨迹、热点同步、车辆事件提示、天气与媒体组件。高德和酷我需自行安装，车辆信号依赖原车固件和所授权限。

## 本地检查

项目使用 Android SDK 命令行工具，无需 Gradle。已验证的环境为 macOS、JDK 23、Android SDK Build Tools 36.0.0 和平台目录 `android-37.0`。需要 `zip`、`shasum` 和 POSIX shell。将 `JAVA_HOME` 和 `ANDROID_HOME` 指向本机 JDK 与 SDK 根目录后，从本目录运行

```sh
./build.sh --check
```

检查包含 18 组本地测试、资源编译、Java 编译、DEX 转换、临时 APK 打包、对齐校验和元数据读取。热点测试会在本机回环地址使用临时端口。默认检查完成后会移除临时文件，无需真实设备和签名证书。

可用 `EADO_JDK`、`EADO_ANDROID_SDK` 覆盖上述目录。平台版本和构建工具版本可分别用 `EADO_PLATFORM`、`EADO_BUILD_TOOLS` 覆盖，取值为 SDK 内对应的目录名。

## 签名构建

在仓库外自行准备密钥库及仅当前用户可读的口令文件。以下示例假定密钥和密钥库共用一个口令。覆盖安装还需要与设备上现有应用相同的签名。

```sh
export EADO_KEYSTORE="$HOME/.config/eado/launcher.jks"
export EADO_KEY_ALIAS="cert"
export EADO_SIGN_PASS_FILE="$HOME/.config/eado/launcher.pass"
./build.sh --release
```

签名构建会重复本地检查并生成带版本号的 APK 和本地验证记录。已有同名包时构建停止。构建过程不自动安装、不清理旧版本。

## 目录与辅助脚本

- `src/cn/eado1027/track/` 包含桌面、导航、音频和轨迹逻辑。测试位于 `tests/`，其中的轨迹坐标使用示例数据。
- `assets/car-event-voice/` 保存离线语音资源，`res/raw/` 保存事件文案、气象站表与图标来源说明。
- `启用大灯跟随.sh` 只检查原车昼夜状态。`启用导航嵌入.sh` 在 Android 8.0 及以上启动导航辅助进程。`启用方向盘日志监听.sh` 会请求日志读取权限。这三项均需手动执行，依赖 PATH 中的 adb，亦可通过 `EADO_ADB` 指定路径。
- `保留最新版桌面安装包.sh` 是可选的 macOS 归档工具。仅在手动指定已验证的新包后，核对本目录内的桌面包并将低构建号的同签名版本移到废纸篓。
