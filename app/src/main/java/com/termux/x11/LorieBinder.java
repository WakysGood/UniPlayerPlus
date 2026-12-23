package com.termux.x11;

import android.os.Parcel;

public class LorieBinder {
    public static native boolean transactNative(int code, Parcel data, Parcel reply);
}
