package com.icehome.up;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Matrix;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Entrada de los iconos como en el iPhone, al desbloquear y al cerrar el centro de notificaciones:
 * salen todos a la vez desde muy cerca (cinco veces más grandes, casi todos fuera de la pantalla) y
 * caen a su sitio; cuanto más lejos del centro, más despacio, así que llegan primero los del centro.
 * Se pasan un poco y vuelven, más cuanto más fuerte se desliza. Medidas en {@code docs/ENTRADA_INICIO_IOS.md}.
 *
 * <ul>
 *   <li><b>Al desbloquear</b> ocupa el lugar de la animación de HyperOS, que ya esconde los iconos
 *       al apagar la pantalla y decide cuándo sueltan: solo se cambia el movimiento.</li>
 *   <li><b>Al cerrar las notificaciones</b> manda SystemUI ({@link com.icehome.up.cc.HomeSignal}):
 *       esconder cuando la lámina lo tapa todo, entrar cuando ya casi se ha ido.</li>
 * </ul>
 *
 * <p>Las piezas se mueven con {@link View#setAnimationMatrix} y se esconden con
 * {@link View#setTransitionAlpha}: van aparte de la escala, la posición y la opacidad del launcher,
 * así que nunca se pisan, y quitarlas lo deja todo como estaba.
 *
 * <p>Todo en el hilo principal del launcher.
 */
public final class HomeEnter {

    /** Ajuste {@code icehome_home_enter}. */
    static volatile boolean enabled;

    /** Mensajes de SystemUI. */
    public static final int HIDE = 1, PLAY = 2, SHOW = 3;
    /** Respuestas: aquí está mi buzón / los iconos ya no se ven. */
    public static final int HOME = 11, HIDDEN = 12;
    public static final String HELLO = "com.icehome.up.ENTER_HELLO";
    public static final String GUARD = "android.permission.STATUS_BAR_SERVICE";

    // Valores medidos siguiendo 12 piezas en un vídeo del iPhone a cámara lenta (~120 por segundo).
    /** Cuánto más grandes empiezan: 4,3 = escala 5,3. */
    private static final float GROW = 4.3f;
    /**
     * Respuesta del muelle (s) según la distancia al centro u (0..1, 1 = la esquina):
     * NEAR + FAR·u^CURVE. Cerca, 0,31 s; un icono de la fila de arriba, unos 0,8 s.
     */
    private static final float NEAR = 0.307f, FAR = 1.488f, CURVE = 3.37f, MAX_U = 0.76f;
    /** Amortiguación: con un deslizamiento suave, normal y fuerte. Menos es más rebote. */
    private static final float SOFT = 0.90f, NORMAL = 0.85f, HARD = 0.73f;
    /** Lo que dura la caída respecto a lo medido: un gesto suave la alarga y uno fuerte la acorta. */
    private static final float SOFT_TIME = 1.05f, HARD_TIME = 0.88f;
    /** Velocidad del dedo (pantallas por segundo) que cuenta como normal y como fuerte. */
    private static final float NORMAL_V = 2f, HARD_V = 7.5f;
    /** El dock no se agranda: sube desde abajo, sale un poco después y rebota más. */
    private static final float DOCK_FROM = 1f, DOCK = 0.57f, DOCK_LAG = 0.04f, DOCK_LOOSER = 0.13f;
    private static final float FADE = 0.03f;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> resumed = new WeakReference<>(null);
    private static boolean attached;

    /** Una pieza del escritorio: un icono, una carpeta, un widget o algo del dock. */
    private static final class Piece {
        View v;
        float dx, dy;                       // del origen de la pieza al centro de la pantalla
        float omega;
        boolean dock;
        boolean fade;                       // su opacidad la llevamos nosotros
    }

    private static final List<Piece> pieces = new ArrayList<>();
    /** Los padres recortarían las piezas agrandadas: se les quita el recorte y se les devuelve. */
    private static final List<Object[]> clips = new ArrayList<>();
    private static final Matrix M = new Matrix();
    private static View root;
    private static boolean hidden, playing;
    private static float clock, zeta = NORMAL, pace = 1f;            // pace: cuánto se alarga o acorta
    private static long lastNs, startedAt;
    private static int frames, slow;
    private static String why = "";

    // ---------------------------------------------------------------- instalación

    static void install(ClassLoader cl) {
        Class<?> c = XposedHelpers.findClass("com.miui.home.launcher.compat.UserPresentAnimationCompatComplex", cl);
        Method show = null;
        for (Method m : XposedHelpers.declaredMethods(c)) {
            if (m.getName().equals("showAnimation") && m.getParameterCount() == 0) show = m;
        }
        if (show == null) throw new IllegalStateException("este launcher no tiene showAnimation");
        XposedBridge.hookMethod(show, new XC_MethodHook() {
            @Override
            protected boolean skip(Object self) {
                return !enabled;
            }

            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!active()) return;
                    Activity a = resumed.get();
                    if (a == null) return;
                    // Primero se reúnen las piezas: si algo falla, sigue la animación de HyperOS.
                    if (!collect(a, p.thisObject)) return;
                    XposedHelpers.callMethod(p.thisObject, "resetAnimation");
                    start("desbloqueo", -1f);
                    p.setResult(null);
                } catch (Throwable t) {
                    Log.e("entrada de iconos (desbloqueo)", t);
                    finish(null);
                }
            }
        });
        Log.i("entrada de los iconos: hook instalado");
    }

    static boolean active() {
        return enabled && !Exclude.paused && ValueAnimator.areAnimatorsEnabled();
    }

    /** Desde el arranque del launcher: qué pantalla se ve y el buzón para SystemUI. */
    static synchronized void attach(Application app) {
        if (attached) return;
        attached = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityResumed(Activity a) {
                if (a.getClass().getSimpleName().equals("Launcher")) {
                    resumed = new WeakReference<>(a);
                    MAIN.removeCallbacks(GONE);
                }
            }

            @Override
            public void onActivityPaused(Activity a) {
                if (resumed.get() != a) return;
                resumed = new WeakReference<>(null);
                // Con la tecla de inicio el launcher se pausa y vuelve enseguida: se espera un
                // poco antes de dar los iconos por perdidos, para que entren con su animación.
                if (hidden) MAIN.postDelayed(GONE, 500);
            }

            @Override
            public void onActivityCreated(Activity a, Bundle b) {
            }

            @Override
            public void onActivityStarted(Activity a) {
            }

            @Override
            public void onActivityStopped(Activity a) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity a, Bundle b) {
            }

            @Override
            public void onActivityDestroyed(Activity a) {
            }
        });
        // Solo lo puede mandar quien tenga el permiso de la barra de estado: SystemUI, no otra app.
        app.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                try {
                    Messenger m = i.getParcelableExtra("m");
                    if (m != null) hello(m);
                } catch (Throwable t) {
                    Log.e("entrada de iconos: saludo", t);
                }
            }
        }, new IntentFilter(HELLO), GUARD, null, Context.RECEIVER_EXPORTED);
    }

    private static void hello(final Messenger systemUi) throws Exception {
        // Si SystemUI se cierra con los iconos escondidos, nadie avisaría de enseñarlos.
        systemUi.getBinder().linkToDeath(new IBinder.DeathRecipient() {
            @Override
            public void binderDied() {
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (hidden) finish("se cerró la interfaz del sistema");
                    }
                });
            }
        }, 0);
        Message r = Message.obtain(null, HOME);
        r.replyTo = new Messenger(new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message m) {
                try {
                    if (m.what == HIDE) hide(systemUi);
                    else if (m.what == PLAY) {
                        if (hidden) {
                            // El retraso del aviso: si crece, los iconos llegarían tarde.
                            float v = m.getData().getFloat("v", -1f);
                            start("notificaciones, aviso en " + (SystemClock.uptimeMillis() - m.getData().getLong("t"))
                                    + " ms, fuerza " + (v < 0f ? "normal" : String.format(java.util.Locale.US, "%.1f", v)), v);
                        }
                    } else if (m.what == SHOW && (hidden || playing)) finish(m.getData().getString("why"));
                } catch (Throwable t) {
                    Log.e("entrada de iconos (aviso)", t);
                    finish(null);
                }
            }
        });
        systemUi.send(r);
    }

    // ---------------------------------------------------------------- esconder

    private static void hide(final Messenger systemUi) {
        Activity a = resumed.get();
        if (a == null || !active() || hidden) return;
        // Solo con el escritorio normal delante: ni cajón, ni recientes, ni editando, ni una carpeta.
        if (!Boolean.TRUE.equals(XposedHelpers.callMethod(a, "shouldShowUserPresentAnimation"))) return;
        try {
            if (Boolean.TRUE.equals(XposedHelpers.callMethod(a, "isFolderShowing"))) return;
        } catch (Throwable ignored) {                           // otro launcher: no tiene ese método
        }
        if (!collect(a, XposedHelpers.callMethod(a, "getUserPresentAnimation"))) return;
        hidden = true;
        for (Piece p : pieces) if (p.fade) p.v.setTransitionAlpha(0f);
        root.getViewTreeObserver().addOnWindowFocusChangeListener(FOCUS);
        MAIN.postDelayed(STILL_FOCUSED, 3000);
        // Tras el siguiente fotograma ya no están en pantalla: SystemUI puede rehacer su foto.
        root.postOnAnimationDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    if (hidden) systemUi.send(Message.obtain(null, HIDDEN));
                } catch (Throwable ignored) {                   // SystemUI ha muerto: lo ve linkToDeath
                }
            }
        }, 34);
    }

    // Redes de seguridad. Con el panel abierto el foco lo tiene él: si vuelve al escritorio, el
    // panel se ha ido y los iconos tienen que estar, haya llegado el aviso o no.
    private static final ViewTreeObserver.OnWindowFocusChangeListener FOCUS = new ViewTreeObserver.OnWindowFocusChangeListener() {
        @Override
        public void onWindowFocusChanged(boolean has) {
            MAIN.removeCallbacks(LATE);
            if (has && hidden) MAIN.postDelayed(LATE, 900);
        }
    };
    private static final Runnable LATE = new Runnable() {
        @Override
        public void run() {
            if (hidden) finish("el aviso de entrar no llegó");
        }
    };
    private static final Runnable GONE = new Runnable() {
        @Override
        public void run() {
            if (hidden) finish("hay otra app delante");
        }
    };
    private static final Runnable STILL_FOCUSED = new Runnable() {
        @Override
        public void run() {
            if (hidden && (root == null || root.hasWindowFocus())) finish("el panel no está delante");
        }
    };

    // ---------------------------------------------------------------- las piezas

    /** Reúne lo que se ve (página actual y dock), con lo que HyperOS usa para su propia animación. */
    private static boolean collect(Activity a, Object anim) {
        finish(null);
        View decor = a.getWindow().getDecorView();
        float w = decor.getWidth(), h = decor.getHeight();
        if (anim == null || w <= 0 || w > h) return false;      // en horizontal no hay medidas
        View workspace = (View) XposedHelpers.callMethod(anim, "getWorkspace");
        Object cell = workspace == null ? null : XposedHelpers.callMethod(workspace, "getCurrentCellLayout");
        if (cell == null || !workspace.isShown()) return false;
        Method all = null;
        for (Class<?> k = anim.getClass(); k != null && all == null; k = k.getSuperclass()) {
            for (Method m : XposedHelpers.declaredMethods(k)) {
                if (m.getName().equals("operateAllPresentAnimationRelatedViews") && m.getParameterCount() == 2) all = m;
            }
        }
        if (all == null) return false;
        final Set<View> found = Collections.newSetFromMap(new IdentityHashMap<View, Boolean>());
        try {
            all.setAccessible(true);
            all.invoke(anim, new Consumer<View>() {
                @Override
                public void accept(View v) {
                    if (v == null || v.getWidth() <= 0 || v.getHeight() <= 0 || !v.isAttachedToWindow()) return;
                    // El dock entra entero, como en el iPhone: la barra de cristal es el fondo de
                    // HotSeats, y moviendo solo sus iconos se quedaba quieta y vacía.
                    View dock = dockOf(v);
                    found.add(dock != null ? dock : v);
                }
            }, cell);
        } catch (Throwable t) {
            Log.e("entrada de iconos: piezas", t);
            return false;
        }
        int[] at = new int[2];
        float far = (float) Math.hypot(w, h) / 2f;
        for (View v : found) {
            if (inside(v, found)) continue;                     // ya la mueve su padre: iría el doble
            rest(v, at);
            Piece p = new Piece();
            p.v = v;
            p.dx = w / 2f - at[0];
            p.dy = h / 2f - at[1];
            p.dock = dockOf(v) == v;
            float cx = v.getWidth() / 2f - p.dx, cy = v.getHeight() / 2f - p.dy;
            float u = Math.min(MAX_U, (float) Math.hypot(cx, cy) / far);
            p.omega = (float) (2 * Math.PI / (p.dock ? DOCK : NEAR + FAR * Math.pow(u, CURVE)));
            if (p.dock) p.dy = cy;                              // lo que baja: su distancia al centro
            p.fade = !com.icehome.up.cc.FluidHome.hides(v);     // ese widget lo lleva el reloj fluido
            pieces.add(p);
        }
        if (pieces.isEmpty()) return false;
        root = decor;
        return true;
    }

    /** El dock en el que está (o que es) esta vista; null si no es del dock. */
    private static View dockOf(View v) {
        for (Object p = v; p instanceof View; p = ((View) p).getParent()) {
            if (p.getClass().getSimpleName().equals("HotSeats")) return (View) p;
        }
        return null;
    }

    private static boolean inside(View v, Set<View> set) {
        for (ViewParent p = v.getParent(); p instanceof View; p = p.getParent()) if (set.contains(p)) return true;
        return false;
    }

    /** Sitio de reposo en la ventana, sin contar escalas ni desplazamientos de otras animaciones. */
    private static void rest(View v, int[] out) {
        int x = 0, y = 0;
        for (View c = v; c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) {
            x += c.getLeft();
            y += c.getTop();
            if (c != v) {
                x -= c.getScrollX();
                y -= c.getScrollY();
            }
        }
        out[0] = x;
        out[1] = y;
    }

    private static void unclip() {
        Set<View> seen = Collections.newSetFromMap(new IdentityHashMap<View, Boolean>());
        for (Piece p : pieces) {
            for (ViewParent q = p.v.getParent(); q instanceof ViewGroup; q = q.getParent()) {
                ViewGroup g = (ViewGroup) q;
                if (!seen.add(g)) break;                        // de aquí para arriba ya está hecho
                boolean c = g.getClipChildren(), d = g.getClipToPadding();
                if (!c && !d) continue;
                clips.add(new Object[]{new WeakReference<>(g), c, d});
                g.setClipChildren(false);
                g.setClipToPadding(false);
            }
        }
    }

    // ---------------------------------------------------------------- la animación

    /** {@code speed}: velocidad del dedo en pantallas por segundo; negativa = no hubo gesto. */
    private static void start(String from, float speed) {
        why = from;
        zeta = NORMAL;
        pace = 1f;
        if (speed >= 0f && speed < NORMAL_V) {
            float k = speed / NORMAL_V;
            zeta = SOFT + (NORMAL - SOFT) * k;
            pace = SOFT_TIME + (1f - SOFT_TIME) * k;
        } else if (speed >= 0f) {
            float k = Math.min(1f, (speed - NORMAL_V) / (HARD_V - NORMAL_V));
            zeta = NORMAL + (HARD - NORMAL) * k;
            pace = 1f + (HARD_TIME - 1f) * k;
        }
        hidden = false;
        playing = true;
        clock = 0f;
        lastNs = 0;
        frames = slow = 0;
        startedAt = SystemClock.uptimeMillis();
        unwatch();
        unclip();
        apply();
        Choreographer.getInstance().removeFrameCallback(FRAME);
        Choreographer.getInstance().postFrameCallback(FRAME);
    }

    private static final Choreographer.FrameCallback FRAME = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long ns) {
            if (!playing) return;
            try {
                // El reloj avanza como mucho 34 ms por fotograma: al desbloquear el móvil va
                // cargado, y un tirón se comería media animación.
                if (lastNs != 0) {
                    float dt = (ns - lastNs) / 1e9f;
                    if (dt > 0.025f) slow++;
                    clock += Math.min(0.034f, Math.max(0f, dt));
                }
                lastNs = ns;
                frames++;
                if (apply()) {
                    String s = "entrada de iconos (" + why + "): " + pieces.size() + " piezas, " + frames + " fotogramas, "
                            + slow + " lentos, " + (SystemClock.uptimeMillis() - startedAt) + " ms";
                    finish(null);
                    Log.i(s);
                } else Choreographer.getInstance().postFrameCallback(this);
            } catch (Throwable t) {
                Log.e("entrada de iconos (animación)", t);
                finish(null);
            }
        }
    };

    /**
     * Coloca cada pieza. Muelle con algo de rebote (amortiguación ζ < 1) que parte parado: lo que le
     * falta es e^(-ζωt)·(cos ωd·t + ζω/ωd·sen ωd·t), con ω = 2π/respuesta y ωd = ω·√(1-ζ²).
     * Agrandar desde el centro de la pantalla mueve y escala a la vez, como si cayeran hacia el fondo.
     *
     * @return true si ya están todas en su sitio.
     */
    private static boolean apply() {
        boolean done = true;
        for (int i = 0; i < pieces.size(); i++) {
            Piece p = pieces.get(i);
            float t = Math.max(0f, clock / pace - (p.dock ? DOCK_LAG : 0f));
            float z = p.dock ? zeta - DOCK_LOOSER : zeta, from = p.dock ? DOCK_FROM : GROW;
            float root1 = (float) Math.sqrt(1f - z * z), wd = p.omega * root1;
            float fall = from * (float) Math.exp(-z * p.omega * t);
            // Se da por llegada cuando ya no puede moverse ni medio píxel: con rebote pasa por su
            // sitio antes de quedarse quieta, así que se mira cuánto le queda por oscilar.
            if (fall / root1 > 0.001f) {
                done = false;
                float left = fall * (float) (Math.cos(wd * t) + z / root1 * Math.sin(wd * t));
                if (p.dock) M.setTranslate(0f, left * p.dy);
                else M.setScale(1f + left, 1f + left, p.dx, p.dy);
                p.v.setAnimationMatrix(M);
            } else p.v.setAnimationMatrix(null);
            if (p.fade) p.v.setTransitionAlpha(Math.min(1f, t / FADE));
        }
        return done;
    }

    private static void unwatch() {
        MAIN.removeCallbacks(LATE);
        MAIN.removeCallbacks(GONE);
        MAIN.removeCallbacks(STILL_FOCUSED);
        try {
            if (root != null) root.getViewTreeObserver().removeOnWindowFocusChangeListener(FOCUS);
        } catch (Throwable ignored) {
        }
    }

    /** Todo a su sitio y visible, desde cualquier estado. {@code reason} != null se anota. */
    private static void finish(String reason) {
        if (reason != null && (hidden || playing)) Log.i("entrada de iconos: fin (" + reason + ")");
        hidden = playing = false;
        unwatch();
        for (Piece p : pieces) {
            try {
                p.v.setAnimationMatrix(null);
                if (p.fade) p.v.setTransitionAlpha(1f);
            } catch (Throwable ignored) {                       // una pieza rota no deja escondidas a las demás
            }
        }
        pieces.clear();
        for (Object[] c : clips) {
            ViewGroup g = (ViewGroup) ((WeakReference<?>) c[0]).get();
            if (g == null) continue;
            g.setClipChildren((Boolean) c[1]);
            g.setClipToPadding((Boolean) c[2]);
        }
        clips.clear();
        root = null;
    }

    private HomeEnter() {
    }
}
