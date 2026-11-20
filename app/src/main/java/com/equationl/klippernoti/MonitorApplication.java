package com.equationl.klippernoti;

import android.app.Application;

public final class MonitorApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        AppLog.initialize(getFilesDir());
        AppLog.i("Application", "应用进程已启动");
    }
}
