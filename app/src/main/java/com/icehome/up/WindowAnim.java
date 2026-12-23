package com.icehome.up;

import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.SurfaceControl;
import android.view.View;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XC_MethodReplacement;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

/**
 * Enganches en la animación de ventanas del launcher (HyperOS, mod de Kashi V7.5):
 * <ul>
 * <li>{@code LocalWindowAnimImplementor.updateElementValue}: cada fotograma del muelle, por el
 *     camino normal y por el de arranque rápido → {@link Genie#frame}.</li>
 * <li>{@code SurfaceParams.applyTo}: la transacción que mueve la ventana; ahí se cambia por la capa.</li>
 * <li>Fin y cancelación del muelle → {@link Genie#animEnded}.</li>
 * <li>{@code HomeLayerElement.bindHomeLeash} y {@code TransactionCompat.setMatrix}: compensar la
 *     escala del inicio en nuestra capa.</li>
 * <li>Icono flotante de MIUI: oculto mientras se ve el genio.</li>
 * <li>{@code SpringParamsProvider}: velocidad y rebote ({@link Springs}).</li>
 * <li>Motor de animación de SurfaceFlinger desactivado: con él el launcher no recibe los fotogramas.</li>
 * </ul>
 */
final class WindowAnim {

    private static final String P = "com.miui.home.recents.";
    private static final String SYS = "com.android.systemui.shared.recents.system.";
    private static final int FLAG_ALPHA = 1;   // SurfaceParams.flags

    // LocalWindowAnimImplementor
    private static Method lastAnimType, currentParams;
    private static Field animContext;
    // WindowAnimContext / RemoteAnimationTargetSet / RemoteAnimationTargetCompat
    private static Method targetSet, firstTarget, hasMultiTask;
    /** Cómo sacar los iconos flotantes del contexto: método o campo (ver {@link #findIcons}); null si no hay. */
    private static Member floatingIcons;
    private static Field targetLeash, targetPosition, targetTask;
    // RectFParams / WindowAnimParams / CornerRadii / FloatingIconInterface
    private static Method windowParams, quickSwitch, startRect, targetRect, outerRadius, iconSurface, shade;
    // SurfaceControlCompat / SurfaceParams / TransactionCompat / ventana del launcher
    private static Field compatSurface, paramsSurface, paramsAlpha, paramsFlags, compatTransaction;
    private static Method surfaceOfView, getLauncher, rootView;

    /** Solo se usa en el hilo de animación de MIUI. */
    private static final Genie.Frame FRAME = new Genie.Frame();
    private static final Set<String> SEEN = new HashSet<>();
    private static final Map<Class<?>, Field> DRAWABLE = new HashMap<>();

