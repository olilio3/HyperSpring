package com.icehome.up.cc;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

/**
 * Centro de control con el material de cristal de HyperOS 4 (plugin miui.systemui.plugin, de
 * serie o los mods de Kashi, también el estilo iOS).
 *
 * Qué es una pieza de cristal: cualquier vista del plugin a la que el sistema le pone el
 * desenfoque mezclado de MIUI (View.setMiBackgroundBlendColors). Se engancha ese método del
 * framework, así entran también las piezas propias de Kashi (tiles de sonido, auriculares, fila
 * superior, etc.) sin tener que conocer cada clase. Si el framework no lo tiene, se usan los
 * cuatro puntos de serie (botones, tarjetas, sliders, tarjetas del panel).
 *
 * Encendido/apagado se lee del propio desenfoque: el color SRC_OVER de la mezcla es casi
 * transparente en reposo y opaco (azul/blanco) cuando la pieza está activa; durante la
 * animación de MIUI la mezcla se interpola, así el cristal la sigue fotograma a fotograma.
 *
 * Cristal real: al empezar a abrirse el centro de control se hace una captura de lo que hay
 * debajo (sin su propia ventana), reducida y desenfocada. Cada pieza la usa para refractar
 * el canto y teñir su borde del color de detrás (GlassShader). Si la captura no está
 * disponible, el canto se ilumina sin refracción.
 * Si el framework tiene el material nativo de HyperOS 4 (View.setMiGlass), se usa ese.
 */
public final class CcGlass {

    // ---------------------------------------------------------------- ajustes
    static final int BUTTON = 0, CARD = 1;
    /** Velo blanco cuando la pieza está apagada. Encendida: 0. */
    static final int VEIL_BUTTON = 0x24, VEIL_CARD = 0x1C;
    static final int SHEEN_OFF = 0x08, SHEEN_ON = 0x06;
    static final float RIM_DP = 1.0f;
    static final int RIM_TOP = 0xD0, RIM_SIDE = 0x26, RIM_BOTTOM = 0x70;
    static final float BAND_DP = 7f, BAND_MAX_FRACTION = 0.16f;
    /** Refracción del canto (con captura): desplazamiento, opacidad y tono de lo de detrás. */
    static final float DISP_DP = 8f, DISPERSION = 0.2f, BAND_ALPHA = 0.6f, TONE = 0.82f;
    /** Canto de luz (núcleo + halo hacia dentro), como el bloom stroke de las fotos del mod iOS. */
    static final float TINT_RIM_DP = 0.8f, GLOW_DP = 0f, TINT_RIM_GAIN = 1.0f, SATURATION = 1.6f;
    /** Velo en piezas que el mod ya pinta como cristal (su propio fondo): más suave. */
    static final int VEIL_STRONG = 0x10;
    /** Captura: un píxel cada 3 dp, desenfoque de 10 dp (el del sistema es mayor). */
    static final float SAMPLE_DP = 1.5f, BACKDROP_BLUR_DP = 9f;

    /** Calidad (Tune.quality 0-2): tamaño de la captura y dp de pantalla por píxel del fondo. */
    static float frameScale() {
        return Tune.quality <= 0 ? 0.18f : Tune.quality >= 2 ? 0.4f : 0.25f;
    }

    static float sampleDp() {
        return Tune.quality <= 0 ? 2f : Tune.quality >= 2 ? 1f : SAMPLE_DP;
    }
    /** Fondo vibrante: muy suave, como el de HyperOS 4. */
    static final float BG_SAMPLE_DP = 6f, BG_BLUR_DP = 50f;
    /**
     * Cristal completo (con captura): bajo el contenido de cada pieza se dibuja lo que hay detrás
     * procesado como el material "Bionics" de HyperOS 4 (DEFAULT_GLASS_TOKEN): saturación 1,4,
     * luces altas atenuadas, velo blanco del 10 %, y un canto grueso que lo refracta.
     */
    static final boolean FULL_GLASS = true;
    /** Quitar la mezcla oscura de MIUI de las piezas con cristal completo (ver syncMiBlur). */
    static final boolean CLEAR_MIUI_BLEND = true;
    /** Luz interior de la lente (encima): baja para que el borde se vea fino. */
    static final float LENS_LIGHT = 0.04f;
    /** Brillo "glossy" superior sobre el cristal completo. */
    static final int GLOSS_TOP = 0x40;
    /** Detección por recorrido: tamaño mínimo y radio mínimo de una ficha con fondo propio. */
    static final float AUTO_MIN_DP = 40f, AUTO_MIN_RADIUS_DP = 8f;
    /** Fondo del centro de control: capa vibrante (captura saturada) sobre el desenfoque del sistema. */
    static final boolean VIBRANT_BACKGROUND = false;
    /** Oscurecido del desenfoque del sistema (0..1), bajo el contenido y según la apertura. */
    static final float BG_DIM = 0.22f;
    private static final Paint DIM_PAINT = new Paint();   // fondo = desenfoque real del sistema (como las notificaciones)
    static final float BG_SAT = 1.4f, BG_ALPHA = 0.95f, BG_GAIN = 0.76f;
    /** Neblina del fondo (0..255 sumado): el aspecto "vidrioso" de HyperOS 4. */
    static final float BG_HAZE = 16f;
    static final float BIO_SAT = 1.55f, BIO_DARKER = 0.08f, BIO_WHITE = 0.03f, BIO_TONE = 1.1f, BIO_EDGE_LIFT = 0f;
    /** Botones redondos apagados: casi sin color propio, gris translúcido como HyperOS 4. */
    static final float BIO_SAT_BUTTON = 1.3f;
    /** Círculos apagados: sin aclarar, translúcidos como en HyperOS 4. */
    static final float BUTTON_TONE = 1.07f;

    /** Con tinte del entorno los botones son el mismo material que las tarjetas y siguen su tono. */
    static float buttonTone() {
        return BUTTON_TONE + (Tune.tone - BUTTON_TONE) * Tune.envTint;
    }
    static final int GLOSS_BUTTON = 0x10;
    /** Línea interior tenue y oscura bajo la raya blanca: da el contorno nítido. */
    static final float INNER_DARK = 0.02f;
    /** Respuesta al dedo: hasta dónde llega (dp), cuánto se hunde y lo que tarda en apretar y soltar. */
    static final float TOUCH_REACH_DP = 56f, TOUCH_REACH_MAX = 0.7f, TOUCH_MARGIN_DP = 16f, TOUCH_SINK = 0.35f, TOUCH_IN_S = 0.24f, TOUCH_OUT_S = 0.5f;
    /** Canto como HyperOS 4: el color de lo que hay junto al borde se estira hacia dentro. */
    static final float EDGE_STRETCH = 1f, EDGE_OVER_DP = 3f, EDGE_SAT = 0.4f;
    static final float THICK_DP = 3f, THICK_MAX_FRACTION = 0.07f, THICK_DISP_DP = 0f, THICK_DISPERSION = 0.06f;
    static final float BIO_MAGNIFY = 0.035f;
    /** Tamaño mínimo de una pieza (los iconos sueltos con mezcla no son cristal). */
    static final float MIN_DP = 34f;
    /** Tamaño mínimo para el contorno, que no necesita sitio para la lente (la píldora de puntos). */
    static final float EDGE_MIN_DP = 20f;
    static final long ACTIVE_ANIM_MS = 260;
    /**
     * Material nativo de HyperOS 4 (View.setMiGlass). Desactivado: en ROMs de HyperOS 3 que traen
     * el método pero no el motor, la llamada no hace nada y el centro de control se queda igual.
     */
    static final boolean USE_NATIVE = false;

