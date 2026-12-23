package com.termux.x11;

import android.os.ParcelFileDescriptor;
import android.view.Surface;

public class CmdEntryPoint {
    static {
        try {
            System.loadLibrary("Xlorie");
        } catch (Throwable ignored) {
        }
    }

    public native boolean start(String[] args);
    public native ParcelFileDescriptor getXConnection();
    public static native void windowChanged(Surface surface);
    public static native void cursorWindowChanged(Surface surface);
    public native ParcelFileDescriptor getLogcatOutput();
    public static native void reportFatalError(String message);
    public static native boolean connected();

    // Callbacks invocados desde libXlorie.so al iniciar el servidor
    public void sendBroadcast() {}
    public void sendBroadcastDelayed() {}
    public void setDocumentTag(String tag) {}
}
