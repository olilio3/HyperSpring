package com.icehome.up;

import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.os.Build;
import android.view.View;

import java.lang.reflect.Method;
import java.util.WeakHashMap;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

/**
 * Desenfoque progresivo en los bordes de la lista del cajón: los iconos que se van por arriba o
 * por abajo se desenfocan cada vez más cerca del borde, como en iOS, en vez de oscurecerse (antes
 * usábamos el «borde difuminado» de Android, que los volvía transparentes y sobre el fondo oscuro
 * parecía una sombra).
 *
 * <h3>Cómo se dibuja (el mismo desenfoque que el de arriba de la app, {@link TopBlur})</h3>
 * Se engancha {@code draw(Canvas)} de la lista. Dentro:
 * <ol>
 *   <li>La lista se graba entera, como siempre, en un {@link RenderNode} propio («contenido») y se
 *       pinta tal cual <i>menos</i> en las dos franjas de los bordes.</li>
 *   <li>Cada franja (unos 56 dp) se pinta con el mismo contenido pasado por un desenfoque
 *       gaussiano propio en AGSL ({@link #VBLUR}) cuyo radio depende de la altura: el máximo en el
 *       mismo borde y cero en el lado de dentro, con una curva suave. Como el radio cambia en cada
 *       fila de píxeles, no hay escalones ni rayas (con el desenfoque del sistema, de radio fijo,
 *       había que apilar capas y se notaban). Se hace en dos pasadas (horizontal y vertical), con
 *       33 muestras cada una.</li>
 * </ol>
 * Todo lo hace la GPU en su hilo; aquí solo se graban instrucciones.
 *
 * <p>Cada borde solo aparece si queda algo por ver por ese lado, y entra poco a poco con los
 * primeros píxeles de desplazamiento (arriba del todo no hay desenfoque arriba). La lista se
 * vuelve a dibujar en cada desplazamiento (RecyclerView lo pide), así que se actualiza sola.
 *
 * <p>Necesita Android 13 (AGSL). En Android 12 se usan franjas con el desenfoque de Xiaomi
 * ({@link #strips}); antes, el borde difuminado de Android.
 */
final class DrawerEdge {

    /** Fuerza (0 = apagado; 1 = normal; 2 = el doble de desenfoque). Lo pone Tune. */
    static volatile float strength = 1f;

    /** Alto de la franja que se desenfoca (dp). */
    private static final float BAND_DP = 56f;
    /** Desenfoque (sigma) en el mismo borde con fuerza 1 (dp). El de arriba de la app usa 11. */
    private static final float MAX_SIGMA_DP = 11f;

    /**
     * Una pasada del desenfoque en la dirección {@code dir}, con el radio según la altura: máximo
     * en el borde ({@code top} = 1: el borde es y = 0; 0: es y = alto) y cero en el otro lado. Es
     * el de {@link TopBlur}: 16 muestras por lado, muy juntas, para que no se vean copias.
     */
    static final String VBLUR =
            "uniform shader content;\n"
            + "uniform float2 size;\n"
            + "uniform float2 dir;\n"
            + "uniform float maxSigma;\n"
            + "uniform float top;\n"
            + "half4 sampleAt(float2 p) {\n"
            // Más allá del borde de la pantalla no hay nada: transparente. Si se repitiera la
            // última fila, lo que se corta en el borde se estiraría en rayas («cometas»). Hacia
            // dentro sí se repite (ahí el radio ya es casi cero).
            + "  bool beyond = top > 0.5 ? (p.y < 0.0) : (p.y > size.y);\n"
            + "  if (beyond) return half4(0.0);\n"
            + "  return content.eval(clamp(p, float2(0.5), size - float2(0.5)));\n"
            + "}\n"
            + "half4 main(float2 coord) {\n"
            + "  float f = top > 0.5 ? 1.0 - coord.y / size.y : coord.y / size.y;\n"
            + "  f = clamp(f, 0.0, 1.0);\n"
            + "  float s = maxSigma * f * f * (3.0 - 2.0 * f);\n"
            + "  if (s < 0.4) return sampleAt(coord);\n"
            + "  float stp = s * 0.24;\n"
            + "  half4 acc = sampleAt(coord);\n"
            + "  float wsum = 1.0;\n"
            + "  for (int i = 1; i <= 16; i++) {\n"
            + "    float x = float(i) * stp;\n"
            + "    float w = exp(-0.5 * x * x / (s * s));\n"
            + "    acc += (sampleAt(coord + dir * x) + sampleAt(coord - dir * x)) * half(w);\n"
            + "    wsum += 2.0 * w;\n"
            + "  }\n"
            + "  return acc / half(wsum);\n"
            + "}\n";

