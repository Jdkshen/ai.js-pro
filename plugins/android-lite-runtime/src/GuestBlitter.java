// SPDX-License-Identifier: GPL-3.0-only
package com.jdkshen.aijspro.lite;

import android.graphics.Bitmap;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLUtils;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import static android.opengl.EGL14.*;
import static android.opengl.GLES20.*;

/** One EGL window per lease. All methods run exclusively on lite-surface.
 * No HWUI draw is queued on RenderThread when the consumer leaves its route. */
final class GuestBlitter {
    private EGLDisplay display = EGL_NO_DISPLAY;
    private EGLContext context = EGL_NO_CONTEXT;
    private EGLSurface window = EGL_NO_SURFACE;
    private boolean initialized, uploaded;
    private final FloatBuffer positions = ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    private static void require(boolean ok, String op) throws IOException {
        if (!ok) throw new IOException(op + " EGL 0x" + Integer.toHexString(eglGetError()));
    }

    private static void checkGl(String op) throws IOException {
        int error = glGetError();
        if (error != GL_NO_ERROR) throw new IOException(op + " GL 0x" + Integer.toHexString(error));
    }

    private static void attach(int program, int type, String source) throws IOException {
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        int[] status = new int[1];
        glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) throw new IOException("PREVIEW_SHADER_FAILED");
        glAttachShader(program, shader);
        glDeleteShader(shader);
    }

    private void start(Surface surface, int w, int h) throws IOException {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        require(display != null && !EGL_NO_DISPLAY.equals(display), "display");
        int[] result = new int[2];
        require(eglInitialize(display, result, 0, result, 1), "initialize");
        initialized = true;
        int[] attrs = { EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
                EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_NONE };
        EGLConfig[] configs = new EGLConfig[1];
        require(eglChooseConfig(display, attrs, 0, configs, 0, 1, result, 0) && result[0] > 0, "config");
        context = eglCreateContext(display, configs[0], EGL_NO_CONTEXT,
                new int[]{EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE}, 0);
        require(context != null && !EGL_NO_CONTEXT.equals(context), "context");
        window = eglCreateWindowSurface(display, configs[0], surface, new int[]{EGL_NONE}, 0);
        require(window != null && !EGL_NO_SURFACE.equals(window), "window");
        require(eglMakeCurrent(display, window, window, context), "makeCurrent");
        require(eglQuerySurface(display, window, EGL_WIDTH, result, 0)
                && eglQuerySurface(display, window, EGL_HEIGHT, result, 1), "query");
        if (result[0] != w || result[1] != h) throw new IOException("SURFACE_SIZE_CHANGED");

        int program = glCreateProgram();
        attach(program, GL_VERTEX_SHADER, "attribute vec2 p; varying vec2 uv; void main(){"
                + "gl_Position=vec4(p,0.,1.); uv=p*vec2(.5,-.5)+.5;}");
        attach(program, GL_FRAGMENT_SHADER, "precision mediump float; varying vec2 uv;"
                + "uniform sampler2D img; void main(){gl_FragColor=texture2D(img,uv);}");
        glBindAttribLocation(program, 0, "p");
        glLinkProgram(program);
        glGetProgramiv(program, GL_LINK_STATUS, result, 0);
        if (result[0] == 0) throw new IOException("PREVIEW_LINK_FAILED");
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "img"), 0);
        positions.put(new float[]{-1,-1, 1,-1, -1,1, 1,1}).position(0);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, positions);
        glEnableVertexAttribArray(0);
        glGenTextures(1, result, 0);
        glBindTexture(GL_TEXTURE_2D, result[0]);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        glViewport(0, 0, w, h);
        checkGl("setup");
    }

    void draw(Surface surface, Bitmap bitmap) throws IOException {
        if (!initialized) start(surface, bitmap.getWidth(), bitmap.getHeight());
        if (uploaded) GLUtils.texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, bitmap);
        else GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        checkGl("draw");
        uploaded = true;
    }

    void post() throws IOException {
        require(eglSwapBuffers(display, window), "swap");
    }

    void close() {
        if (!initialized) return;
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (window != null && !EGL_NO_SURFACE.equals(window)) eglDestroySurface(display, window);
        // The context isn't shared. Destroying it also frees the program and texture.
        if (context != null && !EGL_NO_CONTEXT.equals(context)) eglDestroyContext(display, context);
        eglTerminate(display);
        eglReleaseThread();
        initialized = false;
    }
}
