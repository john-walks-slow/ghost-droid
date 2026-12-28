package dev.adbgateway;

import android.view.Surface;

interface IShellService {
    void destroy() = 16777114;
    String exec(String command, long timeoutMs) = 1;
    byte[] screencapPng() = 2;
    String dumpUiTree(int displayId) = 3;
    boolean writeFile(String remotePath, in byte[] data) = 4;
    byte[] readFile(String remotePath) = 5;
    String createVirtualDisplay(String name, int width, int height, int densityDpi, boolean systemDecorations, boolean destroyContentOnClose) = 6;
    boolean destroyVirtualDisplay(int displayId) = 7;
    String listVirtualDisplays() = 8;
    String captureVirtualDisplayToFile(int displayId, String outPath) = 9;
    boolean attachMirrorSurface(int displayId, in Surface surface, int width, int height) = 10;
    void detachMirrorSurface(int displayId) = 11;
    boolean injectTouchEvent(int displayId, int action, float x, float y, long downTime, long eventTime) = 12;
    boolean injectKeyEvent(int displayId, int keyCode) = 13;
    String getClipboardText() = 14;
    boolean setClipboardText(String text) = 15;
}
