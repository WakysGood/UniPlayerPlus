package com.termux.x11;

public class LorieView {
    static {
        try {
            System.loadLibrary("Xlorie");
        } catch (Throwable ignored) {
        }
    }

    public static class CriticalNativeProbe {
        public static native boolean probe(long ctx);
    }

    public native long nativeInit();
    public static native void nativeDestroy(long ctx);
    public static native void setViewport(long ctx, int x, int y, int width, int height, int screenWidth, int screenHeight, int flags);
    public static native void setRendererZoom(long ctx, int zoom);
    public static native void setZoomAnchor(long ctx, float x, float y, float zoom, float factor);
    public static native void clearZoomAnchor(long ctx);
    public static native void setFollowCursorPan(long ctx, boolean enabled);
    public static native long getCursorPosition(long ctx);
    public static native void sendSync(long ctx, int value);
    public static native void setFiltering(long ctx, int mode);
    public native void connect(long ctx, int fd);
    public static native boolean connected(long ctx);
    public native void startLogcat(long ctx, int fd);
    public static native void setClipboardSyncEnabled(long ctx, boolean enabled, boolean usePrimary);
    public static native void sendClipboardAnnounce(long ctx);
    public static native void sendClipboardEvent(long ctx, byte[] data);
    public static native void sendWindowChange(long ctx, int width, int height, int framerate, String name);
    public static native void sendMouseEvent(long ctx, float x, float y, int whichButton, boolean buttonDown, boolean relative);
    public static native void sendTouchEvent(long ctx, int action, int id, int x, int y);
    public static native void sendStylusEvent(long ctx, float x, float y, int pressure, int tiltX, int tiltY, int orientation, int buttons, boolean eraser, boolean mouseMode);
    public static native void requestStylusEnabled(long ctx, boolean enabled);
    public static native void sendLockKeysState(long ctx, int state);
    public static native boolean sendKeyEvent(long ctx, int scanCode, int keyCode, boolean keyDown);
    public static native void sendTextEvent(long ctx, byte[] utf8);
    public static native boolean requestConnection(long ctx);
    public static native long getLastInputTimestamp();
    public static native void markUserActivity();
    public static native boolean getCursorState(long ctx, int[] out);

    // Campos y callbacks buscados por libXlorie.so en nativeInit()
    public MainActivity activity = new MainActivity();
    public long lastServerHeartbeat = 0L;
    public void clientConnectedStateChanged() {}
    public void clientConnectedStateChanged(boolean connected) {}
    public void resetIme() {}
    public void setRendererViewport(int x, int y, int w, int h, float fx, float fy, float fw, float fh) {}
    public void requestClipboard() {}
    public void setClipboardText(String text) {}
    public void onSyncReply(int value) {}
    public void requestConnection() {}
    public void reset() {}
}
