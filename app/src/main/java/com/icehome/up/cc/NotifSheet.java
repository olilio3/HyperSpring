package com.icehome.up.cc;

import android.app.KeyguardManager;
import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.Display;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import com.icehome.up.telon.Log;
import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;

/**
 * Centro de notificaciones como el del iPhone (primera versión, en pruebas).
 *
 * <h3>Qué se ve</h3>
 * Al bajar las notificaciones con el móvil desbloqueado, una lámina de cristal del tamaño de la
 * pantalla baja pegada al dedo, con toda la lista encima. A través se ve el escritorio nítido y
 * algo oscurecido; solo el canto lo dobla. Abierta del todo, aparece detrás el fondo de bloqueo.
 * Al cerrar, sube con el dedo.
 *
 * <h3>Cómo está hecho</h3>
 * <ul>
 *   <li><b>Seguir al dedo.</b> HyperOS abre el panel a los 200 px y anima el resto él solo. Aquí se
 *       lee la altura que le llega del dedo ({@code setExpandHeight}), que no tiene tope, y con ella
 *       se calcula {@code edge}: la altura del borde de abajo de la lámina.</li>
 *   <li><b>Contenido.</b> La lista, la cabecera y el botón de borrar se desplazan {@code edge - H} px
 *       con su matriz de animación (HyperOS usa translationY: no se le pisa).</li>
 *   <li><b>Frenar a HyperOS.</b> Mientras manda la lámina, las tarjetas se quedan en su posición de
 *       reposo y el fondo no se desenfoca.</li>
 *   <li><b>Reloj y placas.</b> La hora es la de la pantalla de bloqueo, pintada en una imagen; las
 *       placas de las tarjetas se pintan aquí porque las de HyperOS usan el desenfoque que
 *       apagamos.</li>
 *   <li><b>Estados.</b> IDLE → DRAG_OPEN (el dedo manda) → SETTLE (muelle) → OPEN → DRAG_CLOSE.</li>
 * </ul>
 *
 * Todo corre en el hilo principal salvo las dos imágenes (foto y fondo de bloqueo), que se preparan
 * en un hilo propio. Nada de aquí puede lanzar: un fallo en SystemUI activa el modo seguro.
 */
public final class NotifSheet {

    /** Ajuste {@code telon_nc_sheet} (ya con la pausa). Lo asigna telon.Tune.reload. */
    public static volatile boolean enabled;
    /** Ajuste {@code telon_nc_clock}: el reloj de bloqueo arriba de las notificaciones. */
    public static volatile boolean clockOn = true;

    private static volatile boolean installed, broken;
    private static int failures;                                        // con 5 se apaga hasta reiniciar

    /** ¿Manda la lámina? PanelChain lo mira para no mover las mismas notificaciones. */
    public static boolean on() {
        return installed && enabled && !broken;
    }

    // ---------------------------------------------------------------- estado (hilo principal)

    private static final int IDLE = 0, DRAG_OPEN = 1, SETTLE = 2, OPEN = 3, DRAG_CLOSE = 4;
    private static final String[] NAMES = {"IDLE", "DRAG_OPEN", "SETTLE", "OPEN", "DRAG_CLOSE"};
    private static int state = IDLE;

    private static float edge;                                          // borde de abajo de la lámina: 0..H
    private static float dragOff;                                       // para coger al vuelo sin salto
    private static float openY;                                         // altura en la que empezó el dedo al abrir
    private static float wp;                                            // opacidad del fondo de bloqueo
    private static float wpGoal, wpMs = 100f;
    private static boolean suspended;                                   // deslizando de lado al centro de control
    private static boolean rejected;                                    // este gesto se decidió que es de HyperOS

    private static WeakReference<Object> ctrlRef;                       // NotificationPanelExpandController
    private static WeakReference<View> stackRef, rootRef, hostRef;      // lista, ventana y vista que dibuja
    @SuppressWarnings("unchecked")
    private static final WeakReference<View>[] MOVERS = new WeakReference[3];
    private static final Matrix MOVE_M = new Matrix();                  // Android copia sus valores: se reutiliza

    private static int inFinish, inShow, inHide;                        // HyperOS llama a setExpandHeight por dentro
    private static float downY;
    private static long downAt;
    private static long visibleFalseAt;

    private static Handler mainHandler;

    private static Handler mh() {
        if (mainHandler == null) mainHandler = new Handler(Looper.getMainLooper());
        return mainHandler;
    }

    private static boolean main() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    /** ¿Toca frenar a HyperOS? */
    private static boolean holding() {
        return state == DRAG_OPEN || state == SETTLE || state == DRAG_CLOSE;
    }

    private static void setState(int s) {
        if (s == state) return;
        Log.i("centro de notificaciones: " + NAMES[state] + " -> " + NAMES[s] + " @" + SystemClock.uptimeMillis());
        state = s;
        if (s != IDLE) watchRows();
        if (s != OPEN) mh().removeCallbacks(MINUTE);
    }

