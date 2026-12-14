package cn.eado1027.track;

/** Fixed operations only; the shell helper deliberately exposes no shell-command primitive. */
final class NavigationBridgeProtocol {
    static final String PACKAGE = "cn.eado1027.track";
    static final String AUTHORITY = PACKAGE + ".navbridge";
    static final String DESCRIPTOR = PACKAGE + ".NavigationBridge.v3";
    static final int VERSION = 3;
    static final int PING = 1, CREATE = 2, START = 3, RESIZE = 4, INPUT = 5, RELEASE = 6, DETACH = 7,
            BOOTSTRAP = 8, CANCEL_BOOTSTRAP = 9;
    private NavigationBridgeProtocol() { }
}
