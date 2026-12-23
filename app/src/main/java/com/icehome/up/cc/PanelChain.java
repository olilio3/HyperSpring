package com.icehome.up.cc;

import android.app.KeyguardManager;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.AnimationUtils;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.WeakHashMap;

/**
 * Apertura del centro de control y de las notificaciones como ColorOS 16: las filas no aparecen
 * todas a la vez, sino en ola de arriba abajo. En el centro de control son los muelles de la
 * SystemUI de ColorOS (ver ccFrame); en las notificaciones, una cadena: la fila 0 tiene su muelle
 * y cada fila sigue a la de encima. Todo se puede cambiar en «Apertura ColorOS» (Tune).
 *
 * El progreso lo da HyperOS (ya con su propio muelle al soltar); aquí solo se escalona. Los
 * valores se escriben en un OnPreDrawListener: corre después de las animaciones de HyperOS en
 * cada fotograma, así manda lo nuestro sin pelear con ellas. Cuando todo llega a su sitio se deja
 * de escribir. Hay una cadena por panel (CC y notificaciones), cada una con su estado.
 */
public final class PanelChain {

    private static final int ROWS = 10;                 // más filas usan la última
    private static final float MIN_SCALE = 0.5f;        // escala de partida de las notificaciones
    // ColorOS baja el panel desde la barra de estado hasta su cabecera; medido en su vídeo (7 % del alto).
    private static final float PANEL_DROP = 56f;
    private static final float STEP = 1f / 240f;        // subpaso de la física: estable con k≈1700
    private static final int[] TOPS = new int[128];     // solo hilo de UI (compartido por las dos cadenas)
    private static final WeakHashMap<View, Integer> BLURRED = new WeakHashMap<>();
    private static final RenderEffect[] BLURS = new RenderEffect[33];

    private static final PanelChain CC = new PanelChain(false);
    private static final PanelChain SHADE = new PanelChain(true);

    /**
     * Notificaciones: HyperOS coloca cada tarjeta con translationY y le pone su propia opacidad.
     * Ahí no se pisa: se suma la caída y se multiplica la opacidad sobre lo que puso HyperOS.
     */
    private final boolean shade;
    private final float[] R = new float[ROWS], V = new float[ROWS];
    /**
     * Centro de control: el código de ColorOS (QSPanelAnimatorManager.setSecondElementVisible y
     * QSElementAnimator). Cada fila n tiene tres muelles propios que se disparan al mostrar u
     * ocultar las piezas: opacidad (A), escala (S) y desplazamiento (O, 0 = arriba, 1 = en su sitio).
     */
    private final float[] A = new float[ROWS], AV = new float[ROWS], S = new float[ROWS],
            SV = new float[ROWS], O = new float[ROWS], OV = new float[ROWS];
    /** Panel entero: [0] bajada (solo CC), [1] fondo. */
    private final float[] P = new float[2], PV = new float[2];
    /** Cabecera (fecha y operador), el primer elemento de ColorOS: [0] opacidad, [1] escala. */
    private final float[] H = new float[2], HV = new float[2];
    /** Progreso «raw» de ColorOS y tirón del dedo más allá del umbral, en px. */
    private final float[] Q = new float[2], QV = new float[2];
    /** Bajada de cada nodo por ese tirón (0 = cabecera, n+1 = fila n) y la que traía al empezar el gesto. */
    private final float[] C = new float[ROWS + 1], CV = new float[ROWS + 1], L = new float[ROWS + 1];
    /** Notificaciones: cuánto se deja ver la escala de HyperOS (0 al abrir, 1 al cerrar). */
    private float ext;
    /** Notificaciones: HyperOS ya enseña las tarjetas (su escala empieza a crecer), y desde cuándo está abierta. */
    private boolean go;
    private float fullMs;
    private boolean shown, headShown, fast;
    private float showMs;
    /** Dedo en el panel (solo CC): arrastre en px y recorrido que abre. */
    private boolean drag, openDrag;
    private float dragPx, dragFull;
    private long dragNs;
    private float p;                                    // progreso del panel (0..1)
    private long lastNs, openNs, closedNs;
    private boolean touched, searched, skip, failed, closing;
    private final ArrayList<WeakReference<ViewGroup>> lists = new ArrayList<>();
    private WeakReference<View> rootRef;
    private WeakReference<ViewTreeObserver> vtoRef;
    /** Por tarjeta (notificaciones): {translationY que dejamos, caída sumada, alpha que dejamos, alpha de HyperOS}. */
    private final WeakHashMap<View, float[]> base = new WeakHashMap<>();
    private final ViewTreeObserver.OnPreDrawListener preDraw = new ViewTreeObserver.OnPreDrawListener() {
        @Override
        public boolean onPreDraw() {
            try {
                slideFrame();
                frame();
            } catch (Throwable t) {
                // Una vez: corre en cada fotograma y llenaría el registro.
                if (!failed) CcGlass.note("HyperSpring CC: apertura ColorOS " + t);
                failed = true;
            }
            return true;
        }
    };

    private PanelChain(boolean shade) {
        this.shade = shade;
    }