    /**
     * Cristal líquido del buscador flotante: dentro de la cápsula se ve la lista (ya algo
     * desenfocada por la cadena de efectos), normal en el centro y muy doblada hacia fuera en una
     * franja fina junto al canto (bisel squircle, como iOS 26), con los colores un poco separados.
     * Hasta la 3.10.6 se tomaba lo de fuera (se veía doblar hacia dentro, y se notaba poco); en la
     * 3.10.7, un bisel ancho y suave que lo ampliaba todo como una lupa. Fuera de la
     * cápsula, nada. El velo, el brillo y el filo de luz los pinta la cápsula del buscador encima.
     * Coordenadas: las del nodo de la lente; {@code rect} es la cápsula dentro de él.
     */
    static final String LENS =
            "uniform shader content;\n"
            + "uniform float4 rect;\n"
            + "uniform float radius;\n"
            + "uniform float bevel;\n"
            + "uniform float refr;\n"
            + "uniform float chroma;\n"
            + "uniform float alpha;\n"
            + "uniform float sat;\n"
            + "uniform float flatLens;\n"
            + "float sdRR(float2 p, float2 b, float r) {\n"
            + "  float2 q = abs(p) - b + float2(r);\n"
            + "  return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n"
            + "}\n"
            + "half4 main(float2 xy) {\n"
            + "  float2 c = (rect.xy + rect.zw) * 0.5;\n"
            + "  float2 hs = (rect.zw - rect.xy) * 0.5;\n"
            + "  float2 p = xy - c;\n"
            + "  float sd = sdRR(p, hs, radius);\n"
            + "  if (sd > 0.5) return half4(0.0);\n"
            + "  float cov = clamp(0.5 - sd, 0.0, 1.0);\n"
            + "  float2 n = float2(sdRR(p + float2(1.0, 0.0), hs, radius) - sdRR(p - float2(1.0, 0.0), hs, radius),\n"
            + "                    sdRR(p + float2(0.0, 1.0), hs, radius) - sdRR(p - float2(0.0, 1.0), hs, radius));\n"
            + "  n = n / max(length(n), 0.0001);\n"
            + "  float d = max(-sd, 0.0);\n"
            + "  float x = clamp(1.0 - d / bevel, 0.0, 1.0);\n"
            // La forma de la lente del centro de control: bisel redondo (circleMap) y, con «lente
            // plana», tipo squircle (iOS 26): casi nada hasta muy cerca del canto y ahí mucho.
            + "  float k = 1.0 - sqrt(max(1.0 - x * x, 0.0));\n"
            + "  if (flatLens > 0.0) { float x4 = x * x * x * x; k = mix(k, 1.0 - pow(max(1.0 - x4, 0.0), 0.25), flatLens); }\n"
            // Hacia fuera: junto al canto se ve lo de más adentro, doblado con fuerza hacia el borde.
            + "  float2 off = -n * refr * k;\n"
            + "  half4 g = content.eval(xy + off);\n"
            + "  half r = content.eval(xy + off * (1.0 + chroma)).r;\n"
            + "  half b = content.eval(xy + off * (1.0 - chroma)).b;\n"
            + "  half4 col = half4(r, g.g, b, g.a);\n"
            // Como el cuerpo del cristal del centro de control: lo de detrás, más saturado (sin salirse
            // de 0..a: el color está premultiplicado).
            + "  half l = dot(col.rgb, half3(0.2126, 0.7152, 0.0722));\n"
            + "  col.rgb = clamp(mix(half3(l), col.rgb, half(sat)), half3(0.0), half3(col.a));\n"
            + "  return col * half(cov * alpha);\n"
            + "}\n";

