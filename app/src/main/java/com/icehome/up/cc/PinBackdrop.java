package com.icehome.up.cc;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Fondo nítido y poco oscuro detrás del teclado PIN de la pantalla de bloqueo.
 *
 * <p>Por qué: las teclas de cristal ({@link PinGlass}) doblan la foto del fondo, pero HyperOS
 * desenfoca y oscurece mucho el fondo del bouncer (la pantalla del PIN), y un cristal sobre una
 * mancha borrosa no se ve. iOS deja la foto casi nítida. Se toca en tres sitios de SystemUI de
 * HyperOS 3 (nombres sacados de un módulo que funciona en este móvil):
 * <ul>
 *   <li>{@code KeyguardPanelViewController.needWallPagerBlur}: se devuelve false (sin desenfoque
 *       del fondo de pantalla).</li>
 *   <li>{@code KeyguardPanelViewController.setBouncerShowingFraction$default}: su argumento 1 es la
 *       fracción con la que se desenfoca el fondo del bouncer; se pone a 0.</li>
 *   <li>{@code ScrimState.BOUNCER.prepare}: tras prepararse, se fija cuánto oscurece el velo de
 *       detrás ({@code mBehindAlpha}) con el ajuste de oscurecer.</li>
 * </ul>
 * Cada uno se engancha por separado: si en otra versión de HyperOS falta uno, se anota y los
 * demás siguen. Solo actúa con el teclado de cristal activo y «Fondo nítido» encendido; los hooks
 * leen los ajustes en cada llamada, así que se aplica la próxima vez que aparece el teclado.
 * Nunca lanzan excepciones: un fallo aquí no puede romper SystemUI.
 */
public final class PinBackdrop {

    /** ¿Hay que quitar el desenfoque ahora? Mira dos campos: barato. */
    private static boolean active() {
        return PinGlass.enabled && PinGlass.clear;
    }

    public static void install(ClassLoader cl) {
        // Cada pieza en su try/catch: si una no existe, las otras siguen.
        Class<?> panel = null;
        try {
            panel = XposedHelpers.findClassIfExists("com.android.keyguard.panel.KeyguardPanelViewController", cl);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("fondo nítido del PIN (panel)", t);
        }
        if (panel == null) {
            com.icehome.up.telon.Log.i("fondo nítido del PIN: no está KeyguardPanelViewController");
        } else {
            hookPanel(panel);
        }
        try {
            hookTouch(cl);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (toque)", t);
        }
        try {
            hookScrim(cl);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("fondo nítido del PIN (velo)", t);
        }
    }

