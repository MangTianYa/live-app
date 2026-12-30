package cn.chinesetv.app;

interface PlayerCallbacks {
    void onVideoSizeChanged(int width, int height);

    void onReady();

    void onError();
}
