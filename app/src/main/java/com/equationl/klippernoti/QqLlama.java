package com.equationl.klippernoti;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

final class QqLlama implements QqAi.Model {
    private static final boolean SUPPORTED = loadLibrary();

    private final byte[] path;
    private long handle;
    private boolean generating;
    private boolean releaseWhenDone;
    private boolean closed;

    QqLlama(File model) {
        path = utf8(model.getAbsolutePath());
    }

    static boolean supported() {
        return SUPPORTED;
    }

    private static boolean loadLibrary() {
        try {
            System.loadLibrary("klippernoti_ai");
            return nativeSupported();
        } catch (LinkageError e) {
            AppLog.w("QqLlama", "无法加载端侧推理库", e);
            return false;
        }
    }

    @Override public String generate(String prefix, String suffix, String grammar, boolean cachePrefix,
                                     int maxTokens, int timeoutMs)
            throws IOException {
        long session = begin();
        try {
            byte[] output = nativeGenerate(session, path, utf8(prefix), utf8(suffix), utf8(grammar), cachePrefix,
                    maxTokens, timeoutMs);
            if (output == null) throw new IOException("端侧模型暂时无法回复");
            return new String(output, StandardCharsets.UTF_8);
        } finally {
            finish();
        }
    }

    private synchronized long begin() throws IOException {
        if (!SUPPORTED || closed || generating) throw new IOException("端侧模型不可用");
        if (handle == 0) handle = nativeCreate();
        if (handle == 0) throw new IOException("无法初始化端侧模型");
        generating = true;
        return handle;
    }

    private synchronized void finish() {
        generating = false;
        if (releaseWhenDone) unload();
    }

    @Override public synchronized void unload() {
        if (handle == 0) return;
        if (generating) {
            releaseWhenDone = true;
            nativeCancel(handle);
            return;
        }
        nativeDestroy(handle);
        handle = 0;
        releaseWhenDone = false;
        AppLog.i("QqLlama", "端侧推理会话已释放");
    }

    @Override public synchronized void close() {
        closed = true;
        unload();
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static native boolean nativeSupported();
    private static native long nativeCreate();
    private static native byte[] nativeGenerate(long handle, byte[] path, byte[] prefix, byte[] suffix, byte[] grammar,
                                                boolean cachePrefix, int maxTokens, int timeoutMs);
    private static native void nativeCancel(long handle);
    private static native void nativeDestroy(long handle);
}
