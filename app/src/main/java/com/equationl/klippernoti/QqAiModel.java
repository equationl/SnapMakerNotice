package com.equationl.klippernoti;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.IntConsumer;

final class QqAiModel {
    private static final String FILE_NAME = "Qwen_Qwen3.5-2B-Q4_K_M.gguf";
    private static final long SIZE = 1_396_198_496L;
    private static final String SHA256 = "57a1085840f497d764a7fc5d346922dbde961efb54cc792ea81d694fd846a1d8";

    static File file(Context context) {
        return new File(new File(context.getFilesDir(), "qq-ai"), FILE_NAME);
    }

    static boolean installed(File file) {
        return file.isFile() && file.length() == SIZE;
    }

    static synchronized void importFile(Context context, Uri uri, IntConsumer progress) throws IOException {
        File target = file(context);
        File directory = target.getParentFile();
        Files.createDirectories(directory.toPath());
        File pending = new File(directory, "model.importing");
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("无法校验模型文件", e);
        }
        try {
            long size = 0;
            int lastProgress = 0;
            InputStream source = context.getContentResolver().openInputStream(uri);
            if (source == null) throw new IOException("无法打开模型文件");
            try (DigestInputStream input = new DigestInputStream(source, digest);
                 FileOutputStream output = new FileOutputStream(pending)) {
                byte[] buffer = new byte[256 * 1024];
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    size += count;
                    if (size > SIZE) throw wrongModel();
                    output.write(buffer, 0, count);
                    int percent = (int) (size * 100 / SIZE);
                    if (percent != lastProgress) {
                        progress.accept(percent);
                        lastProgress = percent;
                    }
                }
                if (size != SIZE || !SHA256.equals(hex(digest.digest()))) throw wrongModel();
                output.getFD().sync();
            }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            pending.delete();
        }
    }

    private static IOException wrongModel() {
        return new IOException("模型校验失败，请选择项目文档里的 Qwen3.5-2B Q4_K_M 文件");
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(Character.forDigit((value & 0xff) >> 4, 16));
            result.append(Character.forDigit(value & 0xf, 16));
        }
        return result.toString();
    }

    private QqAiModel() {}
}