    // ---------------------------------------------------------------- estado
    private static final Set<ClassLoader> PLUGIN = Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>());
    /**
     * Pieza → su cristal. El cristal vive en el overlay de la vista; aquí solo se guarda una
     * referencia débil, así las vistas que el sistema descarta (al reciclar o recargar el
     * plugin) se liberan. Antes el mapa las retenía y, con el tiempo, crecía sin parar.
     */
    private static final SkinMap SKINS = new SkinMap();

    private static final class SkinMap {
        private final WeakHashMap<View, java.lang.ref.WeakReference<Skin>> m = new WeakHashMap<>();

        Skin get(View v) {
            java.lang.ref.WeakReference<Skin> r = m.get(v);
            return r == null ? null : r.get();
        }

        void put(View v, Skin s) {
            m.put(v, new java.lang.ref.WeakReference<>(s));
        }

        int size() {
            return m.size();
        }

        java.util.List<Skin> values() {
            java.util.List<Skin> out = new ArrayList<>(m.size());
            for (java.lang.ref.WeakReference<Skin> r : m.values()) {
                Skin s = r.get();
                if (s != null) out.add(s);
            }
            return out;
        }

        java.util.List<Map.Entry<View, Skin>> entrySet() {
            java.util.List<Map.Entry<View, Skin>> out = new ArrayList<>(m.size());
            for (Map.Entry<View, java.lang.ref.WeakReference<Skin>> e : m.entrySet()) {
                Skin s = e.getValue().get();
                if (e.getKey() != null && s != null) out.add(new java.util.AbstractMap.SimpleEntry<>(e.getKey(), s));
            }
            return out;
        }
    }
    private static boolean shaderBroken, frameworkHooked, frameworkTried;
    /**
     * Fallos seguidos al dibujar con el shader o al capturar. Un fallo suelto (p. ej. una captura
     * mientras hay una app protegida en pantalla) ya no apaga el cristal para siempre: solo tras
     * varios seguidos. Un acierto pone el contador a cero.
     */
    private static int shaderFails, captureFails;
    static final int SHADER_FAILS_MAX = 5, CAPTURE_FAILS_MAX = 3;

    private static void shaderFailed(String what, Throwable t) {
        once(what, t);
        if (++shaderFails >= SHADER_FAILS_MAX && !shaderBroken) {
            shaderBroken = true;
            note("HyperSpring CC: shader desactivado tras " + SHADER_FAILS_MAX + " fallos seguidos (" + what + ")");
        }
    }

    // Motor nativo de HyperOS 4
    private static Method setMaterial, setGlass;
    private static boolean nativeResolved;
    private static final float[] DEFAULT_GLASS = {0.67f, 0.16f, 0.09f, 0.0f, 0.24f, 1.4f, -0.02f, 0.3f, 0.6f, 1.0f, 0.03f, 1.0f, 1.0f, 1.0f, 0.1f, 0.2f, 0.3f, 1.0f, 1.0f, 72.0f, 3.8f, 80.0f, 800.0f, 1.2f, 1.0f, -0.4f, 0.6f, -0.8f, 1.4f, 0.7f, 0.8f, 1.15f, 4.0f, 2.0f, 0.0f, 0.0f, 0.0f};
    private static final float[] ACTIVATED_GLASS = {1.24f, 0.64f, 0.24f, 0.0f, 0.32f, 2.6f, -0.02f, 0.42f, 0.6f, 1.0f, 0.05f, 1.0f, 1.0f, 1.0f, 1.4f, 0.15f, 0.9f, 0.4f, 1.0f, 72.0f, 3.8f, 80.0f, 800.0f, 1.2f, 1.0f, -0.4f, 0.6f, -0.8f, 3.0f, 2.0f, 0.8f, 1.15f, 4.0f, 2.0f, 0.0f, 0.0f, 0.0f};

    /** En el proceso de SystemUI (antes de que cargue el plugin). */
    public static void installFramework() {
        synchronized (CcGlass.class) {
            if (frameworkTried) return;
            frameworkTried = true;
        }
        resolveNative();
        int n = 0;
        for (Method m : View.class.getDeclaredMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            try {
                if (m.getName().equals("setMiBackgroundBlendColors") && pt.length == 1 && pt[0] == ArrayList.class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            if (selfCall) return;
                            onBlend((View) p.thisObject, (ArrayList<?>) p.args[0]);
                        }
                    });
                    n++;
                } else if ((m.getName().equals("setMiViewBlurMode") && pt.length == 1 && pt[0] == int.class)
                        || (m.getName().equals("clearMiBackgroundBlendColor") && pt.length == 0)) {
                    final boolean clear = pt.length == 0;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            if (selfCall) return;
                            if (clear || (Integer) p.args[0] == 0) off((View) p.thisObject);
                        }
                    });
                } else if (m.getName().equals("setMiBloomStroke") && pt.length == 1 && pt[0] == float[].class) {
                    // El anillo de luz del sistema lo pinta el motor gráfico por encima de todo lo de
                    // la vista. El material del mod iOS lo vuelve a poner cada vez que se aplica, así
                    // que quitarlo una sola vez no basta: con nuestro cristal puesto llega a ceros.
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected boolean skip(Object self) {
                            return !Tune.ccOn || SKINS.get((View) self) == null;
                        }

                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            Skin s = SKINS.get((View) p.thisObject);
                            float[] a = (float[]) p.args[0];
                            if (s == null || a == null) return;
                            if (s.ownRing()) p.args[0] = new float[a.length];
                        }
                    });
                }
            } catch (Throwable t) {
                once("fw " + m.getName(), t);
            }
        }
        frameworkHooked = n > 0;
        hookTouches();
        if (FULL_GLASS) {
            try {
                XposedHelpers.findAndHookMethod(View.class, "drawBackground", Canvas.class, new XC_MethodHook() {
                    // drawBackground lo llama CADA vista de SystemUI que tenga fondo, en cada
                    // fotograma (notificaciones, barra de estado, ajustes rápidos…). Casi ninguna
                    // es nuestra: para esas, el original sin preparar nada.
                    @Override
                    protected boolean skip(Object self) {
                        java.lang.ref.WeakReference<View> r = ccRoot;
                        return !(r != null && r.get() == self) && SKINS.get((View) self) == null;
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        View v = (View) p.thisObject;
                        if (ccRoot != null && ccRoot.get() == v) {
                            if (VIBRANT_BACKGROUND) drawVibrantBackground(v, (Canvas) p.args[0]);
                            else if (Tune.ccOn && Tune.dim > 0f && ccRatio > 0.01f) {
                                DIM_PAINT.setColor(Math.round(255 * Tune.dim * Math.min(1f, ccRatio)) << 24);
                                ((Canvas) p.args[0]).drawRect(0, 0, v.getWidth(), v.getHeight(), DIM_PAINT);
                            }
                            return;
                        }
                        Skin s = SKINS.get(v);
                        if (s != null) s.drawUnder((Canvas) p.args[0]);
                    }
                });
            } catch (Throwable t) {
                once("drawBackground", t);
            }
        }
        note("HyperSpring CC: desenfoque MIUI " + (frameworkHooked ? "enganchado" : "no encontrado")
                + ", material nativo " + (setGlass != null ? "presente" : "ausente") + (hasNative() ? " (en uso)" : " (motor propio)"));
    }

    // ---------------------------------------------------------------- respuesta al dedo
    private static java.lang.ref.WeakReference<Skin> touched;   // la pieza que se está tocando

    /**
     * Mira los toques de las ventanas de SystemUI sin cambiarlos. dispatchPointerEvent lo llama
     * Android una sola vez por toque, en la vista raíz de la ventana: con un gancho basta para
     * todas las piezas.
     */
    private static void hookTouches() {
        try {
            XposedHelpers.findAndHookMethod(View.class, "dispatchPointerEvent", MotionEvent.class, new XC_MethodHook() {
                @Override
                protected boolean skip(Object self) {
                    return !Tune.ccOn || Tune.touch <= 0f || SKINS.size() == 0;
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        onTouch((View) p.thisObject, (MotionEvent) p.args[0]);
                    } catch (Throwable t) {
                        once("toque", t);
                    }
                }
            });
            // Quien lo llama puede llevarlo incrustado, y entonces el gancho no saltaría.
            Deopt.all(XposedHelpers.findClassIfExists("android.view.ViewRootImpl$ViewPostImeInputStage", null));
            Deopt.all(XposedHelpers.findClassIfExists("com.xiaomi.mirror.MiuiMirrorStub", null));
        } catch (Throwable t) {
            once("toques", t);
        }
    }

    private static void onTouch(View root, MotionEvent e) {
        int a = e.getActionMasked();
        Skin s = touched == null ? null : touched.get();
        if (a == MotionEvent.ACTION_DOWN) {
            if (s != null) s.release();
            // La barra de volumen lleva su propio cristal y sus propios gestos.
            s = VolumeFx.ownWindow(root) || !ValueAnimator.areAnimatorsEnabled() ? null : pieceAt(root, e.getRawX(), e.getRawY());
            touched = s == null ? null : new java.lang.ref.WeakReference<>(s);
            if (s != null) s.finger(e.getRawX(), e.getRawY(), true);
        } else if (s != null && s.host.getRootView() == root) {
            if (a == MotionEvent.ACTION_MOVE) s.finger(e.getRawX(), e.getRawY(), false);
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                s.release();
                touched = null;
            }
        }
    }

    /** La pieza de cristal más pequeña que hay bajo el dedo y que de verdad se ve. */
    private static Skin pieceAt(View root, float x, float y) {
        Skin best = null;
        for (Skin s : SKINS.values()) {
            if (!s.on || !s.eligible || s.suppressed || !s.host.isShown() || s.host.getRootView() != root) continue;
            s.place(true);
            if (!s.contains(x, y, 0f) || (best != null && best.w * best.h <= s.w * s.h)) continue;
            float alpha = 1f;                                // con el panel cerrado siguen ahí, transparentes
            for (View v = s.host; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) alpha *= v.getAlpha();
            if (alpha > 0.5f) best = s;
        }
        return best;
    }

    /** Con el cargador de clases del plugin. */
    public static void install(ClassLoader cl) {
        synchronized (PLUGIN) {
            if (!PLUGIN.add(cl)) return;
        }
        installFramework();
        hookOpen(cl);
        try {
            PanelChain.install(cl);
        } catch (Throwable t) {
            once("coloros", t);
        }
        try {
            hookIos(cl);
        } catch (Throwable t) {
            once("ios", t);
        }
        try {
            installFallback(cl);      // las piezas de serie también por su clase (no se duplican)
        } catch (Throwable t) {
            once("fallback", t);
        }
        try {
            hookIconBackgrounds(cl);
        } catch (Throwable t) {
            once("icon hooks", t);
        }
        note("HyperSpring CC: plugin enganchado");
        com.icehome.up.telon.Log.state("cc_seen", System.currentTimeMillis() + "|" + (XposedHelpers.findClassIfExists("com.kashi.ios.Ios", cl) != null ? "ios" : "stock"));
    }

    // ---------------------------------------------------------------- piezas por el desenfoque MIUI
    private static void onBlend(View v, ArrayList<?> list) {
        try {
            if (v.getParent() != null && !ours(v)) return;     // sin padre aún: se decide al colocarse
            if (v instanceof TextView) {                       // sin cristal (el lápiz): como mucho, contorno
                apply(v, -1f, false);
                return;
            }
            float a = 0f;
            if (list != null) {
                for (Object o : list) {
                    if (!(o instanceof Point)) continue;
                    Point pt = (Point) o;
                    if (pt.y == 3) a = Math.max(a, ((pt.x >>> 24) & 255) / 255f);   // SRC_OVER
                }
            }
            float active = clamp01((a - 0.25f) / 0.65f);
            Skin prev = SKINS.get(v);
            apply(v, prev != null && prev.pinned ? -1f : active, false);   // fijada por su clase: no se pisa
            Skin s = SKINS.get(v);
            if (s == null) return;
            if (s.blendActive != active) {
                s.blendActive = active;             // la mezcla también dice si está encendida
                s.invalidateSelf();
                v.invalidate();
            }
            s.lastBlend = list;
            s.miCleared = false;                    // el sistema acaba de ponerle su mezcla
            if (s.stroked > 0f) s.vivid();
            // Icono de botón: su fondo (encendido/apagado) depende de este estado.
            if (v.getParent() != null && v.getParent().getClass().getName().endsWith("QSTileItemIconView")) {
                clearIconBackground(v.getParent());
            }
            s.syncMiBlur();
        } catch (Throwable t) {
            once("blend", t);
        }
    }

    /** ¿Pertenece al centro de control? Por el contexto del plugin o por sus vistas padre. */
    static boolean ours(View v) {
        android.content.Context c = v.getContext();
        if (c != null) {
            if ("miui.systemui.plugin".equals(c.getPackageName())) return true;
            ClassLoader cl = c.getClassLoader();
            synchronized (PLUGIN) {
                if (cl != null && PLUGIN.contains(cl)) return true;
            }
        }
        int depth = 0;
        for (Object o = v; o instanceof View && depth < 40; o = ((View) o).getParent(), depth++) {
            String n = o.getClass().getName();
            if (n.startsWith("miui.systemui.") || n.startsWith("com.kashi.") || n.contains("ControlCenter")) return true;
            if (n.startsWith("com.android.systemui.")) return false;
        }
        return false;
    }

    // ---------------------------------------------------------------- quitar la mezcla de MIUI
    /**
     * El desenfoque mezclado de MIUI (setMiViewBlurMode 1 + colores de mezcla) se aplica al
     * contenido de la vista, también a nuestro cristal: en HyperOS 3 lo oscurece y lo apaga.
     * Mientras el cristal completo está activo y la pieza apagada, se quita; al encenderse (el
     * color lo pone la mezcla) o sin captura, se restaura tal y como la dejó el sistema.
     */
    private static volatile boolean selfCall;
    private static Method mViewBlur, mClearBlend, mSetBlend, mBgBlurMode;
    private static boolean miResolved;

    private static void resolveMi() {
        if (miResolved) return;
        miResolved = true;
        try {
            mViewBlur = View.class.getMethod("setMiViewBlurMode", int.class);
        } catch (Throwable ignored) {
        }
        try {
            mClearBlend = View.class.getMethod("clearMiBackgroundBlendColor");
        } catch (Throwable ignored) {
        }
        try {
            mSetBlend = View.class.getMethod("setMiBackgroundBlendColors", ArrayList.class);
        } catch (Throwable ignored) {
        }
        try {
            mBgBlurMode = View.class.getMethod("setMiBackgroundBlurMode", int.class);
        } catch (Throwable ignored) {
        }
    }

    static void miClear(View v, boolean bgBlur) {
        resolveMi();
        selfCall = true;
        try {
            if (mClearBlend != null) XposedBridge.invokeOriginalMethod(mClearBlend, v, new Object[0]);
            if (mViewBlur != null) XposedBridge.invokeOriginalMethod(mViewBlur, v, new Object[]{0});
            if (bgBlur && mBgBlurMode != null) XposedBridge.invokeOriginalMethod(mBgBlurMode, v, new Object[]{0});
        } catch (Throwable t) {
            once("mi clear", t);
        } finally {
            selfCall = false;
        }
    }

    static void miRestore(View v, ArrayList<?> blend) {
        resolveMi();
        selfCall = true;
        try {
            if (mViewBlur != null) XposedBridge.invokeOriginalMethod(mViewBlur, v, new Object[]{1});
            if (blend != null && mSetBlend != null) XposedBridge.invokeOriginalMethod(mSetBlend, v, new Object[]{blend});
        } catch (Throwable t) {
            once("mi restore", t);
        } finally {
            selfCall = false;
        }
    }

    private static void off(View v) {
        Skin s = SKINS.get(v);
        if (s != null && !s.strong) s.setOn(false);
    }

    /** Pieza marcada como cristal por el propio mod (material, bloom stroke, IosGlass, círculos). */
    static void strong(View v) {
        if (v == null || v instanceof TextView) return;
        if (v.getParent() != null && !ours(v)) return;     // p. ej. notificaciones de SystemUI
        apply(v, -1f, false);
        Skin s = SKINS.get(v);
        if (s != null) s.strong = true;
    }

    static void strongOff(View v) {
        Skin s = v == null ? null : SKINS.get(v);
        if (s != null) {
            s.strong = false;
            s.setOn(false);
        }
    }

    // ---------------------------------------------------------------- fondo oscuro de los botones
    private static final android.graphics.PorterDuffColorFilter CLEAR =
            new android.graphics.PorterDuffColorFilter(0, android.graphics.PorterDuff.Mode.SRC);

    /**
     * Los botones (QSTileItemIconView, también las fichas grandes del mod iOS, que lo estiran)
     * pintan su fondo como primera capa de la IMAGEN del icono, por encima del cristal. Apagados,
     * ese fondo gris se vuelve transparente para que se vea el cristal; encendidos se mantiene
     * (azul, verde, blanco…).
     */
    private static void hookIconBackgrounds(ClassLoader cl) {
        Class<?> c = find("miui.systemui.controlcenter.qs.tileview.QSTileItemIconView", cl);
        if (c == null) return;
        XC_MethodHook h = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                clearIconBackground(p.thisObject);
            }
        };
        hookAll(c, h, "setIconProgress", "updateIconInternal", "updateIcon", "liteIconUpdate",
                "updateResources", "setCornerRadius", "setEnabledBg", "setDisabledBg");
        XposedBridge.hookAllConstructors(c, h);
        Deopt.all(c);
    }

    private static void clearIconBackground(Object tv) {
        try {
            View icon = (View) XposedHelpers.getObjectField(tv, "icon");
            if (!(icon instanceof android.widget.ImageView)) return;
            float prog = 0f;
            try {
                prog = XposedHelpers.getFloatField(tv, "iconProgress");
            } catch (Throwable ignored) {
            }
            Skin sk = SKINS.get(icon);
            boolean on = prog >= 0.5f || (sk != null && sk.blendActive >= 0.5f);
            boolean solidBg = false;
            Drawable d = ((android.widget.ImageView) icon).getDrawable();
            if (d instanceof android.graphics.drawable.LayerDrawable
                    && ((android.graphics.drawable.LayerDrawable) d).getNumberOfLayers() >= 2) {
                Drawable bg = ((android.graphics.drawable.LayerDrawable) d).getDrawable(0);
                boolean keep = on && lit(bg);
                solidBg = keep;
                if (bg.getColorFilter() != (keep ? null : CLEAR)) {
                    bg.mutate();
                    bg.setColorFilter(keep ? null : CLEAR);
                    icon.invalidate();
                }
            }
            for (String f : new String[]{"disabledBg", "enabledBg"}) {
                Object o = XposedHelpers.getObjectField(tv, f);
                if (!(o instanceof Drawable)) continue;
                Drawable bg = (Drawable) o;
                boolean keep = lit(bg) && (on || f.equals("enabledBg"));
                if (f.equals("disabledBg")) keep = false;
                if (bg.getColorFilter() != (keep ? null : CLEAR)) bg.setColorFilter(keep ? null : CLEAR);
            }
            Skin s = SKINS.get(icon);
            if (s == null) {
                apply(icon, clamp01(prog), false);   // fichas sin mezcla de MIUI (grandes del mod)
                s = SKINS.get(icon);
            } else {
                s.setActive(clamp01(prog), false);
            }
            if (s != null) {
                s.pinned = true;                     // encendido según iconProgress, no según la mezcla
                s.solidContent = solidBg;            // encendido con fondo propio: sin la mezcla de MIUI
            }
        } catch (Throwable t) {
            once("icon bg", t);
        }
    }

    /** ¿Es un fondo "encendido" (claro o saturado)? */
    private static boolean lit(Drawable d) {
        if (d instanceof GradientDrawable) {
            android.content.res.ColorStateList cs = ((GradientDrawable) d).getColor();
            return cs != null && litColor(cs.getDefaultColor());
        }
        if (d instanceof android.graphics.drawable.ColorDrawable) {
            return litColor(((android.graphics.drawable.ColorDrawable) d).getColor());
        }
        return true;                        // desconocido: no se toca
    }

    // ---------------------------------------------------------------- recorrido de ventanas
    private static final Set<View> ROOTS = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Map<View, Runnable> WALKS = new WeakHashMap<>();

    /**
     * Vigila una ventana del centro de control: tras cada layout (debounce 120 ms) la recorre y
     * pone cristal a toda ficha con fondo propio redondeado que no lo tenga ya. Así entran las
     * piezas que no pasan por el desenfoque de MIUI ni por el material del mod (fichas grandes
     * oscuras, paneles de detalle, edición, menú de apagado…).
     */
    static void watchRoot(final View root) {
        if (root == null || !ROOTS.add(root)) return;
        final Runnable walk = new Runnable() {
            @Override
            public void run() {
                try {
                    walkInto(root, 0);
                } catch (Throwable t) {
                    once("walk", t);
                }
            }
        };
        WALKS.put(root, walk);
        final ViewTreeObserver.OnGlobalLayoutListener onLayout = new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                root.removeCallbacks(walk);
                root.postDelayed(walk, 120);
            }
        };
        root.getViewTreeObserver().addOnGlobalLayoutListener(onLayout);
        // Si el sistema quita la ventana y la vuelve a poner, su ViewTreeObserver es otro: sin
        // volver a registrarse, las piezas nuevas se quedaban sin cristal "al cabo de un rato".
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                v.getViewTreeObserver().removeOnGlobalLayoutListener(onLayout);
                v.getViewTreeObserver().addOnGlobalLayoutListener(onLayout);
                root.postDelayed(walk, 120);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
            }
        });
        root.postDelayed(walk, 120);
    }

    /** Devuelve el área de la mayor pieza con cristal dentro de {@code v} (incluida). */
    private static long walkInto(View v, int depth) {
        if (depth > 48 || v.getVisibility() != View.VISIBLE) return 0;
        long best = 0;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) best = Math.max(best, walkInto(g.getChildAt(i), depth + 1));
        }
        Skin s = SKINS.get(v);
        if (s == null && candidate(v)) {
            apply(v, -1f, false);
            s = SKINS.get(v);
            if (s != null) s.auto = true;
        }
        if (s == null) return best;
        long area = (long) v.getWidth() * v.getHeight();
        boolean sup = best >= area * 0.9f;
        if (s.suppressed != sup) {
            s.suppressed = sup;
            s.invalidateSelf();
            v.invalidate();
        }
        s.syncMiBlur();
        s.outline();
        if (v instanceof TextView) return best;            // solo lleva contorno: no tapa a nadie
        // En la barra de volumen como iPhone, una pieza sin cristal propio (la barra deslizante, que
        // ocupa toda la cápsula pero no es apta) no tapa a la de fuera: la cápsula se quedaba sin
        // cristal («why=hija», visto en el registro de la 3.10.51).
        if ((!s.on || !s.eligible) && VolumeFx.ownWindow(v.getRootView())) return best;
        return sup ? best : Math.max(best, area);
    }

    private static boolean candidate(View v) {
        if (v instanceof TextView || !ours(v)) return false;
        float d = v.getResources().getDisplayMetrics().density;
        int w = v.getWidth(), h = v.getHeight();
        if (Math.min(w, h) < AUTO_MIN_DP * d) return false;
        android.util.DisplayMetrics dm = v.getResources().getDisplayMetrics();
        if (w > dm.widthPixels * 0.92f && h > dm.heightPixels * 0.5f) return false;
        Drawable bg = v.getBackground();
        if (bg == null && !(v instanceof android.widget.ImageView
                && ((android.widget.ImageView) v).getDrawable() instanceof android.graphics.drawable.LayerDrawable)) return false;
        if (bg != null && bg instanceof android.graphics.drawable.ColorDrawable
                && (((android.graphics.drawable.ColorDrawable) bg).getColor() >>> 24) == 0) return false;
        return strictRadius(v) >= AUTO_MIN_RADIUS_DP * d;
    }

    /** Radio de esquina real (contorno o forma del fondo); -1 si no lo hay. */
    private static float strictRadius(View v) {
        try {
            ViewOutlineProvider p = v.getOutlineProvider();
            if (p != null && v.getWidth() > 0) {
                OUTLINE.setEmpty();
                p.getOutline(v, OUTLINE);
                float r = OUTLINE.getRadius();
                if (r > 0) return r;
            }
        } catch (Throwable ignored) {
        }
        Drawable bg = v.getBackground();
        for (int i = 0; i < 3 && bg != null; i++) {
            if (bg instanceof GradientDrawable) {
                try {
                    float r = ((GradientDrawable) bg).getCornerRadius();
                    if (r > 0) return r;
                    float[] rr = ((GradientDrawable) bg).getCornerRadii();
                    if (rr != null && rr.length > 0 && rr[0] > 0) return rr[0];
                } catch (Throwable ignored) {
                }
                return -1;
            }
            if (bg instanceof android.graphics.drawable.LayerDrawable
                    && ((android.graphics.drawable.LayerDrawable) bg).getNumberOfLayers() > 0) {
                bg = ((android.graphics.drawable.LayerDrawable) bg).getDrawable(0);
            } else if (bg instanceof android.graphics.drawable.DrawableWrapper) {
                bg = ((android.graphics.drawable.DrawableWrapper) bg).getDrawable();
            } else {
                return -1;
            }
        }
        return -1;
    }

    // ---------------------------------------------------------------- mod iOS de Kashi y miuix
    /**
     * Estilo de cristal del mod iOS: Kashi solo lo ofrece con Android 16 (glassStylesAvailable =
     * SDK ≥ 36); si no, fuerza el estilo 0 (fichas oscuras clásicas). Aquí se habilita siempre y,
     * si el ajuste está en 0, se usa el 2 (material: desenfoque + mezcla + canto de luz), que es
     * el mismo cristal de HyperOS 4 hecho con el motor de desenfoque de HyperOS 3.
     */
    static final boolean FORCE_IOS_GLASS = true;
    static final int IOS_GLASS_STYLE = 2;

    private static void forceIosGlass(ClassLoader cl) {
        final Class<?> ios = XposedHelpers.findClassIfExists("com.kashi.ios.Ios", cl);
        if (ios == null || !FORCE_IOS_GLASS) return;
        int n = 0;
        for (Method m : ios.getDeclaredMethods()) {
            if (m.getName().equals("glassStylesAvailable") && m.getParameterTypes().length == 0) {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        p.setResult(true);
                    }
                });
                n++;
            } else if (m.getName().equals("readSwitches")) {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            if (XposedHelpers.getStaticIntField(ios, "sBlurStyle") == 0) {
                                XposedHelpers.setStaticIntField(ios, "sBlurStyle", IOS_GLASS_STYLE);
                            }
                            XposedHelpers.setStaticBooleanField(ios, "sGlass", true);
                        } catch (Throwable t) {
                            once("ios style", t);
                        }
                    }
                });
                n++;
            }
        }
        Deopt.all(ios);
        // Por si el mod ya leyó los ajustes antes de engancharnos.
        try {
            if (XposedHelpers.getStaticIntField(ios, "sBlurStyle") == 0) {
                XposedHelpers.setStaticIntField(ios, "sBlurStyle", IOS_GLASS_STYLE);
                XposedHelpers.setStaticBooleanField(ios, "sGlass", true);
            }
        } catch (Throwable ignored) {
        }
        note("HyperSpring CC: estilo cristal del mod iOS forzado (" + n + " hooks)");
    }

    /**
     * Fichas grandes del mod (CCNewTileCardView) pintan su relleno oscuro en onDraw, encima del
     * cristal, salvo cuando blend() es true. Apagadas y con cristal completo, se fuerza true.
     */
    private static void hookTileCards(ClassLoader cl) {
        final Class<?> c = XposedHelpers.findClassIfExists("miui.systemui.controlcenter.ModsCenter.CCNewTileCardView", cl);
        if (c == null) return;
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals("blend") || m.getParameterTypes().length != 0 || m.getReturnType() != boolean.class) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!FULL_GLASS || backdrop == null || shaderBroken) return;
                    try {
                        Object st = XposedHelpers.getObjectField(p.thisObject, "mState");
                        int state = st != null ? XposedHelpers.getIntField(st, "state") : 1;
                        if (state != 2) p.setResult(true);
                    } catch (Throwable t) {
                        once("tilecard", t);
                    }
                }
            });
        }
        Deopt.all(c);
    }

    private static void hookIos(ClassLoader cl) {
        forceIosGlass(cl);
        try {
            ConnRim.hook(cl);
        } catch (Throwable t) {
            once("círculos de conexiones", t);
        }
        try {
            hookTileCards(cl);
        } catch (Throwable t) {
            once("tilecards", t);
        }
        int n = 0;
        Class<?> hm = XposedHelpers.findClassIfExists("miuix.core.util.HyperMaterialUtils", cl);
        if (hm != null) {
            for (Method m : hm.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 2 || pt[0] != View.class) continue;
                final String name = m.getName();
                if (!name.equals("applyViewMaterial") && !name.startsWith("applyElement")) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        if (p.args[1] == null) strongOff((View) p.args[0]);
                        else strong((View) p.args[0]);
                    }
                });
                n++;
            }
            Deopt.all(hm);
        }
        Class<?> bs = XposedHelpers.findClassIfExists("miuix.core.util.HyperBloomStrokeUtils", cl);
        if (bs != null) {
            for (Method m : bs.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 2 || pt[0] != View.class || !m.getName().startsWith("setBloomStroke")) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (p.args[1] != null) strong((View) p.args[0]);
                    }
                });
                n++;
            }
            Deopt.all(bs);
        }
        Class<?> ig = XposedHelpers.findClassIfExists("com.kashi.ios.IosGlass", cl);
        if (ig != null) {
            for (Method m : ig.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 0 || pt[0] != View.class) continue;
                final boolean clear = m.getName().equals("clear");
                if (!clear && !m.getName().equals("apply") && !m.getName().equals("reapply")) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        if (clear) strongOff((View) p.args[0]);
                        else strong((View) p.args[0]);
                    }
                });
                n++;
            }
            Deopt.all(ig);
        }
        Class<?> gv = XposedHelpers.findClassIfExists("com.kashi.ios.IosCircleGlass$GlassView", cl);
        if (gv != null) {
            XposedBridge.hookAllConstructors(gv, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    strong((View) p.thisObject);
                }
            });
            n++;
        }
        // El mod iOS pinta además un filo blanco de 1,2 dp sobre cada botón. Lo dibuja la lista que
        // los contiene (IosDecor.onDrawOver), no el botón, así que queda por encima de todo. Donde
        // el canto ya lo pone nuestro cristal se vería una segunda línea: ahí no se dibuja.
        Class<?> deco = XposedHelpers.findClassIfExists("com.kashi.ios.IosDecor", cl);
        if (deco != null) {
            for (Method m : XposedHelpers.declaredMethods(deco)) {
                Class<?>[] pt = m.getParameterTypes();
                if (!m.getName().equals("drawRim") || pt.length < 2 || pt[1] != View.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (Tune.ccOn && hasOwnRing((View) p.args[1], 4)) p.setResult(null);
                    }
                });
                n++;
            }
            Deopt.all(deco);
        }
        note("HyperSpring CC: mod iOS/miuix (" + n + " hooks)");
    }

    /** ¿Lleva esta pieza de la lista, o alguna vista de dentro, el canto de nuestro cristal? */
    private static boolean hasOwnRing(View v, int depth) {
        if (v == null) return false;
        Skin s = SKINS.get(v);
        if (s != null && s.ownRing()) return true;
        if (depth == 0 || !(v instanceof android.view.ViewGroup)) return false;
        android.view.ViewGroup g = (android.view.ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) if (hasOwnRing(g.getChildAt(i), depth - 1)) return true;
        return false;
    }

    // ---------------------------------------------------------------- captura al abrir
    private static Bitmap backdrop;
    // Color medio (r,g,b) de la captura: el velo de iOS 26 se tiñe con él (ajuste «Tinte del entorno»).
    static volatile float[] backdropAvg = {1f, 1f, 1f};
    /** ¿Es este el fondo compartido? (GlassLook lo usa para no recalcular su color medio). */
    static boolean isBackdrop(Bitmap b) {
        return b != null && b == backdrop;
    }
    private static float backdropScale = 1f;         // px de captura por px de pantalla
    private static Handler worker;
    private static boolean captureBroken, captureInFlight;

    /** Se puede capturar el fondo (Android 14+ y sin fallos): si no, no tiene sentido esperar a la foto. */
    static boolean canCapture() {
        return !captureBroken && Build.VERSION.SDK_INT >= 34;
    }
    /** Ventana con un reintento de captura pendiente (solo hilo principal). */
    private static View retryView;
    private static long lastCapture;
    /** Ventana (vista raíz) para la que se hizo la captura actual. */
    private static java.lang.ref.WeakReference<View> backdropRoot;
    /**
     * Otras ventanas del plugin con piezas de cristal (la barra de volumen): su captura se
     * rehace cada vez que la ventana aparece, porque lo que tiene detrás cambia. Mientras no la
     * hay, esas piezas usan el desenfoque de MIUI en vez de una captura vieja de otra pantalla.
     */
    private static final Map<View, Boolean> WINDOW_WATCHED = new WeakHashMap<>();
    private static final Set<View> WINDOW_STALE = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    /**
     * Ventanas que acaban de aparecer (abrir el centro de control, mostrarse el volumen). Solo
     * su primera captura hace el fundido de entrada: las que se repiten con la ventana a la vista
     * (teclado PIN con fondo animado, notificaciones) también la marcan vieja, y si cada una
     * reiniciara el fundido el cristal parpadearía.
     */
    private static final Set<View> WINDOW_NEW = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());

    /**
     * Desenfoque del fondo: HyperOS 3 lo aplica muy fuerte y oscuro. Se escala el valor que el
     * plugin envía a SystemUI (radio y oscurecido del fondo), no su estado interno, así la
     * apertura y los gestos siguen igual. Lo regula el ajuste «Desenfoque del fondo» (Tune.bgBlur).
     */
    private static void hookBackgroundBlur(ClassLoader cl) {
        Class<?> c = find("miui.systemui.controlcenter.windowview.ControlCenterExpandController", cl);
        if (c == null) return;
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals("notifyBlurRatioChanged") || m.getParameterTypes().length != 1) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    float r = (Float) p.args[0];
                    // ColorOS: el fondo se desenfoca enseguida (cuánto, lo baja PanelChain en la persiana).
                    if (Tune.coloros) r = Math.min(1f, r / 0.5f);
                    if (Tune.bgBlur != 1f) r *= Tune.bgBlur;
                    p.args[0] = r;
                }
            });
        }
        Deopt.all(c);
    }

    private static void hookOpen(ClassLoader cl) {
        hookBackgroundBlur(cl);
        Class<?> c = find("miui.systemui.controlcenter.windowview.ControlCenterWindowViewController", cl);
        if (c == null) return;
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals("setBlurRatio") || m.getParameterTypes().length != 1) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        float old = XposedHelpers.getFloatField(p.thisObject, "blurRatio");
                        float now = (Float) p.args[0];
                        if (old <= 0.001f && now > 0.001f) {
                            View root = (View) XposedHelpers.callMethod(p.thisObject, "getView");
                            // Con el cristal apagado nadie usa la foto, y hacerla (y rehacer todas las
                            // fichas al llegar) caía en plena apertura.
                            if (Tune.ccOn) {
                                if (root != null) {
                                    // La captura que hay es de la vez anterior (otra pantalla detrás):
                                    // se marca vieja y se devuelve ya la mezcla de MIUI que quitó el
                                    // cristal, para que durante la espera no se vea la pieza sin
                                    // desenfoque ninguno.
                                    View win = root.getRootView();
                                    WINDOW_STALE.add(win);
                                    WINDOW_NEW.add(win);
                                    for (Skin s : SKINS.values()) {
                                        if (s.host.getRootView() == win) s.syncMiBlur();
                                    }
                                    openAt = android.os.SystemClock.uptimeMillis();
                                    openWaiting = true;
                                }
                                capture(root);
                            } else if (root != null) reload(root.getContext());
                            if (root != null) root.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    dumpState();
                                }
                            }, 1500);
                        }
                    } catch (Throwable t) {
                        once("open", t);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        float r = XposedHelpers.getFloatField(p.thisObject, "blurRatio");
                        View root = (View) XposedHelpers.callMethod(p.thisObject, "getView");
                        if (root == null) return;
                        if (ccRoot == null || ccRoot.get() != root) {
                            ccRoot = new java.lang.ref.WeakReference<>(root);
                            if (root.willNotDraw()) root.setWillNotDraw(false);
                        }
                        watchRoot(root);
                        if (Math.abs(r - ccRatio) > 0.002f || (r == 0f) != (ccRatio == 0f)) {
                            ccRatio = r;
                            root.invalidate();
                        }
                    } catch (Throwable t) {
                        once("bg ratio", t);
                    }
                }
            });
        }
        Deopt.all(c);
    }

    private static java.lang.ref.WeakReference<View> ccRoot;
    private static float ccRatio;
    private static Bitmap bgSoft;
    private static float bgSoftScale = 1f;
    private static final Paint BG_PAINT = new Paint(Paint.FILTER_BITMAP_FLAG);
    private static Bitmap bgBound;
    private static final android.graphics.Matrix BG_MATRIX = new android.graphics.Matrix();
    private static final int[] BG_LOC = new int[2];

    /**
     * Fondo vibrante: la captura (desenfocada y saturada) encima del desenfoque del sistema y bajo
     * todo el contenido, con la opacidad del progreso de apertura. Da el fondo colorido de
     * HyperOS 4 en vez del gris oscuro de HyperOS 3.
     */
    private static void drawVibrantBackground(View root, Canvas c) {
        Bitmap b = bgSoft;
        if (b == null || ccRatio <= 0.01f || !c.isHardwareAccelerated()) return;
        try {
            // Solo con la captura de esta ventana y ya llegada: la vieja es de otra pantalla.
            View win = root.getRootView();
            View br = backdropRoot != null ? backdropRoot.get() : null;
            if (br != win || WINDOW_STALE.contains(win)) return;
            float fade = glassFade();
            if (fade < 1f) root.postInvalidateOnAnimation();
            if (bgBound != b) {
                BG_PAINT.setShader(GlassShader.linear(b));
                android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
                cm.setSaturation(BG_SAT);
                android.graphics.ColorMatrix lift = new android.graphics.ColorMatrix();
                lift.set(new float[]{BG_GAIN, 0, 0, 0, BG_HAZE, 0, BG_GAIN, 0, 0, BG_HAZE, 0, 0, BG_GAIN, 0, BG_HAZE, 0, 0, 0, 1, 0});
                cm.postConcat(lift);
                BG_PAINT.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
                bgBound = b;
            }
            root.getLocationOnScreen(BG_LOC);
            BG_MATRIX.setScale(1f / bgSoftScale, 1f / bgSoftScale);
            BG_MATRIX.postTranslate(-BG_LOC[0], -BG_LOC[1]);
            BG_PAINT.getShader().setLocalMatrix(BG_MATRIX);
            BG_PAINT.setAlpha(Math.round(255 * BG_ALPHA * Math.min(1f, ccRatio) * fade));
            int save = c.save();
            c.translate(root.getScrollX(), root.getScrollY());
            c.drawRect(0, 0, root.getWidth(), root.getHeight(), BG_PAINT);
            c.restoreToCount(save);
        } catch (Throwable t) {
            once("bg draw", t);
        }
    }

    /** Captura lo que hay debajo del centro de control (sin su ventana), en segundo plano. */
    private static void capture(final View cc) {
        capture(cc, 300);
    }

    /**
     * Igual, con el tiempo mínimo entre capturas. 300 ms es lo normal (unas 3 por segundo); el
     * teclado PIN lo baja si el usuario quiere más fotogramas para un fondo animado.
     */
    private static void capture(final View cc, final long gap) {
        if (captureBroken || cc == null || Build.VERSION.SDK_INT < 34) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (captureInFlight && now - lastCapture > 2000) captureInFlight = false;   // nunca se queda bloqueada
        if (captureInFlight || now - lastCapture < gap) {
            // Demasiado pronto: un único reintento pendiente (se pide en cada dibujo y no deben
            // acumularse), en cuanto se pueda, en vez de quedarse sin captura.
            if (retryView == null) {
                retryView = cc;
                // En el hilo principal, no en la vista: si la vista se quita antes, su cola se
                // congela hasta que vuelva y no habría más reintentos para nadie.
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        View v = retryView;
                        retryView = null;
                        if (v != null && v.isAttachedToWindow()) capture(v, gap);
                    }
                }, Math.max(16, gap - (now - lastCapture)));
            } else {
                retryView = cc;                    // el último que la pidió
            }
            return;
        }
        lastCapture = now;
        captureInFlight = true;
        final View window = cc.getRootView();
        // La barra de volumen como iPhone lleva su propio cristal (lo pidió el usuario): poco
        // desenfoque. Se decide aquí, en el hilo principal.
        final boolean volLook = VolumeFx.ownWindow(window);
        final SurfaceControl own = surfaceOf(cc);
        if (own == null) {                        // sin ventana que excluir saldría ella misma en el fondo
            captureInFlight = false;
            return;
        }
        final int display = cc.getDisplay() != null ? cc.getDisplay().getDisplayId() : 0;
        final android.util.DisplayMetrics dm = cc.getResources().getDisplayMetrics();
        if (worker == null) {
            // Desde la semilla: con todas las CPU (ver com.icehome.up.Threads).
            worker = com.icehome.up.Threads.start("HyperSpring-ccglass", CAPTURE_PRIORITY);
        }
        // Tiempos de cada paso, para el registro de la apertura (ver «captura nueva … ms»):
        // [0] pedida, [1] empieza en el hilo, [2] foto, [3] ajustes, [4] cristal, [5] fondo.
        final long[] tm = new long[6];
        tm[0] = android.os.SystemClock.uptimeMillis();
        worker.post(new Runnable() {
            @Override
            public void run() {
                try {
                    tm[1] = android.os.SystemClock.uptimeMillis();
                    // La foto lo primero: leer ajustes (IPC) antes la retrasaba y salía el propio cristal.
                    final float frame = frameScale();
                    Bitmap shot = screenshot(display, own, frame);
                    tm[2] = android.os.SystemClock.uptimeMillis();
                    NotifGlass.shotTaken();             // la foto ya está: la emergente puede volver a verse
                    if (shot == null) {
                        captureDone();
                        return;
                    }
                    // Los ajustes ya no se leen aquí: la consulta a la app (IPC) tardaba hasta medio
                    // segundo en plena apertura. Se leen al final, con la captura ya entregada.
                    tm[3] = android.os.SystemClock.uptimeMillis();
                    lastShot = shot;
                    lastDensity = dm.density;
                    lastFrame = frame;
                    float pxPerSample = sampleDp() * dm.density;
                    float blurDp = volLook ? VolumeFx.GLASS_BLUR_DP : Tune.ccBlur;
                    lastVolLook = volLook;
                    // Primero en la GPU (como HyperLight); si no puede, la CPU de siempre.
                    final GlassShader.Shrunk sh = GlassShader.shrinkBlurFast(shot, 1f / frame, pxPerSample, blurDp * dm.density);
                    if (sh == null) {
                        captureDone();
                        return;
                    }
                    final Bitmap small = sh.bmp;
                    final boolean viaGpu = sh.gpu;
                    final float scale = 1f / pxPerSample;
                    // Se mira aquí, en el hilo de la captura, no en el principal: el teclado PIN
                    // descarta una foto negra (fondo dibujado dentro de SystemUI) y usa la suya.
                    // (con la GPU ya viene calculado al leer la imagen; con la CPU, aquí)
                    final boolean isDark = sh.dark;
                    final float[] avgCol = sh.avg;       // se publica junto a backdrop, en el mismo Runnable
                    tm[4] = android.os.SystemClock.uptimeMillis();
                    float bgPx = BG_SAMPLE_DP * dm.density;
                    GlassShader.Shrunk softS = VIBRANT_BACKGROUND
                            ? GlassShader.shrinkBlurFast(shot, 1f / frame, bgPx, BG_BLUR_DP * dm.density) : null;
                    final Bitmap soft = softS != null ? softS.bmp : null;
                    final float softScale = 1f / bgPx;
                    tm[5] = android.os.SystemClock.uptimeMillis();
                    // Al hilo principal como mensaje asíncrono y delante de la cola: durante la
                    // apertura está lleno de trabajo de la animación y la captura esperaba detrás
                    // hasta 250 ms. Asíncrono = no lo frena la barrera de Choreographer.
                    android.os.Message msg = android.os.Message.obtain(MAIN, new Runnable() {
                        @Override
                        public void run() {
                            if (backdrop == null) {
                                note("HyperSpring CC: captura de fondo OK " + small.getWidth() + "x" + small.getHeight());
                            }
                            // El cristal entra con un fundido corto cuando llega la primera captura de
                            // esta aparición (sirve al volumen y al centro de control): mientras tanto
                            // se ve el desenfoque de MIUI y no la foto vieja de otra pantalla.
                            View prevRoot = backdropRoot != null ? backdropRoot.get() : null;
                            // Solo al aparecer la ventana: si cada cambio de ventana reiniciara el fundido,
                            // dos ventanas turnándose la captura harían latir el cristal.
                            if (WINDOW_NEW.remove(window)) {
                                glassAt = android.os.SystemClock.uptimeMillis();
                            }
                            // Aviso si la captura va y viene entre dos ventanas (más de 6 veces en 2 s).
                            if (prevRoot != null && prevRoot != window) {
                                long nowS = android.os.SystemClock.uptimeMillis();
                                if (nowS - swapSince > 2000) {
                                    swapSince = nowS;
                                    swaps = 0;
                                }
                                if (++swaps == 6) {
                                    note("HyperSpring CC: la captura alterna entre ventanas: "
                                            + prevRoot.getClass().getSimpleName() + " y " + window.getClass().getSimpleName()
                                            + (prevRoot == ccWindow() || window == ccWindow() ? " (una es el centro de control)" : ""));
                                }
                            }
                            if (openWaiting && window == ccWindow()) {
                                long end = android.os.SystemClock.uptimeMillis();
                                // Reparto: espera hasta pedirla, cola del hilo, foto, ajustes (IPC),
                                // cristal (copia de la GPU + desenfoque), fondo de color y vuelta al hilo principal.
                                note("HyperSpring CC: captura nueva " + (end - openAt) + " ms tras abrir"
                                        + " (pedir " + (tm[0] - openAt) + ", cola " + (tm[1] - tm[0])
                                        + ", foto " + (tm[2] - tm[1]) + ", ajustes " + (tm[3] - tm[2])
                                        + ", cristal " + (tm[4] - tm[3]) + ", fondo " + (tm[5] - tm[4])
                                        + ", principal " + (end - tm[5]) + ")" + (viaGpu ? " gpu" : " cpu"));
                                openWaiting = false;
                            }
                            backdrop = small;
                            if (avgCol != null) backdropAvg = avgCol;
                            backdropScale = scale;
                            backdropRoot = new java.lang.ref.WeakReference<>(window);
                            backdropAt = android.os.SystemClock.uptimeMillis();
                            backdropDark = isDark;
                            WINDOW_STALE.remove(window);
                            captureFails = 0;
                            captureInFlight = false;
                            bgSoft = soft;
                            bgSoftScale = softScale;
                            if (Tune.ccOn) for (Skin s : SKINS.values()) s.backdropChanged();
                            View root = ccRoot != null ? ccRoot.get() : null;
                            if (root != null) root.invalidate();
                            NotifGlass.backdropChanged();
                            PinGlass.backdropChanged();     // las teclas del PIN también se repintan
                        }
                    });
                    msg.setAsynchronous(true);
                    MAIN.sendMessageAtFrontOfQueue(msg);
                    // Ajustes al día para el desenfoque, pero como mucho cada 2 s: con el PIN de
                    // cristal a la vista hay hasta 30 capturas por segundo, y cada lectura es una
                    // consulta a la app (IPC). Los cambios de ajustes ya llegan aparte (reload).
                    // Valen para la captura siguiente.
                    long tl = android.os.SystemClock.uptimeMillis();
                    if (tl - lastTuneLoad > 2000) {
                        lastTuneLoad = tl;
                        Tune.load(cc.getContext());
                    }
                } catch (Throwable t) {
                    once("capture", t);
                    if (++captureFails >= CAPTURE_FAILS_MAX) {
                        captureBroken = true;
                        note("HyperSpring CC: captura desactivada tras " + CAPTURE_FAILS_MAX + " fallos seguidos");
                    }
                    captureDone();
                }
            }
        });
    }

    // ------------------------------------------------------------------ para NotifGlass

    /**
     * La captura del fondo, si es la de la ventana de {@code host}; si no, null. No pide ninguna:
     * en HyperOS la captura no deja fuera la ventana de las notificaciones, así que solo se captura
     * cuando NotifGlass lo pide ({@link #captureFor}), con la emergente escondida.
     */
    static Bitmap backdropFor(View host) {
        if (captureBroken) return null;
        View root = host.getRootView();
        View br = backdropRoot != null ? backdropRoot.get() : null;
        return root != null && br == root ? backdrop : null;
    }

    /** Pide una captura nueva de lo que hay detrás de la ventana de {@code host}. */
    static void captureFor(View host) {
        View root = host.getRootView();
        if (root == null || captureBroken) return;
        WINDOW_STALE.add(root);
        capture(root);
    }

    /** Pide una captura nueva con un tiempo mínimo propio entre capturas (teclado PIN con fondo animado). */
    static void captureFor(View host, long gap) {
        View root = host.getRootView();
        if (root == null || captureBroken) return;
        WINDOW_STALE.add(root);
        capture(root, Math.max(16L, gap));
    }

    /**
     * Cuándo llegó la captura nueva de esta aparición (para el fundido). Hasta entonces se ve el
     * desenfoque de MIUI (instantáneo) y no la captura vieja, que sería de otra pantalla.
     */
    private static long glassAt;
    /** Cambios de ventana de la captura en los últimos 2 s (para el aviso de arriba). */
    private static long swapSince;
    private static int swaps;
    /**
     * Prioridad del hilo de las capturas. Con la normal (0) perdía la CPU frente a todo lo que se
     * mueve al abrir el centro de control: en un Redmi 14C cargado esperaba hasta 1 s sin hacer
     * nada (medido el 15/12). Su trabajo es corto, así que puede ir con la de dibujar (-4).
     */
    private static final int CAPTURE_PRIORITY = android.os.Process.THREAD_PRIORITY_DISPLAY;
    /** Hilo principal, para entregar las capturas. */
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // 120 ms: con 220 el cristal tardaba en verse del todo más que la propia espera de la foto
    // y se notaba el retraso (15/12). Más corto ya sería un salto.
    private static final float GLASS_FADE_MS = 120f;

    /** Cuándo se abrió el centro de control y si seguimos esperando su captura (solo para el registro). */
    private static long openAt;
    private static boolean openWaiting;

    /** Avance del fundido de entrada del cristal (0 a 1, suavizado: lento al principio y al final). */
    private static float glassFade() {
        float f = clamp01((android.os.SystemClock.uptimeMillis() - glassAt) / GLASS_FADE_MS);
        return f * f * (3f - 2f * f);
    }

    /** Uptime de la última captura buena y si salió negra. Para el teclado PIN. */
    private static volatile long backdropAt;
    private static volatile boolean backdropDark;

    /**
     * La captura del centro de control para el teclado PIN (misma foto, mismo desenfoque y misma
     * escala que los botones). Solo vale si es de la ventana de {@code host} (el bouncer es la
     * ventana de las notificaciones de SystemUI, y la captura la deja fuera), si se hizo después
     * de {@code since} (la de antes puede ser de otra pantalla: la misma ventana la usan las
     * notificaciones) y si no salió negra. No pide ninguna: eso lo hace PinGlass.
     */
    static Bitmap pinBackdrop(View host, long since) {
        Bitmap b = backdropFor(host);
        return b != null && backdropAt >= since && !backdropDark ? b : null;
    }

    /** ¿Hay una captura buena y reciente de esta ventana, pero negra? Entonces el PIN usa su fondo de bloqueo. */
    static boolean pinDark(View host, long since) {
        return backdropFor(host) != null && backdropAt >= since && backdropDark;
    }

    /** px de la captura por px de pantalla. */
    static float backdropScaleNow() {
        return backdropScale;
    }

    /** La ventana de {@code host} se ha vuelto a mostrar: la próxima vez, captura nueva. */
    static void markStale(View host) {
        View root = host.getRootView();
        if (root != null) {
            WINDOW_STALE.add(root);
            WINDOW_NEW.add(root);
        }
    }

    /** Fin de una captura que no llegó a usarse (en el hilo principal). */
    private static void captureDone() {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                captureInFlight = false;
            }
        });
    }

    /** La última captura fue la de la barra de volumen como iPhone (su desenfoque es otro). */
    private static volatile boolean lastVolLook;

    /** Raíz de la ventana del centro de control (o null si aún no se ha abierto). */
    private static View ccWindow() {
        View r = ccRoot != null ? ccRoot.get() : null;
        return r != null ? r.getRootView() : null;
    }

    /**
     * ¿Vale la captura actual para las piezas de esta ventana? Todas las ventanas (también la
     * del centro de control, que además pide la suya al abrirse en hookOpen) piden la suya al
     * aparecer y, hasta tenerla, no usan la de otra pantalla.
     */
    private static boolean backdropFits(View host) {
        View root = host.getRootView();
        if (root == null) return false;
        // El centro de control cerrado no pide capturas: sus piezas pueden seguir dibujándose sin
        // verse, y cada captura suya le quitaba la foto a la barra de volumen, que pedía otra, y así
        // en bucle: el cristal del volumen «latía» entre el desenfoque de HyperOS y el nuestro (16/12).
        if (root == ccWindow() && ccRatio <= 0.001f) return false;
        watchWindow(root);
        View br = backdropRoot != null ? backdropRoot.get() : null;
        if (br == root && !WINDOW_STALE.contains(root)) return true;
        capture(root);
        return false;
    }

    /** Marca la ventana como pendiente de captura cada vez que se vuelve a mostrar. */
    private static void watchWindow(final View root) {
        if (WINDOW_WATCHED.containsKey(root)) return;
        WINDOW_WATCHED.put(root, Boolean.TRUE);
        WINDOW_STALE.add(root);
        WINDOW_NEW.add(root);
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                WINDOW_STALE.add(v);
                WINDOW_NEW.add(v);
                for (Skin s : SKINS.values()) if (s.host.getRootView() == v) s.syncMiBlur();
                if (Tune.ccOn) capture(v);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                WINDOW_STALE.add(v);
            }
        });
    }

    /** Ajuste por comando: settings put global <clave> <valor>. Si no existe, el valor por defecto. */
    static float setting(android.content.Context c, String key, float def) {
        try {
            String v = android.provider.Settings.Global.getString(c.getContentResolver(), key);
            if (v != null) return Math.max(0f, Float.parseFloat(v.trim()));
        } catch (Throwable ignored) {
        }
        return def;
    }

    /** Solo los ajustes («settings put global» no avisa), pasada la apertura para no frenarla. */
    /** Última lectura de ajustes desde el hilo de captura (ver capture). */
    private static volatile long lastTuneLoad;

    private static void reload(final android.content.Context ctx) {
        if (worker == null) {
            worker = com.icehome.up.Threads.start("HyperSpring-ccglass", CAPTURE_PRIORITY);
        }
        worker.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Tune.load(ctx);
                } catch (Throwable t) {
                    once("reload", t);
                }
            }
        }, 1500);
    }

    private static Bitmap lastShot;
    private static float lastDensity = 3f, lastFrame = 0.25f;

    /** Ajustes cambiados desde la app: se releen y se aplican al momento (sin reiniciar). */
    public static void retune(final android.content.Context ctx) {
        if (worker == null) {
            // Desde la semilla: con todas las CPU (ver com.icehome.up.Threads).
            worker = com.icehome.up.Threads.start("HyperSpring-ccglass", CAPTURE_PRIORITY);
        }
        worker.post(new Runnable() {
            @Override
            public void run() {
                Bitmap small0 = null;
                float[] avg0 = null;
                try {
                    Tune.load(ctx);
                    Bitmap shot = lastShot;
                    if (shot != null) {
                        GlassShader.Shrunk r = GlassShader.shrinkBlurFast(shot, 1f / lastFrame, sampleDp() * lastDensity,
                                (lastVolLook ? VolumeFx.GLASS_BLUR_DP : Tune.ccBlur) * lastDensity);
                        small0 = r == null ? null : r.bmp;
                        avg0 = r == null ? null : r.avg;
                    }
                } catch (Throwable t) {
                    once("retune", t);           // la captura anterior pudo liberarse: se usa la que hay
                }
                final Bitmap small = small0;
                final float[] avgR = avg0;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        if (small != null) {
                            backdrop = small;
                            if (avgR != null) backdropAvg = avgR;
                            backdropScale = 1f / (sampleDp() * lastDensity);
                        }
                        for (Skin s : SKINS.values()) {
                            s.miCleared = s.miCleared && Tune.ccOn;
                            s.backdropChanged();
                            s.syncMiBlur();
                        }
                        View root = ccRoot != null ? ccRoot.get() : null;
                        if (root != null) root.invalidate();
                    }
                });
            }
        });
    }

    static SurfaceControl surfaceOf(View v) {
        try {
            Object vri = View.class.getMethod("getViewRootImpl").invoke(v);
            if (vri == null) return null;
            return (SurfaceControl) vri.getClass().getMethod("getSurfaceControl").invoke(vri);
        } catch (Throwable t) {
            return null;
        }
    }

    /** IWindowManager.captureDisplay con la ventana del centro de control excluida (Android 14+). */
    // Capas que Xiaomi deja fuera de la foto por nombre (la misma lista que usa HyperLight).
    private static final String[] SHADE_LAYERS = {"NotificationShade#", "StatusBar#", "StatusBar1#",
            "NavigationBar0#", "DynamicIslandWindow#", "VolumePanelDialogController#", "ShellDropTarget#",
            "MiuiShellDropTarget#", "NotificationModalWindowManager#", "SecondaryHomeHandle0#"};

    static Bitmap screenshot(int display, SurfaceControl exclude, float frameScale) throws Exception {
        Object wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null);
        Method cap = null;
        for (Method m : wm.getClass().getMethods()) {
            if (m.getName().equals("captureDisplay") && m.getParameterTypes().length == 3) cap = m;
        }
        if (cap == null) throw new NoSuchMethodException("captureDisplay");
        // La clase de los argumentos la dice captureDisplay: ScreenCapture$CaptureArgs y, en
        // Android 17, ScreenCaptureInternal$CaptureArgs. Así vale aunque existan las dos.
        Class<?> argsClass = cap.getParameterTypes()[1];
        Class<?> sc = argsClass.getDeclaringClass();
        Class<?> builderClass = Class.forName(argsClass.getName() + "$Builder");
        Object builder = builderClass.getDeclaredConstructor().newInstance();
        builderClass.getMethod("setFrameScale", float.class).invoke(builder, frameScale);
        if (exclude != null) {
            builderClass.getMethod("setExcludeLayers", SurfaceControl[].class)
                    .invoke(builder, (Object) new SurfaceControl[]{exclude});
        }
        // Extra de Xiaomi (como HyperLight): quita capas por nombre para que el panel de
        // notificaciones y las barras nunca entren en el fondo del cristal. Sin él, se salta.
        try {
            builderClass.getMethod("setExcludeOrIncludeLayerNames", String[].class)
                    .invoke(builder, (Object) SHADE_LAYERS);
        } catch (NoSuchMethodException ignored) { }
        try {
            builderClass.getMethod("setCaptureMode", int.class).invoke(builder, 1);
        } catch (NoSuchMethodException ignored) { }
        Object args = builderClass.getMethod("build").invoke(builder);
        Object listener = sc.getMethod("createSyncCaptureListener").invoke(null);
        cap.invoke(wm, display, args, listener);
        Object buffer = listener.getClass().getMethod("getBuffer").invoke(listener);
        if (buffer == null) return null;
        return (Bitmap) buffer.getClass().getMethod("asBitmap").invoke(buffer);
    }

    // ---------------------------------------------------------------- respaldo sin hook del framework
    private static void installFallback(ClassLoader cl) {
        final Class<?> tile = find("miui.systemui.controlcenter.qs.tileview.QSTileItemIconView", cl);
        if (tile != null) {
            hookAll(tile, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        View icon = (View) XposedHelpers.getObjectField(p.thisObject, "icon");
                        if (icon != null) apply(icon, clamp01(tileProgress(p)), false);
                    } catch (Throwable t) {
                        once("tile", t);
                    }
                }
            }, "setIconProgress", "updateIconInternal", "updateIcon", "updateResources", "setCornerRadius");
            Deopt.all(tile);
        }
        final Class<?> card = find("miui.systemui.controlcenter.qs.tileview.QSCardItemView", cl);
        if (card != null) {
            hookAll(card, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object st = XposedHelpers.getObjectField(p.thisObject, "state");
                        boolean on = st != null && XposedHelpers.getIntField(st, "state") == 2;
                        apply((View) p.thisObject, on ? 1f : 0f, true);
                        Skin sk = SKINS.get((View) p.thisObject);
                        if (sk != null) sk.pinned = true;
                    } catch (Throwable t) {
                        once("card", t);
                    }
                }
            }, "updateBlurBlendBackground", "setBackgroundProgress", "onFinishInflate", "onBindViewHolder", "updateState");
            Deopt.all(card);
        }
        final Class<?> slider = find("miui.systemui.controlcenter.panel.main.recyclerview.ToggleSliderViewHolder", cl);
        if (slider != null) {
            hookAll(slider, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object b = sliderViews(p.thisObject);
                        View host = sliderView(b, p.thisObject, "progressBg", "progress_bg");
                        View fill = sliderView(b, p.thisObject, "progress", "progress");
                        exclude(fill);                                                  // relleno: blanco sólido
                        exclude(sliderView(b, p.thisObject, "icon", "icon"));           // icono del slider
                        if (host != null) {
                            CLIPPED.add(host);                                          // antes de medir su radio
                            BARS.add(host);                                             // y de ponerle el canto
                            apply(host, 0f, false);
                            bendFill(fill, host);
                        } else {
                            // Para el siguiente informe: qué campos tiene el slider en esta versión.
                            once("slider", new NoSuchFieldError("fondo del slider; campos: " + fieldNames(p.thisObject)
                                    + (b != p.thisObject ? " / " + fieldNames(b) : "")));
                        }
                    } catch (Throwable t) {
                        once("slider", t);
                    }
                }
            }, "updateBlendBlur", "updateSize", "setDisableState", "onConfigurationChanged", "setOutlineRadius", "setProgressRadius");
            Deopt.all(slider);
        }
        final Class<?> holder = find("miui.systemui.controlcenter.panel.main.recyclerview.MainPanelItemViewHolder", cl);
        if (holder != null) {
            hookAll(holder, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        View item = (View) XposedHelpers.getObjectField(p.thisObject, "itemView");
                        if (item != null) apply(item, 0f, false);
                    } catch (Throwable t) {
                        once("panel", t);
                    }
                }
            }, "updateBlendBlur");
            Deopt.all(holder);
        }
        note("HyperSpring CC: clases de serie enganchadas");
    }

    // ------------------------------------------------- nombres que cambian entre versiones de HyperOS
    private static final Map<Object, Float> TILE_PROGRESS = Collections.synchronizedMap(new WeakHashMap<Object, Float>());

    /**
     * Cuánto está encendido un botón (0..1). En HyperOS 3 es el campo iconProgress; en HyperOS 2
     * (Android 15) no existe, y se usa el valor que recibe setIconProgress (el último conocido).
     */
    private static float tileProgress(XC_MethodHook.MethodHookParam p) {
        Object tv = p.thisObject;
        if (p.method != null && "setIconProgress".equals(p.method.getName())
                && p.args != null && p.args.length > 0 && p.args[0] instanceof Float) {
            float v = (Float) p.args[0];
            TILE_PROGRESS.put(tv, v);
            return v;
        }
        try {
            return XposedHelpers.getFloatField(tv, "iconProgress");
        } catch (Throwable ignored) {
        }
        Float last = TILE_PROGRESS.get(tv);
        return last != null ? last : 0f;
    }

    /** Campo que puede no existir en otra versión: null en vez de excepción. */
    private static Object fieldOrNull(Object o, String name) {
        try {
            return o == null ? null : XposedHelpers.getObjectField(o, name);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Lo que guarda las vistas del slider: el campo binding (HyperOS 3), otro campo *Binding, o el propio holder. */
    private static Object sliderViews(Object holder) {
        Object b = fieldOrNull(holder, "binding");
        if (b != null) return b;
        for (Class<?> c = holder.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            java.lang.reflect.Field[] fs;
            try {
                fs = c.getDeclaredFields();
            } catch (Throwable t) {
                continue;                      // algún campo nombra una clase que no existe
            }
            for (java.lang.reflect.Field f : fs) {
                if (!f.getType().getSimpleName().endsWith("Binding")) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(holder);
                    if (v != null) return v;
                } catch (Throwable ignored) {
                }
            }
        }
        return holder;
    }

    /** Una vista del slider: por su campo, o buscándola por id dentro del itemView del holder. */
    private static View sliderView(Object src, Object holder, String field, String idName) {
        Object v = fieldOrNull(src, field);
        if (v instanceof View) return (View) v;
        Object item = fieldOrNull(holder, "itemView");
        if (!(item instanceof View)) return null;
        View iv = (View) item;
        int id = iv.getResources().getIdentifier(idName, "id", iv.getContext().getPackageName());
        return id != 0 ? iv.findViewById(id) : null;
    }

    /** Nombres y tipos de los campos de un objeto (para el registro cuando algo no se encuentra). */
    private static String fieldNames(Object o) {
        if (o == null) return "-";
        StringBuilder sb = new StringBuilder(o.getClass().getSimpleName()).append('{');
        try {
            for (java.lang.reflect.Field f : o.getClass().getDeclaredFields()) {
                sb.append(f.getName()).append(':').append(f.getType().getSimpleName()).append(' ');
            }
        } catch (Throwable t) {
            sb.append('?');
        }
        return sb.append('}').toString();
    }

    // ---------------------------------------------------------------- aplicar
    private static final Set<View> EXCLUDED = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());

    /** Rellenos de slider con lente, y la pieza de cada uno (débil: no retiene las vistas). */
    private static final java.util.WeakHashMap<View, java.lang.ref.WeakReference<View>> BENT = new java.util.WeakHashMap<>();
    /** Lo último que se le puso a cada relleno (tamaño, sitio, lente), para no rehacerlo igual. */
    private static final java.util.WeakHashMap<View, String> BENT_KEY = new java.util.WeakHashMap<>();

    /**
     * Como HyperLight: el relleno del slider también pasa por la lente, así que su borde se curva
     * mucho al llegar a los lados de la pieza (lo que se ve en el volumen). Solo se dobla el
     * relleno; el fondo ya lo dobla el cristal. Se rehace cuando el relleno cambia de tamaño o de
     * sitio (al subir o bajar el nivel).
     */
    static void bendFill(View fill, View host) {
        if (fill == null || host == null || Build.VERSION.SDK_INT < 33) return;
        if (!BENT.containsKey(fill)) {
            fill.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    java.lang.ref.WeakReference<View> h = BENT.get(v);
                    if (h != null && h.get() != null) bend(v, h.get());
                }
            });
        }
        BENT.put(fill, new java.lang.ref.WeakReference<>(host));
        bend(fill, host);
    }

    private static void bend(View fill, View host) {
        try {
            float w = host.getWidth(), h = host.getHeight();
            if (w <= 0f || h <= 0f || fill.getWidth() <= 0) return;
            float dp = host.getResources().getDisplayMetrics().density;
            // El volumen de HyperLight no reduce la lente por tamaño: hasta la mitad del lado corto.
            boolean vol = VolumeFx.ownWindow(host.getRootView());
            float rh = Math.min((vol ? VolumeFx.GLASS_REFR_H : Tune.refrH) * dp, Math.min(w, h) / 2f),
                    amt = (vol ? VolumeFx.GLASS_REFR : Tune.refr) * dp;
            // Sin las escalas de los padres (getLocationInWindow las incluye): si el panel se estaba
            // animando, el recorte quedaba corrido y las esquinas desaparecían hasta otro cambio.
            int ox = Math.round(layoutPos(fill, true) - layoutPos(host, true));
            int oy = Math.round(layoutPos(fill, false) - layoutPos(host, false));
            float radius = Math.max(radiusOf(host), clipRadius(host));
            String key = w + "," + h + "," + fill.getWidth() + "," + fill.getHeight() + "," + ox + "," + oy + "," + rh + "," + amt + "," + radius + "," + Tune.depth;
            if (key.equals(BENT_KEY.get(fill))) return;
            BENT_KEY.put(fill, key);
            if (rh <= 0f || amt <= 0f) {
                fill.setRenderEffect(null);
                return;
            }
            RuntimeShader s = new RuntimeShader(GlassShader.FILL_LENS);
            s.setFloatUniform("size", w, h);
            s.setFloatUniform("offset", ox, oy);
            s.setFloatUniform("fillSize", fill.getWidth(), fill.getHeight());
            s.setFloatUniform("radius", Math.min(radius, Math.min(w, h) / 2f));
            s.setFloatUniform("refrH", rh);
            s.setFloatUniform("refrAmt", amt);
            s.setFloatUniform("depth", Tune.depth);
            fill.setRenderEffect(android.graphics.RenderEffect.createRuntimeShaderEffect(s, "content"));
        } catch (Throwable t) {
            once("lente del relleno", t);
        }
    }

    /** Posición en la ventana solo con colocación y desplazamientos, sin escalas. */
    private static float layoutPos(View v, boolean x) {
        float s = 0f;
        for (View c = v; c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) {
            s += x ? c.getX() : c.getY();
            if (c != v) s -= x ? c.getScrollX() : c.getScrollY();
        }
        return s;
    }

    /** Piezas que no deben ser cristal (relleno de los sliders): se quita y se restaura MIUI. */
    static void exclude(View v) {
        if (v == null || !EXCLUDED.add(v)) return;
        Skin s = SKINS.get(v);
        if (s != null) {
            if (s.miCleared && s.lastBlend != null) miRestore(v, s.lastBlend);
            s.miCleared = false;
            s.strong = false;
            s.setOn(false);
            v.invalidate();
        }
    }

    private static void apply(View v, float active, boolean animate) {
        if (EXCLUDED.contains(v)) return;
        if (hasNative()) {
            nativeGlass(v, active);
            return;
        }
        Skin s = SKINS.get(v);
        if (s == null) {
            s = new Skin(v);
            SKINS.put(v, s);
            // El relleno blanco de las barras es hermano del fondo y va por delante: con el canto en
            // el overlay del fondo quedaba tapado. En el del padre (mismo tamaño) va por encima.
            (BARS.contains(v) && v.getParent() instanceof View ? (View) v.getParent() : v).getOverlay().add(s);
            if (FULL_GLASS && v.willNotDraw()) v.setWillNotDraw(false);   // para que se llame drawBackground
            final Skin fs = s;
            v.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View view, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    fs.layout();
                }
            });
            s.active = Math.max(0f, active);
            animate = false;
        }
        s.setOn(true);
        s.layout();
        s.invalidateSelf();
        if (active >= 0f) s.setActive(active, animate);
    }

    // ---------------------------------------------------------------- motor nativo
    private static void resolveNative() {
        if (nativeResolved) return;
        nativeResolved = true;
        try {
            setMaterial = View.class.getMethod("setMiViewMaterialType", int.class);
            setGlass = View.class.getMethod("setMiGlass", float[].class);
        } catch (Throwable t) {
            setMaterial = null;
            setGlass = null;
        }
    }

    private static boolean hasNative() {
        return USE_NATIVE && setMaterial != null && setGlass != null;
    }

    private static void nativeGlass(View v, float a) {
        float[] p = new float[42];                // 37 del material + 5 de luz al pulsar (0)
        for (int i = 0; i < 37; i++) p[i] = DEFAULT_GLASS[i] + (ACTIVATED_GLASS[i] - DEFAULT_GLASS[i]) * a;
        try {
            setMaterial.invoke(v, 1);             // MaterialMode.Bionics
            setGlass.invoke(v, (Object) p);
        } catch (Throwable t) {
            once("native", t);
            setMaterial = null;                   // pasa al motor propio
        }
    }

    // ---------------------------------------------------------------- contorno (cristal apagado)
    /**
     * Borde de luz de HyperOS 3 (bloom stroke): lo pinta el motor gráfico junto con la propia vista,
     * así sigue sus escalas y fundidos sin dibujar nada aquí ni capturar el fondo. Es el canto que
     * le falta al centro de control ColorOS de ModsCenter, que espera el cristal de HyperOS 4.
     * Valores de BloomStrokeToken.Glass_Stroke_Middle_Dark: grosor (dp), grados, color, ancho de la
     * curva (dp) y dos focos de luz (posición y color); los índices 5, 13 y 20 son opacidades.
     */
    private static final float[] STROKE = {0.8f, 180f, 1f, 1f, 1f, 0.06f, 2f,
            0.5f, 0.5f, -0.5f, 1f, 1f, 1f, 0.5f, 0.5f, 0.8f, -0.5f, 1f, 1f, 1f, 0.25f};
    private static Method setStroke;
    private static final String[] MATERIALS = {null, "Extra_Thin", "Thin", "Regular", "Thick", "Extra_Thick"};
    private static final Map<String, ArrayList<Point>> MATERIAL = new java.util.HashMap<>();

    /** Mezcla (color y modo) del material elegido, de los de HyperOS que trae el plugin (miuix); null = la de serie. */
    private static ArrayList<Point> material() {
        int i = Tune.material;
        if (i == 0) return null;
        String name = "Colored_" + MATERIALS[i] + "_Dark";       // también en modo claro: el texto del panel es blanco
        if (MATERIAL.containsKey(name)) return MATERIAL.get(name);
        ArrayList<Point> out = null;
        try {
            ClassLoader cl;
            synchronized (PLUGIN) {
                cl = PLUGIN.iterator().next();
            }
            Object t = XposedHelpers.findField(XposedHelpers.findClass("miuix.theme.token.ColorBlendToken", cl), name).get(null);
            int[] c = (int[]) XposedHelpers.getObjectField(t, "colors"), m = (int[]) XposedHelpers.getObjectField(t, "blendModes");
            ArrayList<Point> l = new ArrayList<>();
            for (int k = 0; k < c.length; k++) l.add(new Point(c[k], m[k]));
            out = l;
        } catch (Throwable e) {
            once("material " + name, e);                  // versión sin ese material: la de serie
        }
        MATERIAL.put(name, out);
        return out;
    }
    private static boolean strokeResolved;

    private static Method stroke() {
        if (strokeResolved) return setStroke;
        strokeResolved = true;
        try {
            // Por debajo de 4, HyperOS acepta la llamada pero no pinta nada.
            Object v = Class.forName("android.os.SystemProperties").getMethod("getInt", String.class, int.class)
                    .invoke(null, "persist.sys.advanced_visual_release", 0);
            if ((Integer) v >= 4) setStroke = View.class.getMethod("setMiBloomStroke", float[].class);
        } catch (Throwable ignored) {
        }
        note("HyperSpring CC: contorno " + (setStroke != null ? "de HyperOS" : "propio"));
        return setStroke;
    }

    // ---------------------------------------------------------------- dibujo propio
    static final class Skin extends Drawable {
        final View host;
        final float dp;
        float active, radius = -1;
        /**
         * Último radio de esquina real que tuvo la pieza (contorno o forma del fondo). Las piezas
         * del volumen cambian de forma al ampliarse y, durante algunos fotogramas, su contorno
         * queda vacío o es un trazado sin radio: el cristal pasaba entonces a esquinas de 22 dp o
         * dejaba de dibujarse («nada de cuadrados») y las esquinas desaparecían de golpe (#59).
         * Mientras no haya un radio nuevo, se sigue usando este.
         */
        private float realRadius = -1;
        private boolean on = true, eligible;
        boolean strong;               // marcada por el material del mod (no la apaga el framework)
        boolean auto;                 // encontrada recorriendo la ventana (fondo propio redondeado)
        boolean suppressed;           // una vista hija del mismo tamaño ya lleva el cristal
        boolean pinned;               // encendido fijado por su clase (botón/tarjeta), no por la mezcla
        float blendActive;            // encendido según la mezcla de MIUI
        boolean solidContent;         // encendido con fondo sólido propio (blanco/azul limpio)
        ArrayList<?> lastBlend;       // última mezcla que le puso el sistema (para restaurarla)
        int underCalls;
        String why = "sin-dibujar";
        boolean miCleared;

        /** Quita o restaura la mezcla de MIUI según si se ve nuestro cristal completo. */
        void syncMiBlur() {
            if (!FULL_GLASS || !CLEAR_MIUI_BLEND) return;
            boolean want = Tune.ccOn && backdrop != null && on && eligible && !suppressed
                    && (!host.isAttachedToWindow() || backdropFits(host))
                    // La mezcla de MIUI se quita solo al acabar el fundido: durante él nuestro cristal
                    // entra encima de ella y no hay ningún instante transparente.
                    && (!host.isAttachedToWindow() || glassFade() >= 1f)
                    && (currentActive() < 0.5f || solidContent)
                    && Build.VERSION.SDK_INT >= 33 && !shaderBroken;
            if (want && !miCleared) {
                miClear(host, strong || auto);
                miCleared = true;
                host.invalidate();
            } else if (!want && miCleared) {
                if (lastBlend != null) miRestore(host, lastBlend);
                miCleared = false;
                host.invalidate();
            }
        }
        private int kind = CARD;
        private int w, h;
        private boolean edged;        // vale para el contorno (más piezas que para el cristal: el lápiz, los puntos)
        private float stroked;        // intensidad del contorno que lleva puesta (0 = sin contorno)

        /** Pone o quita el contorno si hace falta (solo hace algo cuando cambia). */
        void outline() {
            // El anillo que la vista ya tuviera antes de llevar nuestro cristal (los que lleguen
            // después los para el hook de setMiBloomStroke).
            if (Tune.ccOn && ownRing()) clearSystemStroke();
            else sysStrokeCleared = false;
            float want = Tune.ccOn || !on || !edged || suppressed || inside() ? 0f : Tune.outline;
            if (want == stroked) return;
            stroked = want;
            invalidateSelf();
            Method m = stroke();
            if (m == null) return;
            float[] p = new float[STROKE.length];             // todo ceros = sin borde
            if (want > 0f) {
                System.arraycopy(STROKE, 0, p, 0, p.length);
                p[0] = p[0] * dp + 0.5f;
                p[6] = p[6] * dp + 0.5f;
                for (int i : new int[]{5, 13, 20}) p[i] = Math.min(1f, p[i] * want);
            }
            vivid();
            try {
                m.invoke(host, (Object) p);
                host.invalidate();
            } catch (Throwable t) {
                setStroke = null;                             // pasa al trazo propio
                once("contorno", t);
            }
        }

        private boolean sysStrokeCleared;   // el contorno del sistema ya se ha quitado bajo el cristal

        /** El canto lo pone nuestro cristal: el de esta vista o el de la hija que la tapa entera. */
        boolean ownRing() {
            return suppressed || (on && eligible);
        }

        /** Pone a ceros el contorno del sistema (una vez por pieza, hasta que se apague el cristal). */
        private void clearSystemStroke() {
            if (sysStrokeCleared) return;
            Method m = stroke();
            if (m == null) return;                            // ROM sin setMiBloomStroke: nada que hacer
            sysStrokeCleared = true;
            try {
                m.invoke(host, (Object) new float[STROKE.length]);
                host.invalidate();
            } catch (Throwable t) {
                once("contorno", t);
            }
        }

        /** El material elegido si lleva contorno; si no, la mezcla del sistema. */
        void vivid() {
            // Con un relleno (SRC_OVER) apreciable lleva su color de encendida: no se toca.
            if (setStroke != null && lastBlend != null && blendActive < 0.2f) {
                ArrayList<?> mat = stroked > 0f ? material() : null;
                miClear(host, false);                      // HyperOS suma las mezclas: sin vaciar, el doble de viva
                miRestore(host, mat != null ? mat : lastBlend);
            }
        }

        /** Dentro de otra ficha (carátula, círculo de un botón): el borde lo lleva la de fuera. */
        private boolean inside() {
            for (Object o = host.getParent(); o instanceof View; o = ((View) o).getParent()) {
                Skin s = SKINS.get((View) o);
                if (s != null && s.on && s.eligible && !s.suppressed) return true;
            }
            return false;
        }

        private ValueAnimator anim;
        private float animTarget = -1;
        private final Path shape = new Path();
        private final Path rimPath = new Path();
        private final RectF rf = new RectF();
        private final Paint veil = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lens = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Object shader;                     // RuntimeShader (API 33+)
        private Bitmap boundBackdrop, underBackdrop;
        private Object under;                      // RuntimeShader del cristal bajo el contenido
        /**
         * Hay que volver a darle los valores a {@link #under}. Se reutiliza el mismo sombreador: crear otro
         * obliga a leer y preparar su código (unos 10 ms por pieza, en el hilo principal), y al abrir el
         * panel cambian de tamaño todas a la vez. Era casi un tercio del trabajo de la apertura.
         */
        private boolean underStale = true;
        private boolean underVol;                  // hecho con el cristal propio del volumen
        private boolean lensVol;                   // lo mismo para la lente de la pasada de luz
        private final Paint underPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean underDrawn;
        private float thick;
        private float band;
        private final int[] loc = new int[2];
        private final int[] last = {Integer.MIN_VALUE, 0};
        private float lastSx = -1, lastSy = -1;
        private final float[] sc = new float[2];
        private long placedAt = -1;
        private boolean tracking;

        /**
         * Rellena {@code loc} y {@code sc} (posición y escala en pantalla). drawUnder y draw del
         * mismo fotograma comparten la cuenta (mismo getDrawingTime): antes se hacía tres veces
         * por pieza y fotograma, y con 20-30 piezas pesaba en el hilo principal.
         */
        private void place(boolean fresh) {
            long t = host.getDrawingTime();
            if (!fresh && t == placedAt) return;
            placedAt = t;
            host.getLocationOnScreen(loc);
            chainScale(host, sc);
        }

        // Respuesta al dedo: cuánto aprieta (muelle) y dónde (sigue al dedo un pelín por detrás).
        private float press, pressV, fx, fy, fxTo, fyTo;
        private boolean pressing, stepping;
        private long stepAt;

        boolean contains(float x, float y, float margin) {
            return x >= loc[0] - margin && y >= loc[1] - margin
                    && x <= loc[0] + w * sc[0] + margin && y <= loc[1] + h * sc[1] + margin;
        }

        /** El dedo está en este punto de la pantalla. */
        void finger(float x, float y, boolean down) {
            place(true);
            if (sc[0] <= 0f || sc[1] <= 0f) return;
            // Fuera de la pieza (con algo de margen) se apaga; si el dedo vuelve, se enciende otra vez.
            pressing = contains(x, y, TOUCH_MARGIN_DP * dp);
            fxTo = Math.max(0f, Math.min(w, (x - loc[0]) / sc[0]));
            fyTo = Math.max(0f, Math.min(h, (y - loc[1]) / sc[1]));
            if (down && press < 0.05f) {                     // al empezar nace bajo el dedo, no viaja hasta él
                fx = fxTo;
                fy = fyTo;
            }
            startSteps();
        }

        void release() {
            pressing = false;
            startSteps();
        }

        private void startSteps() {
            if (stepping) return;
            stepping = true;
            stepAt = 0;
            android.view.Choreographer.getInstance().postFrameCallback(step);
        }

        private final android.view.Choreographer.FrameCallback step = new android.view.Choreographer.FrameCallback() {
            @Override
            public void doFrame(long now) {
                stepping = false;
                float dt = stepAt == 0 ? 1f / 90f : Math.min(0.034f, (now - stepAt) / 1e9f);
                stepAt = now;
                float to = pressing ? 1f : 0f;
                // Aprieta rápido y con un pelín de rebote; al soltar vuelve más despacio y sin rebote.
                float om = (float) (2 * Math.PI) / (pressing ? TOUCH_IN_S : TOUCH_OUT_S), z = pressing ? 0.8f : 1f;
                for (int i = 0; i < 4; i++) {
                    pressV += (om * om * (to - press) - 2f * z * om * pressV) * dt / 4f;
                    press += pressV * dt / 4f;
                }
                float k = 1f - (float) Math.exp(-dt / 0.035f);
                fx += (fxTo - fx) * k;
                fy += (fyTo - fy) * k;
                boolean still = Math.abs(to - press) < 0.004f && Math.abs(pressV) < 0.05f
                        && Math.abs(fxTo - fx) + Math.abs(fyTo - fy) < 0.5f;
                if (still || !host.isAttachedToWindow()) {
                    press = host.isAttachedToWindow() ? to : 0f;
                    pressV = 0f;
                } else {
                    stepping = true;
                    android.view.Choreographer.getInstance().postFrameCallback(this);
                }
                invalidateSelf();
                if (underDrawn) host.invalidate();
            }
        };

        /** Pasa el dedo al sombreador: en la pasada de abajo hunde la lente; en la de encima, da luz. */
        private void setFinger(RuntimeShader rs, boolean below) {
            float p = Math.max(0f, press) * Tune.touch;
            rs.setFloatUniform("fingerLight", below ? 0f : p);
            rs.setFloatUniform("fingerSink", below ? p * TOUCH_SINK : 0f);
            rs.setFloatUniform("finger", fx, fy);
            // En un botón redondo, con el alcance entero se encendería todo el aro a la vez.
            rs.setFloatUniform("reach", Math.min(TOUCH_REACH_DP * dp, Math.min(w, h) * TOUCH_REACH_MAX));
        }

        Skin(View host) {
            this.host = host;
            this.dp = host.getResources().getDisplayMetrics().density;
            veil.setColor(0xFFFFFFFF);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(RIM_DP * dp);
        }

        void setOn(boolean v) {
            if (on == v) return;
            on = v;
            invalidateSelf();
            outline();
        }

        void backdropChanged() {
            underStale = true;            // ajustes releídos: el sombreador necesita los valores nuevos
            w = -1;
            layout();
            invalidateSelf();
            host.invalidate();
            if (stroked > 0f) vivid();    // por si ha cambiado el material
            outline();                    // antes de syncMiBlur: devuelve la mezcla del sistema, que él puede quitar
            syncMiBlur();
            if (!tracking) track();
        }

        /** Si la pieza se mueve (apertura, desplazamiento, pulsación) cambia lo que tiene detrás. */
        private void track() {
            tracking = true;
            final ViewTreeObserver.OnPreDrawListener pre = new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    // Apagado no se dibuja nada; al encender, la captura rehace todas las fichas.
                    if (!Tune.ccOn) return true;
                    // El mod de Kashi cambia el radio de esquina de sus piezas sin volver a
                    // colocarlas: primero las coloca y luego les pone el radio nuevo (en las
                    // conexiones ampliadas, en cada fotograma de la animación). Si solo se mira al
                    // colocarlas, el cristal se queda con el radio de un fotograma antes (el del
                    // círculo que crecía) y sale un «círculo» dentro de la baldosa. Aquí se vuelve a
                    // mirar antes de cada fotograma; layout() no hace nada si no ha cambiado.
                    if (host.isAttachedToWindow() && radius >= 0 && currentRadius() != radius) layout();
                    if (backdrop == null || !on || !eligible || !host.isAttachedToWindow()) return true;
                    place(true);
                    if (loc[0] != last[0] || loc[1] != last[1] || sc[0] != lastSx || sc[1] != lastSy) {
                        invalidateSelf();
                        if (underDrawn) host.invalidate();
                        // Se apunta ya: si la pieza no llega a dibujarse (centro de control cerrado,
                        // ventana oculta), «last» no cambiaba y se pedía otro fotograma sin parar
                        // (la interfaz del sistema trabajando a 90 fps con todo cerrado).
                        last[0] = loc[0];
                        last[1] = loc[1];
                        lastSx = sc[0];
                        lastSy = sc[1];
                    }
                    return true;
                }
            };
            host.getViewTreeObserver().addOnPreDrawListener(pre);
            // Al volver a una ventana nueva el observador cambia: se vuelve a registrar.
            host.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    v.getViewTreeObserver().removeOnPreDrawListener(pre);
                    v.getViewTreeObserver().addOnPreDrawListener(pre);
                    w = -1;
                    layout();
                    invalidateSelf();
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    // Aún es el de la ventana: si no, las fichas recicladas se quedaban en él.
                    v.getViewTreeObserver().removeOnPreDrawListener(pre);
                }
            });
        }

        /** Radio de esquina para dibujar: el real si lo hay; si no, el último real (#59). */
        private float currentRadius() {
            float cr = clipRadius(host);
            if (cr > 0f) return realRadius = cr;
            float sr = strictRadius(host);
            if (sr > 0f) {
                realRadius = sr;
                return radiusOf(host);
            }
            if (realRadius > 0f) return Math.min(realRadius, Math.min(host.getWidth(), host.getHeight()) / 2f);
            return radiusOf(host);
        }

        void layout() {
            int nw = host.getWidth(), nh = host.getHeight();
            float nr = currentRadius();
            if (nw == w && nh == h && nr == radius) return;
            w = nw;
            h = nh;
            radius = nr;
            setBounds(0, 0, w, h);
            android.util.DisplayMetrics dm = host.getResources().getDisplayMetrics();
            edged = w > 0 && h > 0 && Math.min(w, h) >= EDGE_MIN_DP * dp
                    && !(w > dm.widthPixels * 0.92f && h > dm.heightPixels * 0.5f)
                    && ours(host)
                    && (strong || Math.max(strictRadius(host), realRadius) >= AUTO_MIN_RADIUS_DP * dp);   // nada de cuadrados
            eligible = edged && Math.min(w, h) >= MIN_DP * dp && !(host instanceof TextView);
            outline();
            if (!edged) return;
            report(host, w, h);
            if (host.isAttachedToWindow()) watchRoot(host.getRootView());
            float r = Math.min(radius, Math.min(w, h) / 2f);
            kind = r >= Math.min(w, h) / 2f - 1f ? BUTTON : CARD;
            rf.set(0, 0, w, h);
            shape.reset();
            shape.addRoundRect(rf, r, r, Path.Direction.CW);
            float in = RIM_DP * dp / 2f;
            rf.set(in, in, w - in, h - in);
            rimPath.reset();
            rimPath.addRoundRect(rf, Math.max(0, r - in), Math.max(0, r - in), Path.Direction.CW);
            sheen.setShader(new LinearGradient(0, 0, 0, h * 0.55f, 0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            rim.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{argb(RIM_TOP), argb(RIM_SIDE), argb(RIM_SIDE), argb(RIM_BOTTOM)},
                    new float[]{0f, 0.38f, 0.62f, 1f}, Shader.TileMode.CLAMP));
            band = Math.min(BAND_DP * dp, Math.min(w, h) * BAND_MAX_FRACTION);
            thick = Math.min(Tune.edge * dp, Math.min(w, h) * THICK_MAX_FRACTION);
            underStale = true;
            buildLens(r);
            invalidateSelf();
            // Ha cambiado de tamaño: puede que ahora tape (o deje de tapar) a su madre o a una
            // hija. Se vuelve a recorrer la ventana para decidir cuál de las dos lleva el cristal;
            // si no, en las animaciones de ampliar se veían las dos a la vez.
            View root = host.getRootView();
            Runnable walk = WALKS.get(root);
            if (walk != null) {
                root.removeCallbacks(walk);
                root.postDelayed(walk, 120);
            }
        }

        private void buildLens(float r) {
            if (Build.VERSION.SDK_INT >= 33 && !shaderBroken) {
                try {
                    RuntimeShader rs = shader instanceof RuntimeShader ? (RuntimeShader) shader : GlassShader.create();
                    rs.setFloatUniform("size", w, h);
                    rs.setFloatUniform("radius", r);
                    rs.setFloatUniform("band", band);
                    rs.setFloatUniform("disp", 0f);
                    // La raya toma el color de justo fuera del borde: así "mueve" los colores por el canto.
                    rs.setFloatUniform("stretch", 1f);
                    rs.setFloatUniform("overshoot", Tune.edgeOver * dp);
                    // En iOS 26 la lente dobla mucho: separar colores daría a la línea un color que no está detrás.
                    rs.setFloatUniform("dispersion", Tune.rimSym > 0f ? 0f : DISPERSION);
                    rs.setFloatUniform("fill", 0f);
                    rs.setFloatUniform("bandAlpha", BAND_ALPHA);
                    rs.setFloatUniform("tone", TONE);
                    rs.setFloatUniform("mag", 0f);
                    rs.setFloatUniform("rimw", Tune.rim * dp * GlassLook.rimScale(Math.min(w, h), dp));
                    rs.setFloatUniform("glow", GLOW_DP * dp);
                    // Sin canto (estilo limpio, como HyperLight) tampoco la línea oscura de debajo.
                    rs.setFloatUniform("innerDark", Tune.edge > 0f ? INNER_DARK : 0f);
                    rs.setFloatUniform("sat", SATURATION);
                    rs.setFloatUniform("rimGain", Tune.rimGain);
                    rs.setFloatUniform("light", LENS_LIGHT);
                    rs.setFloatUniform("fresnel", Tune.fresnel);
                    rs.setFloatUniform("rimSym", Tune.rimSym);   // canto igual arriba y abajo (iOS 26)
                    rs.setFloatUniform("hairline", Tune.hairline);
                    rs.setFloatUniform("shade", Tune.shade);
                    lensVol = VolumeFx.ownWindow(host.getRootView());
                    lensRefraction(rs, lensVol);
                    shader = rs;
                    lens.setShader(rs);
                    lens.setStyle(Paint.Style.FILL);
                    return;
                } catch (Throwable t) {
                    shaderBroken = true;
                    once("agsl", t);
                }
            }
            shader = null;
            lens.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{0x40FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x22FFFFFF},
                    new float[]{0f, 0.4f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            lens.setStyle(Paint.Style.STROKE);
            lens.setStrokeWidth(band * 0.5f);
        }

        /**
         * Lente de la pasada de luz: solo en iOS 26, para que la línea del canto tome el color de lo ya
         * refractado. El shader se reutiliza, así que sin ella hay que escribir los ceros.
         */
        private void lensRefraction(RuntimeShader rs, boolean vol) {
            boolean refracted = Tune.rimSym > 0f;
            GlassLook.setRefraction(rs, w, h, dp,
                    !refracted ? 0f : vol ? VolumeFx.GLASS_REFR_H : Tune.refrH,
                    !refracted ? 0f : vol ? VolumeFx.GLASS_REFR : Tune.refr,
                    Tune.bevel, Tune.depth);
        }

        void setActive(float target, boolean animate) {
            if (anim != null && anim.isRunning() && animTarget == target) return;
            if ((target >= 0.5f) != (active >= 0.5f)) host.post(new Runnable() {
                @Override
                public void run() {
                    syncMiBlur();
                }
            });
            if (anim != null) anim.cancel();
            animTarget = target;
            if (!animate || !host.isAttachedToWindow() || Math.abs(target - active) < 0.001f) {
                if (active != target) {
                    active = target;
                    invalidateSelf();
                }
                return;
            }
            anim = ValueAnimator.ofFloat(active, target);
            anim.setDuration(ACTIVE_ANIM_MS);
            anim.setInterpolator(new PathInterpolator(0.25f, 0.1f, 0.25f, 1f));
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    active = (Float) va.getAnimatedValue();
                    invalidateSelf();
                }
            });
            anim.start();
        }

        /** Enlaza la captura y la posición de la pieza sobre ella. */
        private boolean bindBackdrop(RuntimeShader rs) {
            Bitmap b = backdrop;
            if (b == null) {
                rs.setFloatUniform("hasWall", 0f);
                return false;
            }
            if (boundBackdrop != b) {
                rs.setInputShader("wall", GlassShader.linear(b));
                boundBackdrop = b;
            }
            place(false);
            last[0] = loc[0];
            last[1] = loc[1];
            lastSx = sc[0];
            lastSy = sc[1];
            rs.setFloatUniform("origin", loc[0] * backdropScale, loc[1] * backdropScale);
            rs.setFloatUniform("scale", sc[0] * backdropScale, sc[1] * backdropScale);
            rs.setFloatUniform("hasWall", 1f);
            return true;
        }

        private float currentActive() {
            float a = Math.max(active, blendActive);
            return strong || auto ? Math.max(a, solid(host)) : a;
        }

        /** Cristal bajo el contenido: lo de detrás procesado como HyperOS 4, con canto grueso. */
        void drawUnder(Canvas c) {
            underDrawn = false;
            underCalls++;
            Bitmap b = backdrop;
            if (!FULL_GLASS || !Tune.ccOn || !on || suppressed || !eligible || b == null || w <= 0 || h <= 0 || shaderBroken
                    || Build.VERSION.SDK_INT < 33 || !c.isHardwareAccelerated()) {
                why = !on ? "off" : suppressed ? "hija" : !eligible ? "no-apta" : b == null ? "sin-captura"
                        : shaderBroken ? "shader-roto" : !c.isHardwareAccelerated() ? "sin-gpu" : "?";
                return;
            }
            if (!backdropFits(host)) {
                why = "esperando-captura";
                syncMiBlur();
                return;
            }
            float scaleB = backdropScale;
            float act = currentActive();
            if (act >= 0.5f) {
                why = "encendida";
                return;                                      // encendida: se ve su color, no lo de detrás
            }
            why = "ok";
            try {
                RuntimeShader u;
                boolean vol = VolumeFx.ownWindow(host.getRootView());
                float sat = vol ? VolumeFx.GLASS_SAT : kind == BUTTON ? Tune.satButton : Tune.sat;
                if (!(under instanceof RuntimeShader) || underStale || underVol != vol) {
                    underVol = vol;
                    u = under instanceof RuntimeShader ? (RuntimeShader) under : GlassShader.create();
                    float r = Math.min(radius, Math.min(w, h) / 2f);
                    u.setFloatUniform("size", w, h);
                    u.setFloatUniform("radius", r);
                    u.setFloatUniform("band", thick);
                    u.setFloatUniform("disp", THICK_DISP_DP * dp);
                    u.setFloatUniform("dispersion", THICK_DISPERSION);
                    u.setFloatUniform("tone", kind == BUTTON ? buttonTone() : Tune.tone);
                    u.setFloatUniform("sat", sat);
                    u.setFloatUniform("darker", BIO_DARKER);
                    u.setFloatUniform("whiteMix", Tune.white);
                    u.setFloatUniform("edgeLift", BIO_EDGE_LIFT);
                    u.setFloatUniform("stretch", EDGE_STRETCH);
                    u.setFloatUniform("overshoot", Tune.edgeOver * dp);
                    u.setFloatUniform("edgeSat", Tune.edgeSat);
                    u.setFloatUniform("mag", vol ? VolumeFx.GLASS_MAG : Tune.magnify);
                    // Refracción del borde (lente de Kyant0/AndroidLiquidGlass), hasta la mitad del
                    // lado corto: los tiles altos doblan mucho, como en HyperLight. Los botones
                    // pequeños ya los frena lensScale.
                    GlassLook.setRefraction(u, w, h, dp, vol ? VolumeFx.GLASS_REFR_H : Tune.refrH,
                            vol ? VolumeFx.GLASS_REFR : Tune.refr, Tune.bevel, Tune.depth);
                    u.setFloatUniform("chroma", vol ? VolumeFx.GLASS_CHROMA : Tune.chroma);
                    u.setFloatUniform("rimGain", 0f);          // el canto de luz va encima (overlay)
                    u.setFloatUniform("rimSym", Tune.rimSym);
                    u.setFloatUniform("light", 0f);
                    under = u;
                    underStale = false;
                    underBackdrop = null;
                } else {
                    u = (RuntimeShader) under;
                }
                // Tinte del entorno: en cada dibujo, porque la captura (y su color medio) cambia.
                float[] av = backdropAvg;
                u.setFloatUniform("envTint", Tune.envTint);
                u.setFloatUniform("envCol", av[0], av[1], av[2]);
                // La captura con el color ya hecho en la CPU (ver GlassShader.baked). Hasta que esté,
                // la de siempre y el shader lo calcula: se ve igual, solo cuesta más.
                final View hv = host;
                Bitmap bk = GlassShader.baked(b, sat,
                        kind == BUTTON ? buttonTone() : Tune.tone, BIO_DARKER, Tune.white, Tune.envTint, av, new Runnable() {
                            @Override
                            public void run() {
                                hv.postInvalidate();
                            }
                        });
                Bitmap use = bk != null ? bk : b;
                if (underBackdrop != use) {
                    u.setInputShader("wall", GlassShader.linear(use));
                    u.setFloatUniform("baked", bk != null ? 1f : 0f);
                    underBackdrop = use;
                }
                place(false);
                last[0] = loc[0];
                last[1] = loc[1];
                lastSx = sc[0];
                lastSy = sc[1];
                u.setFloatUniform("origin", loc[0] * scaleB, loc[1] * scaleB);
                u.setFloatUniform("scale", sc[0] * scaleB, sc[1] * scaleB);
                u.setFloatUniform("pxs", (sc[0] + sc[1]) * 0.5f);
                u.setFloatUniform("hasWall", 1f);
                u.setFloatUniform("fill", 1f);
                u.setFloatUniform("bandAlpha", 1f);
                u.setFloatUniform("active", act);
                setFinger(u, true);
                underPaint.setShader(u);
                // Fundido de entrada siempre (no solo en el volumen): acabado, se quita la mezcla de MIUI.
                float fadeIn = glassFade();
                if (fadeIn < 1f) host.postInvalidateOnAnimation();
                else if (!miCleared) syncMiBlur();
                underPaint.setAlpha(Math.round(255 * clamp01(1f - act * 2f) * fadeIn));
                int save = c.save();
                c.translate(host.getScrollX(), host.getScrollY());
                c.drawRect(0, 0, w, h, underPaint);
                c.restoreToCount(save);
                underDrawn = true;
                shaderFails = 0;
                if (!tracking) track();
            } catch (Throwable t) {
                shaderFailed("under", t);
            }
        }

        @Override
        public void draw(Canvas c) {
            if (!Tune.ccOn && stroked > 0f && setStroke == null) {   // sin el borde de HyperOS: trazo propio
                rim.setAlpha(Math.round(255 * Math.min(1f, 0.5f * stroked)));
                c.drawPath(rimPath, rim);
            }
            if (!Tune.ccOn || !on || suppressed || !eligible || w <= 0 || h <= 0) return;
            float act = currentActive();
            float off = 1f - act;
            // Sin clipPath: en GPU recorta sin antialias y deja el borde dentado. Las formas se
            // dibujan con su propio antialias y el shader ya enmascara con la distancia al borde.
            // Con el cristal completo debajo, encima solo van la luz y el canto (sin velo ni refracción).
            if (underDrawn) off *= 0.35f;
            int va = underDrawn && kind == BUTTON ? 0
                    : Math.round((strong ? VEIL_STRONG : kind == BUTTON ? VEIL_BUTTON : VEIL_CARD) * off);
            if (va > 0) {
                veil.setAlpha(va);
                c.drawPath(shape, veil);
            }
            sheen.setAlpha(underDrawn ? Math.round((kind == BUTTON ? GLOSS_BUTTON : Tune.gloss) * (1f - act) + SHEEN_ON * act)
                    : Math.round(SHEEN_OFF * off + SHEEN_ON * act));
            c.drawPath(shape, sheen);
            boolean lensDrawn = false;
            if (shader != null && !shaderBroken) {
                try {
                    RuntimeShader rs = (RuntimeShader) shader;
                    if (c.isHardwareAccelerated() && backdropFits(host)) {
                        if (bindBackdrop(rs)) rs.setFloatUniform("pxs", (sc[0] + sc[1]) * 0.5f);
                    } else rs.setFloatUniform("hasWall", 0f);
                    rs.setFloatUniform("active", act);
                    // La ventana del volumen pasa a ser «de la barra» después de medirse la pieza.
                    boolean vol = VolumeFx.ownWindow(host.getRootView());
                    if (vol != lensVol) {
                        lensVol = vol;
                        lensRefraction(rs, vol);
                    }
                    setFinger(rs, false);
                    // Sobre un relleno sólido (pieza encendida) no se ve lo de detrás: solo el canto.
                    rs.setFloatUniform("bandAlpha", underDrawn || act >= 0.5f ? 0f : BAND_ALPHA * off);
                    lens.setShader(rs);
                    // Solo el anillo del borde: más adentro esta pasada no pinta nada (fill = 0).
                    GlassShader.drawRing(c, w, h, Math.min(radius, Math.min(w, h) / 2f),
                            Math.max(band, Math.max(Tune.rim * dp * 6.5f, GLOW_DP * dp * 6f)), lens);
                    lensDrawn = true;
                } catch (Throwable t) {
                    shaderFailed("draw", t);
                }
            } else {
                float in = band * 0.25f;
                rf.set(in, in, w - in, h - in);
                float r = Math.max(0, Math.min(radius, Math.min(w, h) / 2f) - in);
                c.drawRoundRect(rf, r, r, lens);
            }
            // Con el shader el canto de luz ya va dentro; el trazo blanco solo sin AGSL.
            if (!lensDrawn) {
                rim.setAlpha(Math.round(255 * (0.85f + 0.15f * active)));
                c.drawPath(rimPath, rim);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** 1 si la pieza (o su primer hijo) tiene un fondo de color casi opaco: está encendida. */
    static float solid(View v) {
        float a = alphaOf(v.getBackground());
        if (a < 0.8f && v instanceof android.view.ViewGroup && ((android.view.ViewGroup) v).getChildCount() > 0) {
            View ch = ((android.view.ViewGroup) v).getChildAt(0);
            if (ch.getWidth() >= v.getWidth() * 0.9f && ch.getHeight() >= v.getHeight() * 0.9f) {
                a = Math.max(a, alphaOf(ch.getBackground()));
            }
        }
        return a >= 0.8f ? 1f : 0f;
    }

    /** Color de fondo "encendido": casi opaco y claro o saturado (no el gris oscuro clásico). */
    private static boolean litColor(int c) {
        float r = ((c >> 16) & 255) / 255f, g = ((c >> 8) & 255) / 255f, b = (c & 255) / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        float lum = 0.299f * r + 0.587f * g + 0.114f * b;
        return lum > 0.45f || (max - min) > 0.35f;
    }

    private static float alphaOf(Drawable d) {
        if (d == null || !d.isVisible()) return 0f;
        int c = 0;
        if (d instanceof android.graphics.drawable.ColorDrawable) {
            c = ((android.graphics.drawable.ColorDrawable) d).getColor();
        } else if (d instanceof GradientDrawable) {
            android.content.res.ColorStateList cs = ((GradientDrawable) d).getColor();
            if (cs != null) c = cs.getDefaultColor();
        } else {
            return 0f;
        }
        if (!litColor(c)) return 0f;
        return ((c >>> 24) / 255f) * (d.getAlpha() / 255f);
    }

    // ---------------------------------------------------------------- utilidades
    private static final Outline OUTLINE = new Outline();

    /** Fondos de los sliders de brillo y volumen (débil). */
    private static final Set<View> BARS = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());

    /** Barras (sliders y volumen): su forma no la ponen ellas, sino la vista que las recorta (débil). */
    private static final Set<View> CLIPPED = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());

    /** La forma de esta pieza la pone un padre que la recorta (columna del volumen como iPhone). */
    static void clippedByParent(View v) {
        CLIPPED.add(v);
    }

    /**
     * Radio con el que un padre del mismo tamaño recorta esta pieza, o 0. El mod iOS deja las barras
     * de brillo y volumen en forma de cápsula recortando el padre, y el fondo conserva su radio de
     * serie: con ese radio el canto y el hilo caían fuera del recorte y se cortaban en las curvas.
     */
    private static float clipRadius(View v) {
        if (!CLIPPED.contains(v) || v.getWidth() <= 0) return 0f;
        int w = v.getWidth(), h = v.getHeight();
        float best = 0f;
        try {
            View c = v;
            for (int i = 0; i < 4 && c.getParent() instanceof View; i++) {
                c = (View) c.getParent();
                if (Math.abs(c.getWidth() - w) > 2 || Math.abs(c.getHeight() - h) > 2) break;
                ViewOutlineProvider p = c.getOutlineProvider();
                if (!c.getClipToOutline() || p == null) continue;
                // La barra de volumen se estrecha recortándose: con el radio de cada fotograma se
                // reharía el cristal sin parar. Entera es una cápsula, y ese es su radio.
                if (VolumeFx.isPill(c)) return Math.min(w, h) / 2f;
                OUTLINE.setEmpty();
                p.getOutline(c, OUTLINE);
                best = Math.max(best, OUTLINE.getRadius());
            }
        } catch (Throwable ignored) {
        }
        return Math.min(best, Math.min(w, h) / 2f);
    }

    static float radiusOf(View v) {
        int w = v.getWidth(), h = v.getHeight();
        float half = Math.min(w, h) / 2f;
        try {
            ViewOutlineProvider p = v.getOutlineProvider();
            if (p != null && w > 0) {
                OUTLINE.setEmpty();
                p.getOutline(v, OUTLINE);
                float r = OUTLINE.getRadius();
                if (r > 0) return Math.min(r, half);
            }
        } catch (Throwable ignored) {
        }
        Drawable bg = v.getBackground();
        if (bg instanceof GradientDrawable) {
            try {
                float r = ((GradientDrawable) bg).getCornerRadius();
                if (r > 0) return Math.min(r, half);
            } catch (Throwable ignored) {
            }
        }
        float d = v.getResources().getDisplayMetrics().density;
        if (w > 0 && Math.abs(w - h) < 2 && w < 90 * d) return half;
        return Math.min(22 * d, half);
    }

    /** Escala acumulada de la vista y sus padres, escrita en {@code out} (sin crear objetos). */
    private static void chainScale(View v, float[] out) {
        float sx = 1f, sy = 1f;
        for (View c = v; c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) {
            sx *= c.getScaleX();
            sy *= c.getScaleY();
        }
        out[0] = sx;
        out[1] = sy;
    }

    private static int hookAll(Class<?> c, XC_MethodHook h, String... names) {
        int n = 0;
        for (String name : names) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name)) continue;
                try {
                    XposedBridge.hookMethod(m, h);
                    n++;
                } catch (Throwable t) {
                    once("hook " + name, t);
                }
            }
        }
        return n;
    }

    private static Class<?> find(String name, ClassLoader cl) {
        try {
            return XposedHelpers.findClass(name, cl);
        } catch (Throwable t) {
            note("HyperSpring CC: no existe " + name);
            return null;
        }
    }

    private static int argb(int a) {
        return (a << 24) | 0xFFFFFF;
    }

    private static float clamp01(float f) {
        return f < 0 ? 0 : f > 1 ? 1 : f;
    }

    /**
     * Estado del cristal en una ventana (para el registro de la barra de volumen como iPhone):
     * cada pieza con cristal de esa ventana, su tamaño y por qué se dibuja o no («why»).
     * Solo lee: no cambia nada.
     */
    static String describe(View root) {
        if (root == null) return "sin ventana";
        StringBuilder sb = new StringBuilder();
        sb.append("ajuste=").append(Tune.ccOn ? "sí" : "no")
                .append(" captura=").append(backdrop != null ? backdrop.getWidth() + "x" + backdrop.getHeight() : "no")
                .append(captureBroken ? " (rota)" : "").append(shaderBroken ? " sombreador roto" : "");
        int n = 0;
        for (Map.Entry<View, Skin> e : SKINS.entrySet()) {
            View v = e.getKey();
            Skin s = e.getValue();
            if (!v.isAttachedToWindow() || v.getRootView() != root || v.getWidth() == 0) continue;
            if (++n > 6) break;
            sb.append(" | ").append(v.getClass().getSimpleName()).append(' ')
                    .append(v.getWidth()).append('x').append(v.getHeight())
                    .append(" why=").append(s.why)
                    .append(" mezcla=").append(Math.round(s.currentActive() * 100)).append('%')
                    .append(s.miCleared ? " sinGrisMIUI" : " conGrisMIUI")
                    .append(" dibujos=").append(s.underCalls)
                    .append(s.strong ? " fuerte" : "").append(s.auto ? " auto" : "")
                    .append(s.suppressed ? " tapada" : "");
        }
        if (n == 0) sb.append(" | ninguna pieza con cristal en esta ventana");
        return sb.toString();
    }

    private static int dumps;

    /** Estado de cada pieza (LSPosed → Registros), las 3 primeras aperturas tras arrancar. */
    private static void dumpState() {
        if (dumps >= 3) return;
        dumps++;
        StringBuilder sb = new StringBuilder("HyperSpring CC: estado #" + dumps + " captura="
                + (backdrop != null ? backdrop.getWidth() + "x" + backdrop.getHeight() : "no")
                + " capturaRota=" + captureBroken + " shaderRoto=" + shaderBroken + " piezas=" + SKINS.size());
        XposedBridge.log(sb.toString());
        int n = 0;
        for (Map.Entry<View, Skin> e : SKINS.entrySet()) {
            View v = e.getKey();
            Skin s = e.getValue();
            if (v == null || !v.isAttachedToWindow() || v.getWidth() == 0) continue;
            if (++n > 45) break;
            Drawable bg = v.getBackground();
            String img = "";
            if (v instanceof android.widget.ImageView) {
                Drawable d = ((android.widget.ImageView) v).getDrawable();
                img = " img=" + (d == null ? "-" : d.getClass().getSimpleName()
                        + (d instanceof android.graphics.drawable.LayerDrawable
                        ? "[" + ((android.graphics.drawable.LayerDrawable) d).getDrawable(0).getClass().getSimpleName() + "]" : ""));
            }
            View par = v.getParent() instanceof View ? (View) v.getParent() : null;
            XposedBridge.log("HyperSpring CC:  " + v.getClass().getSimpleName() + "<" + (par != null ? par.getClass().getSimpleName() : "-")
                    + " " + v.getWidth() + "x" + v.getHeight()
                    + (s.strong ? " mod" : "") + (s.auto ? " auto" : "") + " act=" + String.format(java.util.Locale.ROOT, "%.2f", s.currentActive())
                    + " cristal=" + s.why + " llamadas=" + s.underCalls + " mezclaQuitada=" + s.miCleared
                    + " fondo=" + (bg == null ? "-" : bg.getClass().getSimpleName()) + img
                    + " hijos=" + (v instanceof android.view.ViewGroup ? ((android.view.ViewGroup) v).getChildCount() : 0));
        }
    }

    private static int reported;

    /** Registro de las primeras piezas encontradas (para diagnosticar en LSPosed → Registros). */
    private static void report(View v, int w, int h) {
        if (reported >= 40) return;
        String key = v.getClass().getName() + "@" + (v.getParent() != null ? v.getParent().getClass().getName() : "-");
        if (!LOGGED.add("piece " + key)) return;
        reported++;
        note("HyperSpring CC: cristal en " + key + " " + w + "x" + h);
    }

    private static final Set<String> LOGGED = Collections.synchronizedSet(new HashSet<String>());

    static void once(String what, Throwable t) {
        if (LOGGED.add(what)) {
            XposedBridge.log("HyperSpring CC: fallo en " + what);
            XposedBridge.log(t);
            com.icehome.up.telon.Log.e("centro de control: fallo en " + what, t);
        }
    }

    /** Piezas con cristal ahora mismo (tarjetas y botones), para la apertura por capas. */
    static java.util.List<View> glassHosts() {
        java.util.List<View> out = new java.util.ArrayList<>();
        for (Map.Entry<View, Skin> e : SKINS.entrySet()) {
            Skin sk = e.getValue();
            if (e.getKey() != null && sk != null && !sk.suppressed) out.add(e.getKey());
        }
        return out;
    }

    /** Al registro de LSPosed y al de la app (sin el prefijo antiguo). */
    static void note(String msg) {
        XposedBridge.log(msg);
        com.icehome.up.telon.Log.i(msg.replace("HyperSpring CC: ", "centro de control: "));
    }

    private CcGlass() {
    }
}