    /** Mientras se graba el contenido: la llamada de dentro va directa al dibujo original. */
    private static boolean inside, broken;
    /** El hook de dibujo está puesto (ver {@link #active()}). */
    private static volatile boolean hooked;

    /** ¿Pinta la lista los bordes y el cristal del buscador? Si no, el buscador necesita otro cristal. */
    static boolean active() {
        return hooked && !broken && Build.VERSION.SDK_INT >= 33;
    }
    private static boolean logged, lensLogged;
    private static Method offsetM, rangeM, extentM;
    private static boolean noScrollMethods;

    /** RenderNodes y sombreadores de cada lista (cada lista los suyos: no se pisan). */
    private static final WeakHashMap<View, Nodes> NODES = new WeakHashMap<>();

    private static final class Nodes {
        final RenderNode content = new RenderNode("hs-drawer-content");
        final RenderNode top = new RenderNode("hs-drawer-top"), bot = new RenderNode("hs-drawer-bot");
        /** La lista ya con los bordes desenfocados: lo que se ve y lo que dobla la lente. */
        final RenderNode composite = new RenderNode("hs-drawer-composite");
        final RenderNode lens = new RenderNode("hs-drawer-lens");
        final RuntimeShader lensShader = new RuntimeShader(LENS);
        final android.graphics.Path pill = new android.graphics.Path();
        final android.graphics.RectF lensRect = new android.graphics.RectF();
        final float[] alpha = new float[1];
        final RuntimeShader topH = pass(1f, 0f, 1f), topV = pass(0f, 1f, 1f);
        final RuntimeShader botH = pass(1f, 0f, 0f), botV = pass(0f, 1f, 0f);

        private static RuntimeShader pass(float dx, float dy, float top) {
            RuntimeShader r = new RuntimeShader(VBLUR);
            r.setFloatUniform("dir", dx, dy);
            r.setFloatUniform("top", top);
            return r;
        }
    }

    private DrawerEdge() {
    }

