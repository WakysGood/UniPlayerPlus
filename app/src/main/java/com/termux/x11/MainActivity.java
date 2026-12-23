package com.termux.x11;

/**
 * Stub para compatibilidad con libXlorie.so (JNI_OnLoad busca com/termux/x11/MainActivity).
 */
public class MainActivity {
    static {
        try {
            System.loadLibrary("Xlorie");
        } catch (Throwable ignored) {
        }
    }

    public static native void nativeSetLaunchWindowingModeFreeform(Object activity);
    public long lastServerHeartbeat = 0L;
    public void requestConnection() {}
    public void clientConnectedStateChanged() {}
    public void clientConnectedStateChanged(boolean connected) {}
    public void resetIme() {}
    public void setRendererViewport(int x, int y, int w, int h, float fx, float fy, float fw, float fh) {}
    public void requestClipboard() {}
    public void setClipboardText(String text) {}
    public void onSyncReply(int value) {}
}
