package com.whitepoint.displayfilter;

import android.content.Context;
import android.graphics.Color;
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
import android.os.Looper;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

final class LiveFilterView extends TextureView implements TextureView.SurfaceTextureListener {
    static final int FULL_INVERSION = -1;
    private static final float FULL_INVERSION_DIM_AMOUNT = 0.86f;

    // Column-major RGB coefficients from Android's accessibility color inversion matrix.
    private static final float[] LUMINANCE_INVERSION = {
            0.402f, -0.598f, -0.599f,
            -1.174f, -0.174f, -1.175f,
            -0.228f, -0.228f, 0.772f
    };

    private static final String VERTEX_SHADER = """
            attribute vec2 position;
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            varying highp vec2 uv;
            #else
            varying mediump vec2 uv;
            #endif
            void main() {
                uv = position * 0.5 + 0.5;
                gl_Position = vec4(position, 0.0, 1.0);
            }
            """;

    private static final String FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform samplerExternalOES stream;
            uniform mat4 textureTransform;
            uniform float opacity;
            uniform float backgroundTransmission;
            uniform int graysOnly;
            uniform vec2 grayEdges;
            uniform mat3 luminanceInversion;
            varying vec2 uv;

            vec4 readFrame(vec2 point) {
                return texture2D(stream, (textureTransform * vec4(point, 0.0, 1.0)).xy);
            }

            bool nearBlack(vec2 point) {
                vec4 sampleColor = readFrame(point);
                return sampleColor.a > 0.99 && max(sampleColor.r, max(sampleColor.g, sampleColor.b)) < 0.04;
            }