    static void install(Class<?> list) {
        if (Build.VERSION.SDK_INT < 31) {
            // Sin RenderEffect: el borde difuminado de Android, como antes.
            XposedBridge.hookAllConstructors(list, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    View v = (View) p.thisObject;
                    v.setVerticalFadingEdgeEnabled(true);
                    v.setFadingEdgeLength(Math.round(56 * v.getResources().getDisplayMetrics().density));
                }
            });
            Log.i("cajón: Android < 12, bordes con difuminado de Android");
            return;
        }
        // RecyclerView sobrescribe draw(Canvas): se engancha la sobrescritura más cercana a la
        // clase de la lista (la de View no: la llaman todas las vistas del launcher).
        Method draw = null;
        for (Class<?> c = list; c != null && c != View.class && draw == null; c = c.getSuperclass()) {
            for (Method m : XposedHelpers.declaredMethods(c)) {
                if (m.getName().equals("draw") && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == Canvas.class) {
                    draw = m;
                    break;
                }
            }
        }
        if (draw == null) {
            Log.i("cajón: la lista no tiene draw propio, sin desenfoque en los bordes");
            return;
        }
        final Class<?> listClass = list;
        hooked = true;
        XposedBridge.hookMethod(draw, new XC_MethodHook() {
            @Override
            protected boolean skip(Object self) {
                return inside || broken || !listClass.isInstance(self);
            }

            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    View v = (View) p.thisObject;
                    if (Build.VERSION.SDK_INT >= 33) {
                        if (drawEdges(v, (Canvas) p.args[0])) p.setResult(null);
                    } else if (MiBlur.ok()) {
                        strips(v);                              // Android 12: franjas de Xiaomi
                    }
                } catch (Throwable t) {
                    inside = false;
                    broken = true;                              // no reintentar en cada fotograma
                    Log.e("cajón: desenfoque de los bordes", t);
                }
            }
        });
        // Para que draw() se llame siempre (si la lista «no dibuja», Android salta a sus hijas) y
        // fuera el borde de Android, que es el que oscurecía.
        XposedBridge.hookAllConstructors(list, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                View v = (View) p.thisObject;
                v.setWillNotDraw(false);
                v.setVerticalFadingEdgeEnabled(false);
            }
        });
        Log.i("cajón: desenfoque progresivo en los bordes, enganchado en " + draw.getDeclaringClass().getSimpleName() + ".draw");
    }

    // ------------------------------------------------------------ con el desenfoque de Xiaomi

    /** Franjas por borde: cada una con un poco menos de desenfoque que la de fuera. */
    private static final int STRIPS = 6;
    /** Radio de Xiaomi en el mismo borde con fuerza 1 (el buscador usa 40). */
    private static final float MI_MAX = 44f;

    /** Las franjas de cada lista (vistas sin nada dentro, en la capa de encima de la lista). */
    private static final WeakHashMap<View, Strips> STRIPS_OF = new WeakHashMap<>();
    private static boolean stripsLogged;

    private static final class Strips {
        final View[] top = new View[STRIPS], bot = new View[STRIPS];
        final int[] topR = new int[STRIPS], botR = new int[STRIPS];
    }

    /**
     * Bordes con el material de HyperOS: en cada borde, {@link #STRIPS} franjas finas con el
     * desenfoque de Xiaomi, cada vez más fuerte hacia fuera (desenfoque progresivo por pasos
     * pequeños). Van en la capa de encima de la lista ({@link android.view.ViewGroupOverlay}):
     * se dibujan después de los iconos, así que desenfocan los iconos que pasan por debajo, y se
     * mueven, se ocultan y se van con la lista sin tocar el resto del launcher.
     */
    private static void strips(View v) {
        if (!(v instanceof android.view.ViewGroup)) return;
        int w = v.getWidth(), h = v.getHeight();
        if (w <= 0 || h <= 0) return;
        if (v.isVerticalFadingEdgeEnabled()) v.setVerticalFadingEdgeEnabled(false);
        float dp = v.getResources().getDisplayMetrics().density;
        float band = Math.min(BAND_DP * dp, h / 3f);
        float k = Math.max(0f, strength);
        float ft = k > 0f ? remaining(v, -1, band) : 0f, fb = k > 0f ? remaining(v, 1, band) : 0f;
        boolean clip = ((android.view.ViewGroup) v).getClipToPadding();
        float topY = clip ? v.getPaddingTop() : 0, botY = h - (clip ? v.getPaddingBottom() : 0);

        Strips s = STRIPS_OF.get(v);
        if (s == null) {
            if (ft <= 0f && fb <= 0f) return;                   // aún no hace falta crearlas
            s = new Strips();
            android.view.ViewGroupOverlay o = ((android.view.ViewGroup) v).getOverlay();
            for (int i = 0; i < STRIPS; i++) {
                s.top[i] = strip(v);
                s.bot[i] = strip(v);
                o.add(s.top[i]);
                o.add(s.bot[i]);
            }
            STRIPS_OF.put(v, s);
        }
        for (int i = 0; i < STRIPS; i++) {
            float a = band * i / STRIPS, b = band * (i + 1) / STRIPS;
            // 1 en el borde, casi 0 en la última franja de dentro; con curva, para que empiece suave.
            float f = 1f - (float) i / STRIPS;
            int r = Math.round(MI_MAX * k * f * f);
            place(s.top[i], w, Math.round(topY + a), Math.round(topY + b));
            s.topR[i] = MiBlur.set(s.top[i], Math.round(r * ft), s.topR[i]);
            place(s.bot[i], w, Math.round(botY - b), Math.round(botY - a));
            s.botR[i] = MiBlur.set(s.bot[i], Math.round(r * fb), s.botR[i]);
        }
        if (!stripsLogged) {
            stripsLogged = true;
            Log.i("cajón: bordes con el desenfoque de Xiaomi en " + v.getClass().getSimpleName() + " " + w + "x" + h
                    + ", " + STRIPS + " franjas de " + Math.round(band / STRIPS) + " px, radio " + Math.round(MI_MAX * k));
        }
    }

    private static View strip(View list) {
        View x = new View(list.getContext());
        x.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return x;
    }

    private static void place(View x, int w, int t, int b) {
        if (x.getLeft() != 0 || x.getRight() != w || x.getTop() != t || x.getBottom() != b) x.layout(0, t, w, b);
    }

    // ------------------------------------------------------------ sin él (dibujo propio)

    /** Dibuja la lista con los bordes desenfocados. False: que dibuje el original, tal cual. */
    private static boolean drawEdges(View v, Canvas c) {
        if (!c.isHardwareAccelerated()) return false;
        int w = v.getWidth(), h = v.getHeight();
        if (w <= 0 || h <= 0) return false;
        if (v.isVerticalFadingEdgeEnabled()) v.setVerticalFadingEdgeEnabled(false);
        // Cajón inmersivo: la primera vez, estira la lista hasta los bordes.
        DrawerImmersive.onDraw(v);
        float dp = v.getResources().getDisplayMetrics().density;
        float band = Math.min(BAND_DP * dp, h / 3f);
        float sigma = MAX_SIGMA_DP * dp * strength;
        // Cuánto queda por ver por cada lado: el borde entra poco a poco con los primeros píxeles.
        float ft = strength > 0f ? remaining(v, -1, band) : 0f, fb = strength > 0f ? remaining(v, 1, band) : 0f;
        boolean clip = !(v instanceof android.view.ViewGroup) || ((android.view.ViewGroup) v).getClipToPadding();
        int topY = clip ? v.getPaddingTop() : 0, botY = h - (clip ? v.getPaddingBottom() : 0);
        int b = Math.round(band);
        boolean doTop = ft > 0.01f && botY - topY >= b * 2, doBot = fb > 0.01f && botY - topY >= b * 2;

        Nodes n = NODES.get(v);
        android.graphics.RectF bar = DrawerImmersive.barRect(v, n == null ? new float[1] : n.alpha);
        if (!doTop && !doBot && bar == null) return false;
        if (n == null) {
            n = new Nodes();
            NODES.put(v, n);
            bar = DrawerImmersive.barRect(v, n.alpha);
            if (!doTop && !doBot && bar == null) return false;
        }
        // 1. La lista entera en «contenido» (la llamada de dentro va al draw original).
        n.content.setPosition(0, 0, w, h);
        RecordingCanvas rc = n.content.beginRecording(w, h);
        inside = true;
        try {
            v.draw(rc);
        } finally {
            inside = false;
            n.content.endRecording();
        }
        // 2. «Compuesto»: tal cual, menos las franjas, que van desenfocadas con el radio creciendo
        //    hacia el borde.
        n.composite.setPosition(0, 0, w, h);
        RecordingCanvas cc = n.composite.beginRecording(w, h);
        try {
            int save = cc.save();
            if (doTop) cc.clipOutRect(0, topY, w, topY + b);
            if (doBot) cc.clipOutRect(0, botY - b, w, botY);
            cc.drawRenderNode(n.content);
            cc.restoreToCount(save);
            if (doTop) band(cc, n.content, n.top, n.topH, n.topV, w, topY, b, sigma * ft);
            if (doBot) band(cc, n.content, n.bot, n.botH, n.botV, w, botY - b, b, sigma * fb);
        } finally {
            n.composite.endRecording();
        }
        // 3. A la pantalla: el compuesto, y donde está el buscador, el cristal líquido en su lugar.
        if (bar == null) {
            c.drawRenderNode(n.composite);
        } else {
            float rad = bar.height() / 2f;
            n.pill.rewind();
            n.pill.addRoundRect(bar, rad, rad, android.graphics.Path.Direction.CW);
            int save = c.save();
            c.clipOutPath(n.pill);
            c.drawRenderNode(n.composite);
            c.restoreToCount(save);
            lens(c, n, bar, rad, w, h, dp);
            if (!lensLogged) {
                lensLogged = true;
                Log.i("cajón: buscador de cristal líquido en " + bar.toShortString());
            }
        }
        if (!logged) {
            logged = true;
            Log.i("cajón: bordes con desenfoque progresivo (AGSL) en " + v.getClass().getSimpleName() + " " + w + "x" + h
                    + ", franja " + b + " px, sigma " + Math.round(sigma) + " px"
                    + (bar == null ? "" : ", buscador de cristal líquido en " + bar.toShortString()));
        }
        return true;
    }

    /** Grosor del canto que dobla, cuánto dobla y desenfoque del interior del buscador (dp). */


    /** El cristal del buscador: la parte del compuesto que tiene debajo, desenfocada y doblada en el canto. */
    private static void lens(Canvas c, Nodes n, android.graphics.RectF bar, float rad, int w, int h, float dp) {
        // El nodo abarca la cápsula y un margen, para que el canto doble lo que hay justo fuera.
        com.icehome.up.cc.GlassLook.Params look = DrawerFx.look;
        float m = (look.refr + (look.blur + 9f) * 3f) * dp;
        int l = Math.max(0, (int) Math.floor(bar.left - m)), t = Math.max(0, (int) Math.floor(bar.top - m));
        int r = Math.min(w, (int) Math.ceil(bar.right + m)), bo = Math.min(h, (int) Math.ceil(bar.bottom + m));
        if (r - l < 2 || bo - t < 2) return;
        n.lens.setPosition(l, t, r, bo);
        RecordingCanvas rc = n.lens.beginRecording(r - l, bo - t);
        try {
            rc.translate(-l, -t);
            rc.drawRenderNode(n.composite);
        } finally {
            n.lens.endRecording();
        }
        RuntimeShader s = n.lensShader;
        s.setFloatUniform("rect", bar.left - l, bar.top - t, bar.right - l, bar.bottom - t);
        s.setFloatUniform("radius", rad);
        s.setFloatUniform("bevel", Math.min(Math.max(1f, look.refrH) * dp, rad));
        // Los mismos ajustes que el centro de control (página «Cristal líquido»): refracción, ancho,
        // forma de la lente, dispersión, saturación y desenfoque. La dispersión de allí (1 = normal)
        // se reparte en 7 colores; aquí son 3, así que 1 equivale a 0,12.
        s.setFloatUniform("refr", look.refr * dp);
        s.setFloatUniform("chroma", 0.12f * look.chroma);
        s.setFloatUniform("sat", look.sat);
        s.setFloatUniform("flatLens", look.bevel);
        s.setFloatUniform("alpha", n.alpha[0]);
        // Más opaca la cápsula, más esmerilado el cristal de debajo (como el material blanco de iOS).
        float bl = Math.max(0.01f, (look.blur + 9f * DrawerFx.barOpacity) * dp);
        n.lens.setRenderEffect(RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(s, "content"),
                RenderEffect.createBlurEffect(bl, bl, android.graphics.Shader.TileMode.CLAMP)));
        c.drawRenderNode(n.lens);
    }

    /** Una franja de {@code y} a {@code y + b}: el contenido de ahí, desenfocado con el radio según la altura. */
    private static void band(Canvas c, RenderNode content, RenderNode node, RuntimeShader hp, RuntimeShader vp,
                             int w, int y, int b, float sigma) {
        node.setPosition(0, y, w, y + b);
        RecordingCanvas rc = node.beginRecording(w, b);
        try {
            rc.translate(0, -y);
            rc.drawRenderNode(content);
        } finally {
            node.endRecording();
        }
        hp.setFloatUniform("size", w, b);
        hp.setFloatUniform("maxSigma", sigma);
        vp.setFloatUniform("size", w, b);
        vp.setFloatUniform("maxSigma", sigma);
        // Primero horizontal (la de dentro) y luego vertical sobre el resultado.
        node.setRenderEffect(RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(vp, "content"),
                RenderEffect.createRuntimeShaderEffect(hp, "content")));
        c.drawRenderNode(node);
    }

    /**
     * Cuánto se ha desplazado la lista hacia ese lado, de 0 a 1 (1 = al menos una franja). Con los
     * métodos públicos de RecyclerView; si no están, solo «sí» o «no».
     */
    private static float remaining(View v, int dir, float band) {
        if (!noScrollMethods) {
            try {
                if (offsetM == null) {
                    offsetM = v.getClass().getMethod("computeVerticalScrollOffset");
                    rangeM = v.getClass().getMethod("computeVerticalScrollRange");
                    extentM = v.getClass().getMethod("computeVerticalScrollExtent");
                }
                int off = (Integer) offsetM.invoke(v);
                float left = dir < 0 ? off : (Integer) rangeM.invoke(v) - off - (Integer) extentM.invoke(v);
                return Math.max(0f, Math.min(1f, left / band));
            } catch (Throwable t) {
                noScrollMethods = true;
            }
        }
        return v.canScrollVertically(dir) ? 1f : 0f;
    }
}
