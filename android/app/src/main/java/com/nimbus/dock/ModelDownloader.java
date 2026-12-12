package com.nimbus.dock;

import android.content.Context;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.List;

/** Downloads a voice model once and unpacks just the files Nimbus needs. */
final class ModelDownloader {
    private ModelDownloader() {}

    static final String BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/";

    static String url(String lang) {
        return BASE + ("ko".equals(lang) ? "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2" : "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2");
    }

    static File root(Context c) { return new File(c.getFilesDir(), "voice"); }

    // what the settings screen shows
    static volatile String busyLang = "";
    static volatile long done = 0, total = 0;
    static volatile String error = "";

    static synchronized boolean start(Context c, String lang) {
        if (!busyLang.isEmpty()) return false;
        busyLang = lang; done = 0; total = 0; error = "";
        Context app = c.getApplicationContext();
        new Thread(() -> {
            try { run(app, lang); }
            catch (Exception e) { error = String.valueOf(e.getMessage()); }
            finally { busyLang = ""; }
        }, "nimbus-model-download").start();
        return true;
    }

    private static void run(Context c, String lang) throws IOException {
        File dir = new File(root(c), lang), tmp = new File(root(c), lang + ".part");
        deleteAll(tmp);
        if (!tmp.mkdirs() && !tmp.isDirectory()) throw new IOException("can't make a folder");
        List<String> want = Arrays.asList(SttEngine.files(lang));
        HttpURLConnection con = null;
        String u = url(lang);
        for (int hop = 0; hop < 5; hop++) { // follow GitHub's redirect to its download server
            con = (HttpURLConnection) new URL(u).openConnection();
            con.setInstanceFollowRedirects(false);
            con.setConnectTimeout(20000);
            con.setReadTimeout(60000);
            int code = con.getResponseCode();
            if (code / 100 == 3) { u = con.getHeaderField("Location"); con.disconnect(); continue; }
            if (code != 200) throw new IOException("download failed (" + code + ")");
            break;
        }
        total = con.getContentLengthLong();
        InputStream counted = new FilterInputStream(new BufferedInputStream(con.getInputStream(), 1 << 16)) {
            @Override public int read() throws IOException { int b = super.read(); if (b >= 0) done++; return b; }
            @Override public int read(byte[] b, int off, int len) throws IOException { int n = super.read(b, off, len); if (n > 0) done += n; return n; }
        };
        int found = 0;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(new BZip2CompressorInputStream(counted))) {
            TarArchiveEntry e;
            byte[] buf = new byte[1 << 16];
            while ((e = tar.getNextEntry()) != null) {
                String name = new File(e.getName()).getName();
                if (e.isDirectory() || !want.contains(name)) continue;
                try (OutputStream o = new FileOutputStream(new File(tmp, name))) {
                    int n;
                    while ((n = tar.read(buf)) > 0) o.write(buf, 0, n);
                }
                found++;
            }
        } finally {
            con.disconnect();
        }
        if (found < want.size()) throw new IOException("the download was incomplete");
        deleteAll(dir);
        if (!tmp.renameTo(dir)) throw new IOException("couldn't save the voice model");
    }

    static void delete(Context c, String lang) { deleteAll(new File(root(c), lang)); }

    private static void deleteAll(File f) {
        if (!f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteAll(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
