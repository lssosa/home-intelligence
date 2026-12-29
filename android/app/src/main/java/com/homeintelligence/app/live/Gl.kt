package com.homeintelligence.app.live

import android.opengl.GLES30
import android.util.Log
import com.homeintelligence.live.MeshData
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer

/** Utilidades OpenGL ES 3.0 (sin dependencias externas). */
object Gl {
    fun floatBuffer(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

    fun intBuffer(a: IntArray): IntBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().apply { put(a); position(0) }

    fun program(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
            val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) { Log.e("HiGl", GLES30.glGetShaderInfoLog(s)); throw IllegalStateException("shader: " + GLES30.glGetShaderInfoLog(s)) }
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs)); GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("program: " + GLES30.glGetProgramInfoLog(p))
        return p
    }
}

/** Malla en la GPU (posición, normal, color e índices). */
class GpuMesh(m: MeshData) {
    private val vbo = IntArray(4)
    val count = m.indices.size
    var version = 0

    init {
        GLES30.glGenBuffers(4, vbo, 0)
        upload(0, m.positions); upload(1, m.normals); upload(2, m.colors)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, vbo[3])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.indices.size * 4, Gl.intBuffer(m.indices), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun upload(i: Int, a: FloatArray) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[i])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, a.size * 4, Gl.floatBuffer(a), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun draw(p: MeshProgram) {
        if (count == 0) return
        for ((i, loc) in intArrayOf(p.aPos, p.aNor, p.aCol).withIndex()) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[i])
            GLES30.glEnableVertexAttribArray(loc)
            GLES30.glVertexAttribPointer(loc, 3, GLES30.GL_FLOAT, false, 0, 0)
        }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, vbo[3])
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, count, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun release() { GLES30.glDeleteBuffers(4, vbo, 0) }
}

/** Programa para mallas con color por vértice, luz direccional y un tinte opcional (estimado, selección). */
class MeshProgram {
    val id = Gl.program(
        """#version 300 es
        uniform mat4 uMvp;
        in vec3 aPos; in vec3 aNor; in vec3 aCol;
        out vec3 vCol; out vec3 vNor;
        void main() { gl_Position = uMvp * vec4(aPos, 1.0); vCol = aCol; vNor = aNor; }""",
        """#version 300 es
        precision mediump float;
        uniform vec3 uLight; uniform vec4 uTint; uniform float uMix;
        in vec3 vCol; in vec3 vNor;
        out vec4 o;
        void main() {
            float d = abs(dot(normalize(vNor), uLight));
            vec3 c = mix(vCol, uTint.rgb, uMix) * (0.42 + 0.58 * d);
            o = vec4(c, uTint.a);
        }""")
    val aPos = GLES30.glGetAttribLocation(id, "aPos")
    val aNor = GLES30.glGetAttribLocation(id, "aNor")
    val aCol = GLES30.glGetAttribLocation(id, "aCol")
    private val uMvp = GLES30.glGetUniformLocation(id, "uMvp")
    private val uLight = GLES30.glGetUniformLocation(id, "uLight")
    private val uTint = GLES30.glGetUniformLocation(id, "uTint")
    private val uMix = GLES30.glGetUniformLocation(id, "uMix")

    fun use(mvp: FloatArray) {
        GLES30.glUseProgram(id)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniform3f(uLight, 0.37f, 0.84f, 0.40f)
        tint(1f, 1f, 1f, 1f, 0f)
    }

    fun tint(r: Float, g: Float, b: Float, a: Float, mix: Float) {
        GLES30.glUniform4f(uTint, r, g, b, a); GLES30.glUniform1f(uMix, mix)
    }
}

/** Líneas de un color (trayectoria, cámara del teléfono, contorno). */
class LineProgram {
    val id = Gl.program(
        """#version 300 es
        uniform mat4 uMvp; in vec3 aPos;
        void main() { gl_Position = uMvp * vec4(aPos, 1.0); }""",
        """#version 300 es
        precision mediump float; uniform vec4 uColor; out vec4 o;
        void main() { o = uColor; }""")
    private val aPos = GLES30.glGetAttribLocation(id, "aPos")
    private val uMvp = GLES30.glGetUniformLocation(id, "uMvp")
    private val uColor = GLES30.glGetUniformLocation(id, "uColor")

    fun draw(mvp: FloatArray, pts: FloatArray, mode: Int, r: Float, g: Float, b: Float, a: Float = 1f) {
        if (pts.size < 6) return
        GLES30.glUseProgram(id)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniform4f(uColor, r, g, b, a)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glVertexAttribPointer(aPos, 3, GLES30.GL_FLOAT, false, 0, Gl.floatBuffer(pts))
        GLES30.glDrawArrays(mode, 0, pts.size / 3)
        GLES30.glDisableVertexAttribArray(aPos)
    }
}
