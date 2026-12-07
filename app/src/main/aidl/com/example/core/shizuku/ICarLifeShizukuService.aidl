package com.example.core.shizuku;

interface ICarLifeShizukuService {
    void launchAppOnDisplay(String packageName, String activityName, int displayId);
    void launchAppOnDisplayWithBounds(String packageName, String activityName, int displayId, int left, int top, int right, int bottom);
    void resizePackageOnDisplay(String packageName, int displayId, int left, int top, int right, int bottom);
    void injectTouch(int action, float x, float y, long downTime, long eventTime, int displayId);
    void sendKeyEvent(int keyCode, int displayId);
    boolean setNoCutoutOverlayEnabled(boolean enabled);
    boolean setMirrorDensityOverrideEnabled(boolean enabled, int targetDpi);
    void destroy();
}
