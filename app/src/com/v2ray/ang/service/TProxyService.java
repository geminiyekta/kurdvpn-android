package com.v2ray.ang.service;

/** Native method names required by the upstream hev-socks5-tunnel binary. */
public final class TProxyService {
    static { System.loadLibrary("hev-socks5-tunnel"); }

    private TProxyService() {}

    public static native boolean TProxyStartService(String config, int fd);
    public static native boolean TProxyStopService();
    public static native boolean TProxyIsRunning();
    public static native long[] TProxyGetStats();
}
