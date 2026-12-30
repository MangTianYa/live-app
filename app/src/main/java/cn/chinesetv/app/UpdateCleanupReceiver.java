package cn.chinesetv.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class UpdateCleanupReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            AppUpdater.cleanupApkFiles(context);
        }
    }
}
