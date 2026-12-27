package dev.adbgateway;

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
}