    private static void fail(String where, Throwable t) {
        try {
            failures++;
            Log.e("centro de notificaciones (" + where + ", fallo " + failures + ")", t);
            if (failures >= 5 && !broken) {
                broken = true;
                Log.w("centro de notificaciones: apagado por fallos hasta reiniciar la interfaz");
            }
            reset("fallo");
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- instalación

    public static void install(ClassLoader cl) {
        StringBuilder found = new StringBuilder("centro de notificaciones: hooks");
        try {
            hookStack(cl, found);
        } catch (Throwable t) {
            Log.e("centro de notificaciones (lista)", t);
        }
        try {
            installed = hookController(cl, found);
        } catch (Throwable t) {
            Log.e("centro de notificaciones (controlador)", t);
        }
        try {
            hookTouch(cl, found);
        } catch (Throwable t) {
            Log.e("centro de notificaciones (toque)", t);
        }
        try {
            hookBlur(cl, found);
        } catch (Throwable t) {
            Log.e("centro de notificaciones (desenfoque)", t);
        }
        try {
            hookCards(cl, found);
        } catch (Throwable t) {
            Log.e("centro de notificaciones (tarjetas)", t);
        }
        try {
            hookSwitch(cl, found);
        } catch (Throwable t) {
            Log.e("centro de notificaciones (cambio de lado)", t);
        }
        try {
            hookList(cl, found);
        } catch (Throwable t) {
            Log.e("centro de notificaciones (margen de la lista)", t);
        }
        try {
            hookFinger(cl, found);
        } catch (Throwable t) {
            Log.e("centro de notificaciones (dedo en la ventana)", t);
        }
        Log.i(found.toString());
        if (!installed) Log.w("centro de notificaciones: sin el controlador no se hace nada");
    }

    /** La lista de notificaciones: por ella se llega a la ventana. */
    private static void hookStack(ClassLoader cl, StringBuilder found) {
        Class<?> c = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout", cl);
        if (c == null) {
            found.append(" [sin NotificationStackScrollLayout]");
            return;
        }
        final View.OnAttachStateChangeListener watch = new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                try {
                    adopt(v);
                } catch (Throwable t) {
                    fail("ventana", t);
                }
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                try {
                    if (stackRef != null && stackRef.get() == v) reset("la ventana se quitó");
                } catch (Throwable t) {
                    fail("ventana fuera", t);
                }
            }
        };
        XposedBridge.hookAllConstructors(c, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    View v = (View) p.thisObject;
                    stackRef = new WeakReference<>(v);
                    v.addOnAttachStateChangeListener(watch);
                } catch (Throwable t) {
                    fail("lista", t);
                }
            }
        });
        found.append(" lista");
    }

    /** La lista acaba de entrar en una ventana: se apunta y se prepara el fondo de bloqueo. */
    private static void adopt(View stack) {
        View root = stack.getRootView();
        if (root == null || !root.getClass().getName().endsWith("NotificationShadeWindowView")) return;
        stackRef = new WeakReference<>(stack);
        rootRef = new WeakReference<>(root);
        if (on()) {
            // Aún sin medir: se espera al primer diseño.
            root.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        View r = rootRef == null ? null : rootRef.get();
                        if (r != null) Images.wallpaper(r);
                    } catch (Throwable t) {
                        fail("fondo de bloqueo", t);
                    }
                }
            });
        }
    }

    private static boolean isBool(Method m) {
        Class<?>[] pt = m.getParameterTypes();
        return pt.length == 1 && pt[0] == boolean.class;
    }

    private static boolean named(Method m, String name) {
        return m.getName().equals(name) || m.getName().startsWith(name + "$");
    }

    private static boolean hookController(ClassLoader cl, StringBuilder found) {
        Class<?> c = XposedHelpers.findClassIfExists("com.android.systemui.shade.NotificationPanelExpandController", cl);
        if (c == null) {
            found.append(" [sin NotificationPanelExpandController]");
            return false;
        }
        boolean height = false, finish = false;
        for (Method m : XposedHelpers.declaredMethods(c)) {
            if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())) continue;
            String n = m.getName();
            if (n.startsWith("setExpandHeight") && m.getParameterCount() == 1 && m.getParameterTypes()[0] == float.class) {
                height = true;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        try {
                            ctrlRef = new WeakReference<>(p.thisObject);
                            // Antes del original: así el desenfoque y las tarjetas ya se frenan en esta llamada.
                            if (inFinish + inShow + inHide == 0 && main()) finger((Float) p.args[0]);
                        } catch (Throwable t) {
                            fail("dedo", t);
                        }
                    }
                });
            } else if (n.startsWith("setVisible") && isBool(m)) {
                found.append(' ').append(n);
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            if (main()) visible((Boolean) p.args[0]);
                        } catch (Throwable t) {
                            fail("visible", t);
                        }
                    }
                });
            } else if (n.startsWith("onExpandFinish")) {
                finish = true;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        inFinish++;
                        try {
                            // Antes del original: él mismo puede llamar a hide(true), que hay que parar.
                            if (main() && state == DRAG_CLOSE && !fingerDown) decideClose(velocity());
                        } catch (Throwable t) {
                            fail("decidir", t);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        if (inFinish > 0) inFinish--;
                        try {
                            ctrlRef = new WeakReference<>(p.thisObject);
                            if (main()) released();
                        } catch (Throwable t) {
                            fail("soltar", t);
                        }
                    }
                });
            } else if ((named(m, "show") || named(m, "hide")) && isBool(m)) {
                final boolean show = named(m, "show");
                found.append(' ').append(n);
                m.setAccessible(true);
                if (show) showMethod = m;
                else hideMethod = m;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (show) inShow++;
                        else inHide++;
                        try {
                            ctrlRef = new WeakReference<>(p.thisObject);
                            if (!main()) return;
                            if (show) {
                                shown((Boolean) p.args[0]);
                            } else if ((Boolean) p.args[0] && SystemClock.uptimeMillis() < blockHideUntil) {
                                p.setResult(null);                      // hemos decidido que se queda abierta
                            } else {
                                hidden((Boolean) p.args[0]);
                            }
                        } catch (Throwable t) {
                            fail(show ? "show" : "hide", t);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        if (show) {
                            if (inShow > 0) inShow--;
                        } else if (inHide > 0) {
                            inHide--;
                        }
                    }
                });
            }
        }
        // Los métodos pequeños pueden estar incrustados en quien los llama: sin esto el hook no salta.
        Deopt.all(c);
        found.append(height ? " altura" : " [sin setExpandHeight]").append(finish ? " soltar" : " [sin onExpandFinish]");
        return height && finish;
    }

    /** El dedo que empieza en la barra de estado: de aquí sale la altura de partida. */
    private static void hookTouch(ClassLoader cl, StringBuilder found) {
        Class<?> c = XposedHelpers.findClassIfExists("com.android.systemui.shade.NotificationPanelViewControllerInjector", cl);
        int n = 0;
        if (c != null) XposedBridge.hookAllConstructors(c, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                injectorRef = new WeakReference<>(p.thisObject);
            }
        });
        if (c != null) for (Method m : XposedHelpers.declaredMethods(c)) {
            if (!m.getName().startsWith("handleExternalTouch") || m.getParameterCount() != 1
                    || m.getParameterTypes()[0] != MotionEvent.class) continue;
            n++;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        MotionEvent e = (MotionEvent) p.args[0];
                        if (e == null || e.getActionMasked() != MotionEvent.ACTION_DOWN || !main()) return;
                        injectorRef = new WeakReference<>(p.thisObject);
                        downY = e.getRawY();
                        downAt = SystemClock.uptimeMillis();
                        rejected = false;
                        View root = rootRef == null ? null : rootRef.get();
                        // La foto se pide ya al tocar (mitad izquierda = notificaciones) para que
                        // esté lista cuando la lámina empiece a bajar.
                        if (state == IDLE && root != null && e.getRawX() < root.getWidth() / 2f && allowed(root)) {
                            Images.wallpaper(root);
                            Images.photo(root);
                            Images.clock(root);
                        }
                    } catch (Throwable t) {
                        fail("toque", t);
                    }
                }
            });
        }
        if (n > 0) Deopt.all(c);
        found.append(n > 0 ? " toque" : " [sin handleExternalTouch]");
    }

    // ------------------------------------------------------------------ desenfoque

    private static WeakReference<Object> blurRef;
    private static Method blurMethod;
    private static float blurRatio;                                     // lo último que pidió HyperOS
    private static boolean blurAnimate, blurBlocked, blurReplaying;

    private static void hookBlur(ClassLoader cl, StringBuilder found) {
        Class<?> c = XposedHelpers.findClassIfExists("com.android.systemui.shade.NotificationPanelBlurAnimator", cl);
        int n = 0;
        if (c != null) for (Method m : XposedHelpers.declaredMethods(c)) {
            if (!m.getName().startsWith("updateBlurRatio") || Modifier.isStatic(m.getModifiers())
                    || m.getParameterCount() != 2 || m.getParameterTypes()[0] != float.class
                    || m.getParameterTypes()[1] != boolean.class) continue;
            n++;
            m.setAccessible(true);
            blurMethod = m;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (blurRef == null || blurRef.get() != p.thisObject) blurRef = new WeakReference<>(p.thisObject);
                        if (!blurReplaying) {
                            blurRatio = (Float) p.args[0];
                            blurAnimate = (Boolean) p.args[1];
                        }
                        if (state != IDLE && !suspended) {
                            p.args[0] = 0f;
                            blurBlocked = true;
                        }
                    } catch (Throwable t) {
                        fail("desenfoque", t);
                    }
                }
            });
        }
        if (n > 0) Deopt.all(c);
        found.append(n > 0 ? " desenfoque" : " [sin updateBlurRatio]");
    }

    /** Llama nosotros a updateBlurRatio (sin que cuente como petición de HyperOS). */
    private static void replayBlur(float ratio, boolean animate) {
        Object o = blurRef == null ? null : blurRef.get();
        if (o == null || blurMethod == null) return;
        blurReplaying = true;
        try {
            blurMethod.invoke(o, ratio, animate);
        } catch (Throwable t) {
            Log.e("centro de notificaciones (devolver el desenfoque)", t);
        } finally {
            blurReplaying = false;
        }
    }

    // ------------------------------------------------------------------ tarjetas

    private static final String[] CARD_FIELDS = {"expandAlpha", "expandScale", "expandTransX", "expandTransY",
            "smallTransY", "bigTransY"};
    /** En reposo (panel abierto) los cuatro primeros son progresos al 100 % y los dos últimos desplazamientos a 0. */
    private static final float[] REST = {1f, 1f, 1f, 1f, 0f, 0f};
    private static Field[] cardFields;
    private static final float[] cardSeen = new float[6];               // lo último que quería poner HyperOS
    private static boolean cardAny, cardNoted;

    private static void hookCards(ClassLoader cl, StringBuilder found) {
        Class<?> c = XposedHelpers.findClassIfExists("com.android.systemui.shade.MiuiPanelAnimValueObjectImpl", cl);
        int n = 0;
        if (c != null) for (Method m : XposedHelpers.declaredMethods(c)) {
            if (!m.getName().startsWith("scheduleUpdate") || Modifier.isStatic(m.getModifiers())
                    || m.getParameterCount() != 0) continue;
            n++;
            // Ojo: al empezar DRAG_OPEN puede haber tarjetas cuyo Folme aún no ha llamado aquí; no
            // se fuerza, se corrigen en cuanto llaman.
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected boolean skip(Object self) {
                    return !(holding() || (state == OPEN && !cardNoted));
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        Field[] f = cardFields;
                        if (f == null) {
                            f = new Field[CARD_FIELDS.length];
                            for (int i = 0; i < f.length; i++) {
                                f[i] = XposedHelpers.findField(p.thisObject.getClass(), CARD_FIELDS[i]);
                            }
                            cardFields = f;
                        }
                        boolean force = holding();
                        for (int i = 0; i < f.length; i++) {
                            if (!cardNoted) cardSeen[i] = f[i].getFloat(p.thisObject);
                            if (force) f[i].setFloat(p.thisObject, REST[i]);
                        }
                        cardAny = true;
                    } catch (Throwable t) {
                        fail("tarjetas", t);
                    }
                }
            });
        }
        if (n > 0) Deopt.all(c);
        found.append(n > 0 ? " tarjetas" : " [sin scheduleUpdate]");
    }

    private static final Runnable NOTE_CARD = new Runnable() {
        @Override
        public void run() {
            if (cardNoted || !cardAny || state != OPEN) return;
            cardNoted = true;
            StringBuilder b = new StringBuilder("centro de notificaciones: tarjeta en OPEN (lo que pone HyperOS)");
            for (int i = 0; i < CARD_FIELDS.length; i++) b.append(' ').append(CARD_FIELDS[i]).append('=').append(cardSeen[i]);
            try {
                clockShift();
                if (ambientSeen != null) {
                    b.append("; lista scrollY=").append(number(scrollField, ambientSeen)).append(" stackY=")
                            .append(number(stackYField, ambientSeen)).append(" topPadding=").append(number(topPadField, ambientSeen))
                            .append(", margen pedido ").append(padAsked).append(" puesto ").append(padPut);
                }
            } catch (Throwable ignored) {
            }
            Log.i(b.toString());
        }
    };

    // ------------------------------------------------------------------ cambio de lado

    private static void hookSwitch(ClassLoader cl, StringBuilder found) {
        Class<?> c = XposedHelpers.findClassIfExists("com.miui.systemui.shade.ShadeSwitchControllerImpl", cl);
        int n = 0;
        if (c != null) for (Method m : XposedHelpers.declaredMethods(c)) {
            if (!m.getName().startsWith("setSwitching") || Modifier.isStatic(m.getModifiers()) || !isBool(m)) continue;
            n++;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (main()) switching((Boolean) p.args[0]);
                    } catch (Throwable t) {
                        fail("cambio de lado", t);
                    }
                }
            });
        }
        if (n > 0) Deopt.all(c);
        found.append(n > 0 ? " cambio-de-lado" : " [sin setSwitching]");
    }

    private static void switching(boolean on) {
        if (on) {
            if (state == IDLE || suspended) return;
            if (state != OPEN) {
                reset("deslizando de lado a medias");
                return;
            }
            // Manda HyperOS hasta que se suelte: fondo fuera y su desenfoque de vuelta.
            suspended = true;
            fadeWall(0f, 120f);
            replayBlur(1f, true);
            headerClock();                                              // la cabecera la comparten los dos paneles
            Log.i("centro de notificaciones: en pausa (deslizando al centro de control)");
        } else if (suspended) {
            if (flag("appearance")) {
                suspended = false;
                replayBlur(0f, false);
                blurBlocked = true;
                fadeWall(1f, 100f);
                headerClock();
                redraw();
                Log.i("centro de notificaciones: de vuelta del centro de control");
            } else {
                suspended = false;                                      // así reset no toca el desenfoque de HyperOS
                blurBlocked = false;
                reset("se quedó en el centro de control");
            }
        } else if (state == IDLE && flag("appearance") && flag("visible")) {
            // Llega de lado desde el centro de control: ya está abierta, sin animación.
            View root = rootRef == null ? null : rootRef.get();
            if (root != null && allowed(root) && prepare(root)) openNow(root);
        }
    }

    // ------------------------------------------------------------------ cuándo actúa

    private static boolean flag(String name) {
        Object c = ctrlRef == null ? null : ctrlRef.get();
        if (c == null) return false;
        try {
            return (Boolean) XposedHelpers.getObjectField(c, name);
        } catch (Throwable t) {
            return false;
        }
    }

    private static float thresh() {
        Object c = ctrlRef == null ? null : ctrlRef.get();
        try {
            if (c != null) return XposedHelpers.getFloatField(c, "expandThresh");
        } catch (Throwable ignored) {
        }
        return 200f;
    }

    private static KeyguardManager kgm;
    private static PowerManager pm;

    /**
     * ¿Está el móvil en horizontal? Se mira también la pantalla: cerrada, la ventana de notificaciones
     * conserva el tamaño de antes de girar, y la primera bajada salía con el reloj encima de las tarjetas.
     */
    private static boolean lying(View root) {
        if (root.getWidth() > root.getHeight()) return true;
        Display d = root.getDisplay();
        if (d == null) return false;
        android.graphics.Point size = new android.graphics.Point();
        d.getRealSize(size);
        return size.x > size.y;
    }

    /** Se decide al empezar cada gesto. Si da false, HyperOS queda intacto. */
    private static boolean allowed(View root) {
        if (!on() || Build.VERSION.SDK_INT < 33 || !root.isAttachedToWindow()) return false;
        if (root.getWidth() <= 0 || lying(root)) return false;
        Context c = root.getContext();
        if (kgm == null) kgm = c.getSystemService(KeyguardManager.class);
        if (kgm == null || kgm.isKeyguardLocked()) return false;
        if (pm == null) pm = c.getSystemService(PowerManager.class);
        if (pm != null && pm.isPowerSaveMode()) return false;
        return !fromHeadsUp();
    }

    /** El AmbientState de la lista (su estado de colocación), o null. */
    private static Object ambient() {
        View stack = stackRef == null ? null : stackRef.get();
        if (stack == null) return null;
        Object ambient = null;
        try {
            ambient = XposedHelpers.getObjectField(stack, "mAmbientState");
        } catch (Throwable ignored) {
        }
        try {
            if (ambient == null) ambient = XposedHelpers.getObjectField(stack, "ambientState");
        } catch (Throwable ignored) {
        }
        return ambient;
    }

    /** ¿Se está estirando una notificación flotante? */
    private static boolean fromHeadsUp() {
        Object ambient = ambient();
        if (ambient == null) return false;
        try {
            return (Boolean) XposedHelpers.getObjectField(ambient, "expandingVisibleFromHeadsUp");
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ------------------------------------------------------------------ preparar la ventana

    private static boolean viewsNoted;

    /** Pone el dibujo y busca lo que se mueve. False si no hay dónde. */
    private static boolean prepare(View root) {
        View panel = byId(root, "notification_panel");
        View host = panel;
        if (host != null && host.getBackground() != null && !(host.getBackground() instanceof Sheet)) {
            if (!viewsNoted) {
                Log.i("centro de notificaciones: notification_panel ya tiene fondo ("
                        + host.getBackground().getClass().getName() + "), pruebo notification_container_parent");
            }
            host = byId(root, "notification_container_parent");
        }
        if (host == null || (host.getBackground() != null && !(host.getBackground() instanceof Sheet))) {
            if (!viewsNoted) {
                viewsNoted = true;
                Log.w("centro de notificaciones: no hay dónde dibujar la lámina");
            }
            return false;
        }
        if (!(host.getBackground() instanceof Sheet)) {
            host.setBackground(new Sheet(root.getResources().getDisplayMetrics().density));
        }
        hostRef = new WeakReference<>(host);

        View stack = byId(root, "notification_stack_scroller");
        View header = byId(root, "normal_shade_header");
        View dismiss = byId(root, "notification_dismiss_view");
        View dismissBox = dismiss != null && dismiss.getParent() instanceof View ? (View) dismiss.getParent() : null;
        View[] move = {stack, header, dismissBox};
        for (int i = 0; i < move.length; i++) MOVERS[i] = move[i] == null ? null : new WeakReference<>(move[i]);
        if (!viewsNoted) {
            viewsNoted = true;
            Log.i("centro de notificaciones: ventana " + size(root) + ", dibuja " + host.getClass().getSimpleName()
                    + " " + size(host) + ", lista " + size(stack) + ", cabecera " + size(header)
                    + ", borrar " + size(dismissBox));
        }
        return true;
    }

    private static String size(View v) {
        return v == null ? "no está" : v.getWidth() + "x" + v.getHeight();
    }

    private static View byId(View root, String name) {
        int id = root.getResources().getIdentifier(name, "id", "com.android.systemui");
        return id == 0 ? null : root.findViewById(id);
    }

    private static float height() {
        View r = rootRef == null ? null : rootRef.get();
        return r == null ? 0f : r.getHeight();
    }

    private static float clamp(float v, float h) {
        return Math.max(0f, Math.min(h, v));
    }

    // ------------------------------------------------------------------ el dedo

    private static void finger(float h) {
        View root = rootRef == null ? null : rootRef.get();
        if (root == null || suspended) return;
        // La lámina ya llegó arriba del todo y solo esperaba a que la ventana se fuera: gesto nuevo.
        if (state == SETTLE && springTarget <= 0f && edge <= 0f && h > 0f) reset(null);
        float full = root.getHeight();
        switch (state) {
            case IDLE:
                // Con appearance a true el panel ya estaba abierto por HyperOS: no es un gesto de abrir.
                if (h <= 0f || rejected || flag("appearance")) return;
                if (!allowed(root) || !prepare(root)) {
                    rejected = true;
                    return;
                }
                beginStats();
                Images.wallpaper(root);
                Images.photo(root);
                dragOff = 0f;
                openY = startY();
                wp = wpGoal = 0f;
                setState(DRAG_OPEN);
                startContent(root);
                drag(h + openY, full);
                break;
            case DRAG_OPEN:
                drag(h + openY + dragOff, full);
                break;
            case OPEN:
                if (h >= thresh()) return;                              // es la goma de HyperOS
                if (!prepare(root)) return;
                beginStats();
                Images.wallpaper(root);
                dragOff = 0f;
                setState(DRAG_CLOSE);
                startContent(root);
                drag(full + h - thresh(), full);
                break;
            case DRAG_CLOSE:
                drag(full + h - thresh() + dragOff, full);
                break;
            case SETTLE: {
                // Se coge al vuelo: según hacia dónde iba, HyperOS cuenta desde abierto o desde cerrado.
                boolean closing = springTarget > 0f;
                // HyperOS también llama aquí sin dedo, con el valor justo de abierto o de cerrado.
                if (closing ? h == thresh() : h <= 0f) return;
                if (!closing) openY = startY();
                float base = closing ? full + h - thresh() : h + openY;
                stopSpring();
                dragOff = edge - base;
                if (!closing && wp > 0f) fadeWall(1f, 100f);            // vuelve a abrir: el fondo sube otra vez
                setState(closing ? DRAG_CLOSE : DRAG_OPEN);
                drag(base + dragOff, full);
                break;
            }
            default:
                break;
        }
    }

    /** Dónde tocó el dedo (0 si el gesto no empezó en la barra de estado, o el toque es viejo). */
    private static float startY() {
        return SystemClock.uptimeMillis() - downAt < 5000 ? downY : 0f;
    }

    private static final float[] sampleEdge = new float[16];
    private static final long[] sampleAt = new long[16];
    private static int samples;

    private static void drag(float to, float full) {
        setEdge(clamp(to, full));
        int i = samples++ & 15;
        sampleEdge[i] = edge;
        sampleAt[i] = SystemClock.uptimeMillis();
    }

    /** Velocidad del borde (px/s, positiva hacia abajo) con las muestras de los últimos ~80 ms. */
    private static float velocity() {
        long now = SystemClock.uptimeMillis();
        float first = 0f, last = 0f;
        long t0 = 0, t1 = 0;
        for (int k = 0; k < Math.min(samples, 16); k++) {
            int i = (samples - 1 - k) & 15;
            if (now - sampleAt[i] > 80) break;
            if (k == 0) {
                last = sampleEdge[i];
                t1 = sampleAt[i];
            }
            first = sampleEdge[i];
            t0 = sampleAt[i];
        }
        return t1 > t0 ? (last - first) * 1000f / (t1 - t0) : 0f;
    }

    /** HyperOS ha decidido (appearance) si se queda abierto o no. */
    private static void released() {
        rejected = false;
        // Al pasar el gesto de una vista a otra, HyperOS manda un CANCEL interno con el dedo aún
        // puesto y llega aquí: no es soltar.
        if (state == DRAG_CLOSE && fingerDown) return;
        boolean stay = flag("appearance");
        if (state == DRAG_CLOSE) {
            if (closeDecided) finishClose();
            else {
                decideClose(velocity());
                finishClose();
            }
        } else if (state == DRAG_OPEN) {
            spring(stay ? height() : 0f, velocity());
        } else if (state == OPEN && !stay && !suspended) {
            beginStats();
            spring(0f, 0f);
        }
        samples = 0;
    }

    // ------------------------------------------------------------------ arrepentirse al cerrar

    private static boolean fingerDown;                                  // según la ventana del panel
    private static boolean closeDecided, closeStay;
    private static float closeV, upV;
    private static long blockHideUntil;
    private static Method showMethod, hideMethod;                       // del controlador
    private static WeakReference<Object> injectorRef;                   // NotificationPanelViewControllerInjector

    /**
     * Al soltar un cierre manda lo que hace el dedo, no HyperOS: se queda si va hacia abajo, o si
     * casi no sube y la lámina sigue casi entera.
     */
    private static void decideClose(float v) {
        closeDecided = true;
        closeV = v;
        closeStay = v > 200f || (v > -300f && edge > 0.8f * height());
        if (closeStay) {
            blockHideUntil = SystemClock.uptimeMillis() + 150;
            Log.i("centro de notificaciones: al soltar se queda (v=" + Math.round(v) + " px/s, borde "
                    + Math.round(edge) + ")");
        }
    }

    private static void finishClose() {
        closeDecided = false;
        spring(closeStay ? height() : 0f, closeV);
        mh().post(closeStay ? KEEP_OPEN : ALSO_HIDE);                   // fuera del método de HyperOS
    }

    /** Se queda abierta: se le quita a HyperOS la orden de esconder y, si ya la dio por cerrada, se reabre. */
    private static final Runnable KEEP_OPEN = new Runnable() {
        @Override
        public void run() {
            try {
                Object injector = injectorRef == null ? null : injectorRef.get();
                if (injector != null) {
                    for (Method m : XposedHelpers.declaredMethods(injector.getClass())) {
                        if (m.getName().startsWith("setHidePanelPending") && isBool(m)
                                && !Modifier.isStatic(m.getModifiers())) {
                            m.setAccessible(true);
                            m.invoke(injector, false);
                            break;
                        }
                    }
                }
                Object c = ctrlRef == null ? null : ctrlRef.get();
                if (c != null && showMethod != null && !flag("appearance")) showMethod.invoke(c, true);
                mh().postDelayed(STAY_CHECK, 700);
            } catch (Throwable t) {
                fail("quedarse abierta", t);
            }
        }
    };

    private static final Runnable STAY_CHECK = new Runnable() {
        @Override
        public void run() {
            try {
                if (state != IDLE && !flag("visible")) reset("HyperOS la cerró aunque se quedaba");
            } catch (Throwable t) {
                fail("comprobar", t);
            }
        }
    };

    /** Se cierra por el dedo pero HyperOS pensaba dejarla abierta: que la esconda también. */
    private static final Runnable ALSO_HIDE = new Runnable() {
        @Override
        public void run() {
            try {
                Object c = ctrlRef == null ? null : ctrlRef.get();
                if (c != null && hideMethod != null && flag("appearance")) hideMethod.invoke(c, true);
            } catch (Throwable t) {
                fail("esconder", t);
            }
        }
    };

    /** Red: si tras levantar el dedo HyperOS no dice nada, se suelta igual. */
    private static final Runnable LATE_RELEASE = new Runnable() {
        @Override
        public void run() {
            try {
                if (state != DRAG_CLOSE || fingerDown) return;
                decideClose(upV);
                finishClose();
                samples = 0;
            } catch (Throwable t) {
                fail("soltar tarde", t);
            }
        }
    };

    /** Si hay un dedo puesto en la ventana del panel (solo mira: nunca cambia el toque). */
    private static void hookFinger(ClassLoader cl, StringBuilder found) throws Throwable {
        Class<?> win = XposedHelpers.findClassIfExists("com.android.systemui.shade.NotificationShadeWindowView", cl);
        if (win == null) win = XposedHelpers.findClassIfExists("com.android.systemui.statusbar.phone.NotificationShadeWindowView", cl);
        Method target = null;
        if (win != null) {
            for (Class<?> c = win; c != null && c != ViewGroup.class && c != View.class && target == null; c = c.getSuperclass()) {
                for (Method m : XposedHelpers.declaredMethods(c)) {
                    if (m.getName().equals("dispatchTouchEvent") && m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == MotionEvent.class && !Modifier.isAbstract(m.getModifiers())) {
                        target = m;
                        break;
                    }
                }
            }
        }
        if (target == null) target = ViewGroup.class.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
        XposedBridge.hookMethod(target, new XC_MethodHook() {
            @Override
            protected boolean skip(Object self) {
                return state == IDLE || rootRef == null || rootRef.get() != self;
            }

            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    int a = ((MotionEvent) p.args[0]).getActionMasked();
                    if (a == MotionEvent.ACTION_DOWN) {
                        fingerDown = true;
                        mh().removeCallbacks(LATE_RELEASE);
                    } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                        fingerDown = false;
                        if (state == DRAG_CLOSE) {
                            upV = velocity();                           // más tarde ya no habría muestras
                            mh().removeCallbacks(LATE_RELEASE);
                            mh().postDelayed(LATE_RELEASE, 80);
                        }
                    }
                } catch (Throwable t) {
                    fail("dedo en la ventana", t);
                }
            }
        });
        found.append(" dedo");
    }

    // ------------------------------------------------------------------ reloj y sitio para las tarjetas

    private static Method padMethod, onKeyguardMethod;
    private static float padAsked = -1f, padPut = -1f;                  // lo que pidió HyperOS y lo puesto
    private static Field scrollField, stackYField, topPadField;
    private static Object ambientSeen;

    private static void hookList(ClassLoader cl, StringBuilder found) {
        Class<?> c = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout", cl);
        if (c == null) return;
        boolean pad = false, pos = false;
        for (Method m : XposedHelpers.declaredMethods(c)) {
            if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())) continue;
            String n = m.getName();
            if (n.startsWith("updateTopPadding") && m.getParameterCount() == 2 && m.getParameterTypes()[0] == float.class
                    && m.getParameterTypes()[1] == boolean.class) {
                pad = true;
                m.setAccessible(true);
                padMethod = m;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        try {
                            View stack = stackRef == null ? null : stackRef.get();
                            if (stack != p.thisObject) return;
                            padAsked = (Float) p.args[0];
                            padPut = wantedPad();
                            p.args[0] = padPut;
                        } catch (Throwable t) {
                            fail("margen", t);
                        }
                    }
                });
            } else if (n.startsWith("updateStackPosition") && isBool(m)) {
                pos = true;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected boolean skip(Object self) {
                        return state == IDLE;
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            redraw();
                        } catch (Throwable t) {
                            fail("desplazar", t);
                        }
                    }
                });
            }
        }
        if (pad || pos) Deopt.all(c);
        found.append(pad ? " margen" : " [sin updateTopPadding]").append(pos ? " posición" : " [sin updateStackPosition]");
    }

    /** ¿Las tarjetas tienen que empezar debajo del reloj? Lo barato primero. */
    private static boolean shouldPad() {
        if (!on() || !clockOn || Images.clockImg == null) return false;
        View root = rootRef == null ? null : rootRef.get();
        if (root == null || lying(root)) return false;
        Object a = ambient();
        if (a == null) return false;
        try {
            if (onKeyguardMethod == null) {
                onKeyguardMethod = a.getClass().getMethod("isOnKeyguard");
            }
            if ((Boolean) onKeyguardMethod.invoke(a)) return false;
        } catch (Throwable t) {
            return false;                                               // ante la duda, el de HyperOS
        }
        Context c = root.getContext();
        if (kgm == null) kgm = c.getSystemService(KeyguardManager.class);
        if (kgm == null || kgm.isKeyguardLocked()) return false;
        if (pm == null) pm = c.getSystemService(PowerManager.class);
        return pm == null || !pm.isPowerSaveMode();
    }

    private static float wantedPad() {
        if (!shouldPad()) return padAsked;
        View root = rootRef.get();
        float half = root.getResources().getDisplayMetrics().density / 2f;
        return Math.max(padAsked, Images.clockBottom + 36f * half);
    }

    /** Si el margen puesto no es el que toca, se vuelve a pedir el de HyperOS (el hook lo ajusta). */
    private static void syncPadding() {
        View stack = stackRef == null ? null : stackRef.get();
        if (stack == null || padMethod == null || padAsked < 0f) return;
        try {
            if (wantedPad() != padPut) padMethod.invoke(stack, padAsked, false);
        } catch (Throwable t) {
            fail("margen", t);
        }
    }

    /** La hora pequeña y la fecha de la cabecera. El botón de al lado (ajustes) se queda. */
    private static final String[] HEADER_IDS = {"big_time", "notification_header_date_container"};
    @SuppressWarnings("unchecked")
    private static final WeakReference<View>[] HEADER = new WeakReference[HEADER_IDS.length];
    private static boolean headerHidden;

    /** ¿La imagen del reloj es de este minuto? (Los minutos acaban a la vez en todas las zonas.) */
    private static boolean clockNow() {
        long now = System.currentTimeMillis();
        return Images.clockImg != null && now < Images.clockUntil && now >= Images.clockUntil - 60000L;
    }

    /** Con nuestro reloj puesto, la hora pequeña y la fecha de HyperOS sobran. */
    private static void headerClock() {
        boolean hide = state != IDLE && !suspended && on() && clockOn && clockNow();
        if (hide) {
            View root = rootRef == null ? null : rootRef.get();
            View header = root == null ? null : byId(root, "normal_shade_header");
            // big_time está repetido en otras cabeceras: se busca dentro de la de notificaciones.
            if (header != null) header = byId(header, "normal_notification_header_view");
            if (header == null) return;
            for (int i = 0; i < HEADER.length; i++) {
                View v = byId(header, HEADER_IDS[i]);
                HEADER[i] = v == null ? null : new WeakReference<>(v);
                if (v != null) v.setTransitionAlpha(0f);
            }
            headerHidden = true;
        } else if (headerHidden) {
            for (WeakReference<View> ref : HEADER) {
                View v = ref == null ? null : ref.get();
                if (v != null) v.setTransitionAlpha(1f);
            }
            headerHidden = false;
        }
    }

    /** Empieza un gesto o una apertura: reloj al día, cabecera y margen. */
    private static void startContent(View root) {
        Images.clock(root);
        headerClock();
        syncPadding();
    }

    /** Ajustes cambiados (puede llegar desde otro hilo). */
    public static void retune() {
        mh().post(new Runnable() {
            @Override
            public void run() {
                try {
                    headerClock();
                    syncPadding();
                    redraw();
                } catch (Throwable t) {
                    fail("ajustes", t);
                }
            }
        });
    }

    /** Con la lámina abierta, la hora cambia al cambiar el minuto. */
    private static final Runnable MINUTE = new Runnable() {
        @Override
        public void run() {
            try {
                if (state != OPEN) return;
                View root = rootRef == null ? null : rootRef.get();
                if (root != null && !suspended) Images.clock(root);
                headerClock();
                redraw();
                nextMinute();
            } catch (Throwable t) {
                fail("minuto", t);
            }
        }
    };

    private static void nextMinute() {
        mh().removeCallbacks(MINUTE);
        mh().postDelayed(MINUTE, 60000L - System.currentTimeMillis() % 60000L + 200L);
    }

    /** Lee un número de AmbientState sin crear objetos. Vale para campos float e int. */
    private static float number(Field f, Object o) throws IllegalAccessException {
        return f == null ? 0f : f.getFloat(o);
    }

    private static Field ambientField(Object a, String name) {
        try {
            return XposedHelpers.findField(a.getClass(), "m" + Character.toUpperCase(name.charAt(0)) + name.substring(1));
        } catch (Throwable ignored) {
        }
        try {
            return XposedHelpers.findField(a.getClass(), name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Cuánto baja (o sube) el reloj con la lista: el desplazamiento y, abierta, el estirón. */
    private static float clockShift() {
        if (ambientSeen == null) {
            Object a = ambient();
            if (a == null) return 0f;
            scrollField = ambientField(a, "scrollY");
            stackYField = ambientField(a, "stackY");
            topPadField = ambientField(a, "topPadding");
            ambientSeen = a;
        }
        try {
            // AmbientState es uno por lista; si la lista cambiara, reset() lo olvida.
            float shift = -number(scrollField, ambientSeen);
            if (state == OPEN && stackYField != null && topPadField != null) {
                float y = number(stackYField, ambientSeen);
                if (y > 0f) shift += y - number(topPadField, ambientSeen);
            }
            return shift;
        } catch (Throwable ignored) {
            return 0f;
        }
    }

    // ------------------------------------------------------------------ las filas

    private static final IdentityHashMap<Class<?>, Boolean> ROW_CLASS = new IdentityHashMap<>();
    private static Field actualHeightF, clipTopF, clipBottomF;

    private static boolean isRow(View v) {
        Class<?> c = v.getClass();
        Boolean is = ROW_CLASS.get(c);
        if (is == null) {
            is = Boolean.FALSE;
            for (Class<?> k = c; k != null && k != View.class; k = k.getSuperclass()) {
                if (k.getSimpleName().equals("ExpandableNotificationRow")) {
                    is = Boolean.TRUE;
                    try {
                        actualHeightF = XposedHelpers.findField(k, "mActualHeight");
                        clipTopF = XposedHelpers.findField(k, "mClipTopAmount");
                        clipBottomF = XposedHelpers.findField(k, "mClipBottomAmount");
                    } catch (Throwable t) {
                        Log.e("centro de notificaciones (medidas de la fila)", t);
                    }
                    break;
                }
            }
            ROW_CLASS.put(c, is);
        }
        return is;
    }

    private static int rowInt(Field f, View row, int fallback) {
        try {
            return f == null ? fallback : f.getInt(row);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    /**
     * Desplazamiento en x de la fila. Al deslizar para borrar, según la versión se mueve la fila o
     * solo lo que lleva dentro: entonces se toma lo que se haya movido esto.
     */
    private static float rowSlide(View row) {
        float tx = row.getTranslationX();
        if (tx != 0f || !(row instanceof ViewGroup)) return tx;
        ViewGroup g = (ViewGroup) row;
        for (int i = 0, n = g.getChildCount(); i < n; i++) {
            View ch = g.getChildAt(i);
            if (ch.getVisibility() == View.VISIBLE && Math.abs(ch.getTranslationX()) > Math.abs(tx)) {
                tx = ch.getTranslationX();
            }
        }
        return tx;
    }

    private static WeakReference<ViewTreeObserver> rowsVto;
    private static int rowsSum;
    private static final ViewTreeObserver.OnPreDrawListener ROWS = new ViewTreeObserver.OnPreDrawListener() {
        @Override
        public boolean onPreDraw() {
            try {
                View s = stackRef == null ? null : stackRef.get();
                if (state == IDLE || !(s instanceof ViewGroup)) return true;
                ViewGroup stack = (ViewGroup) s;
                int sum = Float.floatToIntBits(clockShift());
                for (int i = 0, n = stack.getChildCount(); i < n; i++) {
                    View row = stack.getChildAt(i);
                    if (row.getVisibility() != View.VISIBLE || !isRow(row)) continue;
                    sum = 31 * sum + Float.floatToIntBits(row.getX() + rowSlide(row));
                    sum = 31 * sum + Float.floatToIntBits(row.getY());
                    sum = 31 * sum + rowInt(actualHeightF, row, row.getHeight());
                    sum = 31 * sum + rowInt(clipTopF, row, 0) + 7 * rowInt(clipBottomF, row, 0);
                    sum = 31 * sum + Float.floatToIntBits(row.getAlpha());
                }
                if (sum != rowsSum) {
                    rowsSum = sum;
                    redraw();
                }
            } catch (Throwable t) {
                fail("filas", t);
            }
            return true;
        }
    };

    private static void watchRows() {
        View root = rootRef == null ? null : rootRef.get();
        if (root == null) return;
        ViewTreeObserver vto = root.getViewTreeObserver();
        if (rowsVto != null && rowsVto.get() == vto) return;
        unwatchRows();
        vto.addOnPreDrawListener(ROWS);
        rowsVto = new WeakReference<>(vto);
    }

    private static void unwatchRows() {
        ViewTreeObserver vto = rowsVto == null ? null : rowsVto.get();
        if (vto != null && vto.isAlive()) vto.removeOnPreDrawListener(ROWS);
        rowsVto = null;
    }

    private static void shown(boolean animate) {
        if (state != IDLE || inFinish > 0 || flag("appearance")) return;
        View root = rootRef == null ? null : rootRef.get();
        if (root == null || !allowed(root) || !prepare(root)) return;
        Images.wallpaper(root);
        Images.photo(root);
        if (animate) {
            beginStats();
            wp = wpGoal = 0f;
            setEdge(0f);
            spring(root.getHeight(), 0f);
            startContent(root);
        } else {
            openNow(root);
        }
    }

    private static void openNow(View root) {
        beginStats();
        setState(OPEN);
        setEdge(root.getHeight());
        startContent(root);
        arrivedOpen();
    }

    private static void hidden(boolean animate) {
        rejected = false;
        boolean opening = state == SETTLE && springTarget > 0f;
        if (state != OPEN && !opening) return;                          // cerrada, con el dedo o ya subiendo
        if (animate && !suspended) {
            if (!opening) beginStats();
            spring(0f, 0f);
        } else {
            reset("hide sin animación");
        }
    }

    // Red de seguridad: si HyperOS da el panel por cerrado y no hemos acabado, se deja todo como estaba.
    private static final Runnable WATCHDOG = new Runnable() {
        @Override
        public void run() {
            try {
                if (state != IDLE) reset("700 ms después de visible=false");
            } catch (Throwable t) {
                fail("red de seguridad", t);
            }
        }
    };

    private static void visible(boolean v) {
        if (v) {
            mh().removeCallbacks(WATCHDOG);
            return;
        }
        rejected = false;
        if (state == IDLE) return;
        visibleFalseAt = SystemClock.uptimeMillis();
        if (statHidden < 0) statHidden = visibleFalseAt - statStart;
        mh().removeCallbacks(WATCHDOG);
        mh().postDelayed(WATCHDOG, 700);
    }

    // ------------------------------------------------------------------ mover

    private static void setEdge(float e) {
        edge = e;
        float full = height();
        statFar = Math.max(statFar, Math.abs(e - statFrom));
        float dy = e - full;
        Matrix m = null;
        if (Math.abs(dy) > 0.5f) {
            MOVE_M.setTranslate(0f, dy);
            m = MOVE_M;
        }
        for (WeakReference<View> r : MOVERS) {
            View v = r == null ? null : r.get();
            if (v != null) v.setAnimationMatrix(m);
        }
        redraw();
    }

    private static void redraw() {
        View host = hostRef == null ? null : hostRef.get();
        if (host == null) return;
        Drawable d = host.getBackground();
        if (d instanceof Sheet) d.invalidateSelf();
    }

    // ------------------------------------------------------------------ animación (muelle y fondo)

    private static float springTarget, springFrom, springV0, springResponse;
    private static long springNs, frameNs;
    private static boolean ticking, springing;

    private static void spring(float target, float v) {
        springTarget = target;
        springFrom = edge;
        springV0 = Math.max(-12000f, Math.min(12000f, v));
        springResponse = target > 0f ? 0.35f : 0.28f;
        springNs = System.nanoTime();
        springing = true;
        mh().removeCallbacks(CLOSED);
        setState(SETTLE);
        if (target <= 0f) fadeWall(0f, 160f);
        tick();
    }

    private static void stopSpring() {
        springing = false;
        mh().removeCallbacks(CLOSED);
    }

    private static void fadeWall(float goal, float ms) {
        wpGoal = goal;
        wpMs = ms;
        tick();
    }

    private static void tick() {
        if (ticking) return;
        ticking = true;
        frameNs = System.nanoTime();
        Choreographer.getInstance().postFrameCallback(FRAME);
    }

    private static final Choreographer.FrameCallback FRAME = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long ns) {
            ticking = false;
            try {
                if (state == IDLE) return;
                float dt = Math.max(0f, Math.min(0.05f, (ns - frameNs) / 1e9f));
                frameNs = ns;
                if (wp != wpGoal) {
                    float step = dt * 1000f / wpMs;
                    wp = wpGoal > wp ? Math.min(wpGoal, wp + step) : Math.max(wpGoal, wp - step);
                    redraw();
                }
                if (springing && state == SETTLE) springFrame(ns);
                if (state != IDLE && (springing || wp != wpGoal)) {
                    ticking = true;
                    Choreographer.getInstance().postFrameCallback(this);
                }
            } catch (Throwable t) {
                fail("animación", t);
            }
        }
    };

    /**
     * Muelle sin rebote (amortiguación 1), fórmula cerrada: lo que falta a los t segundos es
     * x(t) = e^(-ωt)·(x0 + (v0 + ω·x0)·t), con ω = 2π/respuesta.
     */
    private static void springFrame(long ns) {
        float full = height();
        float t = Math.max(0f, (ns - springNs) / 1e9f);
        double w = 2.0 * Math.PI / springResponse;
        float x0 = springFrom - springTarget;
        double k = springV0 + w * x0, ex = Math.exp(-w * t);
        float x = (float) (ex * (x0 + k * t));
        float v = (float) (ex * (springV0 - w * k * t));
        float at = springTarget + x;
        // Con un lanzamiento fuerte podría pasarse: al tocar el final se da por llegada.
        boolean done = (Math.abs(x) < 0.5f && Math.abs(v) < 30f)
                || (springTarget > 0f ? at >= full : at <= 0f);
        View stack = stackRef == null ? null : stackRef.get();
        if (statHidden < 0 && stack != null && !stack.isShown()) statHidden = SystemClock.uptimeMillis() - statStart;
        setEdge(done ? springTarget : clamp(at, full));
        if (!done) return;
        springing = false;
        if (springTarget > 0f) {
            setState(OPEN);
            arrivedOpen();
        } else {
            // HyperOS deja la ventana unos 250 ms después de visible=false: si la lista volviera a
            // su sitio antes, se vería un fogonazo. Se espera fuera de la pantalla.
            long since = SystemClock.uptimeMillis() - visibleFalseAt;
            long wait = visibleFalseAt >= statStart ? 300 - since : 300;
            if (wait > 0) mh().postDelayed(CLOSED, wait);
            else mh().post(CLOSED);
        }
    }

    private static final Runnable CLOSED = new Runnable() {
        @Override
        public void run() {
            try {
                if (state == SETTLE && springTarget <= 0f) reset(null);
            } catch (Throwable t) {
                fail("final", t);
            }
        }
    };

    private static void arrivedOpen() {
        fadeWall(1f, 100f);
        endStats("abrir");
        nextMinute();
        if (!cardNoted) mh().postDelayed(NOTE_CARD, 500);
    }

    /** Deja todo como estaba. {@code why} != null se anota. */
    private static void reset(String why) {
        boolean was = state != IDLE;
        try {
            mh().removeCallbacks(WATCHDOG);
            mh().removeCallbacks(CLOSED);
            mh().removeCallbacks(MINUTE);
            mh().removeCallbacks(LATE_RELEASE);
            mh().removeCallbacks(KEEP_OPEN);
            mh().removeCallbacks(ALSO_HIDE);
            mh().removeCallbacks(STAY_CHECK);
            springing = false;
            fingerDown = closeDecided = false;
            unwatchRows();
            ambientSeen = null;
            for (WeakReference<View> r : MOVERS) {
                View v = r == null ? null : r.get();
                if (v != null) v.setAnimationMatrix(null);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (was) endStats(state == SETTLE && springTarget <= 0f ? "cerrar" : "a medias");
            setState(IDLE);
            wp = wpGoal = 0f;
            edge = 0f;
            suspended = false;
            samples = 0;
            dragOff = 0f;
            headerClock();                                              // vuelve la hora de HyperOS
            View host = hostRef == null ? null : hostRef.get();
            if (host != null && host.getBackground() instanceof Sheet) ((Sheet) host.getBackground()).release();
            redraw();
            Images.release();
            // Si se corta con el panel aún abierto, HyperOS recupera su desenfoque.
            if (blurBlocked && flag("appearance")) replayBlur(blurRatio, blurAnimate);
            blurBlocked = false;
            if (why != null && was) Log.i("centro de notificaciones: reposo (" + why + ")");
        } catch (Throwable t) {
            state = IDLE;
            Log.e("centro de notificaciones (reposo)", t);
        }
    }

    // ------------------------------------------------------------------ registro de cada gesto

    private static boolean statOn;
    private static long statStart, statHidden = -1, statLastDraw;
    private static float statFrom, statFar;
    private static int statFrames, statGaps;

    private static void beginStats() {
        statOn = true;
        statStart = SystemClock.uptimeMillis();
        statHidden = -1;
        statLastDraw = 0;
        statFrom = state == OPEN ? height() : 0f;
        statFar = 0f;
        statFrames = statGaps = 0;
    }

    private static void endStats(String way) {
        if (!statOn) return;
        statOn = false;
        Log.i("centro de notificaciones: gesto " + way + ", " + Math.round(statFar) + " px, " + statFrames
                + " fotogramas, " + statGaps + " huecos >34 ms, foto " + (Images.photoMs < 0 ? "sin llegar" : Images.photoMs + " ms")
                + ", lista escondida antes de acabar: " + (statHidden < 0 ? "no" : "sí (a los " + statHidden + " ms)"));
    }

    // ------------------------------------------------------------------ las dos imágenes

    /** La foto de lo que hay detrás y el fondo de bloqueo, hechas en su hilo. */
    private static final class Images {
        static Bitmap shot, wall;                                       // solo hilo principal
        static Bitmap shotBlur, wallBlur;                               // copias muy desenfocadas para las placas
        static float shotPer = 1f, wallPer = 1f;                        // px de pantalla por px de la copia
        static Bitmap clockImg;                                         // el reloj, y dónde va (px de pantalla)
        static float clockX, clockY, clockBottom;
        static long clockUntil;                                         // hasta cuándo dice la hora buena
        private static int clockWall, clockLook;                        // con qué fondo y ajustes se hizo
        private static boolean clockBusy;
        static long photoMs = -1;
        private static long shotAt;
        private static int generation;                                  // tira las fotos que llegan tarde
        private static boolean shotBusy, wallBusy, shotNoted;
        private static int wallId = Integer.MIN_VALUE;                  // solo el hilo
        private static Handler worker;

        private static Handler worker() {
            if (worker == null) {
                // Con Threads.start: nunca queda atado a los núcleos grandes.
                worker = com.icehome.up.Threads.start("HyperSpring-notifsheet", android.os.Process.THREAD_PRIORITY_DISPLAY);
            }
            return worker;
        }

        private static final Runnable DROP = new Runnable() {
            @Override
            public void run() {
                if (state == IDLE) release();                           // se tocó la barra pero no se abrió
            }
        };

        static void release() {
            generation++;
            shot = null;
            shotBlur = null;
            shotBusy = false;
            photoMs = -1;
        }

        static void photo(View root) {
            long now = SystemClock.uptimeMillis();
            mh().removeCallbacks(DROP);
            mh().postDelayed(DROP, 3000);
            if (shotBusy || (shot != null && now - shotAt < 1500)) return;     // ya pedida al tocar
            final SurfaceControl own = CcGlass.surfaceOf(root);
            if (own == null || Build.VERSION.SDK_INT < 34) return;      // sin excluirnos saldría el propio panel
            Display d = root.getDisplay();
            final int display = d != null ? d.getDisplayId() : 0;
            final int gen = generation;
            final long t0 = now;
            shot = null;
            shotBlur = null;
            photoMs = -1;
            shotBusy = true;
            final float dp = root.getResources().getDisplayMetrics().density;
            worker().post(new Runnable() {
                @Override
                public void run() {
                    Bitmap out = null;
                    try {
                        Bitmap b = CcGlass.screenshot(display, own, 1f);
                        if (b != null) {
                            out = b.getConfig() == Bitmap.Config.HARDWARE ? b.copy(Bitmap.Config.ARGB_8888, false) : b;
                            if (out != null && LockClock.dark(out)) out = null;
                        }
                    } catch (Throwable t) {
                        Log.e("centro de notificaciones (foto)", t);
                    }
                    final Bitmap done = out;
                    final Bitmap soft = blur(done, dp);
                    mh().post(new Runnable() {
                        @Override
                        public void run() {
                            if (gen != generation) return;
                            shotBusy = false;
                            shot = done;
                            shotBlur = soft;
                            shotPer = 4f * dp;
                            shotAt = SystemClock.uptimeMillis();
                            photoMs = shotAt - t0;
                            if (done == null && !shotNoted) {
                                shotNoted = true;
                                Log.i("centro de notificaciones: la foto sale vacía o negra, el borde va sin doblar");
                            }
                            redraw();
                        }
                    });
                }
            });
        }

        /** Prepara el fondo de bloqueo; solo lo rehace si el usuario ha cambiado de fondo. */
        static void wallpaper(View root) {
            if (wallBusy) return;
            final Context ctx = root.getContext();
            final int w = root.getWidth(), h = root.getHeight();
            if (w <= 0 || h <= 0 || w > h) return;
            final boolean have = wall != null && wall.getWidth() == w && wall.getHeight() == h;
            wallBusy = true;
            final float dp = root.getResources().getDisplayMetrics().density;
            worker().post(new Runnable() {
                @Override
                public void run() {
                    Bitmap out = null;
                    try {
                        WallpaperManager wm = WallpaperManager.getInstance(ctx);
                        int id = wm.getWallpaperId(WallpaperManager.FLAG_LOCK);
                        if (id < 0) id = wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM);   // sin fondo de bloqueo propio
                        if (!have || id != wallId) {
                            out = LockClock.lockWallpaper(ctx, w, h);
                            if (out != null) wallId = id;
                        }
                    } catch (Throwable t) {
                        Log.e("centro de notificaciones (fondo de bloqueo)", t);
                    }
                    final Bitmap done = out;
                    final Bitmap soft = blur(done, dp);
                    mh().post(new Runnable() {
                        @Override
                        public void run() {
                            wallBusy = false;
                            if (done == null) return;
                            wall = done;
                            wallBlur = soft;
                            wallPer = 4f * dp;
                            // El reloj de cristal dobla el fondo: con uno nuevo, se rehace.
                            View r = rootRef == null ? null : rootRef.get();
                            if (state != IDLE && r != null) clock(r);
                            redraw();
                        }
                    });
                }
            });
        }

        /** Una sola copia muy desenfocada para todas las placas. Hilo de las imágenes. */
        private static Bitmap blur(Bitmap src, float dp) {
            if (src == null) return null;
            try {
                return GlassShader.shrinkBlur(src, 1f, 4f * dp, 14f * dp);
            } catch (Throwable t) {
                Log.e("centro de notificaciones (desenfoque de las placas)", t);
                return null;
            }
        }

        /**
         * Rehace el reloj si ha cambiado el minuto, el fondo o los ajustes del cristal. Hilo
         * principal; nunca en reposo salvo al tocar la barra de estado.
         */
        static void clock(View root) {
            if (!clockOn || !on() || clockBusy) return;
            final int w = root.getWidth(), h = root.getHeight();
            if (w <= 0 || h <= 0 || w > h) return;
            final boolean glassy = LockClock.enabled;
            final float g = LockClock.glass;
            int look = (((Float.floatToIntBits(g) * 31 + Float.floatToIntBits(LockClock.edge)) * 31
                    + Float.floatToIntBits(LockClock.refr)) * 31 + Float.floatToIntBits(LockClock.opacity)) * 31
                    + (glassy ? 1 : 0);
            final Bitmap bg = wall;
            int bgId = System.identityHashCode(bg);
            if (clockNow() && look == clockLook && (bg == null || bgId == clockWall)) return;
            final long until = (System.currentTimeMillis() / 60000L + 1) * 60000L;   // antes de pintar
            final Bitmap stock;
            try {
                stock = LockClock.stockFor(0.85f * w, 0.27f * h);
            } catch (Throwable t) {
                Log.e("centro de notificaciones (reloj)", t);
                return;
            }
            if (stock == null) return;
            clockBusy = true;
            clockLook = look;
            clockWall = bgId;
            final Context ctx = root.getContext();
            final float density = root.getResources().getDisplayMetrics().density;
            worker().post(new Runnable() {
                @Override
                public void run() {
                    try {
                        makeClock(stock, w, h, density, bg, ctx, glassy, g, until);
                    } catch (Throwable t) {
                        Log.e("centro de notificaciones (reloj)", t);
                    } finally {
                        mh().post(new Runnable() {
                            @Override
                            public void run() {
                                clockBusy = false;
                            }
                        });
                    }
                }
            });
        }

        /** Hilo de las imágenes: recorta la tinta, la reduce, la coloca y, si toca, la hace de cristal. */
        private static void makeClock(Bitmap stock, int w, int h, float density, Bitmap bg, Context ctx,
                                      boolean glassy, float g, long until) {
            long t0 = SystemClock.uptimeMillis();
            int sw = stock.getWidth(), sh = stock.getHeight();
            int[] line = new int[sw];
            int l = sw, r = -1, t = sh, b = -1;
            for (int y = 0; y < sh; y++) {
                stock.getPixels(line, 0, sw, 0, y, sw, 1);
                for (int x = 0; x < sw; x++) {
                    if ((line[x] >>> 24) <= 8) continue;
                    if (x < l) l = x;
                    if (x > r) r = x;
                    if (y < t) t = y;
                    b = y;
                }
            }
            if (r < 0) return;                                          // reloj vacío
            final int bw = r - l + 1, bh = b - t + 1;
            float scale = Math.min(1f, Math.min(0.27f * h / bh, 0.85f * w / bw));
            int nw = Math.max(1, Math.round(bw * scale)), nh = Math.max(1, Math.round(bh * scale));
            // Reducir de golpe más de la mitad se salta píxeles (dientes): primero a mitades.
            Bitmap cur = Bitmap.createBitmap(stock, l, t, bw, bh);
            while (cur.getWidth() / 2 >= nw && cur.getHeight() / 2 >= nh && cur.getWidth() > 1 && cur.getHeight() > 1) {
                cur = Bitmap.createScaledBitmap(cur, cur.getWidth() / 2, cur.getHeight() / 2, true);
            }
            if (cur.getWidth() != nw || cur.getHeight() != nh) cur = Bitmap.createScaledBitmap(cur, nw, nh, true);
            final int pad = Math.round(4f * density);                   // aire para el filo del cristal
            Bitmap small = Bitmap.createBitmap(nw + 2 * pad, nh + 2 * pad, Bitmap.Config.ARGB_8888);
            new Canvas(small).drawBitmap(cur, pad, pad, null);

            float half = density / 2f;
            final float x = (w - nw) / 2f;
            // Arriba a la derecha están los iconos de la cabecera: un reloj ancho baja más.
            final float y = x + nw > 0.78f * w ? 200f * half : 100f * half;
            final long msSmall = SystemClock.uptimeMillis() - t0;
            publish(small, x - pad, y - pad, y + nh, until);
            final String note = "centro de notificaciones: reloj " + bw + "x" + bh + " x" + Math.round(scale * 100) / 100f
                    + " -> " + nw + "x" + nh + " en y=" + Math.round(y) + ", reducido en " + msSmall + " ms";
            if (!glassy) {
                Log.i(note + ", sin cristal");
                return;
            }
            try {
                long t1 = SystemClock.uptimeMillis();
                Bitmap back = bg != null ? bg : LockClock.lockWallpaper(ctx, w, h);
                if (back == null) return;
                Bitmap soft = GlassShader.shrinkBlur(back, 1f, density, 1.5f * density);
                int[] at = new int[2];
                Bitmap glass = LockClock.render(small, soft, 1f / density, x - pad, y - pad, density, g, at);
                if (glass != null) publish(glass, x - pad + at[0], y - pad + at[1], y + nh, until);
                Log.i(note + ", cristal en " + (SystemClock.uptimeMillis() - t1) + " ms");
            } catch (Throwable e) {
                Log.e("centro de notificaciones (reloj de cristal)", e);   // se queda el reducido
            }
        }

        private static void publish(final Bitmap img, final float x, final float y, final float bottom, final long until) {
            mh().post(new Runnable() {
                @Override
                public void run() {
                    try {
                        clockImg = img;
                        clockX = x;
                        clockY = y;
                        clockBottom = bottom;
                        clockUntil = until;
                        headerClock();
                        syncPadding();
                        redraw();
                    } catch (Throwable t) {
                        fail("reloj", t);
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------------ el dibujo

    /**
     * La lámina, como fondo del panel de notificaciones. No guarda ninguna vista (usa las
     * referencias débiles de fuera).
     */
    private static final class Sheet extends Drawable {
        /**
         * Ancho del canto y cuánto dobla en el filo (dp), cuánto se separan los colores, y SIDE: cuánto
         * dobla el borde de abajo hacia los lados (0 en el centro, más cerca de las esquinas).
         * Tiene que cumplirse {@code 2 * REFR * (1 + CHROMA) * (1 + SIDE / 2) < BEVEL}: si no, un color
         * se da la vuelta y se ve doble.
         */
        private static final float BEVEL = 56f, REFR = 18f, CHROMA = 0.15f, SIDE = 0.6f;

        /**
         * El canto, transparente y nítido. Se parece al de la ficha de bloqueo, con dos diferencias:
         * <ul>
         *   <li>tapa del todo lo que hay debajo. Mezclar la copia doblada con lo real enseñaba los
         *       iconos dos veces. Donde empieza, casi no dobla, así que no se nota el escalón;</li>
         *   <li>separa los colores en seis pasos, no en tres: con tres, un icono se veía como tres copias.</li>
         * </ul>
         * {@code wp} mezcla la foto con el fondo de bloqueo igual que por dentro, y {@code dim} lo oscurece igual.
         */
        private static final String GLASS =
                "uniform shader img;\n"
                + "uniform shader wall;\n"
                + "uniform float2 size;\n"
                + "uniform float radius;\n"
                + "uniform float lift;\n"
                + "uniform float bevel;\n"
                + "uniform float refr;\n"
                + "uniform float chroma;\n"
                + "uniform float side;\n"
                + "uniform float wp;\n"
                + "uniform float dim;\n"
                + "half3 back(float2 p) {\n"
                + "  if (wp >= 1.0) return wall.eval(p).rgb;\n"
                + "  half3 a = img.eval(p).rgb;\n"
                + "  return wp <= 0.0 ? a : mix(a, wall.eval(p).rgb, half(wp));\n"
                + "}\n"
                + "half4 main(float2 xy) {\n"
                + "  float2 hs = size * 0.5;\n"
                + "  float2 p = float2(xy.x, xy.y + lift) - hs;\n"
                + "  float2 qn = abs(p) - hs + radius;\n"
                + "  float sd = length(max(qn, 0.0)) + min(max(qn.x, qn.y), 0.0) - radius;\n"
                + "  float d = -sd;\n"
                + "  if (sd > 0.5) return half4(0.0);\n"
                // Para doblar, la esquina se redondea con el ancho del canto: con la de la pantalla, más
                // cerrada, se vería una arruga en diagonal donde se juntan el lado y el fondo.
                + "  float2 qb = abs(p) - hs + bevel;\n"
                + "  float2 m = max(qb, 0.0);\n"
                + "  float x = min(length(m) / bevel, 1.0);\n"         // 0 dentro, 1 en el filo
                + "  if (x <= 0.0) return half4(0.0);\n"
                + "  float2 n = sign(p) * normalize(m);\n"
                + "  float2 dir = n + float2(side * p.x / hs.x * abs(n.y), 0.0);\n"
                + "  float2 off = -dir * refr * x * x;\n"
                + "  half3 col;\n"
                // Donde los colores se separan menos de un píxel basta con leer la imagen una vez: es
                // un tercio de la franja, y con seis lecturas en todas partes el cierre iba a tirones.
                + "  if (chroma * length(off) < 0.75) {\n"
                + "    col = back(xy + off);\n"
                + "  } else {\n"
                + "    half3 sum = half3(0.0);\n"
                + "    half3 tot = half3(0.0);\n"
                + "    for (int i = 0; i < 6; i++) {\n"
                + "      float t = float(i) * 0.4 - 1.0;\n"                // -1 azul, 0 verde, 1 rojo
                + "      half3 w = half3(half(max(t, 0.0)), half(1.0 - abs(t)), half(max(-t, 0.0)));\n"
                + "      sum += back(xy + off * (1.0 + chroma * t)) * w;\n"
                + "      tot += w;\n"
                + "    }\n"
                + "    col = sum / tot;\n"
                + "  }\n"
                + "  col *= half(1.0 - dim);\n"
                + "  float line = 1.0 - smoothstep(0.75, 2.25, d);\n"
                + "  float lit = 0.45 + 0.55 * max(n.y, 0.0);\n"
                + "  col = mix(col, half3(1.0), half(clamp(line * 0.9 * lit, 0.0, 1.0)));\n"
                + "  float a = clamp(0.5 - sd, 0.0, 1.0) * smoothstep(0.0, 0.1, x);\n"
                + "  return half4(col * half(a), half(a));\n"
                + "}\n";
        private final float dp;
        private float radius;
        private RuntimeShader shader;
        private Bitmap shaderImg, shaderWall;
        private final Paint wallPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint dimPaint = new Paint();
        private final Paint edgePaint = new Paint();
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();
        private final RectF dest = new RectF();
        private final Matrix imgM = new Matrix();
        private final int[] at = new int[2], screen = new int[2];
        private boolean failed;
        private final Paint clockPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint shotPlate = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint wallPlate = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint veil = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hair = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Bitmap shotPlateImg, wallPlateImg;
        private final int[] stackAt = new int[2];

        /** Suelta las imágenes: ni el sombreador del canto ni las placas deben retener la foto. */
        void release() {
            shader = null;
            shaderImg = shaderWall = null;
            edgePaint.setShader(null);
            shotPlate.setShader(null);
            wallPlate.setShader(null);
            shotPlateImg = wallPlateImg = null;
        }

        Sheet(float dp) {
            this.dp = dp;
            dimPaint.setColor(0x1F000000);                              // negro al 12 %
            dimPaint.setAntiAlias(true);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(dp);
            linePaint.setColor(0x59FFFFFF);                             // blanco al 35 %
            hair.setStyle(Paint.Style.STROKE);
            hair.setStrokeWidth(1f);
        }

        @Override
        public void draw(Canvas c) {
            if (state == IDLE || failed) return;                        // en reposo no pinta nada
            int save = -1;
            try {
                View root = rootRef == null ? null : rootRef.get();
                View host = hostRef == null ? null : hostRef.get();
                if (root == null || host == null) return;
                int w = root.getWidth(), h = root.getHeight();
                if (w <= 0 || h <= 0) return;
                if (statOn) {
                    long now = SystemClock.uptimeMillis();
                    long gap = now - statLastDraw;
                    // Más de 250 ms es el dedo parado, no un tirón.
                    if (statLastDraw > 0 && gap > 34 && gap < 250) statGaps++;
                    statLastDraw = now;
                    statFrames++;
                }
                if (radius <= 0f) radius = LockSheet.screenRadius(root, dp);
                float rad = Math.min(radius, w / 2f);
                host.getLocationInWindow(at);
                root.getLocationOnScreen(screen);
                save = c.save();
                c.translate(0f, -at[1]);                                // coordenadas de la ventana en vertical

                // 1. El fondo de bloqueo, a pantalla completa.
                Bitmap wall = Images.wall;
                if (wp > 0f && wall != null) {
                    wallPaint.setAlpha((int) (255f * wp));
                    dest.set(-screen[0], -screen[1], w - screen[0], h - screen[1]);
                    c.drawBitmap(wall, null, dest, wallPaint);
                }

                // 2. Dentro de la lámina, un poco más oscuro, pero solo con el fondo de bloqueo:
                // sobre el escritorio o una app el cristal es transparente del todo.
                rect.set(0f, edge - h, w, edge);
                dimPaint.setAlpha((int) (0x1F * wp));
                c.drawRoundRect(rect, rad, rad, dimPaint);

                // 3. El canto, debajo del reloj y de las placas: ahora es opaco y las taparía.
                float lift = h - edge;
                if (lift > 0.5f && edge > 0f) {
                    boolean full = wp >= 1f && wall != null;
                    Bitmap img = full ? wall : Images.shot;
                    if (img != null) drawRim(c, img, wall != null ? wall : img, w, h, rad, lift);
                    else drawLine(c, w, h, rad);
                }

                // 4. Reloj y placas, solo dentro de la lámina.
                if (edge > 0f) {
                    int inside = c.save();
                    c.clipRect(0f, 0f, w, edge);
                    if (clockOn && clockNow()) {
                        float cy = Images.clockY + (edge - h) + clockShift();
                        clockPaint.setAlpha(suspended ? (int) (255f * wp) : 255);
                        c.drawBitmap(Images.clockImg, Images.clockX - screen[0], cy - screen[1], clockPaint);
                    }
                    if (!suspended) drawPlates(c, root, h);             // en pausa HyperOS pone las suyas
                    c.restoreToCount(inside);
                }

            } catch (Throwable t) {
                failed = true;                                          // una vez: no inundar el registro
                fail("dibujo", t);
            } finally {
                if (save >= 0) c.restoreToCount(save);
            }
        }

        /** Sitio de la vista dentro de la ventana por su colocación (sin la matriz que le ponemos). */
        private void layoutSpot(View v, View root) {
            float x = 0f, y = 0f;
            for (View p = v; p != null && p != root; ) {
                x += p.getLeft() + p.getTranslationX();
                y += p.getTop() + p.getTranslationY();
                Object up = p.getParent();
                p = up instanceof View ? (View) up : null;
                if (p != null) {
                    x -= p.getScrollX();
                    y -= p.getScrollY();
                }
            }
            stackAt[0] = Math.round(x);
            stackAt[1] = Math.round(y);
        }

        /** Alinea la copia desenfocada con la pantalla (no con la tarjeta). */
        private Bitmap align(Paint paint, Bitmap was, Bitmap img, float per) {
            if (img == was) return was;
            BitmapShader b = new BitmapShader(img, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            imgM.setScale(per, per);
            imgM.postTranslate(-screen[0], -screen[1]);
            b.setLocalMatrix(imgM);
            paint.setShader(b);
            return img;
        }

        /** Las placas de las tarjetas: HyperOS las hace con el desenfoque que apagamos. */
        private void drawPlates(Canvas c, View root, int h) {
            View s = stackRef == null ? null : stackRef.get();
            if (!(s instanceof ViewGroup) || !s.isShown()) return;
            ViewGroup stack = (ViewGroup) s;
            layoutSpot(stack, root);
            Bitmap shot = Images.shotBlur, wall = Images.wallBlur;
            if (shot != null) shotPlateImg = align(shotPlate, shotPlateImg, shot, Images.shotPer);
            if (wall != null) wallPlateImg = align(wallPlate, wallPlateImg, wall, Images.wallPer);
            float round = 20f * dp;
            for (int i = 0, n = stack.getChildCount(); i < n; i++) {
                View row = stack.getChildAt(i);
                if (row.getVisibility() != View.VISIBLE || !isRow(row)) continue;
                float alpha = Math.min(1f, row.getAlpha());
                if (alpha <= 0f) continue;
                int full = rowInt(actualHeightF, row, row.getHeight());
                if (full <= 0) continue;
                float left = stackAt[0] + row.getLeft() + rowSlide(row);
                float top = stackAt[1] + row.getY() + (edge - h);
                // El recorte de arriba de HyperOS no se usa: corta la placa donde empieza la lista, y al
                // desplazarla el texto seguía subiendo (como en iOS) pero sin fondo.
                rect.set(left, top, left + row.getWidth(),
                        top + full - rowInt(clipBottomF, row, 0));
                if (rect.bottom <= rect.top) continue;
                boolean under = wp < 1f && shot != null, over = wp > 0f && wall != null;
                if (under) {
                    shotPlate.setAlpha((int) (255f * alpha));
                    c.drawRoundRect(rect, round, round, shotPlate);
                }
                boolean copy = under || (wp >= 1f && over);
                if (!copy) {
                    // Mientras llega la foto (unos 0,2 s), un velo suave. Si no va a llegar (una app casi
                    // negra o protegida), una placa opaca: si no, su texto se mezcla con el de la tarjeta.
                    if (Images.shotBusy) veil.setColor(((int) (0.30f * 255f * alpha)) << 24);
                    else veil.setColor(((int) (0.94f * 255f * alpha)) << 24 | 0x1C1C1E);
                    c.drawRoundRect(rect, round, round, veil);
                }
                if (over) {
                    wallPlate.setAlpha((int) (255f * alpha * wp));
                    c.drawRoundRect(rect, round, round, wallPlate);
                }
                if (copy) {
                    veil.setColor(((int) (0.12f * 255f * alpha)) << 24 | 0xFFFFFF);
                    c.drawRoundRect(rect, round, round, veil);
                }
                hair.setColor(((int) (0.28f * 255f * alpha)) << 24 | 0xFFFFFF);
                c.drawRoundRect(rect, round, round, hair);
            }
        }

        /**
         * El canto de cristal de la ficha de bloqueo, pero solo en tres tiras (abajo y los lados):
         * el sombreador en toda la pantalla costaba mucho y por dentro no pinta nada.
         */
        private void drawRim(Canvas c, Bitmap img, Bitmap wall, int w, int h, float rad, float lift) {
            if (Build.VERSION.SDK_INT < 33) return;
            if (shader == null) shader = new RuntimeShader(GLASS);
            if (shaderImg != img) {
                shaderImg = img;
                shader.setInputShader("img", onScreen(img, w));
            }
            if (shaderWall != wall) {
                shaderWall = wall;
                shader.setInputShader("wall", onScreen(wall, w));
            }
            float bevel = BEVEL * dp;
            shader.setFloatUniform("size", w, h);
            shader.setFloatUniform("radius", rad);
            shader.setFloatUniform("lift", lift);
            shader.setFloatUniform("bevel", bevel);
            shader.setFloatUniform("refr", REFR * dp * Math.min(1f, lift / (h / 8f)));
            shader.setFloatUniform("chroma", CHROMA);
            shader.setFloatUniform("side", SIDE);
            shader.setFloatUniform("wp", wp);
            shader.setFloatUniform("dim", 0x1F / 255f * wp);
            edgePaint.setShader(shader);
            float top = Math.max(0f, edge - Math.max(rad, bevel));
            c.drawRect(0f, top, w, edge, edgePaint);
            if (top > 0f) {
                c.drawRect(0f, 0f, bevel, top, edgePaint);
                c.drawRect(w - bevel, 0f, w, top, edgePaint);
            }
        }

        /** Una imagen de pantalla completa, colocada en las coordenadas de la ventana. */
        private BitmapShader onScreen(Bitmap b, int w) {
            BitmapShader s = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            s.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            float k = w / (float) Math.max(1, b.getWidth());
            imgM.setScale(k, k);
            imgM.postTranslate(-screen[0], -screen[1]);
            s.setLocalMatrix(imgM);
            return s;
        }

        /** Sin foto todavía (o pantalla protegida): solo un filo de luz por el borde de abajo. */
        private void drawLine(Canvas c, int w, int h, float rad) {
            float in = dp / 2f;
            int s = c.save();
            c.clipRect(0f, edge - rad, w, edge);
            rect.set(in, edge - h, w - in, edge - in);
            path.rewind();
            path.addRoundRect(rect, rad, rad, Path.Direction.CW);
            c.drawPath(path, linePaint);
            c.restoreToCount(s);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private NotifSheet() {
    }
}
