package com.equationl.klippernoti;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if ((Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))
                && new Settings(context).enabled()) {
            try {
                RelayService.start(context);
            } catch (IllegalStateException | SecurityException e) {
                Log.w("KlipperNoti", "System deferred automatic relay start");
            }
        }
    }
}