    /** Centro de control (cargador de clases del plugin). */
    static void install(ClassLoader cl) {
        Class<?> c = XposedHelpers.findClassIfExists("miui.systemui.controlcenter.windowview.ControlCenterWindowViewController", cl);
        if (c == null) {
            CcGlass.note("HyperSpring CC: apertura ColorOS sin ControlCenterWindowViewController");
            return;
        }
        int opens = 0;
        for (Method m : c.getDeclaredMethods()) {
            // setBlurRatio y no setExpandProgress: en este plugin nadie llama a setExpandProgress;
            // la apertura (la de serie y la del mod iOS de Kashi) avanza con la proporción del desenfoque.
            if (!m.getName().equals("setBlurRatio") || m.getParameterTypes().length != 1
                    || m.getParameterTypes()[0] != float.class) continue;
            opens++;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected boolean skip(Object self) {
                    return !Tune.coloros && !CC.touched;
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        View root = (View) XposedHelpers.callMethod(param.thisObject, "getView");
                        if (root != null) CC.onProgress((Float) param.args[0], root, null);
                    } catch (Throwable t) {
                        CcGlass.note("HyperSpring CC: apertura ColorOS " + t);
                    }
                }
            });
        }
        if (opens == 0) CcGlass.note("HyperSpring CC: apertura ColorOS sin setBlurRatio");
        Deopt.all(c);
        installDrag(cl);
        installSlider();
        // El mod iOS de Kashi encoge el panel entero desde la esquina de arriba a la derecha en
        // cada fotograma (IosFx.apply: escala 0,86→1, pivote arriba a la derecha) y se notaba por
        // encima de la ola. Con la apertura ColorOS manda solo la ola.
        Class<?> fx = XposedHelpers.findClassIfExists("com.kashi.ios.IosFx", cl);
        int hooked = 0;
        // declaredMethods y no getDeclaredMethods: este falla entero si un método nombra una clase
        // que no existe (pasa con las clases ofuscadas del mod).
        if (fx != null) for (Method m : XposedHelpers.declaredMethods(fx)) {
            if (!m.getName().equals("apply") || m.getParameterCount() != 2) continue;
            try {
                if (m.getParameterTypes()[1] != float.class || m.getReturnType() != void.class) continue;
            } catch (Throwable t) {
                continue;
            }
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Tune.coloros) param.setResult(null);
                }
            });
            hooked++;
        }
        if (hooked > 0) Deopt.all(fx);
        // Siempre al registro: así se sabe si el zoom de la esquina sigue activo.
        CcGlass.note("HyperSpring CC: apertura ColorOS " + (hooked > 0 ? "sin el zoom del mod iOS"
                : fx != null ? "con el zoom del mod iOS (sin su método)" : "sin mod iOS (IosFx no está)"));
    }

    // ------------------------------------------------------------------ deslizadores (#71)
    /**
     * Al mover el brillo (o el volumen) en el centro de control, HyperOS quita el desenfoque del
     * fondo para que se vea cómo queda la pantalla: baja setBlurRatio con el panel abierto. La ola
     * lo tomaba por un cierre y encogía y ocultaba las filas, también la del brillo (#71). Mientras
     * el dedo está en un deslizador, y hasta que el desenfoque vuelve, la ola no se mueve.
     */
    private static volatile boolean sliderTouch;
    private static long sliderUpNs;
    private static float sliderP = -1f;                 // progreso al tocar el deslizador
    private static float sliderLow = 2f;                // lo más bajo desde que se soltó
    private static boolean sliderLogged;
    private static final android.graphics.Rect HIT = new android.graphics.Rect();

    private static void installSlider() {
        try {
            Method m = ViewGroup.class.getDeclaredMethod("dispatchTouchEvent", android.view.MotionEvent.class);
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected boolean skip(Object self) {
                    // Solo la raíz del centro de control: el resto de la interfaz no paga nada.
                    return CC.rootRef == null || CC.rootRef.get() != self;
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        android.view.MotionEvent e = (android.view.MotionEvent) param.args[0];
                        int a = e.getActionMasked();
                        if (a == android.view.MotionEvent.ACTION_DOWN) {
                            String hit = sliderAt((ViewGroup) param.thisObject, (int) e.getRawX(), (int) e.getRawY(), 0);
                            sliderTouch = hit != null;
                            if (sliderTouch) {
                                sliderP = CC.p;
                                if (!sliderLogged) {
                                    sliderLogged = true;
                                    CcGlass.note("HyperSpring CC: deslizador tocado (" + hit + "): la apertura ColorOS se queda quieta mientras se mueve");
                                }
                            }
                        } else if (sliderTouch && (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL)) {
                            sliderTouch = false;
                            sliderUpNs = System.nanoTime();
                            sliderLow = 2f;
                        }
                    } catch (Throwable t) {
                        sliderTouch = false;
                    }
                }
            });
        } catch (Throwable t) {
            CcGlass.note("HyperSpring CC: sin detectar los deslizadores " + t);
        }
    }

    /**
     * El nombre de la clase del deslizador que hay bajo el dedo (en coordenadas de pantalla), o null.
     * Baja por la vista visible más alta que contiene el punto y mira sus clases y las de sus padres.
     */
    private static String sliderAt(ViewGroup g, int x, int y, int depth) {
        if (depth > 40) return null;
        for (int i = g.getChildCount() - 1; i >= 0; i--) {
            View ch = g.getChildAt(i);
            if (ch == null || ch.getVisibility() != View.VISIBLE || ch.getAlpha() <= 0f) continue;
            if (!ch.getGlobalVisibleRect(HIT) || !HIT.contains(x, y)) continue;
            if (isSlider(ch)) return ch.getClass().getName();
            if (ch instanceof ViewGroup) return sliderAt((ViewGroup) ch, x, y, depth + 1);
            return null;
        }
        return null;
    }

    private static boolean isSlider(View v) {
        if (v instanceof android.widget.AbsSeekBar) return true;
        for (Class<?> c = v.getClass(); c != null && c != View.class; c = c.getSuperclass()) {
            String n = c.getSimpleName().toLowerCase(java.util.Locale.ROOT);
            if (n.contains("slider") || n.contains("seekbar") || n.contains("brightness") || n.contains("volume")) return true;
        }
        return false;
    }

    /**
     * ¿Hay que ignorar este progreso porque viene de un deslizador? Mientras el dedo está encima, y
     * después hasta que el desenfoque vuelve a donde estaba (o pasa 1 s).
     */
    private static boolean sliderHold(float now) {
        if (sliderTouch) return true;
        if (sliderP < 0f) return false;
        // Tras soltar, el desenfoque vuelve a subir. Si en vez de eso sigue bajando claramente, es
        // que se está cerrando el centro de control: se deja pasar ya. Si no, la ola se quedaba con
        // el progreso viejo y la siguiente apertura no empezaba de cero.
        boolean closing = now < sliderLow - 0.03f || now <= 0.001f;
        sliderLow = Math.min(sliderLow, now);
        if (closing || now >= sliderP - 0.01f || System.nanoTime() - sliderUpNs > 1_000_000_000L) {
            sliderP = -1f;
            return false;
        }
        return true;
    }

    /** El dedo: la proporción del desenfoque se para en 1 a los 100 dp y no dice si se ha soltado. */
    private static void installDrag(ClassLoader cl) {
        Class<?> c = XposedHelpers.findClassIfExists("miui.systemui.controlcenter.windowview.ControlCenterExpandController", cl);
        int n = 0;
        if (c != null) for (Method m : XposedHelpers.declaredMethods(c)) {
            final boolean moves = m.getName().equals("onExpandChange");
            if (!moves && !m.getName().equals("onExpandFinish") && !m.getName().equals("onExpandCancel")
                    && !m.getName().equals("hidePanel")) continue;
            if (moves) n++;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // Antes: al soltar, HyperOS ya mueve el panel dentro del propio método.
                    if (moves || !CC.drag) return;
                    CC.drag = false;
                    boolean hide = param.method.getName().equals("hidePanel");
                    try {
                        if (param.method.getName().equals("onExpandFinish") && (Float) param.args[0] > 333f * CC.density())
                            CC.fast = true;
                        CC.closing = hide || !((Boolean) XposedHelpers.getObjectField(param.thisObject, "appearance"));
                    } catch (Throwable t) {
                        CC.closing = hide;
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!moves || !Tune.coloros) return;
                    try {
                        CC.onDrag(XposedHelpers.getFloatField(param.thisObject, "expandHeight"),
                                XposedHelpers.getFloatField(param.thisObject, "expandThresh"));
                    } catch (Throwable t) {
                        CcGlass.note("HyperSpring CC: apertura ColorOS (dedo) " + t);
                    }
                }
            });
        }
        if (n > 0) Deopt.all(c);
        else CcGlass.note("HyperSpring CC: apertura ColorOS sin seguir al dedo");
    }

    private float density() {
        View root = rootRef != null ? rootRef.get() : null;
        return root != null ? root.getResources().getDisplayMetrics().density : 2f;
    }

    private void onDrag(float px, float full) {
        if (full < 1f) return;
        long now = System.nanoTime();
        if (!drag) {
            drag = true;
            // Panel abierto y quieto: es un gesto de cerrar (o de estirar, que lo hace HyperOS).
            openDrag = touched || p < 0.99f;
            dragNs = now;
            fast = false;
            // Si aún volvía del gesto anterior, sigue desde donde esté.
            System.arraycopy(C, 0, L, 0, C.length);
            Q[1] = QV[1] = 0f;
        }
        dragPx = px;
        dragFull = full;
        // ColorOS: gesto rápido = más de 1000 px/s (333 dp/s). Media desde el principio: HyperOS
        // entrega varios movimientos de golpe tras colocar la ventana y la de cada uno miente.
        fast = px / Math.max(0.016f, (now - dragNs) / 1e9f) > 333f * density();
        closing = !openDrag && px < full;
        View root = rootRef != null ? rootRef.get() : null;
        if (root != null && p > closed()) root.postInvalidateOnAnimation();
    }

    private static float mix(float a, float b, float t) {
        return a + (b - a) * t;
    }

    // ------------------------------------------------------------------ cabecera

    private static WeakReference<Object> headerRef;
    private static WeakReference<View> headerRoot;
    private static Object[] headerViews;
    private static boolean headerFailed;
    private static final ViewTreeObserver.OnPreDrawListener HEADER_DRAW = new ViewTreeObserver.OnPreDrawListener() {
        @Override
        public boolean onPreDraw() {
            if (CC.touched && Tune.coloros && CC.p > CC.closed()) CC.header(false);
            return true;
        }
    };

    /**
     * Fecha y operador: HyperOS no los enciende hasta que el dedo acaba el recorrido, y en ColorOS
     * son lo primero que sale. Los iconos de estado no se tocan: HyperOS los lleva desde la barra.
     */
    private void header(boolean rest) {
        Object c = headerRef != null ? headerRef.get() : null;
        if (c == null || headerFailed) return;
        try {
            // Al pasar de un panel a otro la cabecera la mueve HyperOS.
            if (!rest && ((Boolean) XposedHelpers.getObjectField(c, "switching"))) return;
            if (headerViews == null) headerViews = new Object[]{XposedHelpers.getObjectField(c, "controlCenterDateView"),
                    XposedHelpers.getObjectField(c, "controlCenterCarrierLayout")};
            for (Object o : headerViews) {
                View v = (View) o;
                View parent = v.getParent() instanceof View ? (View) v.getParent() : null;
                if (parent == null) continue;
                if (rest) {
                    if (openDrag && !drag && parentHeader(c).getTranslationY() != 0f) parentHeader(c).setTranslationY(0f);
                    if (v.getScaleX() == 1f) continue;
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    if (Build.VERSION.SDK_INT >= 28) v.resetPivot();
                    continue;
                }
                v.setPivotX(parent.getWidth() * 0.5f - v.getLeft());
                v.setPivotY(0f);
                v.setScaleX(H[1]);
                v.setScaleY(H[1]);
                v.setAlpha(Math.max(0f, Math.min(1f, H[0])));
                if (!closing) v.setTranslationX(0f);
                // La cabecera baja con el panel (HyperOS le pone su propio estirado).
                if (openDrag && C[0] > 0f) parentHeader(c).setTranslationY(C[0]);
                // Otra ventana u otro orden de dibujo: se repite en el suyo, detrás de Folme.
                View r = v.getRootView();
                if (headerRoot == null || headerRoot.get() != r) {
                    headerRoot = new WeakReference<>(r);
                    r.getViewTreeObserver().addOnPreDrawListener(HEADER_DRAW);
                }
            }
        } catch (Throwable t) {
            headerFailed = true;
            CcGlass.note("HyperSpring CC: apertura ColorOS (cabecera) " + t);
        }
    }

    private static View parentHeader(Object c) {
        return (View) XposedHelpers.getObjectField(c, "controlCenterHeaderView");
    }

    private static WeakReference<ViewGroup> stack;

    // ------------------------------------------------------------------ paso de un panel al otro

    private static final float SLIDE_STEP = 76f;        // dp entre filas
    private static final float SLIDE_LAG = 0.03f;       // s de retraso por fila con el dedo (en el vídeo de ColorOS 17, 0,018)
    private static final float SLIDE_DAMP = 0.68f;      // al soltar: rebote de un 3-4 % (medido)
    /** Por dónde va (en progreso de HyperOS) lo que está a n filas del dedo. */
    private static final float[] SLIDE = new float[ROWS], SLIDE_V = new float[ROWS];
    private static final WeakHashMap<View, Boolean> SLID = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, Boolean> UNCLIPPED = new WeakHashMap<>();
    private static final WeakHashMap<View, Rect> BOUNDS = new WeakHashMap<>();
    private static Path stackPath;
    private static final Matrix SLIDE_M = new Matrix();
    private static final int[] SLIDE_AT = new int[2];
    private static WeakReference<Object> switchRef;
    private static float slideY;
    private static long slideNs;
    private static boolean slideFailed;

    private static void installSwitch(ClassLoader cl) {
        Class<?> c = XposedHelpers.findClassIfExists("com.miui.systemui.shade.ShadeSwitchControllerImpl", cl);
        Class<?> anim = XposedHelpers.findClassIfExists("com.miui.systemui.shade.ShadeSwitchControllerImpl$progressAnimator$1", cl);
        int n = 0;
        if (c != null && anim != null) for (Method m : XposedHelpers.declaredMethods(c)) {
            final boolean moves = m.getName().equals("performProgressChanged");
            if (!moves && !m.getName().equals("setSwitching")) continue;
            n++;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        switchRef = new WeakReference<>(param.thisObject);
                        boolean on = switching();
                        if (!moves && (Boolean) param.args[0] && !on)
                            slideY = (Boolean) XposedHelpers.getObjectField(param.thisObject, "dragging")
                                    ? XposedHelpers.getFloatField(param.thisObject, "initY") : 0f;
                        // Parado, el progreso salta a donde empezará el siguiente cambio: no es movimiento.
                        else if (moves && !on) slideSnap(progress(param.thisObject));
                        for (PanelChain ch : new PanelChain[]{CC, SHADE}) {
                            View root = ch.rootRef != null ? ch.rootRef.get() : null;
                            if (root != null) root.postInvalidateOnAnimation();
                        }
                    } catch (Throwable t) {
                        if (!slideFailed) CcGlass.note("HyperSpring CC: cambio de panel " + t);
                        slideFailed = true;
                    }
                }
            });
        }
        if (n > 0) {
            Deopt.all(c);
            Deopt.all(anim);
        }
        // Como dos páginas: sin el fundido de HyperOS (al acabar, él los deja opacos).
        Class<?> fade = XposedHelpers.findClassIfExists("com.miui.systemui.shade.ShadeSwitchControllerImpl$Companion$ALPHA_PROPERTY$1", cl);
        if (fade != null) for (Method m : XposedHelpers.declaredMethods(fade)) {
            if (!m.getName().equals("setValue")) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Tune.coloros && switching() && XposedHelpers.getIntField(param.thisObject, "$r8$classId") == 0)
                        param.args[1] = 1f;
                }
            });
        }
        CcGlass.note("HyperSpring CC: cambio de panel ColorOS " + (n == 2 ? "enganchado" : "no encontrado"));
    }

    private static boolean switching() {
        Object c = switchRef != null ? switchRef.get() : null;
        return c != null && !slideFailed && (Boolean) XposedHelpers.getObjectField(c, "switching");
    }

    /** Mientras dura se escriben las filas de los dos paneles: HyperOS las corre de lado por su cuenta. */
    private static boolean sliding() {
        return Tune.coloros && (switching() || !SLID.isEmpty());
    }

    private static float progress(Object c) {
        return XposedHelpers.getFloatField(XposedHelpers.getObjectField(c, "progressAnimator"), "_progress");
    }

    private static void slideSnap(float to) {
        Arrays.fill(SLIDE, to);
        Arrays.fill(SLIDE_V, 0f);
    }

    /** El panel que entra de lado ya está abierto: sin la ola de la apertura. */
    private void arrive() {
        Arrays.fill(R, 1f);
        Arrays.fill(A, 1f);
        Arrays.fill(S, 1f);
        Arrays.fill(O, 1f);
        Arrays.fill(P, 1f);
        Arrays.fill(H, 1f);
        Q[0] = 1f;
        shown = headShown = go = true;
        showMs = 10_000f;
    }

    /**
     * Cambio de panel como ColorOS 17: HyperOS mueve los dos paneles en bloque y aquí cada fila se
     * retrasa según lo lejos que esté del dedo. Va en la matriz de animación de la vista y no en
     * translationX: esa la usan HyperOS, la apertura y el gesto de quitar una notificación.
     */
    private static void slideFrame() {
        Object c = switchRef != null ? switchRef.get() : null;
        if (c == null || slideFailed || Build.VERSION.SDK_INT < 29) return;
        long ns = AnimationUtils.currentAnimationTimeMillis() * 1_000_000L;
        float at = progress(c), dt = Math.min(1f / 30f, (ns - slideNs) / 1e9f);
        slideNs = ns;
        float distance = XposedHelpers.getFloatField(c, "switchDistance");
        if (Tune.coloros && switching()) {
            // Sin el salto que HyperOS suma a cada panel.
            page(c, "notification", (at - 1f) * distance);
            page(c, "controlCenter", at * distance);
        }
        // Suelto, cada fila va a su sitio con su muelle y la velocidad que traía; el de HyperOS no rebota.
        boolean free = switching() && !(Boolean) XposedHelpers.getObjectField(c, "dragging");
        float goal = !free ? at : (Boolean) XposedHelpers.getObjectField(c, "toCtrl") ? 0f : 1f;
        boolean moving = Math.abs(at - goal) > 0.002f;
        free |= !switching();
        for (int i = 0; i < ROWS; i++) {
            // Un muelle sin rebote va respuesta/π por detrás de lo que sigue.
            float resp = free ? 0.34f + 0.035f * i : (float) Math.PI * (0.02f + SLIDE_LAG * i);
            for (float t = 0; t < dt; t += STEP)
                spring(SLIDE, SLIDE_V, i, goal, resp, free ? SLIDE_DAMP : 1f, Math.min(STEP, dt - t));
            moving |= off(SLIDE, SLIDE_V, i, goal);
        }
        if (!moving || !Tune.coloros) {
            slideSnap(goal);
            for (View v : SLID.keySet()) v.setAnimationMatrix(null);
            SLID.clear();
            for (ViewGroup g : UNCLIPPED.keySet()) g.setClipChildren(true);
            UNCLIPPED.clear();
            for (View v : BOUNDS.keySet()) v.setClipBounds(BOUNDS.get(v));
            BOUNDS.clear();
            if (stackPath != null) widen(false);
            return;
        }
        CC.slideRows(at, distance);
        // Con el centro de notificaciones como iPhone, las notificaciones las mueve NotifSheet.
        if (!NotifSheet.on()) SHADE.slideRows(at, distance);
    }

    private static void page(Object c, String field, float tx) {
        Object panel = XposedHelpers.getObjectField(XposedHelpers.getObjectField(c, field), "shade");
        ((View) XposedHelpers.callMethod(panel, "getContainer")).setTranslationX(tx);
    }

    /** La pila recorta sus tarjetas con su propia forma: se ensancha hacia los lados y luego vuelve a la suya. */
    private static void widen(boolean on) {
        ViewGroup s = stack != null ? stack.get() : null;
        if (s == null) return;
        Path path = (Path) XposedHelpers.getObjectField(s, "mRoundedClipPath");
        RectF b = new RectF();
        path.computeBounds(b, false);
        // Si HyperOS la rehace a medias, la estrecha es la buena.
        boolean wide = b.width() > s.getWidth() * 2f;
        if (on && !wide && !b.isEmpty()) {
            stackPath = new Path(path);
            path.addRect(b.left - s.getWidth(), b.top, b.right + s.getWidth(), b.bottom, Path.Direction.CW);
            s.invalidate();
        } else if (!on) {
            if (wide) path.set(stackPath);
            stackPath = null;
            s.invalidate();
        }
    }

    private void slideRows(float at, float distance) {
        for (WeakReference<ViewGroup> ref : lists) {
            ViewGroup rv = ref.get();
            if (rv == null || !rv.isShown()) continue;
            // El panel se mueve y recortaría en su borde a las filas que se quedan atrás.
            for (View v = rv; v.getParent() instanceof ViewGroup; v = (View) v.getParent()) {
                ViewGroup g = (ViewGroup) v.getParent();
                if (!g.getClipChildren()) continue;
                g.setClipChildren(false);
                UNCLIPPED.put(g, true);
            }
            if (rv.getClipBounds() != null) {
                BOUNDS.put(rv, rv.getClipBounds());
                rv.setClipBounds(null);
            }
            if (shade) widen(true);
            rv.getLocationInWindow(SLIDE_AT);
            float step = SLIDE_STEP * rv.getResources().getDisplayMetrics().density;
            for (int i = 0; i < rv.getChildCount(); i++) {
                View row = rv.getChildAt(i);
                if (row.getVisibility() != View.VISIBLE) continue;
                float far = Math.abs(SLIDE_AT[1] + top(row) + row.getHeight() * 0.5f - slideY) / step;
                int k = Math.min(ROWS - 2, (int) far);
                SLIDE_M.setTranslate((mix(SLIDE[k], SLIDE[k + 1], Math.min(1f, far - k)) - at) * distance, 0f);
                row.setAnimationMatrix(SLIDE_M);
                SLID.put(row, true);
            }
        }
        View root = rootRef != null ? rootRef.get() : null;
        if (root != null) root.postInvalidateOnAnimation();
    }

    /** Notificaciones (cargador de clases de SystemUI). */
    public static void installShade(ClassLoader cl) {
        installSwitch(cl);
        Class<?> nssl = XposedHelpers.findClassIfExists("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout", cl);
        Class<?> sesm = XposedHelpers.findClassIfExists("com.android.systemui.shade.ShadeExpansionStateManager", cl);
        if (nssl == null || sesm == null) {
            CcGlass.note("HyperSpring CC: apertura ColorOS en las notificaciones sin " + (nssl == null ? "la pila" : "ShadeExpansionStateManager"));
            return;
        }
        XposedBridge.hookAllConstructors(nssl, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    ViewGroup v = (ViewGroup) param.thisObject;
                    stack = new WeakReference<>(v);
                    // Los ajustes del CC se leen al abrirlo; si se abren antes las notificaciones, aquí.
                    CcGlass.retune(v.getContext().getApplicationContext() != null ? v.getContext().getApplicationContext() : v.getContext());
                } catch (Throwable t) {
                    CcGlass.note("HyperSpring CC: apertura ColorOS (pila) " + t);
                }
            }
        });
        int n = 0;
        // HyperOS mueve la persiana con su propio controlador: la fracción de AOSP apenas avanza y
        // salta a 1 al final (la ola se quedaba a medias). Su altura desplegada / umbral sí sigue
        // al dedo y al muelle; la fracción de AOSP queda solo si no existe ese controlador.
        Class<?> npec = XposedHelpers.findClassIfExists("com.android.systemui.shade.NotificationPanelExpandController", cl);
        if (npec != null) for (Method m : npec.getDeclaredMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            if (!m.getName().equals("notifyExpandHeightChanged") || pt.length < 1 || pt[0] != float.class) continue;
            n++;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected boolean skip(Object self) {
                    return !Tune.coloros && !SHADE.touched;
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        float thresh = XposedHelpers.getFloatField(param.thisObject, "expandThresh");
                        ViewGroup s = stack != null ? stack.get() : null;
                        if (s != null && thresh > 1f) SHADE.onProgress((Float) param.args[0] / thresh, s, s);
                    } catch (Throwable t) {
                        CcGlass.note("HyperSpring CC: apertura ColorOS (notificaciones) " + t);
                    }
                }
            });
        }
        if (n == 0) for (Method m : sesm.getDeclaredMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            if (!m.getName().equals("onPanelExpansionChanged") || pt.length < 1 || pt[0] != float.class) continue;
            n++;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!Tune.coloros && !SHADE.touched) return;
                        ViewGroup s = stack != null ? stack.get() : null;
                        if (s != null) SHADE.onProgress((Float) param.args[0], s, s);
                    } catch (Throwable t) {
                        CcGlass.note("HyperSpring CC: apertura ColorOS (notificaciones) " + t);
                    }
                }
            });
        }
        // La pila recoloca sus tarjetas en su propio paso previo al dibujo (applyCurrentState),
        // después del nuestro, y pisaría la ola: se vuelve a aplicar justo detrás.
        for (Method m : nssl.getDeclaredMethods()) {
            if (!m.getName().startsWith("applyCurrentState") || m.getParameterTypes().length != 0) continue;
            n += 100;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected boolean skip(Object self) {
                    return !SHADE.touched || !Tune.coloros || SHADE.skip || NotifSheet.on();
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        // Otra vez la condición: skip() se mira antes del original, que pudo cerrar.
                        if (SHADE.touched) SHADE.apply(false);
                    } catch (Throwable t) {
                        CcGlass.note("HyperSpring CC: apertura ColorOS (notificaciones) " + t);
                    }
                }
            });
        }
        CcGlass.note("HyperSpring CC: apertura ColorOS en las notificaciones " + (n % 100 > 0 ? "enganchada" : "no encontrada")
                + (n >= 100 ? " (con la pila)" : " (sin la pila)"));
        Class<?> head = XposedHelpers.findClassIfExists("com.android.systemui.controlcenter.shade.CombinedHeaderController", cl);
        if (head != null) XposedBridge.hookAllConstructors(head, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                headerRef = new WeakReference<>(param.thisObject);
                headerViews = null;
            }
        });
        // El fondo desenfocado de las texturas avanzadas (PassBlur): se guarda su controlador
        // para encoger su «reflejo» del fondo nosotros (ver reflect()).
        Class<?> blend = XposedHelpers.findClassIfExists("com.miui.systemui.shade.blur.ShadeBlendBlurController", cl);
        if (blend != null) XposedBridge.hookAllConstructors(blend, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                blendRef = new WeakReference<>(param.thisObject);
            }
        });
    }

    // ------------------------------------------------------------------ reflejo del fondo

    private static WeakReference<Object> blendRef;
    private static final String[] PROVIDERS = {"combinedBlurProvider", "notificationBlurProvider", "controlCenterBlurProvider"};
    private static Method blurScale;
    private static float reflectCc, reflectShade, reflectLast = -1f;
    private static boolean reflectFailed, reflectKept;

    /**
     * Retroceso del fondo con el mecanismo de HyperOS: con las texturas avanzadas, el fondo
     * desenfocado de los paneles es un «reflejo» de lo de detrás que HyperOS ya encoge un 7,5 %
     * al abrir (BlurProvider: setMiBackgroundBlurScaleRatio(lerp(0; 0,075; proporción))). Aquí se
     * pone lo que diga el ajuste, siguiendo al muelle ({@code amount}, 0..1).
     */
    private static void reflect(boolean shade, float amount) {
        if (shade) reflectShade = amount;
        else reflectCc = amount;
        float a = Math.max(reflectCc, reflectShade);
        if (reflectFailed || Math.abs(a - reflectLast) < 0.0005f) return;
        Object blend = blendRef != null ? blendRef.get() : null;
        if (blend == null) return;
        try {
            if (blurScale == null) blurScale = View.class.getMethod("setMiBackgroundBlurScaleRatio", float.class);
            int n = 0;
            if (!reflectKept) {
                reflectKept = true;
                keepReflect();
            }
            for (String f : PROVIDERS) {
                Object prov = XposedHelpers.getObjectField(blend, f);
                View v = prov != null ? (View) XposedHelpers.getObjectField(prov, "view") : null;
                if (v == null) continue;
                blurViews.put(v, true);
                blurScale.invoke(v, a * Tune.colorosZoom / 100f);
                n++;
            }
            if (reflectLast < 0f) CcGlass.note("HyperSpring CC: reflejo del fondo en " + n + " fondos");
            reflectLast = a;
        } catch (Throwable t) {
            reflectFailed = true;
            CcGlass.note("HyperSpring CC: sin reflejo del fondo " + t);
        }
    }

    private static final String[] BLENDS = {"combinedBlendBackground", "notificationBlendBackground", "controlCenterBlendBackground"};
    /** Por fondo: {colores de HyperOS, los mismos con nuestro negro detrás}. */
    private static final WeakHashMap<Object, int[][]> blends = new WeakHashMap<>();
    private static float dimLast;
    private static boolean dimFailed;

    /**
     * Oscurece el fondo como ColorOS: un negro más en los colores que HyperOS mezcla con su
     * desenfoque (parejas color, modo). HyperOS ya los lleva al ritmo de la apertura y los comparte
     * entre los dos paneles; pintarlo nosotros quedaba o debajo del desenfoque o encima de todo.
     */
    private static void dim(float amount) {
        Object blend = blendRef != null ? blendRef.get() : null;
        if (blend == null || dimFailed || amount == 0f && dimLast == 0f) return;
        try {
            for (String f : BLENDS) {
                Object bg = XposedHelpers.getObjectField(blend, f);
                if (bg == null) continue;
                int[] now = (int[]) XposedHelpers.getObjectField(bg, "blendColors");
                int[][] old = blends.get(bg);
                if (now == null || old != null && now == old[1] && amount == dimLast) continue;
                // Si no es el nuestro, HyperOS lo ha cambiado (modo oscuro, tema): ese es el bueno.
                int[] own = old != null && now == old[1] ? old[0] : now;
                int[] ours = own;
                if (amount > 0f) {
                    ours = Arrays.copyOf(own, own.length + 2);
                    ours[own.length] = Math.round(255 * amount) << 24;
                    ours[own.length + 1] = 3;           // modo normal (SRC_OVER)
                }
                blends.put(bg, new int[][]{own, ours});
                bg.getClass().getField("blendColors").set(bg, ours);     // público en HyperOS
            }
            dimLast = amount;
        } catch (Throwable t) {
            dimFailed = true;
            CcGlass.note("HyperSpring CC: sin oscurecer el fondo " + t);
        }
    }

    /** Por fondo: {radio de desenfoque de HyperOS, el nuestro}. */
    private static final WeakHashMap<Object, int[]> radii = new WeakHashMap<>();

    /** Cuánto del desenfoque de HyperOS se deja en el fondo (1 = todo): se le baja el radio máximo. */
    private static void soften(float part) {
        Object blend = blendRef != null ? blendRef.get() : null;
        if (blend == null || softenFailed || part == 1f && radii.isEmpty()) return;
        try {
            for (String f : PROVIDERS) {
                Object prov = XposedHelpers.getObjectField(blend, f);
                if (prov == null) continue;
                java.lang.reflect.Field max = prov.getClass().getField("maxRadius");     // público en HyperOS
                int now = max.getInt(prov);
                int[] old = radii.get(prov);
                // Si no es el nuestro, HyperOS lo ha recalculado (densidad, letra): ese es el bueno.
                int own = old != null && now == old[1] ? old[0] : now;
                int ours = Math.max(1, Math.round(own * part));
                if (ours != now) max.setInt(prov, ours);
                radii.put(prov, new int[]{own, ours});
            }
        } catch (Throwable t) {
            softenFailed = true;
            CcGlass.note("HyperSpring CC: sin bajar el desenfoque del fondo " + t);
        }
    }

    private static boolean softenFailed;
    private static final WeakHashMap<View, Boolean> blurViews = new WeakHashMap<>();

    /** HyperOS vuelve a escribir su 7,5 % al acabar de abrir (el fondo daba un salto): manda lo nuestro. */
    private static void keepReflect() {
        XposedBridge.hookMethod(blurScale, new XC_MethodHook() {
            @Override
            protected boolean skip(Object self) {
                // Con «Profundidad» 0 también se manda (un 0): si no, HyperOS ponía su 7,5 % y el fondo
                // se encogía igual, y de golpe al acabar de abrir.
                return !Tune.coloros || Math.max(reflectCc, reflectShade) <= 0f
                        || Looper.myLooper() != Looper.getMainLooper() || !blurViews.containsKey(self);
            }

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.args[0] = Math.max(reflectCc, reflectShade) * Tune.colorosZoom / 100f;
            }
        });
    }

    /** @param list la lista de filas si ya se conoce (notificaciones); null = buscarla en root. */
    private void onProgress(float now, View root, ViewGroup list) {
        now = Math.max(0f, Math.min(1f, now));
        if (!shade && sliderHold(now)) return;              // brillo o volumen: no es un cierre (#71)
        if (shade && NotifSheet.on()) {
            // La lámina manda en las notificaciones: sin ola, y lo que quedara puesto se quita.
            if (touched) apply(true);
            reflect(true, 0f);
            // Deslizando de lado, el fondo es del centro de control: no se le toca.
            if (!switching()) {
                dim(0f);
                soften(1f);
            }
            p = 0f;
            skip = true;
            return;
        }
        if (p <= closed() && now > closed()) {
            // Empieza una apertura: la cadena sale de cero y se buscan de nuevo las listas.
            dim(Tune.coloros ? Tune.colorosDim : 0f);
            soften(Tune.coloros ? Tune.colorosBack : 1f);
            Arrays.fill(R, 0f);
            Arrays.fill(V, 0f);
            for (int i = 0; i < ROWS; i++) S[i] = startScale(i);
            Arrays.fill(A, 0f);
            Arrays.fill(O, 0f);
            Arrays.fill(AV, 0f);
            Arrays.fill(SV, 0f);
            Arrays.fill(OV, 0f);
            Arrays.fill(P, 0f);
            Arrays.fill(PV, 0f);
            H[0] = 0f;
            H[1] = 0.72f;
            Arrays.fill(HV, 0f);
            Arrays.fill(Q, 0f);
            Arrays.fill(QV, 0f);
            Arrays.fill(C, 0f);
            Arrays.fill(CV, 0f);
            Arrays.fill(L, 0f);
            shown = headShown = false;
            showMs = 0f;
            lastNs = 0;
            ext = 0f;
            go = false;
            fullMs = 0f;
            openNs = System.nanoTime();
            searched = false;
            if (switching()) arrive();
            // En la pantalla de bloqueo las notificaciones ya se ven antes de bajar la persiana:
            // hacerlas aparecer desde cero sería un parpadeo.
            skip = shade && locked(root.getContext());
            if (shade) {
                if (skip) CcGlass.note("HyperSpring CC: apertura ColorOS en las notificaciones (pantalla bloqueada: sin ola)");
            }
        }
        // Con el dedo manda el dedo (onDrag), y el rebote del desenfoque cerca de 1 no es cerrar.
        if (drag) closing = closing && !openDrag;
        else if (now < p - 0.0005f && (shade || now < 0.97f)) closing = true;
        else if (now > p + 0.0005f) closing = false;
        p = now;
        if (now <= closed()) {
            // Cerrado: las filas vuelven ya, aunque el panel no se dibuje otra vez (y no corra frame()).
            if (touched) {
                if (shade || !Tune.coloros) apply(true);
                else {
                    // El CC aún dibuja algún fotograma tras llegar a 0: con las filas ya en su sitio
                    // se veía entero un instante, y al abrir asomaba otro antes de la ola. Se quedan
                    // transparentes hasta la próxima apertura (frame() las coloca antes de dibujar).
                    Arrays.fill(A, 0f);
                    Arrays.fill(AV, 0f);
                    apply(false);
                    header(true);
                    closedNs = System.nanoTime();
                }
            }
            if (Tune.coloros) reflect(shade, 0f);
        }
        if (skip) return;
        if (rootRef == null || rootRef.get() != root) {
            rootRef = new WeakReference<>(root);
            searched = false;
        }
        if (!searched) {
            // Una búsqueda por apertura (no en cada fotograma, aunque no encuentre nada).
            searched = true;
            lists.clear();
            if (list != null) lists.add(new WeakReference<>(list));
            else {
                findLists(root, 0);
                if (lists.isEmpty()) CcGlass.note("HyperSpring CC: apertura ColorOS sin listas de filas");
            }
        }
        // El observador cambia si la ventana se quita y se vuelve a poner: se vuelve a registrar.
        ViewTreeObserver vto = root.getViewTreeObserver();
        if (vtoRef == null || vtoRef.get() != vto) {
            vto.addOnPreDrawListener(preDraw);
            vtoRef = new WeakReference<>(vto);
        }
        root.postInvalidateOnAnimation();
    }

    /**
     * Por debajo, el panel cuenta como cerrado. La persiana de HyperOS no siempre vuelve a 0 justo
     * (se quedaba en ~0,01) y la siguiente apertura no reiniciaba la ola: salía entera de golpe.
     */
    private float closed() {
        return shade ? 0.02f : 0.001f;
    }

    /** Por dónde va el fondo (0..1): se encoge con esto. */
    private float reflectAmount() {
        // CC: ColorOS lo encoge con su muelle del desenfoque / 0,86 (getBlurFraction, applyPanelMirrorScale).
        if (!shade) return Math.max(0f, Math.min(1f, P[1] / 0.86f));
        // Notificaciones: su muelle. Antes seguía a p, que salta de 0,1 a 1 en dos fotogramas.
        return Math.max(0f, Math.min(1f, P[1]));
    }

    /** Escala de partida de la fila n en ColorOS (las de abajo, más pequeñas: el trapecio). */
    private static float startScale(int n) {
        return Math.max(0.05f, 1f - (0.2f + 0.05f * n) * Tune.colorosTrap);
    }

    /** Amortiguación de un muelle con ese rebote de serie. */
    private static float damp(float bounce) {
        return Math.max(0.25f, 1f - bounce * Tune.colorosBounce);
    }

    /** Un paso de un muelle de ColorOS (respuesta en segundos y amortiguación = 1 − rebote). */
    private static void spring(float[] x, float[] v, int i, float goal, float resp, float damp, float h) {
        float w = (float) (2 * Math.PI / resp);
        v[i] += (w * w * (goal - x[i]) - 2 * damp * w * v[i]) * h;
        x[i] += v[i] * h;
    }

    private static boolean off(float[] x, float[] v, int i, float goal) {
        return Math.abs(goal - x[i]) > 0.002f || Math.abs(v[i]) > 0.02f;
    }

    /**
     * Centro de control con los números de ColorOS (QSPanelExpandFraction, QSPanelTranslationY,
     * QsElementsChain y QSPanelAnimatorManager):
     * - El dedo mueve un progreso «raw» (1 a los 100 dp, respuesta 0,2 s). Al pasar de 0,86 (0,2 si el
     *   gesto es rápido) se muestran las filas; la cabecera, al pasar de 0,5 (0,2).
     * - Hasta ahí el panel entero (P[0]) baja con el dedo; a partir de ahí, todo lo que el dedo siga
     *   bajando (Q[1]) lo baja también, más despacio: por eso la ola empieza a la altura del dedo.
     *   Al soltar, cada fila vuelve tirando de la de debajo (muelles 150/30 y 450/20 de Origami).
     * - Cada fila n, con su reloj: opacidad 0,35 s sin rebote y 45 ms más tarde por fila (su código
     *   dice 16, pero en su vídeo la última aún no se ve con la primera ya puesta; al ocultar, 0,2 s a la vez); escala desde 0,8 − 0,05·n, respuesta 0,35 + 0,05·n, rebote 0,25;
     *   desplazamiento desde 60 px·n más arriba, respuesta 0,3 + 0,05·n, rebote 0,2.
     * @return si algo sigue moviéndose.
     */
    private boolean ccFrame(float dt) {
        float dp = density();
        float goal = p <= closed() ? 0f : drag ? Math.max(0f, Math.min(1f, dragPx / dragFull)) : closing ? 0f : 1f;
        float over = drag && openDrag ? Math.max(0f, dragPx - 0.86f * dragFull) : 0f;
        float gp = Math.min(1f, goal / 0.86f), soft = fast && goal > 0f ? Math.max(0f, 1f - Q[0] / 0.2f) : 0f;
        float rq = goal > 0f ? mix(0.2f, 0.35f, soft) : 0.3f, rb = goal > 0f ? Tune.colorosBg * mix(1f, 1.28f, soft) : 0.45f;
        View root = rootRef != null ? rootRef.get() : null;
        float height = root != null ? root.getHeight() : 800f * dp;
        for (float t = 0; t < dt; t += STEP) {
            float h = Math.min(STEP, dt - t);
            spring(Q, QV, 0, goal, rq, 1f, h);
            spring(P, PV, 0, gp, 0.35f, 0.85f, h);
            spring(P, PV, 1, goal, rb, 1f, h);
            if (drag && openDrag) spring(Q, QV, 1, over, 0.3f, 0.86f, h);
            else for (int i = 0; i <= ROWS; i++) {
                // (tensión − 30)·3,62 + 194 y (fricción − 8)·3 + 25, como Origami.
                float k = i == 0 ? 628.4f : 1714.4f, c = i == 0 ? 91f : 61f;
                CV[i] += (k * ((i == 0 ? 0f : C[i - 1]) - C[i]) - c * CV[i]) * h;
                C[i] += CV[i] * h;
            }
        }
        if (drag && openDrag) {
            float x = Q[1];
            for (int i = 0; i <= ROWS; i++) {
                // setTranslationYOverValue; sus px son de una pantalla 3x.
                float f = 2000f / 3f * dp * i + height;
                float y = Math.signum(x) * (1f - 1f / ((0.02f * i + 0.25f) * Math.abs(x) / f + 1f)) * f
                        + (1f - (float) Math.exp(-x / (40f * dp))) * 36f * dp;
                C[i] = Math.max(0f, y * Tune.colorosFinger + L[i]);
                CV[i] = 0f;
            }
        }
        boolean quick = fast && goal >= 0.86f;
        boolean show = Q[0] >= (quick ? 0.2f : 0.86f);
        if (show && !shown) showMs = 0f;
        shown = show;
        headShown = Q[0] >= (quick ? 0.2f : 0.5f);
        showMs += dt * 1000f;
        float gh = headShown ? 1f : 0f, ghs = headShown ? 1f : 0.72f;
        boolean moving = sliding() || drag && openDrag || off(Q, QV, 0, goal) || off(P, PV, 0, gp) || off(P, PV, 1, goal);
        for (int i = 0; i <= ROWS; i++) moving |= Math.abs(C[i]) > 0.5f || Math.abs(CV[i]) > 5f;
        for (float t = 0; t < dt; t += STEP) {
            float h = Math.min(STEP, dt - t);
            spring(H, HV, 0, gh, headShown ? 0.3f : 0.2f, 1f, h);
            spring(H, HV, 1, ghs, 0.4f, 0.85f, h);
        }
        moving |= off(H, HV, 0, gh) || off(H, HV, 1, ghs);
        float speed = Tune.colorosSpeed, lag = 450f / Tune.colorosStag;     // 450 = lo de ColorOS
        for (int i = 0; i < ROWS; i++) {
            float ga = shown && showMs >= i * 45 * lag ? 1f : 0f, gs = 1f, gi = 1f;
            // Ocultas o aún sin su turno: las de abajo esperan un poco más y el trapecio se ve cuando
            // ya se ven ellas (con todas a la vez, al aparecer ya casi habían crecido).
            if (!shown || showMs < i * 25 * lag) {
                gs = startScale(i);
                gi = 0f;
            }
            for (float t = 0; t < dt; t += STEP) {
                float h = Math.min(STEP, dt - t);
                spring(A, AV, i, ga, (shown ? 0.35f : 0.2f) / speed, 1f, h);
                spring(S, SV, i, gs, (0.35f + 0.05f * i * lag) / speed, damp(0.25f), h);
                spring(O, OV, i, gi, (0.3f + 0.05f * i * lag) / speed, damp(0.2f), h);
            }
            moving |= off(A, AV, i, ga) || off(S, SV, i, gs) || off(O, OV, i, gi);
        }
        // Mientras se cierra, las filas siguen ocultas hasta que el panel acaba; cerrado, a reposo.
        return p > closed() && (moving || !shown || p < 0.999f);
    }

    private static boolean locked(Context c) {
        try {
            KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Las listas de filas del panel (las de primer nivel: dentro de una tarjeta puede haber otra). */
    private void findLists(View v, int depth) {
        if (!(v instanceof ViewGroup) || depth > 14) return;
        if (v.getClass().getName().endsWith("RecyclerView")) {
            lists.add(new WeakReference<>((ViewGroup) v));
            return;
        }
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) findLists(g.getChildAt(i), depth + 1);
    }

    private void frame() {
        if (!Tune.coloros || skip || shade && NotifSheet.on()) {
            if ((shade ? reflectShade : reflectCc) > 0f) reflect(shade, 0f);    // si se apaga con el panel abierto, el fondo no se queda encogido
            if (touched) apply(true);
            return;
        }
        // Un rato tras cerrar ya no hace falta insistir: las notificaciones comparten la ventana.
        if (!shade && p <= closed() && System.nanoTime() - closedNs > 500_000_000L) return;
        // En reposo y cerrado no hay nada que escribir (la ventana se redibuja por otras cosas).
        if (!touched && p <= closed() && R[0] == 0f && V[0] == 0f) return;
        long ns = AnimationUtils.currentAnimationTimeMillis() * 1_000_000L;   // el del vsync: sin temblor
        // Notificaciones: al colocar la persiana HyperOS pierde 50 ms de golpe; con el tope más bajo
        // la ola sigue por donde iba en vez de dar un salto.
        float dt = lastNs == 0 ? 1f / 60f : Math.min(shade ? 1f / 50f : 1f / 30f, (ns - lastNs) / 1e9f);
        lastNs = ns;
        if (dt <= 0f) return;
        if (!shade) {
            boolean moving = ccFrame(dt);
            reflect(false, reflectAmount());
            if (!moving) {
                // Cerrado siguen ocultas (ver onProgress).
                if (touched) apply(p > closed());
                return;
            }
            apply(false);
            header(false);
            View root = rootRef != null ? rootRef.get() : null;
            if (root != null) root.postInvalidateOnAnimation();
            return;
        }
        // HyperOS abre la persiana entera en ~100 ms al deslizar, y una ola pegada a eso no se veía:
        // va con su propio reloj. Empieza cuando HyperOS enseña las tarjetas (al soltar el dedo o casi):
        // antes no se ven y la ola se gastaba a escondidas. Sin esa señal, a los 0,3 s de abrirse.
        if (p > 0.9f) fullMs += dt * 1000f;
        if (!go && fullMs > 300f) go();
        float goal0 = go && p > 0.02f ? 1f : 0f, speed = Tune.colorosSpeed;
        float bg = closing ? Math.min(1f, p / 0.3f) : p > 0.02f ? 1f : 0f, rb = closing ? 0.2f : Tune.colorosBg;
        // Origami (Rebound) → rigidez: k = (t − 30)·3,62 + 194, más blando que ColorOS: con la suya
        // las filas llegaban casi juntas y el trapecio apenas se veía.
        // Casi sin rebote propio: en una cadena, por debajo de 0,71 de amortiguación cada fila rebota
        // más que la de encima (con siete, la última se pasaba un 30 %).
        float ka = ((Tune.colorosStag - 30) * 3.62f + 194) * 0.515f * speed * speed;
        float ca = 2 * Math.max(0.71f, damp(0.15f)) * (float) Math.sqrt(ka);
        ext += ((closing ? 1f : 0f) - ext) * Math.min(1f, dt / 0.06f);
        for (float t = 0; t < dt; t += STEP) {
            float h = Math.min(STEP, dt - t);
            spring(R, V, 0, goal0, 0.42f / speed, damp(0.25f), h);
            spring(P, PV, 1, bg, rb, 1f, h);
            for (int i = 1; i < ROWS; i++) {
                V[i] += (ka * (R[i - 1] - R[i]) - ca * V[i]) * h;
                R[i] += V[i] * h;
            }
        }
        boolean moving = p > closed() && sliding() || p > closed() && (!go || p < 0.999f) || off(P, PV, 1, bg);
        // Notificaciones: HyperOS deja las tarjetas casi transparentes mientras baja la persiana y
        // las funde al final. Se sigue mandando un rato tras abrir para tapar ese fundido tardío.
        // Y hasta que su escala llega a 1 (si se suelta antes, las tarjetas dan un saltito).
        if (p > 0.5f && System.nanoTime() - openNs < 1_100_000_000L) moving = true;
        for (int i = 0; i < ROWS && !moving; i++) {
            float goal = i == 0 ? goal0 : R[i - 1];
            moving = Math.abs(goal - R[i]) > 0.002f || Math.abs(V[i]) > 0.02f;
        }
        if (!moving) {
            Arrays.fill(V, 0f);
            Arrays.fill(R, goal0);
            P[1] = bg;
            PV[1] = 0f;
            reflect(shade, reflectAmount());
            if (touched) apply(true);
            return;
        }
        reflect(shade, reflectAmount());
        apply(false);
        View root = rootRef != null ? rootRef.get() : null;
        if (root != null) root.postInvalidateOnAnimation();      // la ola sigue aunque el dedo pare
    }

    private void go() {
        if (go) return;
        go = true;
        openNs = System.nanoTime();
    }

    /** Escribe cada fila según su muelle; con {@code rest} las deja como HyperOS las espera. */
    private void apply(boolean rest) {
        View root = rootRef != null ? rootRef.get() : null;
        if (root == null) return;
        // Las filas se ordenan por su altura en la pantalla, juntando todas las listas: el panel
        // tiene varias (columnas), y contarlas por separado hacía que la ola fuera de lado.
        int n = 0;
        for (int l = lists.size() - 1; l >= 0; l--) {
            ViewGroup rv = lists.get(l).get();
            if (rv == null) {
                lists.remove(l);
                continue;
            }
            if (rest || !rv.isShown()) continue;
            // Al cerrar no: el mod iOS funde y encoge el panel entero, y si se lo quitábamos el
            // panel se quedaba opaco y quieto hasta desaparecer de golpe.
            if (!shade && !closing) flatten(rv, root);
            int off = topIn(rv, root);
            for (int i = 0; i < rv.getChildCount() && n < TOPS.length; i++) {
                View c = rv.getChildAt(i);
                // Las ocultas tienen alturas viejas, y el CC tiene huecos invisibles que no son filas.
                if (shade ? c.getVisibility() != View.GONE : c.getVisibility() == View.VISIBLE) TOPS[n++] = off + top(c);
            }
        }
        float dp = root.getResources().getDisplayMetrics().density;
        int tol = Math.round(12 * dp);                  // tarjetas de la misma fila con alturas algo distintas
        int rows = distinct(n, tol);
        int panelTop = rows > 0 ? TOPS[0] : 0;          // borde de arriba de la primera fila
        float pitch = Float.MAX_VALUE;
        // Celda de la cuadrícula: el menor salto entre filas (el pie «Editar» va más pegado).
        for (int i = 1; i < rows; i++) if (TOPS[i] - TOPS[i - 1] > 60 * dp) pitch = Math.min(pitch, TOPS[i] - TOPS[i - 1]);
        // Notificaciones: 22 dp con el valor de serie (20), como antes de pasar el CC a ColorOS.
        float drop = Tune.colorosDrop * dp * (shade ? 1.1f : 1f), blurMax = Tune.colorosBlur * dp;
        for (int l = 0; l < lists.size(); l++) {
            ViewGroup rv = lists.get(l).get();
            if (rv == null) continue;
            int off = topIn(rv, root);
            for (int i = 0; i < rv.getChildCount(); i++) {
                View row = rv.getChildAt(i);
                if (rest || !rv.isShown() || row.getVisibility() == View.GONE) {
                    settle(row, !shade && drag && !openDrag ? stretch(rv, row) : 0f);
                    continue;
                }
                // CC: el número de fila cuenta celdas de la cuadrícula, como ColorOS (la tarjeta de
                // música ocupa dos).
                int k = Math.min(ROWS - 1, shade ? rowOf(off + top(row), rows, tol)
                        : Math.max(0, Math.round((off + top(row) - panelTop) / pitch)));
                float r = R[k], a, s, ty;
                if (shade) {
                    a = Math.max(0f, Math.min(1f, (r - 0.05f) / 0.35f));   // visibles ya estrechas: se ve el trapecio
                    // Escala desde el 50 %: como las filas de abajo van por detrás, a mitad de la
                    // apertura el panel forma un trapecio (ancho arriba, estrecho abajo).
                    float from = Math.max(0.1f, 1f - (1f - MIN_SCALE) * Tune.colorosTrap);
                    // El rebote asoma poco y no crece con el trapecio: la escala va desde arriba del
                    // panel, así que un 10 % de más bajaba la última fila más de 50 dp.
                    s = r <= 1f ? from + (1f - from) * r : 1f + 0.3f * Math.min(r - 1f, 0.1f);
                    ty = -(1f - Math.min(r, 1.2f)) * drop;
                } else {
                    // ColorOS (ver ccFrame): la fila n empieza n·caída más arriba y más pequeña.
                    a = Math.max(0f, Math.min(1f, A[k]));
                    s = S[k];
                    ty = -(1f - O[k]) * drop * k - (1f - P[0]) * PANEL_DROP * dp + C[k + 1];
                }
                // Todas crecen desde el centro del borde de arriba del panel (como el vídeo de
                // ColorOS): las de abajo quedan más estrechas y más arriba, y se despliegan hacia
                // abajo al llegar. Ese es el trapecio. El pivote va en coordenadas de la fila.
                float[] b = shade ? baseOf(row) : null;
                float rowY = off + row.getTop() + (shade ? baseTy(row, b) + ty : ty);
                float px = root.getWidth() * 0.5f - leftIn(row, root), py = panelTop - rowY;
                if (shade) {
                    // HyperOS dibuja las tarjetas sin hacer caso del pivote (crecían desde la esquina
                    // de arriba a la izquierda aunque el pivote estuviera en el centro): pivote en 0,0
                    // y el desplazamiento que daría el pivote del centro va en la traslación.
                    row.setPivotX(0f);
                    row.setPivotY(0f);
                    // Se suma a la de HyperOS (la usa al deslizar una tarjeta para quitarla), como la caída.
                    // HyperOS multiplica su propia escala (la de cerrar) por la nuestra: entra en la
                    // cuenta, o al cerrar las tarjetas se iban a la esquina de la izquierda.
                    // Al abrir se quita: HyperOS espera a tener la persiana abierta y entonces la lleva
                    // de 0,5 a 1; sumada a la ola, las tarjetas crecían dos veces (el tirón).
                    // Lo mismo su desplazamiento (encoge hacia arriba), menos lo que comparte con el reloj:
                    // el estirado (bigTransY; negativo es su bajada, y la nuestra es la ola) y el paso desde el centro de control (slideTransX).
                    float e = extra(row, 0, 1f);
                    if (e > 0.51f) go();
                    if (e > 0.05f) s *= (float) Math.pow(e, ext - 1f);
                    float total = s * e;
                    Object panel = ext < 1f ? panelOf(row) : null;
                    float nowTx = row.getTranslationX(), hyperTx = nowTx == b[4] ? nowTx - b[5] : nowTx;
                    b[5] = px * (1f - total) - (1f - ext) * (extra(row, 1, 0f) - (sliding() ? 0f : panelValue(panel, "slideTransX")));
                    b[4] = hyperTx + b[5];
                    row.setTranslationX(b[4]);
                    ty += py * (1f - total) - (1f - ext) * (extra(row, 2, 0f) - Math.max(0f, panelValue(panel, "bigTransY")));
                } else {
                    // ColorOS (PullAnimationProxy.updatePivotXY): pivote en el borde de arriba de
                    // cada fila y a la altura del centro del panel.
                    row.setPivotX(px);
                    row.setPivotY(0f);
                }
                row.setScaleX(s);
                row.setScaleY(s);
                if (shade) {
                    float hyperTy = baseTy(row, b);
                    b[1] = ty;
                    b[0] = hyperTy + ty;
                    // Solo nuestra opacidad: la de HyperOS es ~0 hasta el final (ver frame()).
                    b[2] = a;
                    row.setTranslationY(b[0]);
                    row.setAlpha(b[2]);
                } else {
                    // Como la maqueta: sin el deslizamiento lateral de HyperOS (spreadSlideTransX) y
                    // creciendo desde el centro de la tarjeta, no desde el lado donde HyperOS pone el pivote.
                    row.setTranslationX(0f);
                    row.setTranslationY(ty);
                    // La otra página, fuera de la pantalla: al encogerse hacia el centro asomaba por el lado.
                    int x = leftIn(row, root);
                    row.setAlpha(x >= root.getWidth() || x + row.getWidth() <= 0 ? 0f : a);
                }
                blur(row, Math.round((1f - a) * blurMax));
            }
        }
        touched = !rest;
        if (rest && !shade) header(true);
    }

    private static Method holderOf;
    private static boolean noStretch;

    /**
     * El estiramiento de HyperOS al tirar del panel ya abierto (expandTransY de la fila): al dejar
     * de escribir nosotros con el dedo puesto, la fila se queda en él.
     */
    private float stretch(ViewGroup rv, View row) {
        if (noStretch || dragPx < dragFull) return 0f;
        try {
            if (holderOf == null) holderOf = rv.getClass().getMethod("getChildViewHolder", View.class);
            Object h = holderOf.invoke(rv, row);
            if (h == null) return 0f;
            return Math.max(0f, XposedHelpers.getFloatField(h, "expandTransY"));
        } catch (Throwable t) {
            noStretch = true;
            CcGlass.note("HyperSpring CC: apertura ColorOS (estirado) " + t);
            return 0f;
        }
    }

    private static final String[] EXTRA = {"getExtScaleX", "getExtTranslationX", "getExtTranslationY"};
    private static final Method[] extras = new Method[EXTRA.length];
    private static boolean noExtra;

    /** Lo que HyperOS añade por su cuenta a la tarjeta (ExpandableViewBase.getExt…); {@code def} si no lo hay. */
    private static float extra(View row, int which, float def) {
        if (noExtra) return def;
        try {
            if (extras[which] == null || !extras[which].getDeclaringClass().isInstance(row)) {
                Method m = null;
                for (Class<?> c = row.getClass(); c != null && m == null; c = c.getSuperclass()) {
                    try {
                        m = c.getDeclaredMethod(EXTRA[which]);
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                if (m == null) return def;       // otra vista de la pila (cabecera, pie)
                m.setAccessible(true);
                extras[which] = m;
            }
            return (Float) extras[which].invoke(row);
        } catch (Throwable t) {
            noExtra = true;
            return def;
        }
    }

    private static Method injector;
    private static boolean noPanelValue;

    /** La animación del panel de HyperOS en esa tarjeta (MiuiPanelAnimValueObjectImpl); null si no la hay. */
    private static Object panelOf(View row) {
        if (noPanelValue || extras[0] == null || !extras[0].getDeclaringClass().isInstance(row)) return null;
        try {
            if (injector == null) {
                // La declaración de más arriba vale para todas las tarjetas.
                for (Class<?> c = row.getClass(); c != null; c = c.getSuperclass()) {
                    try {
                        injector = c.getDeclaredMethod("getInjector");
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                injector.setAccessible(true);
            }
            return XposedHelpers.getObjectField(injector.invoke(row), "animator");
        } catch (Throwable t) {
            noPanelValue = true;
            CcGlass.note("HyperSpring CC: apertura ColorOS (tarjeta) " + t);
            return null;
        }
    }

    private static float panelValue(Object panel, String field) {
        if (panel == null || noPanelValue) return 0f;
        try {
            return XposedHelpers.getFloatField(panel, field);
        } catch (Throwable t) {
            noPanelValue = true;
            CcGlass.note("HyperSpring CC: apertura ColorOS (tarjeta) " + t);
            return 0f;
        }
    }

    /** Altura de la fila para ordenar la ola. En las notificaciones, la posición la da translationY. */
    private int top(View row) {
        if (!shade) return row.getTop();
        float[] b = base.get(row);
        return row.getTop() + Math.round(b == null ? row.getTranslationY() : baseTy(row, b));
    }

    private float[] baseOf(View row) {
        float[] b = base.get(row);
        if (b == null) {
            // Primera vez: lo que hay es de HyperOS (NaN nunca es igual a nada: baseTy lo toma tal cual).
            b = new float[]{Float.NaN, 0f, Float.NaN, row.getAlpha(), Float.NaN, 0f};
            base.put(row, b);
        } else if (row.getAlpha() != b[2]) {
            b[3] = row.getAlpha();                       // HyperOS cambió la opacidad: esa es la nueva base
        }
        return b;
    }

    /**
     * translationY de HyperOS sin nuestra caída: si sigue siendo la que dejamos, se le resta lo que
     * sumamos; si HyperOS la cambió desde entonces, la suya es la base.
     */
    private static float baseTy(View row, float[] b) {
        float now = row.getTranslationY();
        return now == b[0] ? now - b[1] : now;
    }

    /**
     * Opacidad que la pila quiere para la tarjeta. La anotada (b[3]) puede ser el 0 de media apertura:
     * si HyperOS acaba en el mismo 1 que escribimos, el cambio no se nota y las tarjetas desaparecían.
     */
    private static float stackAlpha(View row, float noted) {
        try {
            return XposedHelpers.getFloatField(XposedHelpers.getObjectField(row, "mViewState"), "mAlpha");
        } catch (Throwable t) {
            return noted;                                // otra vista de la pila, sin estado propio
        }
    }

    /** Fila a su sitio: lo de HyperOS sin nada nuestro. */
    private void settle(View row, float ty) {
        if (shade) {
            float[] b = base.remove(row);
            if (b != null) {
                if (row.getTranslationY() == b[0]) row.setTranslationY(b[0] - b[1]);
                if (row.getAlpha() == b[2]) row.setAlpha(stackAlpha(row, b[3]));
                // Lo que sumamos para imitar el pivote del centro; el pivote vuelve al de serie
                // (HyperOS lo pone en el centro de la tarjeta, que es el de serie).
                if (row.getTranslationX() == b[4]) row.setTranslationX(b[4] - b[5]);
                if (Build.VERSION.SDK_INT >= 28) row.resetPivot();
            }
        } else if (row.getAlpha() != 1f || row.getTranslationY() != ty || row.getTranslationX() != 0f) {
            row.setAlpha(1f);
            row.setTranslationX(0f);
            row.setTranslationY(ty);
        }
        if (row.getScaleX() != 1f || row.getScaleY() != 1f) {
            row.setScaleX(1f);
            row.setScaleY(1f);
            // Si no, al pulsar el botón se encogería hacia el centro del panel.
            if (!shade && Build.VERSION.SDK_INT >= 28) row.resetPivot();
        }
        blur(row, 0);
    }

    /**
     * El mod iOS de Kashi escala y funde el panel entero desde la esquina de arriba a la derecha
     * (IosFx.apply). Como la maqueta de ColorOS, mientras dura la ola solo se animan las filas:
     * la lista y sus contenedores se quedan a tamaño y opacidad completos.
     */
    private static void flatten(View v, View root) {
        while (v != null && v != root) {
            if (v.getScaleX() != 1f || v.getScaleY() != 1f) {
                v.setScaleX(1f);
                v.setScaleY(1f);
            }
            if (v.getAlpha() != 1f) v.setAlpha(1f);
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
    }

    /** Altura de la vista dentro de root según su colocación (sin las animaciones de HyperOS o Kashi). */
    private static int topIn(View v, View root) {
        int y = 0;
        while (v != null && v != root) {
            y += v.getTop() - (v.getParent() instanceof View ? ((View) v.getParent()).getScrollY() : 0);
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        return y;
    }

    /** Posición horizontal de la vista dentro de root según su colocación. */
    private static int leftIn(View v, View root) {
        int x = 0;
        while (v != null && v != root) {
            x += v.getLeft() - (v.getParent() instanceof View ? ((View) v.getParent()).getScrollX() : 0);
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        return x;
    }

    /** Deja en TOPS[0..rows) las alturas distintas (ordenadas; las que distan menos de tol son la misma fila). */
    private static int distinct(int n, int tol) {
        Arrays.sort(TOPS, 0, n);
        int rows = 0;
        for (int i = 0; i < n; i++) if (rows == 0 || TOPS[i] - TOPS[rows - 1] > tol) TOPS[rows++] = TOPS[i];
        return rows;
    }

    private static int rowOf(int top, int rows, int tol) {
        int r = 0;
        while (r + 1 < rows && TOPS[r + 1] <= top + tol) r++;
        return r;
    }

    /** Desenfoque de la fila mientras aparece; los efectos se guardan por radio (sin crear en cada fotograma). */
    private static void blur(View v, int px) {
        if (Build.VERSION.SDK_INT < 31) return;
        px = Math.min(px, BLURS.length - 1);
        Integer old = BLURRED.get(v);
        if ((old == null ? 0 : old) == px) return;
        if (px <= 0) {
            v.setRenderEffect(null);
            BLURRED.remove(v);
            return;
        }
        if (BLURS[px] == null) BLURS[px] = RenderEffect.createBlurEffect(px, px, Shader.TileMode.DECAL);
        v.setRenderEffect(BLURS[px]);
        BLURRED.put(v, px);
    }
}