    static void install(ClassLoader cl) {
        Class<?> impl = XposedHelpers.findClass(P + "anim.windowanim.LocalWindowAnimImplementor", cl);
        Class<?> ctx = XposedHelpers.findClass(P + "anim.windowanim.WindowAnimContext", cl);
        Class<?> set = XposedHelpers.findClass(P + "util.RemoteAnimationTargetSet", cl);
        Class<?> target = XposedHelpers.findClass(SYS + "RemoteAnimationTargetCompat", cl);
        Class<?> compat = XposedHelpers.findClass(SYS + "SurfaceControlCompat", cl);
        Class<?> params = XposedHelpers.findClass(SYS + "SyncRtSurfaceTransactionApplierCompat$SurfaceParams", cl);
        Class<?> tx = XposedHelpers.findClass(SYS + "TransactionCompat", cl);
        Class<?> rectParams = XposedHelpers.findClass(P + "anim.RectFParams", cl);
        Class<?> wp = XposedHelpers.findClass(P + "util.WindowAnimParams", cl);
        Class<?> floating = XposedHelpers.findClass(P + "FloatingIconInterface", cl);

        lastAnimType = method(impl, "getLastAnimType");
        currentParams = method(impl, "getCurrentRectFParams");
        animContext = field(impl, "windowAnimContext");
        targetSet = method(ctx, "getRemoteAnimationTargetSet");
        floatingIcons = findIcons(ctx, floating);
        firstTarget = method(set, "getFirstTarget");
        hasMultiTask = method(set, "hasMultiTask");
        targetLeash = field(target, "leash");
        targetPosition = field(target, "position");
        targetTask = field(target, "taskId");
        windowParams = method(rectParams, "getWindowAnimParams");
        quickSwitch = method(rectParams, "isQuickSwitchMode");
        startRect = method(wp, "getStartRect");
        targetRect = method(wp, "getTargetRect");
        outerRadius = method(XposedHelpers.findClass("com.android.systemui.shared.recents.utilities.CornerRadii", cl),
                "getOuterCornerRadius");
        // Opcionales: los launcher de HyperOS 2 (6.01.02…) no los tienen todos (#58). Sin ellos el
        // genio funciona igual, solo que sin tapar el icono flotante de MIUI ni el color de fondo.
        iconSurface = optMethod(floating, "getFloatingIconSurfaceControl");
        shade = optMethod(floating, "getShadeColor");
        if (floatingIcons == null || iconSurface == null || shade == null) {
            Log.i("genio: launcher sin parte del icono flotante (iconos " + (floatingIcons != null)
                    + ", capa " + (iconSurface != null) + ", color " + (shade != null) + "); sigue sin ello");
        }
        compatSurface = field(compat, "mSurfaceControl");
        paramsSurface = field(params, "surface");
        paramsAlpha = field(params, "alpha");
        paramsFlags = field(params, "flags");
        compatTransaction = field(tx, "mTransaction");
        surfaceOfView = method(XposedHelpers.findClass(SYS + "SurfaceControlUtils", cl), "getSurfaceControlCompat", View.class);
        getLauncher = method(XposedHelpers.findClass("com.miui.home.launcher.Application", cl), "getLauncher");
        rootView = method(XposedHelpers.findClass("com.miui.home.launcher.BaseLauncher", cl), "getRootView");

        disableSfAnim(cl);

        // (alfa, alfa2, rect, radios, progreso, bool, límites de la pila, rect girado, …)
        XposedBridge.hookAllMethods(impl, "updateElementValue", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                long t0 = System.nanoTime();
                try {
                    forceOpaque = false;
                    heldIcon = null;
                    onFrame(p.thisObject, (RectF) p.args[2], p.args[3], (Rect) p.args[6]);
                    // Cola de MIUI tras la entrega temprana: ventana opaca (alfa 1) además de a pantalla completa.
                    if (forceOpaque) {
                        forceOpaque = false;
                        if (p.args[0] instanceof Float) p.args[0] = 1f;
                        if (p.args[1] instanceof Float) p.args[1] = 1f;
                    }
                } catch (Throwable t) {
                    Genie.stop("error");
                    Log.e("genio: fotograma", t);
                }
                long d = System.nanoTime() - t0;
                hookNs += d;
                hookFrames++;
                if (d > hookMaxNs) hookMaxNs = d;
            }
        });

        XposedHelpers.findAndHookMethod(params, "applyTo", SurfaceControl.Transaction.class, new XC_MethodHook() {
            // Se llama en cada fotograma de cada ventana que anima MIUI (también en recientes, al
            // girar…). Sin genio en marcha no hay nada que hacer: el original, sin más.
            @Override
            protected boolean skip(Object self) {
                return Genie.idle();
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (Genie.idle()) return;
                long t0 = System.nanoTime();
                Object sp = p.thisObject;
                Genie.onApply((SurfaceControl.Transaction) p.args[0], (SurfaceControl) paramsSurface.get(sp),
                        paramsAlpha.getFloat(sp), (paramsFlags.getInt(sp) & FLAG_ALPHA) != 0);
                applyNs += System.nanoTime() - t0;
            }
        });

        Class<?> listener = XposedHelpers.findClass(P + "anim.windowanim.LocalWindowAnimImplementor$rectFSpringAnimListener$1", cl);
        final Field owner = field(listener, "this$0");
        XC_MethodHook ended = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                Genie.animEnded(owner.get(p.thisObject));
                IconPush.ended();
                // Lo que ha costado HyperSpring en cada fotograma de MIUI (su hilo de animación).
                if (hookFrames > 0) {
                    Log.i(String.format(java.util.Locale.ROOT, "hilo de MIUI: %d fotogramas, HyperSpring %.2f ms de media (+%.2f en transacciones), máx. %.1f ms (%s)",
                            hookFrames, hookNs / 1e6 / hookFrames, applyNs / 1e6 / hookFrames, hookMaxNs / 1e6, Thread.currentThread().getName()));
                }
                hookNs = hookMaxNs = applyNs = 0;
                hookFrames = 0;
            }
        };
        XposedBridge.hookAllMethods(listener, "onAnimationEnd", ended);
        XposedBridge.hookAllMethods(listener, "onAnimationCancel", ended);

        XposedHelpers.findAndHookMethod(P + "anim.HomeLayerElement", cl, "bindHomeLeash", compat, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                Genie.homeLeash = surface(p.args[0]);
            }
        });
        XposedHelpers.findAndHookMethod(tx, "setMatrix", compat, Matrix.class, new XC_MethodHook() {
            @Override
            protected boolean skip(Object self) {
                return Genie.idle();
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                if (Genie.idle() || p.args[0] == null) return;
                Genie.onMatrix((SurfaceControl.Transaction) compatTransaction.get(p.thisObject),
                        surface(p.args[0]), (Matrix) p.args[1]);
            }
        });

        // Al volver al escritorio se prepara el genio (capa, GPU y shader) para la próxima vez.
        final Class<?> launcherClass = XposedHelpers.findClass("com.miui.home.launcher.BaseLauncher", cl);
        XposedHelpers.findAndHookMethod(android.app.Activity.class, "onResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!launcherClass.isInstance(p.thisObject)) return;
                try {
                    android.graphics.Rect b = ((android.app.Activity) p.thisObject).getWindowManager()
                            .getCurrentWindowMetrics().getBounds();
                    Genie.prewarm(launcherSurface(), b.width(), b.height());
                    TapCatcher.context = ((android.app.Activity) p.thisObject).getApplicationContext();
                } catch (Throwable t) {
                    Log.e("genio: preparación", t);
                }
            }
        });

        try {
            hookFloatingIcon(cl, tx, compat);
        } catch (Throwable t) {
            Log.e("icono flotante: puede verse la animación de MIUI por debajo", t);
        }
        try {
            hookReopenTap(cl);
        } catch (Throwable t) {
            Log.e("reabrir al tocar el icono durante el cierre: no disponible", t);
        }
        try {
            hookPreload(cl);
        } catch (Throwable t) {
            Log.e("precarga: no disponible", t);
        }
        Springs.install(cl);
        Log.i("genio y muelles de abrir/cerrar activos");
    }

    /**
     * Sin el motor de animación de SurfaceFlinger (lo usan los móviles de gama media y baja): con
     * él, el launcher no recibe los fotogramas. El valor se cambia en el propio campo: el getter
     * es tan corto que ART lo incrusta en quien lo llama y un hook no se ejecutaría.
     */
    private static void disableSfAnim(ClassLoader cl) {
        Class<?> c = XposedHelpers.findClass("com.miui.home.common.sfanim.SfAnimCapability", cl);
        StringBuilder before = new StringBuilder();
        for (String name : new String[]{"shouldUseSfAnim", "shouldUseSfBigIconAnim", "useMultiLayersForSfAnim"}) {
            try {
                Field f = field(c, name);
                before.append(name).append('=').append(f.getBoolean(null)).append(' ');
                f.setBoolean(null, false);
            } catch (Throwable t) {
                Log.e("no se pudo cambiar " + name, t);
            }
        }
        XposedHelpers.findAndHookMethod("com.miui.home.common.sfanim.SfAnimCapability$Companion", cl,
                "getShouldUseSfAnim", XC_MethodReplacement.returnConstant(false));
        Log.i("motor de SurfaceFlinger desactivado (antes: " + before.toString().trim() + ")");
    }

    /**
     * El icono flotante de MIUI, en sus dos variantes: vista en la ventana del launcher
     * ({@code FloatingIconView2}) o capa sobre la app ({@code FloatingIconLayer2}). Ver
     * {@link Genie#floatingIconAlpha()}.
     */
    private static void hookFloatingIcon(ClassLoader cl, Class<?> tx, Class<?> compat) {
        // El icono flotante tiene su propio rectángulo: sus update(rect, rect, …) lo colocan. Aparte,
        // para que si una versión del launcher no los tiene, lo demás siga.
        for (String c : new String[] {"views.FloatingIconView2", "views.FloatingIconLayer2"}) {
            try {
                holdIcon(XposedHelpers.findClass(P + c, cl));
            } catch (Throwable t) {
                Log.e("genio: parar el icono flotante (" + c + ")", t);
            }
        }
        XposedHelpers.findAndHookMethod(P + "views.FloatingIconView2", cl, "draw", Canvas.class, new XC_MethodHook() {
            // Sin sesión de genio el icono flotante se dibuja entero (transparencia 1): nada que hacer.
            @Override
            protected boolean skip(Object self) {
                return !Genie.hasSession();
            }

            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                float a = Genie.floatingIconAlpha();
                if (a >= 0.999f) return;
                if (a <= 0.001f) {
                    p.setResult(null);                                 // no se dibuja nada
                    return;
                }
                p.setObjectExtra("save", ((Canvas) p.args[0]).saveLayerAlpha(null, Math.round(a * 255)));
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Object save = p.getObjectExtra("save");
                if (save != null) ((Canvas) p.args[0]).restoreToCount((Integer) save);
            }
        });

        Class<?> layer2 = XposedHelpers.findClass(P + "views.FloatingIconLayer2", cl);
        final Method iconSc = method(layer2, "getFloatingIconSurfaceControl");
        final Field shaderSc = field(layer2, "mFloatingIconShaderSurfaceControl");
        final Field drawIcon = field(layer2, "mIsDrawIcon");
        final Method setAlpha = method(tx, "setAlpha", compat, float.class);
        // showSurfaceControl(ventana, rect, radio, alfa del icono, alfa del velo) → transacción
        XposedBridge.hookAllMethods(layer2, "showSurfaceControl", new XC_MethodHook() {
            @Override
            protected boolean skip(Object self) {
                return !Genie.hasSession();
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) throws Throwable {
                Object t = p.getResult();
                if (t == null || p.args.length < 5) return;
                Object self = p.thisObject;
                Object veil = shaderSc.get(self);
                // El velo, fuera desde el primer fotograma (era el rectángulo oscuro alrededor).
                if (veil != null && Genie.hideVeil()) setAlpha.invoke(t, veil, 0f);
                float a = Genie.floatingIconAlpha();
                if (a >= 0.999f) return;
                Object icon = iconSc.invoke(self);
                if (icon != null) setAlpha.invoke(t, icon, drawIcon.getBoolean(self) ? (Float) p.args[3] * a : 0f);
            }
        });
    }

    /** El icono flotante de MIUI, quieto mientras {@link Genie#holdOpen} lo pida. */
    private static void holdIcon(Class<?> icon) {
        XposedBridge.hookAllMethods(icon, "update", new XC_MethodHook() {
            // Los números (radio, velo, transparencia) del primer fotograma parado, por número de
            // argumentos (hay dos update). Si no, parado y todo se iba redondeando y oscureciendo.
            private final android.util.SparseArray<Object[]> first = new android.util.SparseArray<>();
            private long lastMs;

            @Override
            protected boolean skip(Object self) {
                return heldIcon == null;
            }

            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                RectF r = heldIcon;
                if (r != null && android.os.SystemClock.uptimeMillis() - heldIconMs > 100) r = heldIcon = null;
                if (r == null || p.args.length < 2 || !(p.args[0] instanceof RectF) || !(p.args[1] instanceof RectF)) return;
                long now = android.os.SystemClock.uptimeMillis();
                if (now - lastMs > 250) first.clear();         // otra apertura
                lastMs = now;
                Object[] was = first.get(p.args.length);
                if (was == null) {
                    first.put(p.args.length, p.args.clone());
                } else {
                    for (int i = 2; i < was.length; i++) if (was[i] instanceof Float) p.args[i] = was[i];
                }
                p.args[0] = new RectF(r);
                p.args[1] = new RectF(r);
            }
        });
    }

    // Toque en curso (solo hilo principal).
    private static float downX, downY;
    private static long downMs;
    private static boolean clicked, tapCandidate;
    /**
     * Hasta cuándo (uptime) MIUI sigue animando el cierre de una app. Va por los fotogramas de
     * MIUI, no por la sesión del genio: esa a menudo ya no existe al tocar (o no la hay, en el
     * estilo HyperOS), y entonces el toque en el icono se perdía.
     */
    private static volatile long closingUntilMs;
    // StateManager de MIUI: icono del escritorio al que vuelve la app (para el genio suelto).
    private static Method smInstanceM, targetViewM;
    private static Field smCompanionF, smWindowF;

    /** Icono del escritorio al que vuelve la app según MIUI, o null. */
    private static View currentTargetView() {
        try {
            if (smInstanceM == null) return null;
            Object window = smWindowF.get(smInstanceM.invoke(smCompanionF.get(null)));
            return window == null ? null : (View) targetViewM.invoke(window);
        } catch (Throwable t) {
            return null;
        }
    }

    private static final Rect HIT = new Rect();

    /** Icono de app (ShortcutIcon) visible bajo el punto de la pantalla, o null. */
    private static View iconAt(View v, float x, float y, int depth) {
        if (depth > 24 || !v.isShown() || !v.getGlobalVisibleRect(HIT) || !HIT.contains((int) x, (int) y)) return null;
        for (Class<?> c = v.getClass(); c != null && c != View.class; c = c.getSuperclass()) {
            if (c.getName().startsWith("com.miui.home.") && c.getName().endsWith(".ShortcutIcon")) return v;
        }
        if (!(v instanceof android.view.ViewGroup)) return null;
        android.view.ViewGroup g = (android.view.ViewGroup) v;
        for (int i = g.getChildCount() - 1; i >= 0; i--) {        // de arriba abajo, como el toque
            View hit = iconAt(g.getChildAt(i), x, y, depth + 1);
            if (hit != null) return hit;
        }
        return null;
    }

    /** Hasta cuándo (uptime) un clic en el icono de la app que se cierra debe darle la vuelta. */
    private static volatile long reuseUntilMs;

    /**
     * Reabrir la app tocando su icono mientras se cierra (como en Samsung). MIUI ya sabe darle la
     * vuelta a la animación (StateManager.animToFullScreen), pero mientras se cierra el toque no
     * llega a convertirse en clic del icono. Si se levanta el dedo sobre el icono de la app que
     * se cierra y MIUI no dio el clic, se lo damos nosotros: el camino normal de MIUI hace el resto.
     *
     * Además, MIUI solo da la vuelta si el icono tocado es exactamente la vista a la que vuelve la
     * app ({@code WindowElement.isSameElement}); si no, la lanza de cero (≈200 ms de espera y una
     * apertura nueva desde el icono). Un clic que empezó sobre el icono de la app que se cierra
     * cuenta como el mismo.
     */
    /** El icono tocado es el de la app que se está cerrando (por posición o porque MIUI vuelve a él). */
    private static boolean closingIcon(View v) {
        return Genie.tapOnClosingIcon(downX, downY) || (v != null && v == currentTargetView());
    }

    private static void hookReopenTap(ClassLoader cl) {
        Class<?> launcher = XposedHelpers.findClass("com.miui.home.launcher.BaseLauncher", cl);
        final Method onClick = method(launcher, "onClick", View.class);
        Class<?> sm = XposedHelpers.findClass(P + "anim.StateManager", cl);
        final Method smInstance = method(XposedHelpers.findClass(P + "anim.StateManager$Companion", cl), "getInstance");
        final Field smCompanion = field(sm, "Companion");
        final Field smWindow = field(sm, "windowElement");
        final Class<?> we = XposedHelpers.findClass(P + "anim.WindowElement", cl);
        final Method targetView = method(we, "getLauncherTargetView");
        final Method reusable = method(we, "isReusefulAnimRunning");
        final Method toFullScreen = method(sm, "animToFullScreen", View.class);
        final Method gotoState = XposedHelpers.findMethodExact(sm, "gotoState", XposedHelpers.findClass(P + "anim.State", cl));
        gotoState.setAccessible(true);
        final Field appState = field(sm, "appState");
        smInstanceM = smInstance;
        smCompanionF = smCompanion;
        smWindowF = smWindow;
        targetViewM = targetView;

        // El genio suelto (la app que vuelve sola a su icono mientras se abre otra) oculta el
        // icono real hasta llegar; MIUI lo enseñaría al abandonar el cierre.
        final Class<?> shortcut = XposedHelpers.findClassIfExists("com.miui.home.launcher.ShortcutIcon", cl);
        if (shortcut != null) {
            final Method setIconVisibility = method(shortcut, "setIconVisibility", int.class);
            XposedBridge.hookMethod(setIconVisibility, new XC_MethodHook() {
                @Override
                protected boolean skip(Object self) {
                    return !Genie.hasGhost();
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if ((Integer) p.args[0] == View.VISIBLE && Genie.ghostHolds(p.thisObject)) {
                        p.args[0] = View.INVISIBLE;
                    }
                }
            });
            Genie.icons = new Genie.Icons() {
                @Override
                public void setVisible(View icon, boolean visible) {
                    if (!shortcut.isInstance(icon)) return;
                    try {
                        setIconVisibility.invoke(icon, visible ? View.VISIBLE : View.INVISIBLE);
                    } catch (Throwable t) {
                        Log.e("genio suelto: icono", t);
                    }
                }
            };
        }

        // Toque en la ventanita sobre el icono (TapCatcher): lo mismo que hace MIUI al tocar el
        // icono de la app que vuelve (StateManager.HomeState.onIconClick), sin depender de que el
        // toque llegue al launcher ni de que MIUI reconozca el icono.
        TapCatcher.listener = new TapCatcher.Listener() {
            @Override
            public void onTap(float x, float y) {
                try {
                    Object manager = smInstance.invoke(smCompanion.get(null));
                    Object window = smWindow.get(manager);
                    View target = window == null ? null : (View) targetView.invoke(window);
                    if (target == null) {
                        // Al final del cierre MIUI ya olvidó el icono: se abre el que hay bajo el dedo.
                        Object l = getLauncher.invoke(null);
                        View icon = l instanceof android.app.Activity
                                ? iconAt(((android.app.Activity) l).getWindow().getDecorView(), x, y, 0) : null;
                        Log.i(icon == null ? "toque: en el icono, pero MIUI ya no sabe a qué icono vuelve la app"
                                : "toque: MIUI ya olvidó el icono; se abre el que hay bajo el dedo");
                        if (icon != null) onClick.invoke(l, icon);
                        return;
                    }
                    if ((Boolean) reusable.invoke(window)) {
                        Log.i("toque: se reabre la app desde donde está");
                        toFullScreen.invoke(manager, target);
                        gotoState.invoke(manager, appState.get(manager));
                    } else {
                        Log.i("toque: MIUI no puede darle la vuelta; se abre de nuevo");
                        Object l = getLauncher.invoke(null);
                        reuseUntilMs = android.os.SystemClock.uptimeMillis() + 400;
                        if (l != null) onClick.invoke(l, target);
                    }
                } catch (Throwable t) {
                    Log.e("toque: no se pudo reabrir", t);
                }
            }

            private final int[] loc = new int[2];

            @Override
            public void forward(android.view.MotionEvent e) {
                try {
                    Object l = getLauncher.invoke(null);
                    if (!(l instanceof android.app.Activity)) return;
                    View decor = ((android.app.Activity) l).getWindow().getDecorView();
                    decor.getLocationOnScreen(loc);
                    e.offsetLocation(-loc[0], -loc[1]);
                    decor.dispatchTouchEvent(e);
                } catch (Throwable t) {
                    Log.e("toque: no se pudo pasar al escritorio", t);
                }
            }
        };

        XposedBridge.hookMethod(onClick, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                clicked = true;
                iconHome((View) p.args[0]);
                // Solo se le da la vuelta al cierre si se toca el icono de la app que se cierra: con
                // otro icono (Chrome mientras se cierra Ajustes) MIUI reabría la app que se cerraba.
                if (tapCandidate && closingIcon((View) p.args[0])) reuseUntilMs = android.os.SystemClock.uptimeMillis() + 400;
                if (!Genie.idle()) Log.i("toque: clic durante el genio" + (tapCandidate ? ", en el icono de la app que se cierra" : ""));
            }
        });
        XposedHelpers.findAndHookMethod(XposedHelpers.findClass(P + "anim.WindowElement", cl), "isSameElement", View.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (Boolean.TRUE.equals(p.getResult())) return;
                if (android.os.SystemClock.uptimeMillis() > reuseUntilMs) return;
                reuseUntilMs = 0;
                p.setResult(true);
                Log.i("toque: MIUI no lo veía como el mismo icono; se le da la vuelta a la animación");
            }
        });
        XposedHelpers.findAndHookMethod(launcher, "dispatchTouchEvent", android.view.MotionEvent.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                android.view.MotionEvent e = (android.view.MotionEvent) p.args[0];
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    downX = e.getRawX();
                    downY = e.getRawY();
                    downMs = e.getEventTime();
                    clicked = false;
                    tapCandidate = Genie.tapOnClosingIcon(downX, downY) || e.getEventTime() < closingUntilMs;
                } else if (e.getActionMasked() == android.view.MotionEvent.ACTION_POINTER_DOWN) {
                    tapCandidate = false;
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                android.view.MotionEvent e = (android.view.MotionEvent) p.args[0];
                if (e.getActionMasked() != android.view.MotionEvent.ACTION_UP || !tapCandidate) return;
                tapCandidate = false;
                if (clicked) return;                                  // MIUI ya lo hizo
                Object self = p.thisObject;
                float slop = android.view.ViewConfiguration.get((android.content.Context) self).getScaledTouchSlop() * 2f;
                if (Math.hypot(e.getRawX() - downX, e.getRawY() - downY) > slop
                        || e.getEventTime() - downMs > 500) {
                    return;
                }
                try {
                    // El icono bajo el dedo (el de la app que se cierra u otro); si no hay, el
                    // icono al que vuelve la app según MIUI, si el toque cae en él.
                    View target = iconAt(((android.app.Activity) self).getWindow().getDecorView(), e.getRawX(), e.getRawY(), 0);
                    if (target == null && Genie.tapOnClosingIcon(e.getRawX(), e.getRawY())) {
                        Object window = smWindow.get(smInstance.invoke(smCompanion.get(null)));
                        target = window == null ? null : (View) targetView.invoke(window);
                    }
                    if (target == null) {
                        Log.i("toque: durante el cierre, pero no en un icono");
                        return;
                    }
                    Log.i("toque: abro el icono tocado durante el cierre (MIUI no dio el clic)");
                    tapCandidate = true;                                 // para isSameElement
                    onClick.invoke(self, target);
                } catch (Throwable t) {
                    Log.e("toque: no se pudo reabrir", t);
                }
            }
        });
    }

    /**
     * Precarga, para que el genio responda en el primer fotograma:
     * <ul>
     * <li>Al empezar el gesto de cerrar, el sistema le da la ventana de la app al launcher
     *     ({@code RecentsAnimationListenerImpl.onAnimationStart}) antes de que se mueva: se
     *     captura ya, en vez de en el primer fotograma del genio.</li>
     * <li>Al poner el dedo en un icono, se sube a la GPU antes de soltarlo: cuando empieza la
     *     apertura (con el sistema ocupado lanzando la app) ya está.</li>
     * </ul>
     */
    private static void hookPreload(ClassLoader cl) {
        final Class<?> targetClass = XposedHelpers.findClass("com.android.systemui.shared.recents.system.RemoteAnimationTargetCompat", cl);
        Class<?> targetCls = targetClass;
        final Field mode = field(targetCls, "mode");
        final Field activityType = field(targetCls, "activityType");
        final Field leash = field(targetCls, "leash");
        final Field position = field(targetCls, "position");
        final Field task = field(targetCls, "taskId");
        final Field pkgField = field(targetCls, "packageName");
        XposedBridge.hookAllMethods(XposedHelpers.findClass("com.miui.home.recents.RecentsAnimationListenerImpl", cl),
                "onAnimationStart", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (!Genie.draws()) return;
                        try {
                            for (Object arg : p.args) {
                                if (!(arg instanceof Object[])) continue;
                                for (Object t : (Object[]) arg) {
                                    if (t == null || !targetClass.isInstance(t)) continue;
                                    if (mode.getInt(t) != 1 || activityType.getInt(t) != 1) continue;  // la app que se cierra
                                    // Una app excluida se cierra sin genio: no hace falta capturarla.
                                    if (Exclude.genie(packageOf(t, pkgField))) return;
                                    SurfaceControl sc = surface(leash.get(t));
                                    Point pos = (Point) position.get(t);
                                    Genie.precapture(sc, task.getInt(t), pos == null ? 0 : pos.x, pos == null ? 0 : pos.y,
                                            packageOf(t, pkgField));
                                    return;
                                }
                            }
                        } catch (Throwable e) {
                            Log.e("precarga: captura", e);
                        }
                    }
                });

        final Class<?> shortcut = XposedHelpers.findClass("com.miui.home.launcher.ShortcutIcon", cl);
        final Field iconDrawable = field(shortcut, "mIconDrawable");
        final Method iconBounds = method(shortcut, "getIconBounds", Rect.class);
        final int[] loc = new int[2];
        final Rect r = new Rect();
        XposedHelpers.findAndHookMethod(shortcut, "onTouchEvent", android.view.MotionEvent.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (((android.view.MotionEvent) p.args[0]).getActionMasked() != android.view.MotionEvent.ACTION_DOWN) return;
                iconHome((View) p.thisObject);
                if (!Genie.draws()) return;
                try {
                    View v = (View) p.thisObject;
                    String pkg = packageOfIcon(v);
                    touchedPkg = pkg;
                    if (Exclude.genie(pkg)) return;                 // va sin genio: no se prepara nada
                    Drawable d = copy((Drawable) iconDrawable.get(v));
                    if (d == null) return;
                    iconBounds.invoke(v, r);
                    v.getLocationOnScreen(loc);
                    Genie.prepareIcon(d, new RectF(r.left + loc[0], r.top + loc[1], r.right + loc[0], r.bottom + loc[1]),
                            pkg);
                } catch (Throwable e) {
                    Log.e("precarga: icono", e);
                }
            }
        });
    }

    /** Paquete de la app de una ventana (campo de MIUI, o la tarea del sistema). */
    private static String packageOf(Object target, Field pkgField) {
        try {
            String p = (String) pkgField.get(target);
            if (p != null) return p;
            Object rat = XposedHelpers.getObjectField(target, "target");
            Object info = rat == null ? null : XposedHelpers.getObjectField(rat, "taskInfo");
            Object base = info == null ? null : XposedHelpers.getObjectField(info, "baseActivity");
            return base instanceof android.content.ComponentName ? ((android.content.ComponentName) base).getPackageName() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Paquete de la app de un icono del escritorio (su ShortcutInfo). */
    private static String packageOfIcon(View icon) {
        try {
            Object info = icon.getTag();
            Object intent = info == null ? null : XposedHelpers.callMethod(info, "getIntent");
            if (!(intent instanceof android.content.Intent)) return null;
            android.content.Intent i = (android.content.Intent) intent;
            if (i.getComponent() != null) return i.getComponent().getPackageName();
            return i.getPackage();
        } catch (Throwable t) {
            return null;
        }
    }

    /** Lo pone onFrame para que el hook deje la ventana opaca en la cola de MIUI tras la entrega. */
    private static boolean forceOpaque;

    /** Un fotograma: decide si va con genio y pasa el estado al controlador. */
    private static void onFrame(Object impl, RectF cur, Object radii, Rect bounds) throws Throwable {
        // Sin tipo (el animador aún no lo sabe): nada que hacer. Antes daba un error con traza
        // completa en el registro en cada fotograma, que además es lento.
        Object kind = lastAnimType.invoke(impl);
        if (!(kind instanceof Enum)) return;
        String type = ((Enum<?>) kind).name();
        if (SEEN.add(type + impl.getClass().getSimpleName())) {
            Log.i("animación " + type + " por " + impl.getClass().getSimpleName());
        }
        boolean open = "OPEN_FROM_HOME".equals(type);
        boolean drag = "CLOSE_TO_DRAG".equals(type);
        if (drag || "CLOSE_TO_HOME".equals(type)) closingUntilMs = android.os.SystemClock.uptimeMillis() + 250;
        // Empujar iconos: antes de decidir el genio, porque va también sin él.
        if ((open || drag || "CLOSE_TO_HOME".equals(type)) && IconPush.on()) push(impl, open, drag, cur, bounds);
        // Otros cierres (a la isla dinámica: CLOSE_TO_ELEMENT…) no vuelven al icono: si quedaban
        // iconos empujados de la apertura, vuelven ya en vez de esperar al vigilante.
        else if (type.startsWith("CLOSE")) IconPush.settle();
        if (!Genie.draws() || !(open || drag || "CLOSE_TO_HOME".equals(type))) {
            Genie.stopFor(impl, type);
            // Otra app que se abre sin genio (desde un widget…) mientras una se cierra.
            if (Genie.draws() && type.startsWith("OPEN")) Genie.otherAppOpening(impl, windowOf(impl));
            return;
        }
        Object params = currentParams.invoke(impl);
        if (params == null) return;
        if ((Boolean) quickSwitch.invoke(params)) {                 // deslizar entre apps
            Genie.stopFor(impl, "cambio rápido");
            return;
        }
        boolean starting = !Genie.running(impl);
        boolean fresh = !Genie.active();                             // ni siquiera otro genio en marcha

        Object ctx = animContext.get(impl);
        Object set = targetSet.invoke(ctx);                          // null en el arranque rápido
        SurfaceControl leash = null;
        Point pos = null;
        int task = -1;
        String pkg = null;
        if (set != null) {
            if ((Boolean) hasMultiTask.invoke(set)) {
                Genie.stopFor(impl, "varias ventanas");
                return;
            }
            Object target = firstTarget.invoke(set);
            // Apps excluidas: solo se mira al empezar (no se corta un genio ya en marcha).
            if (starting) pkg = packageOfTarget(target);
            if (starting && Exclude.any() && Exclude.genie(pkg)) {
                excluded(impl, type);
                return;
            }
            if (starting && Exclude.secure(pkg)) {
                secured(impl, type);
                return;
            }
            if (target != null) {
                leash = surface(targetLeash.get(target));
                pos = (Point) targetPosition.get(target);
                task = targetTask.getInt(target);
            }
            if (leash != null && !leash.isValid()) leash = null;
        }
        // Al abrir, el primer fotograma a veces llega sin ventana todavía (arranque rápido): entonces
        // vale el icono que se acaba de tocar.
        if (open && set == null && starting && Exclude.genie(touchedPkg)) {
            excluded(impl, type);
            return;
        }
        if (open && set == null && starting && Exclude.secure(touchedPkg)) {
            secured(impl, type);
            return;
        }
        if (open && pkg == null && starting) pkg = touchedPkg;
        if (!open && leash == null) {                                // cerrar sin ventana: nada
            reject(type, "sin ventana");
            return;
        }

        Object wp = windowParams.invoke(params);
        RectF start = (RectF) startRect.invoke(wp);
        RectF end = (RectF) targetRect.invoke(wp);
        Genie.Frame f = FRAME;
        if (bounds != null && !bounds.isEmpty()) f.full.set(bounds);
        else if (open && end != null) f.full.set(end);
        else if (start != null) f.full.set(start);
        else return;
        if (f.full.width() >= f.full.height()) {                     // solo en vertical
            Genie.stopFor(impl, "horizontal");
            return;
        }
        RectF icon = drag ? null : (open ? start : end);
        f.hasIcon = icon != null && !icon.isEmpty();
        if (f.hasIcon) f.icon.set(icon);
        else if (!drag) return;

        if (fresh) {
            // No empezar cuando la animación ya acaba (MIUI coloca la ventana al final con un
            // último fotograma fuera del muelle): al abrir, con la ventana ya grande; al cerrar,
            // ya en el icono.
            float pw = (cur.width() - (f.hasIcon ? f.icon.width() : 0f)) / Math.max(1f, f.full.width());
            if (open ? pw > 0.6f : (!drag && pw < 0.08f)) {
                // Tras una entrega temprana, al pintar la app su primera ventana MIUI lanza otra
                // apertura de la misma tarea que empieza al ~96 % y redondeada: se vería el escritorio
                // borroso y la ventana creciendo oscura. La dejamos en su estado final (pantalla
                // completa y opaca) en vez de rechazarla fotograma a fotograma.
                if (open && Genie.justHandedBack(task)) {
                    cur.set(f.full);
                    forceOpaque = true;
                    if (Genie.firstTailLog()) Log.i("genio: cola de MIUI tras la entrega, a pantalla completa");
                    return;
                }
                reject(type, "la animación ya está acabando (anchura " + Math.round(pw * 100) + "%)");
                return;
            }
        }
        f.key = impl;
        f.open = open;
        f.leash = leash;
        f.taskId = task;
        f.pkg = pkg;
        f.originX = pos == null ? 0 : pos.x;
        f.originY = pos == null ? 0 : pos.y;
        f.cur.set(cur);
        f.radius = (Float) outerRadius.invoke(radii);
        f.root = null;
        f.exclude = null;
        f.iconDrawable = null;
        f.targetView = null;
        f.bg = 0;
        boolean wantIcon = f.hasIcon && (starting || Genie.needsIcon(impl));
        // MIUI fija el color del velo (el de la ventana de inicio de la app) cuando el sistema
        // responde a la apertura, unos fotogramas después de empezar: hasta tenerlo, se relee.
        boolean wantShade = open && (starting || Genie.needsShade(impl));
        if (starting || wantIcon || wantShade) {
            Object icons = iconsOf(ctx);
            Object first = icons != null && Array.getLength(icons) > 0 ? Array.get(icons, 0) : null;
            if (starting) {
                f.root = launcherSurface();
                if (f.root == null) {
                    reject(type, "sin superficie del launcher");
                    return;
                }
                f.exclude = iconLayers(icons);
            }
            if (first != null && shade != null && (starting || wantShade)) f.bg = (Integer) shade.invoke(first);
            // El icono solo cuando ya se sabe cuál es (al cerrar, al soltar el dedo).
            if (wantIcon && first != null) f.iconDrawable = copy(drawableOf(first));
        }
        if (!open && f.hasIcon && (starting || wantIcon || Genie.needsTarget(impl))) f.targetView = currentTargetView();
        Genie.frame(f);
        // Al cerrar, la ventana real espera quieta y opaca a que el genio se vea (ver Session.hold).
        if (!open && !drag && Genie.holdClose(impl, cur)) forceOpaque = true;
        // Al abrir, el icono flotante de MIUI espera quieto a que salga el genio (ver Genie.holdOpen).
        if (open && f.hasIcon && Genie.holdOpen(impl)) {
            cur.set(f.icon);
            heldIcon = new RectF(f.icon);
            heldIconMs = android.os.SystemClock.uptimeMillis();
        }
        // Al final de abrir, la ventana real (oculta bajo el genio) se coloca ya a pantalla completa y
        // opaca. Al devolverla a MIUI (entrega temprana) se enseña tal como la dejó su último
        // fotograma: con su muelle, más lento que el nuestro, estaba al ~97 % y redondeada, y se veía
        // un salto atrás de uno o dos fotogramas antes de la cola a pantalla completa (vídeo del
        // 19/12/2026: «un movimiento rígido al final de abrir»). f.cur ya tiene la copia de MIUI.
        if (open && Genie.forceFull(impl)) {
            cur.set(f.full);
            forceOpaque = true;
        }
    }

    /** Dónde debe quedarse quieto el icono flotante en este fotograma (null = que siga). Ver holdIcon. */
    private static volatile RectF heldIcon;
    /** Cuándo se puso heldIcon: si MIUI deja de mandar fotogramas, el icono no se queda parado para siempre. */
    private static volatile long heldIconMs;

    /** Paquete del último icono del escritorio que se ha tocado. */
    private static volatile String touchedPkg;

    /** ¿La app que se acaba de tocar se abre sin genio (excluida, en pausa o protegida)? */
    static boolean plainOpen() {
        return Exclude.genie(touchedPkg) || Exclude.secure(touchedPkg);
    }

    /** Coste de nuestros hooks por fotograma (solo hilo de animación de MIUI). */
    private static long hookNs, hookMaxNs, applyNs;
    private static int hookFrames;

    private static boolean pushFailed;
    /** Solo se usa en el hilo de animación de MIUI. */
    private static final RectF PUSH_FULL = new RectF();

    /** Pasa el fotograma a {@link IconPush}: pantalla completa e icono, igual que para el genio. */
    private static void push(Object impl, boolean open, boolean drag, RectF cur, Rect bounds) {
        try {
            Object params = currentParams.invoke(impl);
            if (params == null || (Boolean) quickSwitch.invoke(params)) return;
            Object wp = windowParams.invoke(params);
            RectF start = (RectF) startRect.invoke(wp);
            RectF end = (RectF) targetRect.invoke(wp);
            if (bounds != null && !bounds.isEmpty()) PUSH_FULL.set(bounds);
            else if (open && end != null) PUSH_FULL.set(end);
            else if (start != null) PUSH_FULL.set(start);
            else return;
            if (PUSH_FULL.width() >= PUSH_FULL.height() || (start != null && start.width() > start.height())) {
                IconPush.settle();                                         // en horizontal: que vuelvan ya
                return;
            }
            // La vista raíz del launcher, de él mismo: así va aunque no se haya tocado un icono
            // (en la 3.1.0 solo se sabía al tocar uno, y solo con el genio puesto).
            if (IconPush.needsRoot()) {
                Object l = getLauncher.invoke(null);
                if (l != null) IconPush.setRoot((View) rootView.invoke(l));
            }
            IconPush.frame(cur, drag ? null : (open ? start : end), PUSH_FULL);
        } catch (Throwable e) {
            if (!pushFailed) Log.e("empujar iconos: fotograma", e);
            pushFailed = true;
            IconPush.settle();
        }
    }

    private static void iconHome(View v) {
        try {
            IconPush.home(v);
        } catch (Throwable e) {
            Log.e("empujar iconos: icono tocado", e);
        }
    }

    private static void excluded(Object impl, String type) {
        // En el registro se distingue la pausa (tile) de una app de la lista: si no, un usuario
        // con la pausa puesta parecería tener todas sus apps excluidas.
        String why = Exclude.paused ? "HyperSpring en pausa" : "app excluida por el usuario";
        Genie.stopFor(impl, why);
        reject(type, why);
    }

    /**
     * App protegida (FLAG_SECURE): sus capturas salen negras, así que va con la animación normal
     * de MIUI, que sí enseña la ventana de verdad. Se aprende la primera vez (ver Genie.Session).
     */
    private static void secured(Object impl, String type) {
        Genie.stopFor(impl, "app protegida contra capturas");
        reject(type, "app protegida contra capturas");
    }

    /** Paquete de una ventana del conjunto de MIUI (su campo, o la tarea del sistema). */
    private static String packageOfTarget(Object target) {
        if (target == null) return null;
        try {
            Object p = XposedHelpers.getObjectField(target, "packageName");
            if (p instanceof String) return (String) p;
        } catch (Throwable ignored) {
        }
        try {
            Object rat = XposedHelpers.getObjectField(target, "target");
            Object info = rat == null ? null : XposedHelpers.getObjectField(rat, "taskInfo");
            Object base = info == null ? null : XposedHelpers.getObjectField(info, "baseActivity");
            return base instanceof android.content.ComponentName ? ((android.content.ComponentName) base).getPackageName() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Ventana que anima este animador (o null). */
    private static SurfaceControl windowOf(Object impl) {
        try {
            Object set = targetSet.invoke(animContext.get(impl));
            Object target = set == null ? null : firstTarget.invoke(set);
            SurfaceControl sc = target == null ? null : surface(targetLeash.get(target));
            return sc != null && sc.isValid() ? sc : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Motivo por el que un fotograma no lleva genio; se anota una vez por tipo y motivo. */
    private static void reject(String type, String why) {
        if (SEEN.add(type + why)) Log.i("sin genio en " + type + ": " + why);
    }

    /** Superficie de la ventana del launcher (padre de nuestra capa). */
    private static SurfaceControl launcherSurface() throws Throwable {
        Object launcher = getLauncher.invoke(null);
        if (launcher == null) return null;
        SurfaceControl sc = surface(surfaceOfView.invoke(null, rootView.invoke(launcher)));
        return sc != null && sc.isValid() ? sc : null;
    }

    /** Capas del icono flotante de MIUI: se excluyen de la captura de la ventana. */
    private static SurfaceControl[] iconLayers(Object icons) throws Throwable {
        List<SurfaceControl> out = new ArrayList<>();
        if (iconSurface == null) return out.toArray(new SurfaceControl[0]);
        for (int i = 0, n = icons == null ? 0 : Array.getLength(icons); i < n; i++) {
            SurfaceControl sc = surface(iconSurface.invoke(Array.get(icons, i)));
            if (sc != null && sc.isValid()) out.add(sc);
        }
        return out.toArray(new SurfaceControl[0]);
    }

    /** Icono de la app tal como lo tiene el icono flotante de MIUI (campo mDrawable). */
    private static Drawable drawableOf(Object floating) {
        Class<?> c = floating.getClass();
        try {
            Field f;
            synchronized (DRAWABLE) {
                f = DRAWABLE.get(c);
                if (f == null && !DRAWABLE.containsKey(c)) {
                    try {
                        f = field(c, "mDrawable");
                    } catch (Throwable ignored) {
                    }
                    DRAWABLE.put(c, f);
                }
            }
            return f == null ? null : (Drawable) f.get(floating);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Copia propia: el original lo dibuja el launcher en su hilo y no se debe tocar desde otro. */
    private static Drawable copy(Drawable d) {
        if (d == null) return null;
        Drawable.ConstantState cs = d.getConstantState();
        return cs == null ? null : cs.newDrawable().mutate();
    }

    private static SurfaceControl surface(Object compat) throws IllegalAccessException {
        return compat == null ? null : (SurfaceControl) compatSurface.get(compat);
    }

    /**
     * Busca en el contexto de la animación los iconos flotantes. En HyperOS 3 es
     * {@code getFloatingIcons()} (un array); en launchers más antiguos (HyperOS 2, #58) no existe y
     * puede haber otro método o un campo con un icono suelto o un array. Se mira por el tipo, no
     * por el nombre, y en la clase y sus padres.
     */
    private static Member findIcons(Class<?> ctx, Class<?> floating) {
        try {
            return method(ctx, "getFloatingIcons");
        } catch (Throwable ignored) {
        }
        for (Class<?> c = ctx; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : XposedHelpers.declaredMethods(c)) {
                if (m.getParameterCount() == 0 && iconType(m.getReturnType(), floating)) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        for (Class<?> c = ctx; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()) && iconType(f.getType(), floating)) {
                        f.setAccessible(true);
                        return f;
                    }
                }
            } catch (Throwable ignored) {                                // un campo de una clase que no existe
            }
        }
        return null;
    }

    private static boolean iconType(Class<?> t, Class<?> floating) {
        if (t.isArray()) t = t.getComponentType();
        return floating.isAssignableFrom(t);
    }

    /** Los iconos flotantes como array (aunque el launcher tenga uno suelto), o null. */
    private static Object iconsOf(Object ctx) throws Throwable {
        Member m = floatingIcons;
        if (m == null || ctx == null) return null;
        Object v = m instanceof Method ? ((Method) m).invoke(ctx) : ((Field) m).get(ctx);
        if (v == null || v.getClass().isArray()) return v;
        Object[] one = (Object[]) Array.newInstance(v.getClass(), 1);
        one[0] = v;
        return one;
    }

    /** Como {@link #method}, pero null si el launcher no lo tiene. */
    static Method optMethod(Class<?> c, String name, Class<?>... types) {
        try {
            return method(c, name, types);
        } catch (Throwable t) {
            return null;
        }
    }

    static Method method(Class<?> c, String name, Class<?>... types) {
        Method m = XposedHelpers.findMethodExact(c, name, types);
        m.setAccessible(true);
        return m;
    }

    static Field field(Class<?> c, String name) {
        Field f = XposedHelpers.findField(c, name);
        f.setAccessible(true);
        return f;
    }

    private WindowAnim() {
    }
}
