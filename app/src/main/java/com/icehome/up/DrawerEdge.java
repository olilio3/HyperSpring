package com.icehome.up;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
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
 * <h3>Con el desenfoque de Xiaomi (lo normal en HyperOS)</h3>
 * Para mantener el material de HyperOS (texturas avanzadas), en cada borde se ponen unas franjas
 * finas con el desenfoque de Xiaomi, cada una algo más fuerte que la de dentro ({@link #strips}).
 *
 * <h3>Sin él: dibujo propio</h3>
 * Se engancha {@code draw(Canvas)} de la lista. Dentro:
 * <ol>
 *   <li>La lista se dibuja entera, como siempre, en un {@link RenderNode} propio («contenido»). Se
 *       pinta una vez tal cual (los iconos nítidos).</li>
 *   <li>En cada borde se pinta encima el mismo contenido en {@link #LEVELS} capas, cada una más
 *       desenfocada ({@link RenderEffect#createBlurEffect}) y que empieza más cerca del borde. Cada
 *       capa entra con un degradado de transparencia, así el desenfoque crece sin escalones.</li>
 * </ol>
 * Las capas solo cubren la franja del borde (unos 64 dp), así que el trabajo de la GPU es pequeño.
 * Todo lo hace la GPU en su hilo; aquí solo se graban instrucciones.
 *
 * <p>Cada borde solo aparece si queda algo por ver por ese lado, y entra poco a poco con los
 * primeros píxeles de desplazamiento (arriba del todo no hay desenfoque arriba). La lista se
 * vuelve a dibujar en cada desplazamiento (RecyclerView lo pide), así que se actualiza sola.
 *
 * <p>Necesita Android 12 (RenderEffect). En versiones anteriores se deja el borde de Android.
 */
final class DrawerEdge {

    /** Fuerza (0 = apagado; 1 = normal; 2 = el doble de desenfoque). Lo pone Tune. */
    static volatile float strength = 1f;

    /** Alto de la franja que se desenfoca (dp). */
    private static final float BAND_DP = 64f;
    /** Desenfoque en el mismo borde con fuerza 1 (dp). */
    private static final float MAX_BLUR_DP = 16f;
    /** Capas por borde: más capas, degradado más suave (y más trabajo). */
    private static final int LEVELS = 3;

    /** Mientras se graba el contenido: la llamada de dentro va directa al dibujo original. */
    private static boolean inside, broken;
    private static boolean logged;
    private static Method offsetM, rangeM, extentM;
    private static boolean noScrollMethods;

    /** RenderNodes de cada lista (cada lista los suyos: si no, una pisaría el dibujo de otra). */
    private static final WeakHashMap<View, Nodes> NODES = new WeakHashMap<>();

    private static final class Nodes {
        final RenderNode content = new RenderNode("hs-drawer-content");
        final RenderNode[] top = new RenderNode[LEVELS], bot = new RenderNode[LEVELS];
        final float[] topR = new float[LEVELS], botR = new float[LEVELS];

        Nodes() {
            for (int i = 0; i < LEVELS; i++) {
                top[i] = new RenderNode("hs-drawer-top" + i);
                bot[i] = new RenderNode("hs-drawer-bot" + i);
            }
        }
    }

    private static final Paint MASK = new Paint();

    static {
        MASK.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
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
        XposedBridge.hookMethod(draw, new XC_MethodHook() {
            @Override
            protected boolean skip(Object self) {
                return inside || broken || !listClass.isInstance(self);
            }

            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    View v = (View) p.thisObject;
                    // Con el desenfoque de Xiaomi (texturas avanzadas): franjas encima de la lista.
                    if (MiBlur.ok()) {
                        strips(v);
                        return;
                    }
                    if (strength > 0f && drawEdges(v, (Canvas) p.args[0])) p.setResult(null);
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
        float dp = v.getResources().getDisplayMetrics().density;
        float band = Math.min(BAND_DP * dp, h / 3f);
        float maxR = MAX_BLUR_DP * dp * strength;
        // Cuánto queda por ver por cada lado: el borde entra poco a poco con los primeros píxeles.
        float ft = remaining(v, -1, band), fb = remaining(v, 1, band);
        if (ft <= 0.01f && fb <= 0.01f) return false;
        boolean clip = !(v instanceof android.view.ViewGroup) || ((android.view.ViewGroup) v).getClipToPadding();
        float topY = clip ? v.getPaddingTop() : 0, botY = h - (clip ? v.getPaddingBottom() : 0);
        if (botY - topY < band * 2f) return false;

        Nodes n = NODES.get(v);
        if (n == null) {
            n = new Nodes();
            NODES.put(v, n);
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
        c.drawRenderNode(n.content);
        // 2. Las capas desenfocadas de cada borde.
        if (ft > 0.01f) edge(c, n.content, n.top, n.topR, w, topY, band, 1f, maxR * ft);
        if (fb > 0.01f) edge(c, n.content, n.bot, n.botR, w, botY, band, -1f, maxR * fb);
        if (!logged) {
            logged = true;
            Log.i("cajón: bordes desenfocados en " + v.getClass().getSimpleName() + " " + w + "x" + h
                    + ", franja " + Math.round(band) + " px, desenfoque " + Math.round(maxR) + " px");
        }
        return true;
    }

    /**
     * Las capas de un borde. {@code edgeY}: la línea del borde; {@code dir}: hacia dónde queda la
     * lista (1 = abajo, para el borde de arriba). La capa k (1..LEVELS) tiene desenfoque R·k/LEVELS
     * y aparece en la parte de la franja más cercana al borde: la última solo pegada a él.
     */
    private static void edge(Canvas c, RenderNode content, RenderNode[] nodes, float[] radii, int w,
                             float edgeY, float band, float dir, float maxR) {
        for (int k = 1; k <= LEVELS; k++) {
            float r = maxR * k / LEVELS;
            if (r < 0.5f) continue;
            // Degradado de la capa: transparente en «start», opaca en «full» y hasta el borde.
            float start = edgeY + dir * band * (LEVELS - k + 1) / LEVELS;
            float full = edgeY + dir * band * (LEVELS - k) / LEVELS;
            // La capa graba un poco más allá de donde se ve (r px), para que el desenfoque del
            // final tome iconos de verdad y no se estire el último píxel.
            float nTop, nBot;
            if (dir > 0) {
                nTop = edgeY;
                nBot = start + r;
            } else {
                nTop = start - r;
                nBot = edgeY;
            }
            RenderNode node = nodes[k - 1];
            int t = Math.round(nTop), b = Math.round(nBot);
            if (b - t < 1) continue;
            node.setPosition(0, t, w, b);
            if (Math.abs(radii[k - 1] - r) > 0.5f) {
                node.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP));
                radii[k - 1] = r;
            }
            RecordingCanvas rc = node.beginRecording(w, b - t);
            try {
                rc.translate(0, -t);
                rc.drawRenderNode(content);
            } finally {
                node.endRecording();
            }
            // Solo la parte entre el borde y «start», con su degradado.
            float y0 = Math.min(edgeY, start), y1 = Math.max(edgeY, start);
            int save = c.saveLayer(0, y0, w, y1, null);
            c.drawRenderNode(node);
            MASK.setShader(new LinearGradient(0, start, 0, full, 0x00000000, 0xFF000000, Shader.TileMode.CLAMP));
            c.drawRect(0, y0, w, y1, MASK);
            c.restoreToCount(save);
        }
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
