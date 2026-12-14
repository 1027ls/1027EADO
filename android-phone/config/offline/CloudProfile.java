package cn.eado1027.phone;

import java.io.IOException;

/** Deterministic fixtures for protocol tests. No account, vehicle or vendor identity. */
final class CloudProfile {
    private CloudProfile() {}
    static final String APP_ID = "offline-app";
    static final String PACKAGE_NAME = "cn.eado1027.phone";
    static final String AGENT = "EADO-Test/1.0";
    static final String CLIENT_ID = "offline-client";
    static final String CAMERA_DEVICE_ID = "offline-camera";
    static final String AIR_CLIENT_ID = "offline-air";
    static final String AIR_CLIENT_SECRET = "fixture+=";
    static final String AIR_QR_DEVICE_ID = "offline-device";
    static final String AIR_OAUTH_AGENT = AGENT;
    static final String AIR_NONCE = "TEST";
    static final String AIR_STATE = "OFFLINE";

    static void requireEnabled() throws IOException {
        throw new IOException("当前构建未配置授权的车辆云服务，云端功能不可用。");
    }
}
