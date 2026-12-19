# 1027EADO · 逸动助手

个人开发，面向 **2023 款长安逸动 PLUS**。车机桌面负责导航、媒体和行程记录，Android 与 iPhone 助手可以通过局域网接收轨迹。车机没联网时也能先记录，等手机和车机重新连到同一个网络再同步。

**[下载三端最新源码 ZIP](https://github.com/1027ls/1027EADO/archive/refs/heads/main.zip)** · [车机桌面](launcher/README.md) · [Android 助手](android-phone/README.md) · [iPhone 助手](ios/README.md)

## 下载与使用

欢迎下载本仓库公开的源码，在自己的设备上学习、编译和测试。也可以在 GitHub 项目主页选择 **Code → Download ZIP**。下载内容包括三个工程、测试和构建脚本。ZIP 解压后需要自行构建，里面没有可直接安装的 APK 或 IPA。

使用 Git 可保留脚本执行权限，并在后续更新时只拉取变化的文件。

```sh
git clone https://github.com/1027ls/1027EADO.git
cd 1027EADO
```

已经克隆过的用户可以在仓库根目录运行 `git pull --ff-only` 更新。

## 选择工程

| 工程与说明 | 版本基线 | 主要功能 |
| --- | --- | --- |
| [车机桌面](launcher/README.md) | 2.5.66 · 316 | 1920 × 720 横屏布局、导航与媒体联动、车辆事件、D 挡雷达变化提醒、离线轨迹、热点同步和倒挡闪灯逻辑（公开版离线） |
| [Android 手机助手](android-phone/README.md) | 1.5.10 · 19 | Android 8.0 及以上，车况、车辆示意、行程同步、手机轨迹和保养提醒 |
| [iPhone 助手](ios/README.md) | 7.0.79 · 365 | iOS 17 及以上，车况与车控界面、轨迹同步、小组件和实时活动 |

## 开始构建

### 车机桌面与 Android 手机助手

两个工程独立构建。在 macOS 上准备 JDK、Android SDK、Build Tools 36.0.0 和 Android 37 平台。设置 `JAVA_HOME` 和 `ANDROID_HOME` 后，从仓库根目录运行以下离线检查。平台目录与签名参数见各工程说明。

```sh
(cd launcher && sh build.sh --check)
(cd android-phone && EADO_CHECK_COMPILE_ONLY=1 sh tests/run-device-checks.sh)
```

车机桌面的默认检查不会安装应用。要生成可安装包，请按 [桌面签名构建说明](launcher/README.md#签名构建) 或 [安卓助手构建说明](android-phone/README.md#本地编译) 操作。用不同签名生成的安装包不能直接覆盖已有应用，请先备份轨迹等本地数据。

### iPhone 助手

用 Xcode 打开 [SuisuiChangan.xcodeproj](ios/SuisuiChangan.xcodeproj)，按 [iOS 配置说明](ios/README.md) 为主应用和小组件设置自己的开发团队、Bundle ID 和 App Group。可先在 Mac 上运行合成轨迹与车辆示意图测试。

```sh
(cd ios && python3 Tests/run-hotspot-recovery-checks.py)
(cd ios && python3 Tests/run-vehicle-stage-checks.py)
```

## 第一次同步行程

1. 在车机桌面开启自动记录并授予定位权限，行程结束后确认车机已保存记录。
2. 让车机和手机连接同一个局域网，也可让车机连接手机热点。打开车机的「行程与同步 → 热点同步」。
3. 在手机助手打开车机同步功能，按提示发现车机并核对配对码。首次连接完成后，确认手机能看到已保存的行程。

请在停车时完成设置。车机的车辆信号、方向盘按键和导航嵌入取决于固件及授权。本项目独立开发，与长安汽车、高德和酷我没有官方隶属关系，仓库不提供这些应用的安装包。

## 公开版的配置和素材

- Android 使用程序绘制的三维轿车，iPhone 使用原生 SwiftUI 侧视和俯视图。两端使用替代图标或素材，外观与自用版有差异。源代码中不附带原车签名、账号会话、实车轨迹或车辆云服务凭据。
- 云端车况和远程控制需要车辆绑定及合法有效的服务授权。请查看各端配置说明。下载源码不会获得账号或接口权限。
- 本项目允许下载自研源码。第三方依赖及素材遵循各自条款，相关说明见 [桌面图标来源](launcher/res/raw/iconfont_notice.txt)、[Android 依赖许可](android-phone/assets/licenses/)、[车辆渲染依赖](android-phone/assets/vehicle/) 和 [ZXing](android-phone/vendor/qr/)。本仓库没有为全部内容统一授予商业或再分发许可。
- 请勿将个人轨迹、位置、车辆识别码、登录令牌、签名密钥及含有这些信息的日志提交到公开仓库或问题区。
