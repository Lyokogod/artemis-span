package com.limelight.span;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Surface;

import com.limelight.LimeLog;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tách một khung 3840×1080 thành 2 nửa, mỗi nửa vẽ lên Surface của một màn ngoài.
 *
 * Bộ giải mã ghi vào {@link #inputSurface()} (một SurfaceTexture). Mọi việc GL chạy trên một luồng riêng:
 * mỗi lần có khung mới thì lấy hết khung đang chờ, chỉ giữ khung cuối, rồi vẽ nửa trái và nửa phải
 * với eglSwapInterval(0) để màn này không phải chờ nhịp quét của màn kia.
 */
public final class SpanRenderer implements SurfaceTexture.OnFrameAvailableListener {
    public static final int LEFT = 0;
    public static final int RIGHT = 1;

    private static final Object LOCK = new Object();
    private static SpanRenderer current;
    private static final Surface[] published = new Surface[2];

    private static final String VERTEX_SHADER =
            "attribute vec2 aPos;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "uniform float uOffset;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  vec2 tc = vec2(uOffset + 0.5 * (aPos.x + 1.0) * 0.5, (aPos.y + 1.0) * 0.5);\n" +
            "  vTex = (uTexMatrix * vec4(tc, 0.0, 1.0)).xy;\n" +
            "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "}\n";

    private static final String FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uTex;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(uTex, vTex);\n" +
            "}\n";

    private final HandlerThread thread = new HandlerThread("SpanRenderer", android.os.Process.THREAD_PRIORITY_DISPLAY);
    private final Handler handler;

    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLConfig config;
    private EGLSurface idleSurface = EGL14.EGL_NO_SURFACE;
    private final EGLSurface[] outputs = {EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE};
    private final int[] outWidth = new int[2];
    private final int[] outHeight = new int[2];

    private int textureId;
    private SurfaceTexture surfaceTexture;
    private Surface input;
    private int program;
    private int aPos;
    private int uTexMatrix;
    private int uOffset;
    private final float[] texMatrix = new float[16];
    private FloatBuffer quad;

    private final AtomicInteger pendingFrames = new AtomicInteger();
    private final AtomicBoolean drawPosted = new AtomicBoolean();
    private volatile boolean released;

    /** Số đo cho lớp chẩn đoán. Chỉ luồng GL ghi; đọc từ luồng khác chấp nhận lệch nhẹ. */
    public static final class Stats {
        public long framesIn;
        public long framesSkipped;
        public final long[] swaps = new long[2];
        public final long[] drawNanos = new long[2];
        public final long[] maxDrawNanos = new long[2];
        public final long startedAt = SystemClock.elapsedRealtime();
    }

    private final Stats stats = new Stats();

    private SpanRenderer(int width, int height) {
        thread.start();
        handler = new Handler(thread.getLooper());
        CountDownLatch ready = new CountDownLatch(1);
        handler.post(() -> {
            try {
                initGl(width, height);
            } catch (RuntimeException e) {
                LimeLog.severe("Span: GL init failed: " + e);
            }
            ready.countDown();
        });
        try {
            ready.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Tạo bộ vẽ cho phiên 2 màn. Gọi trên luồng chính, trước khi bộ giải mã cần Surface. */
    public static SpanRenderer start(int width, int height) {
        SpanRenderer renderer = new SpanRenderer(width, height);
        synchronized (LOCK) {
            if (current != null) {
                current.release();
            }
            current = renderer;
            for (int slot = 0; slot < 2; slot++) {
                if (published[slot] != null) {
                    renderer.attachSync(slot, published[slot]);
                }
            }
        }
        return renderer;
    }

    /**
     * Gắn (hoặc gỡ, khi surface = null) Surface hiển thị của một nửa. Được gọi từ surfaceChanged/surfaceDestroyed:
     * chờ luồng GL gỡ xong rồi mới trả về, vì sau surfaceDestroyed Surface không còn dùng được.
     */
    public static void publish(int slot, Surface surface) {
        synchronized (LOCK) {
            published[slot] = surface;
            if (current != null) {
                current.attachSync(slot, surface);
            }
        }
    }

    public static SpanRenderer current() {
        synchronized (LOCK) {
            return current;
        }
    }

    public Surface inputSurface() {
        return input;
    }

    public Stats stats() {
        return stats;
    }

    /** Dừng hẳn. Gọi sau khi bộ giải mã đã dừng. */
    public void release() {
        synchronized (LOCK) {
            if (current == this) {
                current = null;
            }
        }
        if (released) {
            return;
        }
        released = true;
        runSync(this::releaseGl);
        thread.quitSafely();
    }

    private void attachSync(int slot, Surface surface) {
        if (released) {
            return;
        }
        runSync(() -> {
            destroyOutput(slot);
            if (surface != null && surface.isValid()) {
                createOutput(slot, surface);
                drawLatest(false);
            }
        });
    }

    private void runSync(Runnable r) {
        if (Thread.currentThread() == thread) {
            r.run();
            return;
        }
        CountDownLatch done = new CountDownLatch(1);
        boolean posted = handler.post(() -> {
            try {
                r.run();
            } finally {
                done.countDown();
            }
        });
        if (!posted) {
            return;
        }
        try {
            if (!done.await(2, TimeUnit.SECONDS)) {
                LimeLog.warning("Span: GL thread did not answer in 2 s");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- luồng GL

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        pendingFrames.incrementAndGet();
        if (drawPosted.compareAndSet(false, true)) {
            handler.post(() -> {
                drawPosted.set(false);
                drawLatest(true);
            });
        }
    }

    private void drawLatest(boolean latchNew) {
        if (surfaceTexture == null) {
            return;
        }
        if (latchNew) {
            int frames = pendingFrames.getAndSet(0);
            if (frames == 0) {
                return;
            }
            makeCurrent(idleSurface);
            // Mỗi lần updateTexImage lấy 1 khung theo thứ tự; lấy hết để chỉ khung mới nhất được vẽ
            for (int i = 0; i < frames; i++) {
                surfaceTexture.updateTexImage();
            }
            stats.framesIn += frames;
            stats.framesSkipped += frames - 1;
            surfaceTexture.getTransformMatrix(texMatrix);
        }

        for (int slot = 0; slot < 2; slot++) {
            if (outputs[slot] == EGL14.EGL_NO_SURFACE) {
                continue;
            }
            long t0 = System.nanoTime();
            makeCurrent(outputs[slot]);
            GLES20.glViewport(0, 0, outWidth[slot], outHeight[slot]);
            GLES20.glUseProgram(program);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0);
            GLES20.glUniform1f(uOffset, slot == LEFT ? 0f : 0.5f);
            GLES20.glEnableVertexAttribArray(aPos);
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            if (!EGL14.eglSwapBuffers(display, outputs[slot])) {
                int err = EGL14.eglGetError();
                LimeLog.warning("Span: swap failed on slot " + slot + ": 0x" + Integer.toHexString(err));
                if (err == EGL14.EGL_BAD_SURFACE || err == EGL14.EGL_BAD_NATIVE_WINDOW) {
                    destroyOutput(slot);
                }
                continue;
            }
            long dt = System.nanoTime() - t0;
            stats.swaps[slot]++;
            stats.drawNanos[slot] += dt;
            if (dt > stats.maxDrawNanos[slot]) {
                stats.maxDrawNanos[slot] = dt;
            }
        }
    }

    private void initGl(int width, int height) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
            throw new RuntimeException("eglInitialize");
        }
        int[] attribs = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            throw new RuntimeException("eglChooseConfig");
        }
        config = configs[0];
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        idleSurface = EGL14.eglCreatePbufferSurface(display, config,
                new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        makeCurrent(idleSurface);

        program = buildProgram();
        aPos = GLES20.glGetAttribLocation(program, "aPos");
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix");
        uOffset = GLES20.glGetUniformLocation(program, "uOffset");
        GLES20.glUseProgram(program);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTex"), 0);

        float[] corners = {-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f};
        quad = ByteBuffer.allocateDirect(corners.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(corners).position(0);

        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        textureId = tex[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        android.opengl.Matrix.setIdentityM(texMatrix, 0);

        surfaceTexture = new SurfaceTexture(textureId);
        surfaceTexture.setDefaultBufferSize(width, height);
        // handler null: gọi trên luồng của bên ghi khung, chỉ để đếm và hẹn vẽ trên luồng GL
        surfaceTexture.setOnFrameAvailableListener(this, null);
        input = new Surface(surfaceTexture);
        LimeLog.info("Span: renderer ready " + width + "x" + height + ", EGL " + version[0] + "." + version[1]);
    }

    private void createOutput(int slot, Surface surface) {
        EGLSurface s = EGL14.eglCreateWindowSurface(display, config, surface, new int[]{EGL14.EGL_NONE}, 0);
        if (s == null || s == EGL14.EGL_NO_SURFACE) {
            LimeLog.warning("Span: eglCreateWindowSurface failed on slot " + slot + ": 0x"
                    + Integer.toHexString(EGL14.eglGetError()));
            return;
        }
        outputs[slot] = s;
        makeCurrent(s);
        // Không chờ nhịp quét: 2 màn MST có nhịp riêng, chờ màn này sẽ làm trễ màn kia
        EGL14.eglSwapInterval(display, 0);
        int[] v = new int[1];
        EGL14.eglQuerySurface(display, s, EGL14.EGL_WIDTH, v, 0);
        outWidth[slot] = v[0];
        EGL14.eglQuerySurface(display, s, EGL14.EGL_HEIGHT, v, 0);
        outHeight[slot] = v[0];
        LimeLog.info("Span: output " + slot + " attached " + outWidth[slot] + "x" + outHeight[slot]);
    }

    private void destroyOutput(int slot) {
        if (outputs[slot] == EGL14.EGL_NO_SURFACE) {
            return;
        }
        makeCurrent(idleSurface);
        EGL14.eglDestroySurface(display, outputs[slot]);
        outputs[slot] = EGL14.EGL_NO_SURFACE;
        LimeLog.info("Span: output " + slot + " detached");
    }

    private void releaseGl() {
        for (int slot = 0; slot < 2; slot++) {
            destroyOutput(slot);
        }
        if (surfaceTexture != null) {
            surfaceTexture.setOnFrameAvailableListener(null);
            surfaceTexture.release();
            surfaceTexture = null;
        }
        if (input != null) {
            input.release();
            input = null;
        }
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (idleSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(display, idleSurface);
            }
            if (context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(display, context);
            }
            EGL14.eglReleaseThread();
            EGL14.eglTerminate(display);
            display = EGL14.EGL_NO_DISPLAY;
        }
    }

    private void makeCurrent(EGLSurface surface) {
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
            LimeLog.warning("Span: eglMakeCurrent failed: 0x" + Integer.toHexString(EGL14.eglGetError()));
        }
    }

    private static int buildProgram() {
        int vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
        int fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            throw new RuntimeException("link: " + GLES20.glGetProgramInfoLog(p));
        }
        return p;
    }

    private static int compile(int type, String source) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, source);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            throw new RuntimeException("compile: " + GLES20.glGetShaderInfoLog(s));
        }
        return s;
    }
}