            void main() {
                vec4 pixel = readFrame(uv);
                float strength = 1.0;
                if (graysOnly != 0) {
                    float highest = max(pixel.r, max(pixel.g, pixel.b));
                    float lowest = min(pixel.r, min(pixel.g, pixel.b));
                    float tint = (highest - lowest) / max(pixel.a, 0.001);
                    strength = 1.0 - smoothstep(grayEdges.x, grayEdges.y, tint);
                    if (strength <= 0.0) {
                        gl_FragColor = vec4(0.0);
                        return;
                    }
                }
                // Keep black loading screens dark.
                bool darkLoadingFrame = nearBlack(vec2(0.12, 0.20)) && nearBlack(vec2(0.88, 0.20))
                    && nearBlack(vec2(0.12, 0.50)) && nearBlack(vec2(0.88, 0.50))
                    && nearBlack(vec2(0.12, 0.80)) && nearBlack(vec2(0.88, 0.80));
                if (darkLoadingFrame && graysOnly != 0) {
                    gl_FragColor = vec4(0.0);
                    return;
                }
                vec3 desired = pixel.rgb;
                if (!darkLoadingFrame) {
                    desired = graysOnly != 0
                            ? vec3(pixel.a) - pixel.rgb
                            : luminanceInversion * pixel.rgb + vec3(pixel.a);
                }
                // Android composites the dimmed original behind the touch-through window.
                vec3 backdrop = backgroundTransmission * pixel.rgb;
                vec3 adjusted = (desired - (1.0 - opacity) * backdrop) / opacity;
                gl_FragColor = vec4(clamp(adjusted, vec3(0.0), vec3(pixel.a)), pixel.a) * strength;
            }
            """;

    interface Callback {
        void onInputReady(Surface surface);
        void onFirstFrame();
        void onRenderError();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final int captureWidth;
    private final int captureHeight;
    private final float opacity;
    private final int grayRange;
    private final Callback callback;
    private FilterRenderer renderer;

    LiveFilterView(Context context, int width, int height, float opacity, int grayRange, Callback callback) {
        super(context);
        captureWidth = width;
        captureHeight = height;
        this.opacity = opacity;
        this.grayRange = grayRange;
        this.callback = callback;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setOpaque(false);
        // Draw into this window's own texture rather than composing a second SurfaceView layer.
        setSurfaceTextureListener(this);
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture output, int width, int height) {
        if (renderer != null) renderer.close();
        renderer = new FilterRenderer(output);
        renderer.start(width, height);
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture output, int width, int height) {
        if (renderer != null) renderer.resize(width, height);
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture output) {
        if (renderer != null) {
            renderer.close();
            renderer = null;
        }
        return true;
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture output) {}

    private final class FilterRenderer {
        private final SurfaceTexture output;
        private final HandlerThread thread = new HandlerThread("Nightpane renderer");
        private final FloatBuffer vertices = ByteBuffer.allocateDirect(8 * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1});
        private final float[] transform = new float[16];
        private Handler render;
        private SurfaceTexture input;
        private Surface outputSurface;
        private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
        private EGLContext context = EGL14.EGL_NO_CONTEXT;
        private EGLSurface window = EGL14.EGL_NO_SURFACE;
        private int position;
        private int textureTransform;
        private boolean initialized;
        private boolean receivedFrame;
        private boolean failed;
        private volatile boolean closed;

        FilterRenderer(SurfaceTexture output) {
            this.output = output;
            vertices.position(0);
        }

        void start(int width, int height) {
            thread.start();
            render = new Handler(thread.getLooper());
            render.post(() -> open(width, height));
        }

        private void open(int width, int height) {
            if (closed || failed) return;
            try {
                openEgl();
                GLES20.glViewport(0, 0, width, height);
                int program = linkProgram();
                GLES20.glUseProgram(program);
                position = GLES20.glGetAttribLocation(program, "position");
                textureTransform = GLES20.glGetUniformLocation(program, "textureTransform");
                int[] names = new int[1];
                GLES20.glGenTextures(1, names, 0);
                int texture = names[0];
                int target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(target, texture);
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "stream"), 0);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "opacity"), opacity);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "backgroundTransmission"),
                        1f - dimAmount(grayRange));
                boolean graysOnly = grayRange != FULL_INVERSION;
                GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "graysOnly"), graysOnly ? 1 : 0);
                if (graysOnly) {
                    float start = grayStart(grayRange);
                    GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "grayEdges"),
                            start / 255f, (start + grayFeather(grayRange)) / 255f);
                } else {
                    GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(program, "luminanceInversion"),
                            1, false, LUMINANCE_INVERSION, 0);
                }

                input = new SurfaceTexture(texture);
                input.setDefaultBufferSize(captureWidth, captureHeight);
                input.setOnFrameAvailableListener(source -> draw(), render);
                Surface surface = new Surface(input);
                main.post(() -> {
                    if (closed) surface.release();
                    else callback.onInputReady(surface);
                });
            } catch (RuntimeException error) {
                fail(error);
            }
        }

        private void openEgl() {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] version = new int[2];
            require(display != EGL14.EGL_NO_DISPLAY
                    && EGL14.eglInitialize(display, version, 0, version, 1), "initialize");
            initialized = true;
            require(EGL14.eglBindAPI(EGL14.EGL_OPENGL_ES_API), "bind OpenGL ES");
            int[] attributes = {
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] count = new int[1];
            require(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0)
                    && count[0] > 0, "choose an RGBA config");
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                    new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            require(context != EGL14.EGL_NO_CONTEXT, "create a context");
            outputSurface = new Surface(output);
            window = EGL14.eglCreateWindowSurface(display, configs[0], outputSurface,
                    new int[]{EGL14.EGL_NONE}, 0);
            require(window != EGL14.EGL_NO_SURFACE
                    && EGL14.eglMakeCurrent(display, window, window, context), "attach the output texture");
        }

        void resize(int width, int height) {
            render.post(() -> {
                if (!closed && !failed && initialized) GLES20.glViewport(0, 0, width, height);
            });
        }

        private void draw() {
            if (closed || failed || input == null) return;
            try {
                input.updateTexImage();
                input.getTransformMatrix(transform);
                GLES20.glClearColor(0, 0, 0, 0);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                GLES20.glUniformMatrix4fv(textureTransform, 1, false, transform, 0);
                GLES20.glEnableVertexAttribArray(position);
                GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, vertices);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                require(EGL14.eglSwapBuffers(display, window), "display a frame");
                if (!receivedFrame) {
                    int error = GLES20.glGetError();
                    if (error != GLES20.GL_NO_ERROR) {
                        throw new IllegalStateException("OpenGL draw error " + error);
                    }
                    receivedFrame = true;
                    main.post(() -> {
                        if (!closed) callback.onFirstFrame();
                    });
                }
            } catch (RuntimeException error) {
                fail(error);
            }
        }

        void close() {
            closed = true;
            render.post(() -> {
                if (input != null) input.release();
                if (initialized) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                    if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window);
                    if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
                    EGL14.eglTerminate(display);
                    EGL14.eglReleaseThread();
                }
                if (outputSurface != null) outputSurface.release();
                thread.quitSafely();
            });
        }

        private void fail(RuntimeException error) {
            if (failed) return;
            failed = true;
            Log.w("Nightpane", "OpenGL live filter failed", error);
            main.post(() -> {
                if (!closed) callback.onRenderError();
            });
        }
    }

    private static void require(boolean ok, String action) {
        if (!ok) throw new IllegalStateException("Could not " + action + " (EGL " + EGL14.eglGetError() + ")");
    }

    static float dimAmount(int grayRange) {
        return grayRange == FULL_INVERSION ? FULL_INVERSION_DIM_AMOUNT : 0f;
    }

    static int previewColor(int color, int grayRange, float opacity) {
        if (opacity <= 0f) return color;
        int red = Color.red(color);
        int green = Color.green(color);
        int blue = Color.blue(color);
        float transmission = 1f - dimAmount(grayRange);
        if (grayRange == FULL_INVERSION) {
            return Color.rgb(
                    previewChannel(red * transmission, invertedChannel(0, red, green, blue), opacity, 1f),
                    previewChannel(green * transmission, invertedChannel(1, red, green, blue), opacity, 1f),
                    previewChannel(blue * transmission, invertedChannel(2, red, green, blue), opacity, 1f));
        }

        int spread = Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue));
        float t = (spread - grayStart(grayRange)) / grayFeather(grayRange);
        t = Math.max(0f, Math.min(1f, t));
        float strength = 1f - t * t * (3f - 2f * t);
        return Color.rgb(
                previewChannel(red, 255f - red, opacity, strength),
                previewChannel(green, 255f - green, opacity, strength),
                previewChannel(blue, 255f - blue, opacity, strength));
    }

    private static float invertedChannel(int channel, int red, int green, int blue) {
        return 255f + LUMINANCE_INVERSION[channel] * red
                + LUMINANCE_INVERSION[channel + 3] * green + LUMINANCE_INVERSION[channel + 6] * blue;
    }

    private static int previewChannel(float backdrop, float desired, float opacity, float strength) {
        float painted = (desired - (1f - opacity) * backdrop) / opacity;
        painted = Math.max(0f, Math.min(255f, painted));
        float alpha = opacity * strength;
        return Math.round(alpha * painted + (1f - alpha) * backdrop);
    }

    private static float grayStart(int range) {
        return range == 0 ? 1.5f : range + 0.5f;
    }

    private static float grayFeather(int range) {
        return range == 0 ? 0.5f : 8f;
    }

    private static int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            String message = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException(message);
        }
        return shader;
    }

    private static int linkProgram() {
        int vertex = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
        int fragment = 0;
        try {
            fragment = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
            int program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vertex);
            GLES20.glAttachShader(program, fragment);
            GLES20.glLinkProgram(program);
            int[] status = new int[1];
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
            if (status[0] == 0) {
                String message = GLES20.glGetProgramInfoLog(program);
                GLES20.glDeleteProgram(program);
                throw new IllegalStateException(message);
            }
            return program;
        } finally {
            GLES20.glDeleteShader(vertex);
            if (fragment != 0) GLES20.glDeleteShader(fragment);
        }
    }
}
