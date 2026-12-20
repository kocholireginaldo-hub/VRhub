package com.vrhub.proto

import android.opengl.GLES30
import android.util.Log

/**
 * Compilação e fontes GLSL ES 3.0 (como strings Kotlin — sem pasta res).
 */
object ShaderProgram {

    private const val TAG = "ShaderProgram"

    val VERTEX_SHADER = """
        #version 300 es
        precision mediump float;
        
        layout(location = 0) in vec2 aPosition;
        layout(location = 1) in vec2 aTexCoord;
        
        uniform mat4 uMVP;
        
        out vec2 vTexCoord;
        
        void main() {
            gl_Position = uMVP * vec4(aPosition, 0.0, 1.0);
            vTexCoord = aTexCoord;
        }
    """.trimIndent()

    val FRAGMENT_SHADER = """
        #version 300 es
        precision mediump float;
        
        in vec2 vTexCoord;
        out vec4 fragColor;
        
        uniform int uMaskShape;
        uniform float uCornerRadius;
        uniform vec2 uWindowSize;
        uniform float uTime;
        
        float sdCircle(vec2 p, float r) {
            return length(p) - r;
        }
        
        float sdRoundedBox(vec2 p, vec2 b, float r) {
            vec2 q = abs(p) - b + r;
            return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
        }
        
        float grid(vec2 uv, float spacing) {
            vec2 g = abs(fract(uv / spacing - 0.5) - 0.5) / fwidth(uv / spacing);
            float line = min(g.x, g.y);
            return 1.0 - min(line, 1.0);
        }
        
        float rings(vec2 uv, float spacing) {
            float d = length(uv - 0.5);
            float r = abs(fract(d / spacing - 0.5) - 0.5) / fwidth(d / spacing);
            return 1.0 - min(r, 1.0);
        }
        
        void main() {
            vec2 uv = vTexCoord;
            vec2 p = uv - 0.5;
            
            float sdf;
            if (uMaskShape == 0) {
                sdf = sdCircle(p, 0.5);
            } else {
                vec2 halfSize = vec2(0.5, 0.5);
                float rn = clamp(uCornerRadius / max(uWindowSize.x, uWindowSize.y), 0.0, 0.5);
                sdf = sdRoundedBox(p, halfSize, rn);
            }
            
            float alpha = 1.0 - smoothstep(-0.002, 0.002, sdf);
            
            if (alpha < 0.01) {
                fragColor = vec4(0.0, 0.0, 0.0, 1.0);
                return;
            }
            
            vec3 color = vec3(0.05, 0.07, 0.12);
            
            float g1 = grid(uv, 0.1);
            color = mix(color, vec3(0.2, 0.35, 0.5), g1 * 0.6);
            
            float g2 = grid(uv, 0.025);
            color = mix(color, vec3(0.15, 0.25, 0.35), g2 * 0.3);
            
            float r1 = rings(uv, 0.08);
            color = mix(color, vec3(0.3, 0.6, 0.9), r1 * 0.5);
            
            float cross = 0.0;
            if (abs(uv.x - 0.5) < 0.003 || abs(uv.y - 0.5) < 0.003) {
                cross = 1.0;
            }
            color = mix(color, vec3(1.0, 0.9, 0.2), cross * 0.9);
            
            float centerDist = length(uv - 0.5);
            if (centerDist < 0.03) {
                color = mix(color, vec3(1.0, 0.3, 0.2), 0.8);
            }
            
            float cornerMarker = 0.0;
            vec2 c1 = abs(uv - vec2(0.15, 0.15));
            vec2 c2 = abs(uv - vec2(0.85, 0.15));
            vec2 c3 = abs(uv - vec2(0.15, 0.85));
            vec2 c4 = abs(uv - vec2(0.85, 0.85));
            if (min(min(length(c1), length(c2)), min(length(c3), length(c4))) < 0.02) {
                cornerMarker = 1.0;
            }
            color = mix(color, vec3(0.2, 1.0, 0.4), cornerMarker * 0.9);
            
            if (uv.y > 0.72 && uv.y < 0.78 && uv.x > 0.25 && uv.x < 0.75) {
                color = mix(color, vec3(0.9, 0.95, 1.0), 0.7);
            }
            if (uv.y > 0.22 && uv.y < 0.28 && uv.x > 0.3 && uv.x < 0.7) {
                color = mix(color, vec3(0.7, 0.8, 0.9), 0.5);
            }
            
            fragColor = vec4(color, 1.0) * alpha;
        }
    """.trimIndent()

    fun loadShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            Log.e(TAG, "Shader compile error: $log")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertexShader = loadShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        if (vertexShader == 0) return 0
        val fragmentShader = loadShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        if (fragmentShader == 0) {
            GLES30.glDeleteShader(vertexShader)
            return 0
        }
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertexShader)
        GLES30.glAttachShader(program, fragmentShader)
        GLES30.glLinkProgram(program)
        val linked = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            Log.e(TAG, "Program link error: $log")
            GLES30.glDeleteProgram(program)
            GLES30.glDeleteShader(vertexShader)
            GLES30.glDeleteShader(fragmentShader)
            return 0
        }
        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)
        return program
    }
}
