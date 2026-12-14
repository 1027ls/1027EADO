# 1027EADO 安卓手机助手

版本 1.5.10，应用包名 `cn.eado1027.phone`，最低支持 Android 8.0（API 26）。包含车况界面、三维车模、热点同步、手机轨迹和保养提醒。

公开版使用 Three.js 在本机绘制通用轿车示意，支持拖动旋转、切换俯视、调整车漆和开闭状态联动。四轮胎压来自车辆上报，缺失项显示“--”。本项目不附带原厂车模及环境贴图。

## 本地编译

准备 JDK 17 或更新版本、Android SDK Platform 37、Build Tools 36.0.0、Node.js 18 或更新版本、npm、Python 3、OpenSSL、zip 和 shasum。设置 `JAVA_HOME` 与 `ANDROID_HOME`，也可分别使用 `EADO_JDK` 与 `EADO_ANDROID_SDK`。

在此目录运行以下命令。第一条仅做资源和 Java 编译检查，无需连接手机或安装 npm 依赖。

```sh
EADO_CHECK_COMPILE_ONLY=1 sh tests/run-device-checks.sh
node tests/sedan.cjs
(cd tools/release && npm ci --ignore-scripts --no-audit --no-fund)
sh build.sh
```

构建会生成 `build/1027EADO-安卓助手-1.5.10.apk`，同名文件已存在时会停止。也可以将其他输出路径作为第一个参数传入。资源与混淆映射保存在本机 `build/metadata`。

默认签名目录为 `$HOME/.android/1027eado-source-phone`，首次打包时生成独立签名。可用 `EADO_PHONE_SIGNING_DIR` 指向自己的签名目录，其中需有 `release.p12` 和 `signing.pass`，别名为 `eado-phone`。请在仓库外妥善备份。新签名无法覆盖其他签名的已装版本。

## 车辆云服务

源码版使用 `config/offline/CloudProfile.java` 的合成测试数据，默认在请求车辆云服务之前返回未配置提示。登录、车况更新、远程操作及云端影像需要另行配置已获授权的服务。热点同步、手机定位与在线地图瓦片使用各自的通信路径。

构建脚本可通过 `EADO_PHONE_PROFILE` 加载仓库外的 `CloudProfile.java`，接口见离线示例。测试脚本始终采用离线配置。请勿提交账号、设备标识、服务凭据或签名材料。长期密钥应由服务端保管，客户端代码和 APK 均不能安全保存这类密钥。

## 依赖

ZXing 3.5.3 随附于 `vendor/qr`，可在该目录运行 `shasum -a 256 -c SHA256SUMS.txt` 校验。图标、二维码和车模渲染依赖的许可文件在 `assets/licenses`、`assets/vehicle` 和 `vendor/qr`。
