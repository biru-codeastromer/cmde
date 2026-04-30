package com.alemnomarkerscanner;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import androidx.annotation.NonNull;

import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;
import com.facebook.react.bridge.WritableMap;

import java.io.File;
import java.io.FileOutputStream;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Native module that detects and extracts a "Marker 1" from a captured image.
 * Heavy lifting is in {@link MarkerPipeline} which is a pure-Java class so it
 * can be tested on a plain JVM without any Android dependencies.
 */
public class MarkerDetectorModule extends ReactContextBaseJavaModule {
    private static final String TAG = "MarkerDetector";
    private static final int WORK_SIZE = 720;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public MarkerDetectorModule(ReactApplicationContext reactContext) {
        super(reactContext);
    }

    @NonNull
    @Override
    public String getName() {
        return "MarkerDetector";
    }

    /**
     * Detect and extract a marker from an image file on disk. Resolves with
     * {@code { detected: bool, path?: string, rotationApplied?: int, reason?: string }}.
     */
    @ReactMethod
    public void detectAndExtract(final String imagePath, final Promise promise) {
        executor.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                Bitmap src = BitmapFactory.decodeFile(imagePath, opts);
                if (src == null) {
                    rejectWithReason(promise, "decode_failed");
                    return;
                }

                int sw = src.getWidth();
                int sh = src.getHeight();
                int[] argb = new int[sw * sh];
                src.getPixels(argb, 0, sw, 0, 0, sw, sh);
                src.recycle();
                int[] gray = new int[sw * sh];
                for (int i = 0; i < argb.length; i++) {
                    int p = argb[i];
                    int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
                    gray[i] = (299 * r + 587 * g + 114 * b + 500) / 1000;
                }
                argb = null;

                MarkerPipeline.PipelineResult res = MarkerPipeline.runPipelineGray(gray, sw, sh, WORK_SIZE);

                WritableMap map = Arguments.createMap();
                map.putBoolean("detected", res.detected);
                if (res.detected) {
                    Bitmap outBmp = grayToBitmap(res.outputGray, MarkerPipeline.OUTPUT_SIZE, MarkerPipeline.OUTPUT_SIZE);
                    String outPath = saveBitmap(outBmp);
                    outBmp.recycle();
                    map.putString("path", outPath);
                    map.putInt("rotationApplied", res.rotationDeg);
                } else {
                    map.putString("reason", res.reason == null ? "no_marker" : res.reason);
                }
                map.putInt("durationMs", (int) (System.currentTimeMillis() - t0));
                promise.resolve(map);
            } catch (Throwable t) {
                Log.e(TAG, "detectAndExtract failed", t);
                promise.reject("MarkerDetector", t);
            }
        });
    }

    private void rejectWithReason(Promise promise, String reason) {
        WritableMap map = Arguments.createMap();
        map.putBoolean("detected", false);
        map.putString("reason", reason);
        promise.resolve(map);
    }

    private String saveBitmap(Bitmap bmp) throws Exception {
        File cacheDir = getReactApplicationContext().getCacheDir();
        File markersDir = new File(cacheDir, "markers");
        if (!markersDir.exists()) markersDir.mkdirs();
        String name = "marker_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 6) + ".png";
        File out = new File(markersDir, name);
        FileOutputStream fos = new FileOutputStream(out);
        try {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
        } finally {
            fos.close();
        }
        return out.getAbsolutePath();
    }

    static Bitmap grayToBitmap(int[] g, int w, int h) {
        int[] argb = new int[w * h];
        for (int i = 0; i < g.length; i++) {
            int v = g[i] & 0xFF;
            argb[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(argb, 0, w, 0, 0, w, h);
        return bmp;
    }
}
