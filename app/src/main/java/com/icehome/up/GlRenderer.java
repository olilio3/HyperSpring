package com.icehome.up;

import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Matrix;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.HardwareBuffer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.view.Surface;
import android.view.SurfaceControl;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Dibujo del genio con OpenGL ES en un hilo y contexto propios.
 *
 * Todo lo que dibuja el launcher (HWUI) pasa por un único hilo de render, y mientras abre o cierra
 * una app ese hilo está ocupado con su desenfoque y sus vistas: dibujar ahí costaba 15-50 ms por
 * fotograma en un móvil modesto. Con un contexto propio el genio no espera a nadie.
 *
 * <ul>
 * <li>Salida: una capa hija de la ventana del launcher, a la resolución del ajuste (50-100 %),
 *     que el compositor escala a pantalla completa.</li>
 * <li>Contenido: las capturas de la ventana entran sin copias en una {@link SurfaceTexture}
 *     (textura externa), como hace Android con la animación de girar la pantalla. Antes de la
 *     primera captura, al abrir, el color de la app con su icono en el centro, hecho en el propio
 *     shader (sin crear ni subir imágenes al empezar).</li>
 * <li>Forma: un solo fragment shader, la misma deformación analítica e invertible de siempre.</li>
 * </ul>
 *
 * Todo en el hilo de dibujo, salvo {@link #queue}, que llama el hilo de capturas.
 */
final class GlRenderer {

    /** Resolución pedida en ajustes (respecto a la pantalla); se aplica al empezar una animación. */
    static volatile float wantedScale = 0.75f;
    /** Resolución de la capa actual: dibujo y capturas (solo hilo de dibujo, salvo lectura). */
    static volatile float scale = 0.75f;

    /** Filas de la malla del genio: la curva de los bordes se calcula una vez por fila, no por píxel. */
    static final int ROWS = 64;

    /**
     * Deformación "genio", en coordenadas de pantalla. Cada fila (s = 0 arriba, 1 abajo) está a
     * n del extremo lejano (0) al cercano al icono (1): con el icono abajo n = s; con el icono
     * arriba la copa se da la vuelta, n = 1 - s ({@code flip}, que pasa de uno a otro sin saltos
     * según la altura del icono). Su progreso de anchura es k = pw^e(n): e va de g.y (< 1, el
     * extremo lejano se adelanta al muelle de MIUI) a g.z (> 1, el cercano se queda pegado al
     * icono). La anchura de la fila va de la del icono a la de la pantalla con k; su centro, del
     * del muelle hacia el del icono con un peso pw^((g.z - 1)·n²), curva suave sin esquinas (con
     * una esquina, al cerrar en diagonal la copa se doblaba como una camiseta). Y la inclinación
     * de la lámpara ({@code bend}, repartida en curva desde el extremo cercano).
     *
     * Todo eso solo depende de la fila: lo calcula el vertex shader en una malla de {@link #ROWS}
     * filas que sigue el contorno del genio (con 2 px de margen para el antialias). Así la GPU no
     * repite potencias en cada píxel y solo pinta los píxeles del genio, no la pantalla entera.
     * Al fragment shader le llegan los bordes de su fila (vE) y la corrección por su pendiente (vD).
     * aRow = (posición de la fila 0..1, lado 0 = izquierdo / 1 = derecho).
     */
    /**
     * Profundidad: la ventana es una lámina que se inclina y se curva hacia el fondo, vista con
     * una cámara. A una altura y0 de la lámina (px desde su centro, sin perspectiva) está a
     * z = persp.z + persp.x·y0 + persp.y·y0² más lejos (en fracción de la distancia a la cámara):
     * persp.x la inclina (arriba atrás o abajo atrás) y persp.y dobla los dos extremos hacia
     * atrás, como una hoja que se curva. persp.z la empuja entera lo justo para que ningún punto
     * quede más cerca que el rectángulo de MIUI: la ventana solo se aleja, nunca se sale de la
     * pantalla. A esa altura todo se ve 1 / (1 + z) de grande. {@code unproject} es la cuenta al
     * revés (de la pantalla a la lámina), exacta con la fórmula de segundo grado en su forma
     * estable (sin dividir por persp.y, que puede ser 0).
     */
    private static final String PERSP =
            "float shrink(float y0) { return 1.0 / (1.0 + persp.z + persp.x * y0 + persp.y * y0 * y0); }\n"
            + "float project(float y0) { return y0 * shrink(y0); }\n"
            + "float unproject(float yy) {\n"
            + "  float a = 1.0 - yy * persp.x, b = 1.0 + persp.z;\n"
            + "  return 2.0 * yy * b / max(a + sqrt(max(a * a - 4.0 * yy * yy * persp.y * b, 0.0)), 0.001);\n"
            + "}\n";

    private static final String VERTEX =
            "attribute vec2 aRow;\n"
            + "uniform vec4 cur;\n"
            + "uniform vec4 icon;\n"
            + "uniform vec4 g;\n"
            + "uniform float fullHalf;\n"
            + "uniform float bend;\n"
            + "uniform float flip;\n"
            + "uniform float cup;\n"
            + "uniform float scale;\n"
            + "uniform vec2 buf;\n"
            + "uniform vec3 persp;\n"
            + "uniform vec4 vel;\n"
            + "uniform vec4 ex;\n"
            + "uniform vec4 ex2;\n"
            + "uniform float sheet;\n"
            + "uniform vec4 rows[24];\n"
            + "varying vec2 vE;\n"
            + "varying vec2 vD;\n"
            + "varying vec2 vS;\n"
            + PERSP
            + "vec2 row(float s) {\n"
            + "  float q = max(g.x, 0.0001);\n"
            + "  float n = mix(s, 1.0 - s, flip);\n"
            // Genio clásico: la misma desaparición cerca del icono (Genie.shape) para salir
            // del icono y volver a él sin saltos.
            + "  float envc = smoothstep(0.0, 0.12, q);\n"
            + "  float k = mix(q, pow(q, mix(g.y, g.z, n)), envc);\n"
            + "  float w = mix(1.0, pow(q, max(g.z - 1.0, 0.0) * n * n), envc);\n"
            + "  float c = mix((icon.x + icon.z) * 0.5, (cur.x + cur.z) * 0.5, w);\n"
            + "  c += bend * (1.0 - n) * (1.0 - n);\n"
            + "  float h = mix((icon.z - icon.x) * 0.5, fullHalf, k);\n"
            + "  return vec2(c - h, c + h);\n"
            + "}\n"
            + "void main() {\n"
            + "  float h = max(cur.w - cur.y, 1.0);\n"
            // Margen de la malla: 2 px de antialias, más la mitad de la estela del desenfoque
            // (si no, el borde desenfocado quedaría cortado).
            + "  float mb = 2.0 + 0.5 * max(max(abs(vel.x), abs(vel.y)), max(abs(vel.z), abs(vel.w)));\n"
            // iOS (cup 3): el cuadrilátero de esquinas ex.xy, ex.zw, ex2.xy, ex2.zw. La malla es el
            // rectángulo que lo contiene; el fragment shader recorta la forma exacta.
            + "  vS = vec2(0.0, 1.0);\n"
            // iOS 26, la hoja: la fila k de la malla (0..64) va a su franja. Las filas 1..63 recorren
            // la hoja de arriba (v = 0) abajo (v = 1) interpolando entre las 24 franjas; la 0 y la 64
            // son el margen (antialias y sombra) por encima y por debajo. Cada fila lleva sus bordes
            // (vE), la corrección por la pendiente de cada lado (vD) y su v y su luz (vS).
            + "  if (cup > 2.5 && sheet > 0.5) {\n"
            + "    float k = floor(aRow.x * 64.0 + 0.5);\n"
            + "    float vv = clamp((k - 1.0) / 62.0, 0.0, 1.0);\n"
            + "    float fi = vv * 23.0;\n"
            + "    float i0 = min(floor(fi), 22.0);\n"
            + "    vec4 ra = rows[int(i0)];\n"
            + "    vec4 rb = rows[int(i0) + 1];\n"
            + "    vec4 r = mix(ra, rb, fi - i0);\n"
            + "    float m = mb + 3.0 * g.z;\n"
            + "    float y = r.x;\n"
            + "    if (k < 0.5) y = rows[0].x - m;\n"
            + "    if (k > 63.5) y = rows[23].x + m;\n"
            + "    float dyr = max(rb.x - ra.x, 0.01);\n"
            + "    float sl = (rb.y - ra.y) / dyr, sr = (rb.z - ra.z) / dyr;\n"
            + "    vE = r.yz;\n"
            + "    vD = vec2(inversesqrt(1.0 + sl * sl), inversesqrt(1.0 + sr * sr));\n"
            + "    vS = vec2(vv, r.w);\n"
            + "    float xs = aRow.y < 0.5 ? r.y - m : r.z + m;\n"
            + "    gl_Position = vec4(xs * scale / buf.x * 2.0 - 1.0, 1.0 - 2.0 * y * scale / buf.y, 0.0, 1.0);\n"
            + "    return;\n"
            + "  }\n"
            + "  if (cup > 2.5) {\n"
            + "    float x0 = min(min(ex.x, ex.z), min(ex2.x, ex2.z)), x1 = max(max(ex.x, ex.z), max(ex2.x, ex2.z));\n"
            + "    float y0 = min(min(ex.y, ex.w), min(ex2.y, ex2.w)), y1 = max(max(ex.y, ex.w), max(ex2.y, ex2.w));\n"
            // Margen extra para la sombra (g.z = su largo; a 3 largos ya casi no se ve).
            + "    float m = mb + 3.0 * g.z;\n"
            + "    float yb = mix(y0 - m, y1 + m, aRow.x);\n"
            + "    float xb = aRow.y < 0.5 ? x0 - m : x1 + m;\n"
            + "    vE = vec2(0.0);\n"
            + "    vD = vec2(1.0);\n"
            + "    gl_Position = vec4(xb * scale / buf.x * 2.0 - 1.0, 1.0 - 2.0 * yb * scale / buf.y, 0.0, 1.0);\n"
            + "    return;\n"
            + "  }\n"
            // Profundidad (cup = 2): la lámina inclinada y curvada, vista en perspectiva. Cada fila
            // de la malla es una altura de la pantalla; su anchura es la de la lámina a esa altura
            // (más lejos, más estrecha). El fragment shader hace la cuenta exacta en cada píxel.
            + "  if (cup > 1.5) {\n"
            + "    float cx = (cur.x + cur.z) * 0.5, cy = (cur.y + cur.w) * 0.5;\n"
            + "    float hw = (cur.z - cur.x) * 0.5, hh = h * 0.5;\n"
            + "    float yt = project(-hh), yb = project(hh);\n"
            + "    float yd = cy + mix(yt - mb, yb + mb, aRow.x);\n"
            + "    float y0 = clamp(unproject(yd - cy), -hh, hh);\n"
            + "    float xd = cx + (aRow.y < 0.5 ? -1.0 : 1.0) * (hw * shrink(y0) + mb);\n"
            + "    vE = vec2(0.0);\n"
            + "    vD = vec2(1.0);\n"
            + "    gl_Position = vec4(xd * scale / buf.x * 2.0 - 1.0, 1.0 - 2.0 * yd * scale / buf.y, 0.0, 1.0);\n"
            + "    return;\n"
            + "  }\n"
            + "  float y = cur.y - mb + aRow.x * (h + 2.0 * mb);\n"
            + "  float s = clamp((y - cur.y) / h, 0.0, 1.0);\n"
            + "  vec2 e = row(s);\n"
            + "  vec2 e2 = row(clamp(s + 1.0 / h, 0.0, 1.0)) - e;\n"
            + "  vE = e;\n"
            + "  vD = vec2(inversesqrt(1.0 + e2.x * e2.x), inversesqrt(1.0 + e2.y * e2.y));\n"
            + "  float x = aRow.y < 0.5 ? e.x - mb : e.y + mb;\n"
            + "  gl_Position = vec4(x * scale / buf.x * 2.0 - 1.0, 1.0 - 2.0 * y * scale / buf.y, 0.0, 1.0);\n"
            + "}\n";

    /**
     * Cada píxel: distancia al borde (esquinas redondeadas, antialias corregido por la pendiente),
     * contenido en (u, s), debajo el color de la app y encima, fundido, el icono ({@code iconMix}):
     * el genio sale del icono y vuelve a ser el icono. g = (pw, ex.x, ex.y, radio).
     */
    static final String FRAGMENT_BODY =
            "uniform vec4 cur;\n"
            + "uniform vec4 icon;\n"
            + "uniform vec4 g;\n"
            + "uniform float iconMix;\n"
            + "uniform vec4 bg;\n"
            + "uniform float scale;\n"
            + "uniform float bufH;\n"
            // Profundidad: persp = inclinación, curvatura y empuje (ver PERSP); vel = lo que se mueve cada
            // borde (izquierdo, arriba, derecho, abajo) mientras «el obturador está abierto».
            // En los demás estilos los dos son 0 y todo queda como antes.
            + "uniform float cup;\n"
            + "uniform float curve26;\n"
            + "uniform float iconTall;\n"
            + "uniform float radNear;\n"
            + "uniform vec3 persp;\n"
            + "uniform vec4 vel;\n"
            // iOS: las 4 esquinas de su cuadrilátero (ver Genie.shapeOnly); media pantalla.
            + "uniform vec4 ex;\n"
            + "uniform vec4 ex2;\n"
            + "uniform float fullHalf;\n"
            // iOS 26: 0 = el contenido se estira a la forma (los demás estilos); si no, la
            // proporción (alto/ancho) de la pantalla: app e icono van al ancho y pegados arriba, y lo
            // que no cabe abajo se recorta (la forma es más baja que la pantalla).
            + "uniform float fit;\n"
            // iOS 26, la hoja: 1 = la forma son las franjas (vE, vD y vS por fila, ver VERTEX).
            + "uniform float sheet;\n"
            + "varying vec2 vE;\n"
            + "varying vec2 vD;\n"
            + "varying vec2 vS;\n"
            + PERSP
            // iOS: dónde está cada lado a la altura v (0 arriba, 1 abajo), de 0 (x de la esquina
            // de arriba) a 1 (x de la de abajo). t va del extremo ancho (0) al estrecho (1): la
            // potencia (1,35) deja ancho más tramo y el smoothstep pone los lados verticales en
            // las esquinas. Con 1.0 y sin smoothstep sería la línea recta de antes.
            // curve26 (iOS 26): 0 = curva de siempre, 1 = la del iPhone 18 Pro (17/12/2026): los
            // lados bajan casi rectos desde el extremo ancho y se van cerrando cada vez más hacia
            // el icono, sin enderezarse al final (como un vaso): t elevado a 2 (modelo de 4 esquinas, medido: casi rectos arriba y se cierran más hacia el icono). La S de siempre
            // se ponía vertical en la esquina estrecha, y los lados rectos (3.7.2) parecían un trapecio.
            + "float iosEdge(float v, float wide) {\n"
            + "  float t = clamp(mix(1.0 - v, v, wide), 0.0, 1.0);\n"
            + "  float b = pow(t, 1.35);\n"
            + "  float e = b * b * (3.0 - 2.0 * b);\n"
            + "  float c = pow(t, 2.0);\n"
            + "  return mix(mix(1.0 - e, e, wide), mix(1.0 - c, c, wide), curve26);\n"
            + "}\n"
            + "void main() {\n"
            + "  vec2 p = vec2(gl_FragCoord.x, bufH - gl_FragCoord.y) / scale;\n"
            + "  float wE, h, u, s, d;\n"
            // iOS (cup 3): cuadrilátero de esquinas q0 arriba-izq., q1 arriba-der., q2 abajo-der.,
            // q3 abajo-izq. (copa hacia el icono, ver Genie.shapeOnly). Cada píxel se lleva a (u, s)
            // con la inversa de la interpolación bilineal (el contenido se deforma con la forma); la
            // distancia al borde, en px, con el ancho y el alto del cuadrilátero en ese punto, y las
            // esquinas redondeadas como en los demás estilos (antialias de un píxel).
            // iOS 26, la hoja (ver Genie.ios26): cada fila llega con sus bordes (vE), su v dentro de
            // la app y su luz (vS). Arriba y abajo de la hoja, en ex.x y ex.y, y el alto de la franja
            // de delante (la que manda en el contenido al ancho) en ex.z. Esquinas continuas como las
            // de Apple: superelipse de exponente 3,3 que llega a 1,53 veces el radio (ver abajo).
            + "  if (cup > 2.5 && sheet > 0.5) {\n"
            + "    wE = max(vE.y - vE.x, 1.0);\n"
            + "    h = max(ex.z, 1.0);\n"
            + "    u = clamp((p.x - vE.x) / wE, 0.0, 1.0);\n"
            + "    s = clamp(vS.x, 0.0, 1.0);\n"
            + "    float dx = min((p.x - vE.x) * vD.x, (vE.y - p.x) * vD.y);\n"
            + "    float dy = min(p.y - ex.x, ex.y - p.y);\n"
            // Arriba ex2.x y abajo ex2.y (hasta dónde llega la curva), con exponente ex2.z.
            + "    float radS = min(s < 0.5 ? ex2.x : ex2.y, min(wE, max(ex.y - ex.x, 1.0)) * 0.5);\n"
            + "    vec2 cs = max(vec2(radS - dx, radS - dy), 0.0) / max(radS, 0.001);\n"
            + "    float nrm = pow(pow(cs.x, ex2.z) + pow(cs.y, ex2.z), 1.0 / ex2.z);\n"
            + "    d = (dx < radS && dy < radS) ? (1.0 - nrm) * radS : min(dx, dy);\n"
            + "  } else if (cup > 2.5) {\n"
            + "    vec2 q0 = ex.xy, q1 = ex.zw, q2 = ex2.xy, q3 = ex2.zw;\n"
            + "    vec2 e = q1 - q0, f = q3 - q0, gq = q0 - q1 + q2 - q3, hv = p - q0;\n"
            + "    float k2 = gq.x * f.y - gq.y * f.x;\n"
            + "    float k1 = e.x * f.y - e.y * f.x + hv.x * gq.y - hv.y * gq.x;\n"
            + "    float k0 = hv.x * e.y - hv.y * e.x;\n"
            + "    float vv;\n"
            + "    if (abs(k2) < 0.001 * abs(k1)) vv = -k0 / k1;\n"
            + "    else {\n"
            + "      float w = sqrt(max(k1 * k1 - 4.0 * k0 * k2, 0.0));\n"
            + "      vv = (-k1 - w) / (2.0 * k2);\n"
            + "      if (vv < -0.5 || vv > 1.5) vv = (-k1 + w) / (2.0 * k2);\n"
            + "    }\n"
            // Lados curvos (3.6.1): con lados rectos el cambio de anchura de arriba abajo era una
            // línea (un trapecio). En iOS la anchura cambia en curva: el lado ancho sigue ancho
            // casi hasta la mitad y la ventana se estrecha suave hacia el icono, con los lados
            // verticales en las dos esquinas (forma de genio suave). Solo se curva la x de cada
            // lado (iosEdge); la altura de cada fila no cambia, así que el vv de la bilineal sirve.
            // Sin diferencia de anchura entre arriba y abajo (ventana quieta) no se nota nada.
            + "    float wide = step(length(q2 - q3), length(q1 - q0));\n"
            + "    float ev = iosEdge(vv, wide);\n"
            + "    float evn = iosEdge(vv + 0.002, wide);\n"
            + "    vec2 lp = vec2(mix(q0.x, q3.x, ev), mix(q0.y, q3.y, vv));\n"
            + "    vec2 rp = vec2(mix(q1.x, q2.x, ev), mix(q1.y, q2.y, vv));\n"
            + "    vec2 rw = rp - lp;\n"
            + "    float uu = dot(p - lp, rw) / max(dot(rw, rw), 1.0);\n"
            + "    wE = max(length(rw), 1.0);\n"
            + "    h = max(length(mix(q3, q2, uu) - mix(q0, q1, uu)), 1.0);\n"
            + "    u = clamp(uu, 0.0, 1.0);\n"
            + "    s = clamp(vv, 0.0, 1.0);\n"
            // Antialias de un píxel también donde el lado va inclinado: la distancia en
            // horizontal se corrige con la pendiente de cada lado en esta fila.
            + "    float hy = max(abs(q3.y - q0.y), 1.0) * 0.002;\n"
            + "    float sl = (q3.x - q0.x) * (evn - ev) / hy, sr = (q2.x - q1.x) * (evn - ev) / hy;\n"
            + "    float dx = min(uu * inversesqrt(1.0 + sl * sl), (1.0 - uu) * inversesqrt(1.0 + sr * sr)) * wE;\n"
            + "    float dy = min(vv, 1.0 - vv) * h;\n"
            // Esquinas del lado estrecho (el del icono) con su propio radio (radNear, iOS 26):
            // en el iPhone son bastante más redondas que las del lado ancho. El lado estrecho
            // es el de abajo si wide = 1 y el de arriba si wide = 0. Con radNear <= 0, igual que antes.
            + "    float nearSide = mix(step(vv, 0.5), step(0.5, vv), wide);\n"
            + "    float rBase = (radNear > 0.0 && nearSide > 0.5) ? radNear : g.w;\n"
            + "    float rad = min(rBase, min(wE * 0.5, h * 0.5));\n"
            + "    d = (dx < rad && dy < rad) ? rad - length(vec2(rad - dx, rad - dy)) : min(dx, dy);\n"
            // Esquinas continuas de iOS (solo iOS 26), en vez del cuarto de círculo (que deja una unión
            // seca con el lado recto y delata el cuadrado plano). Superelipse de exponente 3,3 que llega
            // a 1,53 veces el radio: así se mete en la diagonal lo mismo que un círculo de ese radio (se
            // ve igual de redonda) y empieza a curvarse antes, como la esquina continua de Apple. La de
            // antes (exponente 5, x1,28) se pegaba tanto al ángulo recto que se veía la mitad de redonda
            // (medido en un vídeo de iOS 26, 17/12/2026: ~8 % del ancho frente a ~29 %). El max evita
            // pow de un negativo; cerca del borde esta d es casi la distancia real (sirve para el antialias).
            + "    if (curve26 > 0.5) {\n"
            + "      float radS = min(rad * 1.53, min(wE, h) * 0.5);\n"
            + "      vec2 cs = max(vec2(radS - dx, radS - dy), 0.0) / max(radS, 0.001);\n"
            + "      float nrm = pow(pow(cs.x, 3.3) + pow(cs.y, 3.3), 0.303);\n"
            + "      d = (dx < radS && dy < radS) ? (1.0 - nrm) * radS : min(dx, dy);\n"
            + "    }\n"
            + "  } else if (cup > 1.5) {\n"
            // Profundidad: de la pantalla al punto de la lámina (y0, x0), y allí, como siempre,
            // la distancia al borde redondeado. Se pasa a píxeles de pantalla con la escala de
            // esa altura (k), para que el antialias sea de un píxel también lejos.
            + "    float cx = (cur.x + cur.z) * 0.5, cy = (cur.y + cur.w) * 0.5;\n"
            + "    float hw = max((cur.z - cur.x) * 0.5, 0.5), hh = max((cur.w - cur.y) * 0.5, 0.5);\n"
            + "    float y0 = unproject(p.y - cy);\n"
            + "    float k = shrink(y0);\n"
            + "    float x0 = (p.x - cx) / k;\n"
            + "    wE = 2.0 * hw * k;\n"
            + "    h = 2.0 * hh * k;\n"
            + "    u = clamp(x0 / (2.0 * hw) + 0.5, 0.0, 1.0);\n"
            + "    s = clamp(y0 / (2.0 * hh) + 0.5, 0.0, 1.0);\n"
            + "    float dx = hw - abs(x0), dy = hh - abs(y0);\n"
            + "    float rad = min(g.w, min(hw, hh));\n"
            + "    d = ((dx < rad && dy < rad) ? rad - length(vec2(rad - dx, rad - dy)) : min(dx, dy)) * k;\n"
            + "  } else {\n"
            + "    wE = max(vE.y - vE.x, 1.0);\n"
            + "    u = clamp((p.x - vE.x) / wE, 0.0, 1.0);\n"
            + "    h = max(cur.w - cur.y, 1.0);\n"
            + "    s = clamp((p.y - cur.y) / h, 0.0, 1.0);\n"
            + "    float dx = min((p.x - vE.x) * vD.x, (vE.y - p.x) * vD.y);\n"
            + "    float dy = min(p.y - cur.y, cur.w - p.y);\n"
            + "    float rad = min(g.w, min(wE * 0.5, h * 0.5));\n"
            + "    d = (dx < rad && dy < rad) ? rad - length(vec2(rad - dx, rad - dy)) : min(dx, dy);\n"
            + "  }\n"
            // Lo que se mueve este punto: mezcla de la velocidad de los bordes según dónde está.
            // Así, al crecer, cada borde se desenfoca hacia fuera (un zoom) y el centro casi nada.
            // Altura dentro de la app: la misma s, o (iOS 26) al ancho desde arriba.
            // Con el ancho total de la forma (cur, el lado ancho), no el de la fila: en el lado
            // estrecho h/wE pasaba de la proporción de la pantalla y se repetía la última fila.
            + "  float wF = max(cur.z - cur.x, 1.0);\n"
            + "  float sc = fit > 0.0 ? min(s * h / (wF * fit), 1.0) : s;\n"
            + "  vec2 mv = vec2(mix(vel.x, vel.z, u), mix(vel.y, vel.w, s));\n"
            + "  float ml = length(mv);\n"
            // El borde también se desenfoca: el antialias se ensancha con la estela.
            + "  float a = clamp(d / max(1.0 / scale, ml * 0.5) + 0.5, 0.0, 1.0);\n"
            // iOS: fuera de la ventana, su sombra (g.y = fuerza, g.z = largo; fuera, d < 0).
            + "  if (a <= 0.0) { gl_FragColor = cup > 2.5 ? vec4(0.0, 0.0, 0.0, g.y * exp(d / max(g.z, 1.0))) : vec4(0.0); return; }\n"
            + "  vec4 col;\n"
            + "  if (ml * scale < 1.5) {\n"
            + "    col = CONTENT(u, sc);\n"
            + "  } else {\n"
            // Desenfoque de movimiento: 8 muestras a lo largo de la estela, centradas en el punto
            // (de −0,5 a +0,5 del recorrido). Es lo que haría una cámara con el obturador abierto.
            + "    vec2 duv = mv / vec2(wE, h);\n"
            + "    col = vec4(0.0);\n"
            + "    for (int i = 0; i < 8; i++) {\n"
            + "      float t = float(i) / 7.0 - 0.5;\n"
            + "      col += CONTENT(clamp(u - duv.x * t, 0.0, 1.0), clamp(sc - duv.y * t, 0.0, 1.0));\n"
            + "    }\n"
            + "    col *= 0.125;\n"
            + "  }\n"
            + "  col = col + bg * (1.0 - col.a);\n"
            // Hoja de iOS 26: lo que va inclinado hacia el fondo (la franja comprimida) recibe menos
            // luz (vS.y < 1). En los demás estilos vS.y es 1.
            + "  col.rgb *= vS.y;\n"
            // Fundido con el icono. El icono va cuadrado y centrado (antes se
            // estiraba a toda la forma); lo que sobra arriba y abajo se desvanece a transparente, así la
            // forma acaba siendo solo el icono (rellenarlo con el color del borde dejaba franjas oscuras).
            + "  if (iconMix > 0.0) {\n"
            // iOS 26: el icono, del ancho de la forma y arriba (como la app); debajo sigue la app.
            // En vuelo la forma es algo más alta que ancha: el icono se estira con ella (hasta 1,45).
            + "    float tall = max(h / wF, 0.001), over = tall / clamp(tall, 1.0, 1.45);\n"
            + "    vec2 qm = fit > 0.0 ? vec2(u, s * over)\n"
            + "        : (vec2(u, s) - 0.5) * vec2(wE, h) / max(min(wE, h), 1.0) + 0.5;\n"
            // Desde un widget: con su proporción, sin estirarse, y lo que falta por debajo se rellena
            // con su propio fondo (la fila de casi abajo del todo, lejos de sus esquinas redondeadas).
            + "    if (iconTall > 0.0) {\n"
            + "      over = tall / iconTall;\n"
            + "      float grown = clamp((over - 1.0) * 20.0, 0.0, 1.0), end = mix(1.0, 0.955, grown);\n"
            + "      qm = vec2(u, s * over);\n"
            + "      if (qm.y > end) qm = vec2(clamp(u, 0.06 * grown, 1.0 - 0.06 * grown), end);\n"
            + "    }\n"
            + "    vec4 ik = vec4(0.0);\n"
            // (Un píxel de margen abajo: con el redondeo, h/wF puede pasar de 1 por muy poco y el
            // antialias del borde cogía el color de la app, una raya al posarse con apps oscuras.)
            + "    bool inIcon = qm.x >= 0.0 && qm.x <= 1.0 && qm.y >= 0.0 && qm.y <= 1.0 + 1.0 / wF;\n"
            + "    if (inIcon) ik = texture2D(iconTex, clamp(qm, 0.0, 1.0));\n"
            // Temas con iconos de cristal (semitransparentes, #56): el genio salía translúcido.
            // En el icono se ve como el del tema; según se aleja de él pasa a opaco. La forma
            // (esquinas, borde suave) se conserva: solo sube la opacidad de lo que ya se ve.
            + "    vec4 op = ik.a > 0.004 ? vec4(ik.rgb / ik.a, 1.0) * min(1.0, ik.a * 4.0) : vec4(0.0);\n"
            + "    ik = mix(ik, op, 1.0 - iconMix);\n"
            // iOS 26: con la forma ya más alta que el icono, el icono va encima de la app (no en su
            // lugar): en sus esquinas redondeadas (transparentes) se veía el escritorio, como mordiscos.
            // Y antes que la app, el propio fondo del icono (su canto de arriba o de abajo, donde no hay dibujo), también
            // por debajo de él: en el iPhone su color llena la tarjeta entera mientras se funde. Con la
            // app a la vista ahí, si era oscura, el icono llevaba un filo negro (22/12/2026).
            + "    if (fit > 0.0) {\n"
            + "      float more = clamp((over - 1.0) * 10.0, 0.0, 1.0);\n"
            + "      ik += texture2D(iconTex, vec2(mix(0.5, u, 0.6), qm.y < 0.5 ? 0.05 : 0.95)) * (1.0 - ik.a) * more;\n"
            + "      ik += col * (1.0 - ik.a) * more;\n"
            + "    }\n"
            + "    col = mix(col, ik, iconMix);\n"
            + "  }\n"
            // (iOS: en el borde con antialias, la sombra por debajo, para que no quede una raya clara.)
            + "  gl_FragColor = col * a + (cup > 2.5 ? vec4(0.0, 0.0, 0.0, g.y * (1.0 - a)) : vec4(0.0));\n"
            + "}\n";

    /** Contenido = captura de la ventana (textura externa, con la transformación de SurfaceTexture). */
    /** Pantalla provisional: icono centrado (splash = media anchura en u, ídem en v, 1 si hay icono). */
    private static final String SPLASH_AT =
            "vec4 splashAt(vec2 uv) {\n"
            + "  vec2 q = (uv - 0.5) / (2.0 * splash.xy) + 0.5;\n"
            + "  vec2 inside = step(0.0, q) * step(q, vec2(1.0));\n"
            + "  return texture2D(iconTex, clamp(q, 0.0, 1.0)) * (inside.x * inside.y * splash.z);\n"
            + "}\n";

    /**
     * Contenido = captura de la ventana. Al llegar la primera (al abrir), {@code fade} la funde
     * desde la pantalla provisional en unos fotogramas, sin cambio en seco.
     */
    static final String FRAGMENT_WINDOW =
            "#extension GL_OES_EGL_image_external : require\n"
            + "precision highp float;\n"
            + "uniform samplerExternalOES content;\n"
            + "uniform mat4 texM;\n"
            + "uniform sampler2D iconTex;\n"
            + "uniform vec3 splash;\n"
            + "uniform float fade;\n"
            + SPLASH_AT
            + "vec4 windowAt(vec2 uv) {\n"
            + "  vec4 w = texture2D(content, (texM * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy);\n"
            + "  return fade >= 1.0 ? w : mix(splashAt(uv), w, fade);\n"
            + "}\n"
            + "#define CONTENT(u, v) windowAt(vec2(u, v))\n";

    /**
     * Contenido = pantalla de inicio provisional: transparente (queda el color de la app) con el
     * icono en el centro. splash = (media anchura del icono en u, ídem en v, 1 si hay icono).
     */
    static final String FRAGMENT_SPLASH =
            "precision highp float;\n"
            + "uniform sampler2D iconTex;\n"
            + "uniform vec3 splash;\n"
            + SPLASH_AT
            + "#define CONTENT(u, v) splashAt(vec2(u, v))\n";

    /** Geometría de un instante (coordenadas de pantalla). */
    static final class Geo {
        final RectF cur = new RectF(), icon = new RectF();
        float pw, lead, lag, radius, iconMix;
        /** Pantalla provisional: icono de este tamaño (fracción del ancho) en el centro; 0 = sin icono. */
        float splashIcon;
        /** Físicas de lámpara: desplazamiento horizontal (px) del extremo lejano. */
        float bend;
        /** 0 = icono abajo (la copa se estrecha hacia abajo), 1 = icono arriba (al revés). */
        float flip;
        /** 1 = forma de copa; 0 = genio clásico. */
        float cup;
        /** iOS 26: 0 = la curva en S de siempre, 1 = la del iPhone (ver iosEdge); solo lo pone Genie.ios26. */
        float curve26;
        /** iOS 26, desde un widget: su alto/ancho (no se estira, solo se alarga su fondo); 0 = un icono. */
        float iconTall;
        /** iOS 26: radio en px de las dos esquinas del lado estrecho (el del icono); 0 = igual que radius. */
        float radiusNear;
        /** Con captura: 1 = solo la captura; menos, fundida con la pantalla provisional. */
        float fade = 1f;
        /** iOS 26: proporción alto/ancho de la pantalla (app e icono al ancho, arriba); 0 = estirados. */
        float fit;
        /** Profundidad: inclinación (1/px), curvatura (1/px²) y empuje hacia el fondo de la lámina (ver PERSP). 0 = plana. */
        float tilt, curl, push;
        /** Profundidad: cuánto más lejos está arriba que abajo (ver Genie.applyTilt). */
        float tiltTarget;
        /** Profundidad: lo que se mueve cada borde (izq., arriba, der., abajo) con el obturador abierto, en px. */
        final float[] vel = new float[4];
        /** iOS: esquinas del cuadrilátero, en px: ex = arriba-izq. y arriba-der., ex2 = abajo-der. y abajo-izq. */
        final float[] ex = new float[4], ex2 = new float[4];
        /**
         * iOS 26, la hoja (ver Genie.ios26): 1 = la forma son las {@link #SHEET_ROWS} franjas de
         * {@link #rows}; 0 = el cuadrilátero de siempre (todos los demás estilos).
         */
        float sheet;
        /** Franjas de arriba abajo, 4 números cada una: y, borde izquierdo, borde derecho (px) y luz (0-1). */
        final float[] rows = new float[SHEET_ROWS * 4];
    }

    /** Franjas de la hoja de iOS 26. La malla ({@link #ROWS} filas) las recorre interpolando. */
    static final int SHEET_ROWS = 24;

    static String fragment(boolean window) {
        return (window ? FRAGMENT_WINDOW : FRAGMENT_SPLASH) + FRAGMENT_BODY;
    }

    private static EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private static EGLContext context = EGL14.EGL_NO_CONTEXT;
    private static EGLConfig config;
    private static EGLSurface window = EGL14.EGL_NO_SURFACE;
    /** [ventana, pantalla de inicio] */
    private static final Program[] programs = new Program[2];
    /**
     * Contenido de un genio: la captura de su ventana (textura externa alimentada sin copias por
     * una SurfaceTexture) y su icono. Las capturas entran siempre en {@link #main}; un genio que
     * sigue solo (el cierre de una app mientras se abre otra) se queda con el suyo
     * ({@link #detach}) y el principal pasa a ser uno nuevo.
     */
    static final class Content {
        int windowTexture, iconTexture;
        /** De quién es el icono que hay en la textura (una animación, o la precarga). */
        volatile Object iconOwner;
        /** De quién es la imagen que hay en la textura de la ventana. */
        volatile Object windowOwner;
        SurfaceTexture input;
        Surface inputSurface;
        final float[] texMatrix = new float[16];

        /** Solo hilo de dibujo, con el contexto actual. */
        static Content create() {
            Content c = new Content();
            int[] tex = new int[2];
            GLES20.glGenTextures(2, tex, 0);
            c.windowTexture = tex[0];
            c.iconTexture = tex[1];
            setupTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, c.windowTexture);
            setupTexture(GLES20.GL_TEXTURE_2D, c.iconTexture);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR);
            c.input = new SurfaceTexture(c.windowTexture);
            c.inputSurface = new Surface(c.input);
            return c;
        }

        void release() {
            try {
                inputSurface.release();
                input.release();
                GLES20.glDeleteTextures(2, new int[]{windowTexture, iconTexture}, 0);
            } catch (Throwable ignored) {
            }
        }
    }

    private static volatile Content main;
    /** Captura en espera en el contenido principal (y de qué animación es: otra no la usa). */
    private static final Object queueLock = new Object();
    private static boolean queued;
    private static Object queuedOwner;
    /** Malla fija: por cada fila, su vértice izquierdo y su vértice derecho (tira de triángulos). */
    private static final FloatBuffer mesh = buildMesh();

    private static FloatBuffer buildMesh() {
        FloatBuffer b = ByteBuffer.allocateDirect((ROWS + 1) * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int i = 0; i <= ROWS; i++) {
            float t = i / (float) ROWS;
            b.put(t).put(0f).put(t).put(1f);
        }
        b.position(0);
        return b;
    }

    static SurfaceControl layer, parent;
    /**
     * Tamaño de la pantalla en la última {@link #ensure}. El búfer puede ser mayor: tras girar se
     * queda con lo máximo de ambos lados (cuadrado), y el desenfoque del fondo debe cubrir solo la pantalla.
     */
    private static int screenW0, screenH0;
    private static Surface output;
    private static int width, height;          // tamaño del búfer (media resolución)
    static boolean warmed;

    // ------------------------------------------------------------------ capa y contexto

    /**
     * Capa colgada de {@code root} que cubre {@code screenW × screenH}, con su contexto listo. Si ya
     * está, no hace nada; rehacerla es lento y no debería pasar en mitad de una animación.
     */
    /** Pone una marca en la cola de la GPU, detrás de lo dibujado hasta ahora (0 si no se puede). */
    static long mark() {
        long m = android.opengl.GLES30.glFenceSync(android.opengl.GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        GLES20.glFlush();                                      // si no, la marca podría no llegar a enviarse
        return m;
    }

    /** La GPU ya ha pasado por la marca (no espera). Si ha pasado, la borra. */
    static boolean markDone(long m) {
        int r = android.opengl.GLES30.glClientWaitSync(m, 0, 0);
        if (r == android.opengl.GLES30.GL_TIMEOUT_EXPIRED) return false;
        android.opengl.GLES30.glDeleteSync(m);
        return true;                                           // pasada, o error: no seguir esperando
    }

    static boolean ensure(SurfaceControl root, int screenW, int screenH) {
        float sc0 = Math.max(0.5f, Math.min(1f, wantedScale));
        int w = Math.round(screenW * sc0), h = Math.round(screenH * sc0);
        boolean sameScale = Math.abs(sc0 - scale) < 0.001f;
        screenW0 = screenW;
        screenH0 = screenH;
        if (layer != null && layer.isValid() && parent == root && sameScale && w <= width && h <= height
                && window != EGL14.EGL_NO_SURFACE) {
            return true;
        }
        if (layer != null) Log.i("genio: capa nueva a " + w + "×" + h + " (antes " + width + "×" + height + ")");
        if (sameScale) {                                   // p. ej. al girar: cabe en ambos sentidos
            w = Math.max(w, width);
            h = Math.max(h, height);
        }
        releaseLayer();
        try {
            if (!initContext()) return false;
            SurfaceControl sc = new SurfaceControl.Builder()
                    .setName("IceHome genie")
                    .setBufferSize(w, h)
                    .setFormat(PixelFormat.TRANSLUCENT)
                    .setOpaque(false)
                    .setParent(root)
                    .build();
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            t.setVisibility(sc, false);
            t.apply();
            output = new Surface(sc);
            window = EGL14.eglCreateWindowSurface(display, config, output, new int[]{EGL14.EGL_NONE}, 0);
            if (window == EGL14.EGL_NO_SURFACE) throw new IllegalStateException("eglCreateWindowSurface " + EGL14.eglGetError());
            makeCurrent();
            EGL14.eglSwapInterval(display, 0);              // nunca esperar al refresco
            layer = sc;
            parent = root;
            scale = sc0;
            width = w;
            height = h;
            return true;
        } catch (Throwable e) {
            Log.e("genio: no se pudo preparar OpenGL", e);
            releaseLayer();
            return false;
        }
    }

    /**
     * Cuelga la capa de la superficie actual del launcher. Android la destruye cuando el launcher
     * pasa a segundo plano y crea otra al volver, en el mismo objeto Java: sin esto, la capa
     * quedaría colgando de la superficie vieja y no se vería.
     */
    static void attach(SurfaceControl.Transaction t, SurfaceControl root) {
        if (layer != null && root != null && root.isValid()) t.reparent(layer, root);
    }

    /** Matriz de la capa: escala a pantalla completa y, si hace falta, la inversa del inicio. */
    static Matrix layerMatrix(Matrix homeInverse, Matrix out) {
        if (homeInverse != null) out.set(homeInverse);
        else out.reset();
        out.preScale(1f / scale, 1f / scale);
        return out;
    }

    private static boolean initContext() {
        if (context != EGL14.EGL_NO_CONTEXT) return true;
        try {
            return createContext();
        } catch (RuntimeException | Error e) {
            // A medias (p. ej. un shader que este driver no compila) el contexto quedaba creado
            // pero sin programas: cada animación siguiente fallaba igual hasta reiniciar el
            // launcher. Se deshace todo y la próxima vez se vuelve a intentar desde cero.
            destroyContext();
            throw e;
        }
    }

    /** Deshace lo que haya hecho {@link #createContext} (en el hilo de dibujo). */
    private static void destroyContext() {
        try {
            if (context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                EGL14.eglDestroyContext(display, context);
            }
        } catch (Throwable ignored) {
        }
        context = EGL14.EGL_NO_CONTEXT;
        java.util.Arrays.fill(programs, null);
        main = null;
        probeProgram = probeFbo = probeTex = 0;              // eran del contexto que se va
        blurProgram = blurTex = 0;
        blurBroken = false;
        Bitmap old = blurUploaded;
        blurUploaded = null;
        if (old != null && !old.isRecycled()) old.recycle();
    }

    private static boolean createContext() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw new IllegalStateException("eglInitialize");
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        int[] attrs = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE};
        if (!EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            throw new IllegalStateException("eglChooseConfig");
        }
        config = configs[0];
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        if (context == EGL14.EGL_NO_CONTEXT) throw new IllegalStateException("eglCreateContext");
        // Un pbuffer mínimo para crear texturas y programas antes de tener la capa.
        EGLSurface pb = EGL14.eglCreatePbufferSurface(display, config,
                new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        EGL14.eglMakeCurrent(display, pb, pb, context);
        programs[0] = new Program(fragment(true));
        programs[1] = new Program(fragment(false));
        main = Content.create();
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        EGL14.eglDestroySurface(display, pb);
        return true;
    }

    private static void setupTexture(int target, int name) {
        GLES20.glBindTexture(target, name);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    private static void makeCurrent() {
        if (!EGL14.eglMakeCurrent(display, window, window, context)) {
            throw new IllegalStateException("eglMakeCurrent " + EGL14.eglGetError());
        }
    }

    // ------------------------------------------------------------------ contenido

    /** Hilo de capturas: deja una captura lista para el siguiente dibujo, sin copiarla. */
    static boolean queue(HardwareBuffer buffer, ColorSpace colorSpace, Object owner) {
        synchronized (queueLock) {
            Content c = main;
            if (c == null || queued) return false;
            if (!Hidden.queueBuffer(c.inputSurface, buffer, colorSpace)) return false;
            queuedOwner = owner;
            queued = true;
            return true;
        }
    }

    /** Si queda una captura sin usar (de una animación anterior), se descarta. */
    static boolean hasQueued() {
        synchronized (queueLock) {
            return queued;
        }
    }

    /** Hilo de dibujo: pasa la última captura a la textura principal. Devuelve de quién era, o null. */
    /** Como {@link #consume}, pero solo si la captura que espera es de {@code owner}. */
    static boolean consumeFor(Object owner) {
        synchronized (queueLock) {
            if (!queued || queuedOwner != owner || window == EGL14.EGL_NO_SURFACE) return false;
            try {
                makeCurrent();                              // updateTexImage necesita el contexto
            } catch (Throwable e) {
                return false;                               // la deja en espera para render()
            }
            return consume() == owner;
        }
    }

    static Object consume() {
        synchronized (queueLock) {
            if (!queued) return null;
            queued = false;
            try {
                main.input.updateTexImage();
                main.input.getTransformMatrix(main.texMatrix);
                main.windowOwner = queuedOwner;
                return queuedOwner;
            } catch (Throwable e) {
                Log.e("genio: textura de la captura", e);
                return null;
            }
        }
    }

    // ------------------------------------------------------------------ captura vacía (issue #73)

    /**
     * Lado de la muestra: la captura se dibuja en un cuadrado de 32×32 píxeles y se leen esos
     * 1024 puntos (4 KB). Basta para saber si hay algo y si es de un solo color, y leer tan poco no
     * frena a la GPU (menos de 1 ms). Era 8×8, pero 64 puntos no bastaban para ver una interfaz oscura.
     */
    private static final int PROBE = 32;
    /** Por debajo de esta opacidad (0-255) en todos los puntos, la captura está vacía. */
    private static final int PROBE_MIN_ALPHA = 8;
    private static final String PROBE_VERTEX =
            "attribute vec2 aPos;\n"
            + "varying vec2 uv;\n"
            + "void main() {\n"
            + "  uv = aPos;\n"
            + "  gl_Position = vec4(aPos * 2.0 - 1.0, 0.0, 1.0);\n"
            + "}\n";
    static final String PROBE_FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n"
            + "precision mediump float;\n"
            + "uniform samplerExternalOES content;\n"
            + "varying vec2 uv;\n"
            + "void main() {\n"
            + "  gl_FragColor = texture2D(content, uv);\n"
            + "}\n";
    /** Programa, su atributo y su uniforme; búfer de 32×32 donde se dibuja (0 = aún no creados). */
    private static int probeProgram, probePos, probeContent, probeFbo, probeTex;
    private static final FloatBuffer probeQuad = (FloatBuffer) ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().put(new float[]{0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f}).position(0);
    private static final ByteBuffer probePixels = ByteBuffer.allocateDirect(PROBE * PROBE * 4).order(ByteOrder.nativeOrder());

    /**
     * Hilo de dibujo, justo después de {@link #consume}: la captura que acaba de entrar en la
     * textura de la ventana es transparente del todo.
     *
     * Por qué (issue #73): en algunos móviles con Android 16, la captura tomada al empezar el
     * gesto de cerrar llega a tiempo y sin error, pero vacía. Es probable que el compositor aún
     * no hubiera metido la app en la capa que el sistema le acaba de dar al launcher. Al cerrar
     * no se vuelve a capturar, así que el genio se encogía entero sin contenido (solo el contorno).
     * Con esto se nota y se pide otra captura.
     *
     * Ante cualquier fallo devuelve false: se usa la captura como siempre.
     */
    static boolean windowEmpty() {
        return probeWindow() == PROBE_EMPTY;
    }

    /**
     * Hilo de dibujo, justo después de {@link #consume}: la captura que acaba de entrar es opaca y de
     * un solo color en los 1024 puntos de la muestra. Es la ventana de arranque de una app que aún no
     * ha pintado nada (Ajustes con tema oscuro: negro opaco). Al abrir con la última imagen, esa
     * captura la tapaba y se veía una tarjeta negra (vídeo del 17/12/2026). Ante cualquier fallo, false.
     */
    static boolean windowFlat() {
        return probeWindow() == PROBE_FLAT;
    }

    /** Resultado de {@link #probeWindow}: con contenido, transparente del todo, o de un solo color. */
    static final int PROBE_OK = 0, PROBE_EMPTY = 1, PROBE_FLAT = 2;
    /**
     * Diferencia máxima (0-255, por canal) entre los puntos de la muestra para que sea «de un solo
     * color». Casi exacta: una ventana de arranque es de un color exacto, y una interfaz real (aun
     * oscura y con poco texto) siempre tiene algo distinto entre 1024 puntos. Con 64 puntos y 6 de
     * margen, la interfaz oscura de HyperSpring pasaba por «sin pintar» y se quedaba el icono.
     */
    private static final int PROBE_FLAT_RANGE = 2;

    /**
     * Hilo de dibujo, justo después de {@link #consume}: la GPU usa ya la captura nueva (la copia a
     * la muestra de 32×32), sin esperar el resultado. El primer uso de cada captura le cuesta al
     * driver 5-9 ms en el Mali-G52 (medido el 17/12/2026, con la GPU libre). Hecho en el rato libre
     * entre dos fotogramas, el siguiente ya no lo paga (era un tirón cada vez que llegaba una).
     */
    static void touchWindow() {
        if (main == null || window == EGL14.EGL_NO_SURFACE) return;
        try {
            if (probeDraw()) GLES20.glFlush();
        } catch (Throwable e) {
            Log.e("genio: no se pudo preparar la captura", e);
        } finally {
            try {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Copia la captura a la muestra de 32×32 (con el contexto actual). Devuelve si lo hizo. */
    private static boolean probeDraw() {
        Content c = main;
        if (c == null) return false;
        makeCurrent();
        if (probeProgram == 0) makeProbe();
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, probeFbo);
        GLES20.glViewport(0, 0, PROBE, PROBE);
        GLES20.glDisable(GLES20.GL_BLEND);              // copiar tal cual, sin mezclar
        GLES20.glUseProgram(probeProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, c.windowTexture);
        GLES20.glUniform1i(probeContent, 0);
        probeQuad.position(0);
        GLES20.glEnableVertexAttribArray(probePos);
        GLES20.glVertexAttribPointer(probePos, 2, GLES20.GL_FLOAT, false, 0, probeQuad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(probePos);
        return true;
    }

    /** Mira la captura de la textura de la ventana con la muestra de 32×32 (ver {@link #windowEmpty}). */
    private static int probeWindow() {
        Content c = main;
        if (c == null || window == EGL14.EGL_NO_SURFACE) return PROBE_OK;
        try {
            probeDraw();
            probePixels.position(0);
            GLES20.glReadPixels(0, 0, PROBE, PROBE, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, probePixels);
            int max = 0, minA = 255;
            int[] lo = {255, 255, 255}, hi = {0, 0, 0};
            for (int i = 0; i < PROBE * PROBE * 4; i += 4) {
                int a = probePixels.get(i + 3) & 255;
                max = Math.max(max, a);
                minA = Math.min(minA, a);
                for (int k = 0; k < 3; k++) {
                    int v = probePixels.get(i + k) & 255;
                    lo[k] = Math.min(lo[k], v);
                    hi[k] = Math.max(hi[k], v);
                }
            }
            if (max < PROBE_MIN_ALPHA) return PROBE_EMPTY;
            boolean flat = minA > 250;
            for (int k = 0; k < 3; k++) flat &= hi[k] - lo[k] <= PROBE_FLAT_RANGE;
            return flat ? PROBE_FLAT : PROBE_OK;
        } catch (Throwable e) {
            Log.e("genio: no se pudo mirar la captura", e);
            return PROBE_OK;
        } finally {
            // El genio dibuja en la pantalla (búfer 0); beginFrame vuelve a poner tamaño y mezcla.
            try {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Crea el programa y el búfer de 32×32 de {@link #windowEmpty} (con el contexto actual). */
    private static void makeProbe() {
        int id = GLES20.glCreateProgram();
        GLES20.glAttachShader(id, Program.compile(GLES20.GL_VERTEX_SHADER, PROBE_VERTEX));
        GLES20.glAttachShader(id, Program.compile(GLES20.GL_FRAGMENT_SHADER, PROBE_FRAGMENT));
        GLES20.glLinkProgram(id);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("link: " + GLES20.glGetProgramInfoLog(id));
        int[] names = new int[1];
        GLES20.glGenTextures(1, names, 0);
        int tex = names[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, PROBE, PROBE, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glGenFramebuffers(1, names, 0);
        int fbo = names[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0);
        int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("framebuffer " + status);
        probePos = GLES20.glGetAttribLocation(id, "aPos");
        probeContent = GLES20.glGetUniformLocation(id, "content");
        probeTex = tex;
        probeFbo = fbo;
        probeProgram = id;                                   // el último: solo si todo salió bien
    }

    /**
     * Hilo de dibujo: el contenido principal pasa a ser de un genio que sigue solo (con la última
     * captura de {@code owner}, si había una en espera) y las capturas van a uno nuevo.
     */
    static Content detach(Object owner) {
        synchronized (queueLock) {
            Content old = main;
            if (old == null || window == EGL14.EGL_NO_SURFACE) return null;
            try {
                makeCurrent();
            } catch (Throwable e) {
                return null;
            }
            if (queued && queuedOwner == owner) consume();
            queued = false;
            main = Content.create();
            return old;
        }
    }

    /** Icono de la app (cuadrado, potencia de 2): el genio sale de él y vuelve a él. */
    static void uploadIcon(Bitmap b, Object owner) {
        makeCurrent();
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, main.iconTexture);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
        main.iconOwner = owner;
    }

    static Object iconOwner() {
        Content c = main;
        return c == null ? null : c.iconOwner;
    }

    static Object windowOwner() {
        Content c = main;
        return c == null ? null : c.windowOwner;
    }

    /** Una animación se queda con la imagen precargada. */
    static void claimWindow(Object owner) {
        Content c = main;
        if (c != null) c.windowOwner = owner;
    }

    /** Una animación se queda con el icono precargado. */
    static void claimIcon(Object owner) {
        Content c = main;
        if (c != null) c.iconOwner = owner;
    }

    static Content main() {
        return main;
    }

    /** Hilo de dibujo: libera el contenido de un genio que ya terminó. */
    static void release(Content c) {
        if (c == null || c == main) return;
        try {
            if (window != EGL14.EGL_NO_SURFACE) makeCurrent();
            c.release();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ dibujo

    /** Un fotograma de un solo genio, con el contenido principal. */
    static boolean draw(boolean fromWindow, Geo g, float fullHalf, float fullH, int bg) {
        return beginFrame(0f, 0f) && drawGenie(main, fromWindow, g, fullHalf, fullH, bg) && endFrame();
    }

    // ------------------------------------------------------------------ escritorio desenfocado (iOS 26)

    /**
     * Cuadrado a pantalla completa con el fondo de pantalla ya desenfocado ({@link GenieBlur}).
     * El vértice calcula la coordenada de textura (uvm = escala y desplazamiento, ya con el
     * desplazamiento del fondo entre páginas) y el fragmento lo pinta ya premultiplicado.
     */
    private static final String BLUR_VERTEX =
            "attribute vec2 aPos;\n"
            + "uniform vec4 uvm;\n"
            + "varying vec2 uv;\n"
            + "void main() {\n"
            + "  uv = vec2(uvm.z + aPos.x * uvm.x, uvm.w + (1.0 - aPos.y) * uvm.y);\n"
            + "  gl_Position = vec4(aPos * 2.0 - 1.0, 0.0, 1.0);\n"
            + "}\n";
    /**
     * k = 1 - oscurecido. Sobre el escritorio D queda k·(a·W + (1-a)·D): con a = 0 es justo el
     * oscurecido de siempre (rgb 0, alfa = dim). Se dibuja SIN mezcla (sustituye al clear).
     */
    static final String BLUR_FRAGMENT =
            "precision mediump float;\n"
            + "uniform sampler2D wall;\n"
            + "uniform vec2 mixDimBlur;\n"
            + "varying vec2 uv;\n"
            + "void main() {\n"
            + "  float k = 1.0 - mixDimBlur.x;\n"
            + "  float a = mixDimBlur.y;\n"
            + "  vec3 w = texture2D(wall, uv).rgb;\n"
            + "  gl_FragColor = vec4(k * a * w, 1.0 - k * (1.0 - a));\n"
            + "}\n";
    private static int blurProgram, blurPos, blurUvm, blurMix, blurWall, blurTex;
    private static boolean blurBroken;
    /** El Bitmap que hay ahora en {@link #blurTex} (para subirlo solo cuando cambie). */
    private static Bitmap blurUploaded;

    /** Hilo de dibujo: crea el programa del desenfoque (una vez). Si falla, no se reintenta. */
    private static boolean makeBlur() {
        if (blurProgram != 0) return true;
        if (blurBroken) return false;
        try {
            int id = GLES20.glCreateProgram();
            GLES20.glAttachShader(id, Program.compile(GLES20.GL_VERTEX_SHADER, BLUR_VERTEX));
            GLES20.glAttachShader(id, Program.compile(GLES20.GL_FRAGMENT_SHADER, BLUR_FRAGMENT));
            GLES20.glLinkProgram(id);
            int[] ok = new int[1];
            GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0);
            if (ok[0] == 0) throw new IllegalStateException("link: " + GLES20.glGetProgramInfoLog(id));
            blurPos = GLES20.glGetAttribLocation(id, "aPos");
            blurUvm = GLES20.glGetUniformLocation(id, "uvm");
            blurMix = GLES20.glGetUniformLocation(id, "mixDimBlur");
            blurWall = GLES20.glGetUniformLocation(id, "wall");
            blurProgram = id;
            return true;
        } catch (Throwable e) {
            blurBroken = true;                       // sin desenfoque, pero el genio sigue como siempre
            Log.e("genio: sin desenfoque del escritorio", e);
            return false;
        }
    }

    /**
     * Hilo de dibujo: deja en la GPU el Bitmap pedido (null = ninguno). Solo sube cuando la
     * referencia cambia; el Bitmap viejo se recicla aquí, que es quien lo usaba.
     */
    private static boolean syncBlurTexture(Bitmap b) {
        if (b == blurUploaded) return b != null && blurTex != 0;
        Bitmap old = blurUploaded;
        blurUploaded = null;
        if (blurTex != 0) {
            GLES20.glDeleteTextures(1, new int[]{blurTex}, 0);
            blurTex = 0;
        }
        if (old != null && !old.isRecycled()) old.recycle();
        if (b == null || b.isRecycled()) return false;
        int[] names = new int[1];
        GLES20.glGenTextures(1, names, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        setupTexture(GLES20.GL_TEXTURE_2D, names[0]);       // lineal y CLAMP_TO_EDGE
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
        blurTex = names[0];
        blurUploaded = b;
        return true;
    }

    /** Pinta el fondo desenfocado ocupando el sitio del clear. Devuelve false si no se pudo (y no toca nada). */
    private static boolean drawBlur(float dim, float blur) {
        Bitmap b = GenieBlur.bitmap();
        if (b == null) {                                        // sin fondo: suelta la textura vieja, si la hay
            if (blurUploaded != null) syncBlurTexture(null);
            return false;
        }
        if (blur <= 0f) return false;                           // listo pero sin usar: no se sube aún
        if (!makeBlur() || !syncBlurTexture(b)) return false;
        // La pantalla en píxeles (la capa se dibuja más pequeña y se escala). El búfer puede ser
        // mayor que la pantalla (tras girar): se dibuja solo en su parte de arriba a la izquierda.
        float sw = screenW0 > 0 ? screenW0 : width / scale, sh = screenH0 > 0 ? screenH0 : height / scale;
        int vw = Math.min(width, Math.round(sw * scale)), vh = Math.min(height, Math.round(sh * scale));
        GLES20.glViewport(0, height - vh, vw, vh);
        float bw = b.getWidth(), bh = b.getHeight();
        float s = Math.max(sw / bw, sh / bh);                   // el fondo cubre la pantalla (center-crop)
        float ux = Math.min(1f, sw / (bw * s)), uy = Math.min(1f, sh / (bh * s));
        // Igual que GlassFolder: left = (bw·s - sw)·offsetX, en fracción del bitmap.
        float ox = (1f - ux) * GlassFolder.wallOffsetX(), oy = (1f - uy) * GlassFolder.wallOffsetY();
        GLES20.glDisable(GLES20.GL_BLEND);                      // sustituye al clear (ver BLUR_FRAGMENT)
        GLES20.glUseProgram(blurProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blurTex);
        GLES20.glUniform1i(blurWall, 0);
        GLES20.glUniform4f(blurUvm, ux, uy, ox, oy);
        GLES20.glUniform2f(blurMix, Math.max(0f, Math.min(1f, dim)), Math.min(1f, blur));
        probeQuad.position(0);
        GLES20.glEnableVertexAttribArray(blurPos);
        GLES20.glVertexAttribPointer(blurPos, 2, GLES20.GL_FLOAT, false, 0, probeQuad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(blurPos);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glViewport(0, 0, width, height);
        return true;
    }

    /**
     * Empieza un fotograma: búfer limpio y transparente. Luego {@link #drawGenie} y {@link #endFrame}.
     *
     * @param dim  oscurecido del escritorio detrás (negro premultiplicado; 0 = transparente)
     * @param blur cuánto escritorio desenfocado se ve detrás (0-1); 0, o sin fondo listo, es solo el oscurecido
     */
    static boolean beginFrame(float dim, float blur) {
        try {
            makeCurrent();
            GLES20.glViewport(0, 0, width, height);
            GLES20.glClearColor(0f, 0f, 0f, Math.max(0f, Math.min(1f, dim)));
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            // Fondo desenfocado: si falla, se queda el clear de arriba y el genio sigue igual.
            try {
                drawBlur(dim, blur);
            } catch (Throwable e) {
                blurBroken = true;
                Log.e("genio: desenfoque del escritorio", e);
            }
            GLES20.glViewport(0, 0, width, height);         // por si drawBlur falló con la suya puesta
            // Alfa premultiplicado: un genio encima de otro (el que se abre sobre el que se cierra).
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            return true;
        } catch (Throwable e) {
            Log.e("genio: no se pudo dibujar", e);
            releaseLayer();
            return false;
        }
    }

    /**
     * Un genio.
     *
     * @param fromWindow contenido: captura de la ventana (true) o pantalla provisional (false)
     * @param fullHalf   media anchura de la ventana a pantalla completa
     * @param bg         color de la app (ARGB)
     */
    static boolean drawGenie(Content c, boolean fromWindow, Geo g, float fullHalf, float fullH, int bg) {
        try {
            Program p = programs[fromWindow ? 0 : 1];
            GLES20.glUseProgram(p.id);
            if (fromWindow) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, c.windowTexture);
                GLES20.glUniformMatrix4fv(p.texM, 1, false, c.texMatrix, 0);
                GLES20.glUniform1i(p.content, 0);
                GLES20.glUniform1f(p.fade, g.fade);
            }
            float half = g.splashIcon * 0.5f;
            // Icono cuadrado aunque la tarjeta no tenga la forma de la pantalla (al abrir es más
            // ancha de proporción): la mitad en v sale de la proporción actual de la tarjeta.
            GLES20.glUniform3f(p.splash, half, half * Math.max(1f, g.cur.width()) / Math.max(1f, g.cur.height()),
                    g.splashIcon > 0f ? 1f : 0f);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, c.iconTexture);
            GLES20.glUniform1i(p.iconTex, 1);
            rect(p.cur, g.cur);
            rect(p.icon, g.icon);
            GLES20.glUniform4f(p.g, g.pw, g.lead, g.lag, g.radius);
            GLES20.glUniform1f(p.iconMix, g.iconMix);
            GLES20.glUniform1f(p.fullHalf, fullHalf);
            // Color de la app bajo el contenido, premultiplicado (transparente al cerrar: ver Genie).
            float bgA = (bg >>> 24) / 255f;
            GLES20.glUniform4f(p.bg, ((bg >> 16) & 255) / 255f * bgA, ((bg >> 8) & 255) / 255f * bgA,
                    (bg & 255) / 255f * bgA, bgA);
            GLES20.glUniform1f(p.scale, scale);
            GLES20.glUniform1f(p.bufH, height);
            GLES20.glUniform2f(p.buf, width, height);
            GLES20.glUniform1f(p.bend, g.bend);
            GLES20.glUniform1f(p.flip, g.flip);
            GLES20.glUniform1f(p.cup, g.cup);
            GLES20.glUniform1f(p.curve26, g.curve26);
            GLES20.glUniform1f(p.iconTall, g.iconTall);
            GLES20.glUniform1f(p.radNear, g.radiusNear);
            GLES20.glUniform3f(p.persp, g.tilt, g.curl, g.push);
            GLES20.glUniform4f(p.vel, g.vel[0], g.vel[1], g.vel[2], g.vel[3]);
            GLES20.glUniform4f(p.ex, g.ex[0], g.ex[1], g.ex[2], g.ex[3]);
            GLES20.glUniform4f(p.ex2, g.ex2[0], g.ex2[1], g.ex2[2], g.ex2[3]);
            GLES20.glUniform1f(p.fit, g.fit);
            GLES20.glUniform1f(p.sheet, g.sheet);
            if (g.sheet > 0.5f) GLES20.glUniform4fv(p.rows, SHEET_ROWS, g.rows, 0);
            mesh.position(0);
            GLES20.glEnableVertexAttribArray(p.pos);
            GLES20.glVertexAttribPointer(p.pos, 2, GLES20.GL_FLOAT, false, 0, mesh);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, (ROWS + 1) * 2);
            return true;
        } catch (Throwable e) {
            Log.e("genio: no se pudo dibujar", e);
            releaseLayer();
            return false;
        }
    }

    /** Termina el fotograma y lo manda al compositor. */
    static boolean endFrame() {
        try {
            if (!EGL14.eglSwapBuffers(display, window)) throw new IllegalStateException("eglSwapBuffers " + EGL14.eglGetError());
            return true;
        } catch (Throwable e) {
            Log.e("genio: no se pudo dibujar", e);
            releaseLayer();
            return false;
        }
    }

    private static void rect(int loc, RectF r) {
        GLES20.glUniform4f(loc, r.left, r.top, r.right, r.bottom);
    }

    /** Compila los programas y dibuja una vez con cada uno, sin que se vea (la capa está oculta). */
    static void warm(SurfaceControl root, int screenW, int screenH) {
        long t0 = android.os.SystemClock.uptimeMillis();
        SurfaceControl before = layer;
        if (!ensure(root, screenW, screenH) || (layer == before && warmed)) return;
        makeCurrent();
        Bitmap one = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
        uploadIcon(one, null);
        one.recycle();
        Geo g = new Geo();
        g.cur.set(0, 0, 8, 8);
        g.icon.set(0, 0, 8, 8);
        g.pw = g.lead = g.lag = 1f;
        g.radius = 2f;
        g.splashIcon = 0.3f;
        warmed = draw(true, g, 4f, 8f, 0xFFFFFFFF) && draw(false, g, 4f, 8f, 0xFFFFFFFF);
        Log.i("genio preparado en " + (android.os.SystemClock.uptimeMillis() - t0) + " ms");
    }

    private static void releaseLayer() {
        if (window != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display, window);
            window = EGL14.EGL_NO_SURFACE;
        }
        if (output != null) output.release();
        if (layer != null) {
            try {
                SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                t.reparent(layer, null);
                t.apply();
            } catch (Throwable ignored) {
            }
            layer.release();
        }
        output = null;
        layer = parent = null;
        width = height = 0;
        warmed = false;
    }

    /** Un programa con sus uniformes. */
    private static final class Program {
        final int id, pos, content, texM, iconTex, splash, fade, bend, flip, cup, curve26, iconTall, radNear, buf, cur, icon, g, iconMix, fullHalf, bg, scale, bufH,
                persp, vel, ex, ex2, fit, sheet, rows;

        Program(String fragment) {
            id = GLES20.glCreateProgram();
            GLES20.glAttachShader(id, compile(GLES20.GL_VERTEX_SHADER, VERTEX));
            GLES20.glAttachShader(id, compile(GLES20.GL_FRAGMENT_SHADER, fragment));
            GLES20.glLinkProgram(id);
            int[] ok = new int[1];
            GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0);
            if (ok[0] == 0) throw new IllegalStateException("link: " + GLES20.glGetProgramInfoLog(id));
            pos = GLES20.glGetAttribLocation(id, "aRow");
            content = u("content");
            texM = u("texM");
            iconTex = u("iconTex");
            splash = u("splash");
            fade = u("fade");
            bend = u("bend");
            flip = u("flip");
            cup = u("cup");
            curve26 = u("curve26");
            iconTall = u("iconTall");
            radNear = u("radNear");
            buf = u("buf");
            cur = u("cur");
            icon = u("icon");
            g = u("g");
            iconMix = u("iconMix");
            fullHalf = u("fullHalf");
            bg = u("bg");
            scale = u("scale");
            bufH = u("bufH");
            persp = u("persp");
            vel = u("vel");
            ex = u("ex");
            ex2 = u("ex2");
            fit = u("fit");
            sheet = u("sheet");
            rows = u("rows");
        }

        private int u(String name) {
            return GLES20.glGetUniformLocation(id, name);
        }

        private static int compile(int type, String src) {
            int s = GLES20.glCreateShader(type);
            GLES20.glShaderSource(s, src);
            GLES20.glCompileShader(s);
            int[] ok = new int[1];
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
            if (ok[0] == 0) throw new IllegalStateException("shader: " + GLES20.glGetShaderInfoLog(s));
            return s;
        }
    }

    private GlRenderer() {
    }
}