    private static void hookPanel(Class<?> panel) {
        boolean blur = false, fraction = false;
        try {
            for (Method m : XposedHelpers.declaredMethods(panel)) {
                if (m.getName().equals("needWallPagerBlur") && m.getParameterTypes().length == 0
                        && !Modifier.isAbstract(m.getModifiers())) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            try {
                                // Con el resultado puesto, el original ni se ejecuta.
                                if (active()) p.setResult(Boolean.FALSE);
                            } catch (Throwable t) {
                                com.icehome.up.telon.Log.e("fondo nítido del PIN (needWallPagerBlur)", t);
                            }
                        }
                    });
                    blur = true;
                }
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("fondo nítido del PIN (needWallPagerBlur)", t);
        }
        if (!blur) com.icehome.up.telon.Log.i("fondo nítido del PIN: no está needWallPagerBlur");

        try {
            for (Method m : XposedHelpers.declaredMethods(panel)) {
                if (m.getName().equals("setBouncerShowingFraction$default") && !Modifier.isAbstract(m.getModifiers())) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            try {
                                // Es el método sintético de Kotlin con valores por defecto: el
                                // argumento 0 es el controlador (método estático) y el 1 la
                                // fracción que gobierna el desenfoque del bouncer.
                                if (p.args != null && p.args.length > 1 && p.args[1] instanceof Float) {
                                    // La ficha de cristal necesita la fracción REAL, así que se avisa
                                    // antes de ponerla a 0. Lleva su propio try/catch y sus interruptores.
                                    LockSheet.onFraction(p.args[0], (Float) p.args[1]);
                                    if (active()) p.args[1] = 0f;
                                }
                            } catch (Throwable t) {
                                com.icehome.up.telon.Log.e("fondo nítido del PIN (fracción)", t);
                            }
                        }
                    });
                    fraction = true;
                }
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("fondo nítido del PIN (fracción)", t);
        }
        if (!fraction) com.icehome.up.telon.Log.i("fondo nítido del PIN: no está setBouncerShowingFraction$default");
        LockSheet.hookInstalled(fraction);
    }

    /**
     * Engancha {@code dispatchTouchEvent} de la vista raíz de la ventana del panel para que la
     * ficha de cristal siga al dedo (solo observa el toque). Si la clase no declara el método
     * (lo hereda de ViewGroup), se engancha el de ViewGroup, pero el filtro {@code skip} deja
     * pasar solo a la raíz conocida: barato para las demás vistas.
     */
    private static void hookTouch(ClassLoader cl) {
        Class<?> win = XposedHelpers.findClassIfExists("com.android.systemui.shade.NotificationShadeWindowView", cl);
        if (win == null) win = XposedHelpers.findClassIfExists("com.android.systemui.statusbar.phone.NotificationShadeWindowView", cl);
        Method target = null;
        boolean generic = false;
        if (win != null) {
            // El método puede estar declarado en la clase o en un padre que no sea ViewGroup/View.
            for (Class<?> c = win; c != null && c != android.view.ViewGroup.class && c != android.view.View.class && target == null; c = c.getSuperclass()) {
                for (Method m : XposedHelpers.declaredMethods(c)) {
                    Class<?>[] pt = m.getParameterTypes();
                    if (m.getName().equals("dispatchTouchEvent") && pt.length == 1
                            && pt[0] == android.view.MotionEvent.class && !Modifier.isAbstract(m.getModifiers())) {
                        target = m;
                        break;
                    }
                }
            }
        }
        if (target == null) {
            try {
                target = android.view.ViewGroup.class.getDeclaredMethod("dispatchTouchEvent", android.view.MotionEvent.class);
                generic = true;
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("ficha de cristal (dispatchTouchEvent)", t);
                return;
            }
            com.icehome.up.telon.Log.i("ficha de cristal: " + (win == null ? "no está NotificationShadeWindowView" : "NotificationShadeWindowView no declara dispatchTouchEvent")
                    + "; se engancha el de ViewGroup (solo actúa en la raíz del panel)");
        }
        LockSheet.setFallbackHook(generic);
        XposedBridge.hookMethod(target, new XC_MethodHook() {
            @Override
            protected boolean skip(Object self) {
                return LockSheet.skipTouch(self);                       // apagado o no es la raíz: ni se crean datos de la llamada
            }

            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    // Solo se observa: el toque sigue su camino sin cambios.
                    if (p.args != null && p.args.length > 0 && p.args[0] instanceof android.view.MotionEvent) {
                        LockSheet.onTouch(p.thisObject, (android.view.MotionEvent) p.args[0]);
                    }
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("ficha de cristal (toque)", t);
                }
            }
        });
        com.icehome.up.telon.Log.i("ficha de cristal: toque enganchado en " + target.getDeclaringClass().getName());
    }

    private static void hookScrim(ClassLoader cl) {
        Class<?> scrim = XposedHelpers.findClassIfExists("com.android.systemui.statusbar.phone.ScrimState", cl);
        if (scrim == null || !scrim.isEnum()) {
            com.icehome.up.telon.Log.i("fondo nítido del PIN: no está ScrimState");
            return;
        }
        // El mismo gancho para la clase base y, si la hay, para la subclase de BOUNCER: una
        // constante con cuerpo propio (ScrimState$N) puede sobrescribir prepare, y entonces
        // enganchar solo la base no se llega a ejecutar nunca.
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (!active() || !(p.thisObject instanceof Enum)) return;
                    // Cada constante del enum puede tener su propia clase anónima: se
                    // reconoce por el nombre, no por la clase.
                    if (!"BOUNCER".equals(((Enum<?>) p.thisObject).name())) return;
                    float d = Math.max(0f, Math.min(0.9f, PinGlass.dim));
                    setField(p.thisObject, "mBehindAlpha", d);
                    setField(p.thisObject, "mBehindTint", 0xFF000000);
                    if (!appliedLogged) {
                        appliedLogged = true;
                        com.icehome.up.telon.Log.i("fondo nítido del PIN: velo aplicado en " + p.thisObject.getClass().getName());
                    }
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("fondo nítido del PIN (velo)", t);
                }
            }
        };
        boolean any = hookPrepare(scrim, hook);
        try {
            Object[] consts = scrim.getEnumConstants();
            if (consts != null) {
                for (Object o : consts) {
                    if (!"BOUNCER".equals(((Enum<?>) o).name())) continue;
                    Class<?> sub = o.getClass();
                    if (sub != scrim) any |= hookPrepare(sub, hook);
                }
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("fondo nítido del PIN (subclase de BOUNCER)", t);
        }
        if (!any) com.icehome.up.telon.Log.i("fondo nítido del PIN: no está ScrimState.prepare");
    }

    /** Para anotar una sola vez en el registro que el velo se aplica de verdad. */
    private static volatile boolean appliedLogged;

    /** Engancha los {@code prepare} que declara la clase (no los abstractos). */
    private static boolean hookPrepare(Class<?> c, XC_MethodHook hook) {
        boolean any = false;
        for (Method m : XposedHelpers.declaredMethods(c)) {
            if (!m.getName().equals("prepare") || Modifier.isAbstract(m.getModifiers())) continue;
            try {
                XposedBridge.hookMethod(m, hook);
                any = true;
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("fondo nítido del PIN (enganchar prepare)", t);
            }
        }
        return any;
    }

    /** Pone un campo float o int buscándolo también en las clases padre (la constante puede ser una subclase). */
    private static void setField(Object o, String name, Object value) throws Exception {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                if (value instanceof Float) f.setFloat(o, (Float) value);
                else f.setInt(o, (Integer) value);
                return;
            } catch (NoSuchFieldException ignored) {
            }
        }
        com.icehome.up.telon.Log.i("fondo nítido del PIN: no está el campo " + name);
    }

    private PinBackdrop() {
    }
}
