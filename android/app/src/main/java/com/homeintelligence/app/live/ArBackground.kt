package com.homeintelligence.app.live

import android.opengl.GLES11Ext
import android.opengl.GLES30
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame

/** Dibuja la imagen de la cámara de ARCore (textura externa) en el área de la pantalla que se le indique. */
class ArBackground {
    var textureId = -1; private set
    private var prog = 0; private var aPos = 0; private var aTex = 0
    private val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val tex = FloatArray(8)
    private var texReady = false

    fun init() {
        val t = IntArray(1); GLES30.glGenTextures(1, t, 0); textureId = t[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        prog = Gl.program(
            """attribute vec2 aPos; attribute vec2 aTex; varying vec2 vTex;
            void main() { gl_Position = vec4(aPos, 0.0, 1.0); vTex = aTex; }""",
            """#extension GL_OES_EGL_image_external : require
            precision mediump float; varying vec2 vTex; uniform samplerExternalOES uTex;
            void main() { gl_FragColor = texture2D(uTex, vTex); }""")
        aPos = GLES30.glGetAttribLocation(prog, "aPos"); aTex = GLES30.glGetAttribLocation(prog, "aTex")
        texReady = false
    }

    fun draw(frame: Frame) {
        if (frame.hasDisplayGeometryChanged() || !texReady) {
            val out = java.nio.ByteBuffer.allocateDirect(32).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, Gl.floatBuffer(quad),
                Coordinates2d.TEXTURE_NORMALIZED, out)
            out.position(0); out.get(tex)
            texReady = true
        }
        if (frame.timestamp == 0L) return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST); GLES30.glDepthMask(false)
        GLES30.glUseProgram(prog)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glEnableVertexAttribArray(aPos); GLES30.glEnableVertexAttribArray(aTex)
        GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 0, Gl.floatBuffer(quad))
        GLES30.glVertexAttribPointer(aTex, 2, GLES30.GL_FLOAT, false, 0, Gl.floatBuffer(tex))
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(aPos); GLES30.glDisableVertexAttribArray(aTex)
        GLES30.glDepthMask(true)
    }
}
