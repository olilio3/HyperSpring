package com.icehome.up.cc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Matrix;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;

import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.KeyguardManager;
import android.view.Display;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.animation.LinearInterpolator;
import android.view.RoundedCorner;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.WeakHashMap;

/**
 * Ficha de cristal al deslizar hacia arriba en la pantalla de bloqueo (estilo iOS 26).
 *
 * <p>En HyperOS, deslizar hacia arriba saca el teclado PIN (el bouncer) y
 * {@code KeyguardPanelViewController.setBouncerShowingFraction$default} recibe cuánto ha subido.
 * {@link PinBackdrop} engancha ese método y avisa aquí con {@link #onFraction}. Con la fracción
 * se pinta, en el {@code ViewOverlay} de la raíz de la ventana, una «ficha»: la pantalla de bloqueo
 * que sube con el borde inferior en {@code y = H·(1-f)}, con las esquinas de abajo redondeadas como
 * las de la pantalla y un canto de cristal líquido (aro de luz y banda de lente que dobla el fondo).
 *
 * <p>Se usa el overlay (y no una vista nueva) porque no toca el árbol de vistas de SystemUI: añadir
 * o quitar vistas dentro de un hook podría romper su layout. El drawable se queda en el overlay;
 * cuando la fracción es 0 o 1 simplemente no pinta. Nunca lanza: un fallo aquí no puede romper
 * SystemUI.
 */
public final class LockSheet {

    /** Interruptor del ajuste {@code telon_pin_sheet}. Lo asigna telon.Tune.reload. */
    public static volatile boolean enabled;
    /** Interruptor de {@code telon_pin_sheet_move}: el reloj y lo que va con él suben con la ficha. */
    public static volatile boolean moveClock = true;

    /** Una ficha por ventana raíz. Débil por la clave; el valor solo guarda la raíz con WeakReference. */
    private static final WeakHashMap<View, Sheet> SHEETS = new WeakHashMap<>();
    private static boolean shown;                                       // alguna ficha pintando (solo hilo principal)

    // Seguimiento del gesto, para anotar una sola vez min→max de la fracción.
    private static long lastCall;
    private static float gMin, gMax;
    /** Desde cuándo se quiere el fondo: una captura anterior puede ser de otra pantalla. */
    private static volatile long since;

    // Vista del controlador, buscada con reflexión una sola vez por clase.
    private static Field viewField;
    private static Class<?> viewFieldOwner;
    private static boolean viewFieldTried;
    private static boolean sheetNoted;

    // Paso del hilo del hook al principal (casi siempre ya es el principal: entonces no se usa).
    private static volatile WeakReference<Object> pendingCtl;
    private static volatile float pendingF;
    private static Handler mainHandler;
    private static final Runnable APPLY = new Runnable() {
        @Override
        public void run() {
            WeakReference<Object> r = pendingCtl;
            handle(r == null ? null : r.get(), pendingF);
        }
    };

    /** Lo llama PinBackdrop tras intentar el hook de la fracción. */
    static void hookInstalled(boolean ok) {
        try {
            com.icehome.up.telon.Log.i(ok ? "ficha de cristal: hook instalado"
                    : "ficha de cristal: sin hook (no está setBouncerShowingFraction$default)");
        } catch (Throwable ignored) {
        }
    }

    /** Llamado desde el hook en cada cambio de fracción. Barato cuando está apagada. */
    static void onFraction(Object controller, float f) {
        try {
            float prevFrac = lastFrac;
            lastFrac = f;                                               // la usa el gesto del dedo para saber si el PIN ya está a la vista
            if (prevFrac < 0.5f && f >= 0.5f) PinGlass.bouncerShown();  // las teclas entran con rebote
            boolean on = enabled && PinGlass.enabled && Build.VERSION.SDK_INT >= 33;
            if (!on && !shown) return;
            if (Looper.myLooper() == Looper.getMainLooper()) {
                handle(controller, on ? f : 0f);
            } else {
                pendingCtl = new WeakReference<>(controller);
                pendingF = on ? f : 0f;
                if (mainHandler == null) mainHandler = new Handler(Looper.getMainLooper());
                mainHandler.removeCallbacks(APPLY);
                mainHandler.post(APPLY);
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (fracción)", t);
        }
    }

    /** Hilo principal. */
    private static void handle(Object controller, float f) {
        try {
            // El teclado PIN se ha cerrado y nadie maneja ya el contenido: que vuelva a su sitio.
            if (f <= 0.01f && moverSet && !owned && !tracking && !releasing) restoreMover();
            long now = SystemClock.uptimeMillis();
            if (now - lastCall > 1500) {                                // gesto nuevo
                gMin = gMax = f;
                since = now;
            }
            lastCall = now;
            if (f < gMin) gMin = f;
            if (f > gMax) gMax = f;

            View root = rootOf(controller);
            if (root == null) return;
            rootRef = new WeakReference<>(root);                        // para el gancho de reserva del toque
            // Si el dedo (o su animación) manda, la fracción del sistema no toca la ficha: HyperOS
            // la salta casi de 0 a 1 y la ficha apenas se vería.
            if (owned) return;
            Sheet s = sheetFor(root, f > 0.01f);
            if (s == null) return;
            s.setEdge(root, root.getHeight() * (1f - f));
            shown = s.visible();

            if ((f <= 0.01f || f >= 0.99f) && gMax - gMin > 0.02f) {   // fin del gesto: una línea
                com.icehome.up.telon.Log.i("ficha de cristal: f " + gMin + "→" + gMax + ", vista "
                        + root.getClass().getName() + " " + root.getWidth() + "x" + root.getHeight());
                gMin = gMax = f;
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal", t);
        }
    }

    /** La ficha de esa raíz; si no existe y {@code create}, la crea y la mete en el overlay. */
    private static Sheet sheetFor(View root, boolean create) {
        Sheet s = SHEETS.get(root);
        if (s == null && create) {
            s = new Sheet(root);
            root.getOverlay().add(s);
            SHEETS.put(root, s);
        }
        return s;
    }

    // ---------------------------------------------------------------- el dedo manda

    // Estado del gesto del dedo (solo hilo principal: dispatchTouchEvent corre ahí).
    private static volatile float lastFrac;                             // última fracción conocida del bouncer
    private static boolean tracking;                                    // DOWN aceptado
    private static boolean fingerOn;                                    // el gesto ya pasó el umbral de 8 dp
    private static boolean owned;                                       // dedo o animación propia manejan la ficha
    private static float y0, x0, dyMax;
    private static KeyguardManager kgm;
    private static VelocityTracker vt;                                  // uno solo, reutilizado
    private static WeakReference<View> rootRef;                         // raíz conocida (para el gancho de reserva)
    private static volatile boolean fallbackHook;                       // el gancho está en ViewGroup: solo vale para rootRef
    private static final ValueAnimator ANIM = ValueAnimator.ofFloat(0f, 1f);   // un solo animador reutilizado
    private static float animFrom, animTo;
    private static float animV0;                                         // velocidad del borde al soltar (px/s; negativa = hacia arriba)
    private static boolean animEnding;                                   // ya se pidió terminar (el muelle se asentó)
    private static WeakReference<View> animRoot;
    private static boolean animInit;

    /** El gancho del toque se instaló sobre ViewGroup: solo debe actuar en la raíz conocida. */
    static void setFallbackHook(boolean on) {
        fallbackHook = on;
    }

    /** Para {@code XC_MethodHook.skip}: true = no hacer nada (apagado, o no es la raíz en modo reserva). */
    static boolean skipTouch(Object self) {
        if (!enabled || !PinGlass.enabled) return true;
        if (!fallbackHook) return false;
        WeakReference<View> r = rootRef;
        return r == null || r.get() != self;
    }

    /**
     * Muelle amortiguado (como los de iOS): cuánto le falta al borde para llegar a su destino a
     * los {@code t} segundos de soltar, partiendo de {@code x0} px de distancia y con la velocidad
     * del dedo {@code v0} (px/s). Fórmula cerrada del oscilador subamortiguado:
     * x(t) = e^(-ζωt)·(x0·cos(ωd·t) + (v0 + ζω·x0)/ωd · sin(ωd·t)), con ωd = ω·√(1-ζ²).
     * Respuesta 0,38 s (ω = 2π/0,38). Con ζ < 1 se pasa un poco y vuelve: el «rebote» de la ficha.
     */
    private static float spring(float x0, float v0, float t, float zeta) {
        double w = 2.0 * Math.PI / SPRING_RESPONSE;
        double wd = w * Math.sqrt(1.0 - zeta * zeta);
        double e = Math.exp(-zeta * w * t);
        return (float) (e * (x0 * Math.cos(wd * t) + (v0 + zeta * w * x0) / wd * Math.sin(wd * t)));
    }

    /** Segundos que tarda el muelle en hacer casi todo el camino. */
    private static final float SPRING_RESPONSE = 0.38f;
    /** Amortiguación: subiendo casi sin rebote; volviendo abajo, un rebote pequeño que se nota. */
    private static final float ZETA_UP = 0.86f, ZETA_DOWN = 0.72f;

    private static void initAnim() {
        animInit = true;
        // Duración de sobra: el muelle termina antes él solo, cuando se asienta (ver abajo).
        ANIM.setDuration(1500);
        ANIM.setInterpolator(new LinearInterpolator());
        ANIM.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                try {
                    View root = animRoot == null ? null : animRoot.get();
                    if (root == null) return;
                    Sheet s = SHEETS.get(root);
                    if (s == null) return;
                    float h = root.getHeight();
                    float t = va.getCurrentPlayTime() / 1000f;
                    float x0 = animFrom - animTo;
                    float zeta = animTo <= 0f ? ZETA_UP : ZETA_DOWN;
                    float x = spring(x0, animV0, t, zeta);
                    // Velocidad aproximada (8 ms antes) para saber si ya está quieto.
                    float v = (x - spring(x0, animV0, Math.max(0f, t - 0.008f), zeta)) / 0.008f;
                    // El borde no puede salirse de la pantalla: el rebote se ve en el otro sentido.
                    float e = Math.max(0f, Math.min(h, animTo + x));
                    s.setEdge(root, e);
                    shown = s.visible();
                    // Hacia arriba el contenido se desvanece según lo que falta; de vuelta, solo baja.
                    float left = Math.abs(x0) < 1f ? 0f : Math.max(0f, Math.min(1f, Math.abs(x) / Math.abs(x0)));
                    moveContent(h - e, animTo <= 0f ? left : 1f);
                    // Asentado: menos de medio píxel y casi sin velocidad. Se termina fuera de este
                    // listener (terminar un animador desde su propio fotograma no es seguro).
                    if (!animEnding && t > 0.05f && Math.abs(x) < 0.5f && Math.abs(v) < 30f) {
                        animEnding = true;
                        mh().post(ANIM_END);
                    }
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("ficha de cristal (animación)", t);
                }
            }
        });
        ANIM.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                // También salta al cancelar; quien cancela pone después su propio estado.
                owned = false;
                try {
                    if (moverSet && animTo <= 0f && !tracking) {
                        // Subió del todo: el contenido espera oculto a que el PIN cubra la pantalla
                        // (o 600 ms como mucho) y entonces vuelve a su sitio sin que se note.
                        releasing = true;
                        releaseAt = SystemClock.uptimeMillis();
                        mh().postDelayed(RELEASE_CHECK, 40);
                    } else {
                        restoreMover();
                    }
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("ficha de cristal (fin de animación)", t);
                }
            }
        });
    }

    private static final Runnable ANIM_END = new Runnable() {
        @Override
        public void run() {
            try {
                if (ANIM.isRunning()) ANIM.end();
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("ficha de cristal (fin del muelle)", t);
            }
        }
    };

    /**
     * Observa el toque de la ventana del panel (solo lee, nunca lo consume ni lo cambia). El dedo
     * sube la ficha: el borde inferior va en {@code H - dy}. Al soltar se anima hasta arriba o de
     * vuelta según la distancia y la velocidad. Nunca lanza.
     */
    static void onTouch(Object self, MotionEvent e) {
        try {
            if (!(self instanceof View) || e == null) return;
            if (Looper.myLooper() != Looper.getMainLooper()) return;
            View v = (View) self;
            View root = v.getRootView();
            if (root == null) root = v;
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                restoreMover();                                         // nunca debe quedarse desplazado de un gesto anterior
                tracking = false;
                fingerOn = false;
                if (!enabled || !PinGlass.enabled || Build.VERSION.SDK_INT < 33 || !root.isAttachedToWindow()) return;
                if (kgm == null) kgm = v.getContext().getSystemService(KeyguardManager.class);
                // Solo en la pantalla de bloqueo y con el PIN aún sin asomar.
                if (kgm == null || !kgm.isKeyguardLocked() || lastFrac >= 0.5f) return;
                if (root.getHeight() <= 0) return;
                if (ANIM.isRunning()) {
                    // Cancelar deja la ficha donde estuviera a mitad de camino y, como ya no la
                    // anima nadie, se quedaría pintada ahí. Se lleva antes al destino de la animación.
                    ANIM.cancel();
                    try {
                        View ar = animRoot == null ? null : animRoot.get();
                        Sheet as = ar == null ? null : SHEETS.get(ar);
                        if (as != null) {
                            as.setEdge(ar, animTo);
                            shown = as.visible();
                        }
                    } catch (Throwable t) {
                        com.icehome.up.telon.Log.e("ficha de cristal (cancelar animación)", t);
                    }
                }
                owned = false;
                // Gesto nuevo: la captura de fondo no puede ser anterior a este toque.
                since = SystemClock.uptimeMillis();
                if (vt == null) vt = VelocityTracker.obtain();
                vt.clear();
                vt.addMovement(e);
                tracking = true;
                x0 = e.getRawX();
                y0 = e.getRawY();
                dyMax = 0f;
                rootRef = new WeakReference<>(root);
                return;
            }
            if (!tracking) return;
            if (vt != null) vt.addMovement(e);
            float h = root.getHeight();
            if (act == MotionEvent.ACTION_MOVE) {
                float dy = y0 - e.getRawY();
                if (!fingerOn) {
                    float dp = root.getResources().getDisplayMetrics().density;
                    // Empieza al pasar 8 dp hacia arriba y más vertical que horizontal (así no
                    // se mezcla con los deslizamientos laterales de la pantalla de bloqueo).
                    if (dy <= 8f * dp || dy <= Math.abs(e.getRawX() - x0)) return;
                    fingerOn = true;
                    owned = true;
                    beginMove(root);
                }
                if (dy > dyMax) dyMax = dy;
                Sheet s = sheetFor(root, true);
                if (s == null) return;
                float ed = Math.max(0f, Math.min(h, h - dy));
                s.setEdge(root, ed);
                shown = s.visible();
                moveContent(h - ed, 1f);                                // el contenido sube lo mismo que el borde
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                tracking = false;
                if (!fingerOn) return;
                fingerOn = false;
                float dy = y0 - e.getRawY();
                float vy = 0f;
                if (vt != null) {
                    vt.computeCurrentVelocity(1000);
                    vy = -vt.getYVelocity();                            // positivo = hacia arriba
                }
                boolean up = dy > 0.18f * h || vy > 1000f;
                Sheet s = sheetFor(root, false);
                float from = Math.max(0f, Math.min(h, h - dy));
                if (s == null) {
                    owned = false;
                    restoreMover();
                    return;
                }
                if (!animInit) initAnim();
                animFrom = from;
                animTo = up ? 0f : h;
                // La velocidad del dedo pasa al muelle (el borde baja cuando el dedo sube: signo -).
                animV0 = Math.max(-9000f, Math.min(9000f, -vy));
                animEnding = false;
                mh().removeCallbacks(ANIM_END);
                animRoot = new WeakReference<>(root);
                owned = true;                                           // la animación manda hasta que termine
                ANIM.start();
                com.icehome.up.telon.Log.i("ficha de cristal: dedo dy max=" + Math.round(dyMax)
                        + " px, fin=" + (up ? "arriba" : "abajo"));
            }
        } catch (Throwable t) {
            owned = false;
            com.icehome.up.telon.Log.e("ficha de cristal (toque)", t);
        }
    }

    // ---------------------------------------------------------------- el contenido sube con la ficha

    private static WeakReference<View> moverRef;                        // contenedor movido (débil)
    private static float moverBaseY, moverBaseA, moverOurY, moverOurA;
    private static boolean moverSet;                                    // hemos escrito la translación
    private static boolean alphaSet;                                    // y también la opacidad
    private static boolean releasing;                                   // esperando a que el PIN cubra la pantalla
    private static long releaseAt;
    private static boolean moverNoted, recvOn;

    private static Handler mh() {
        if (mainHandler == null) mainHandler = new Handler(Looper.getMainLooper());
        return mainHandler;
    }

    /** Cada 40 ms tras subir del todo: cuando el bouncer ya se ve (o pasan 600 ms) se restaura. */
    private static final Runnable RELEASE_CHECK = new Runnable() {
        @Override
        public void run() {
            try {
                if (!releasing) return;
                if (lastFrac >= 0.99f || SystemClock.uptimeMillis() - releaseAt >= 600) restoreMover();
                else mh().postDelayed(this, 40);
            } catch (Throwable t) {
                releasing = false;
                com.icehome.up.telon.Log.e("ficha de cristal (restaurar reloj)", t);
            }
        }
    };

    /** Pantalla apagada o desbloqueada: pase lo que pase, el contenido vuelve a su base. */
    private static final BroadcastReceiver RECV = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            try {
                restoreMover();
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("ficha de cristal (restaurar reloj, aviso)", t);
            }
        }
    };

    /** ¿Contiene el subárbol el teclado PIN o el bouncer? Solo se llama al empezar un gesto. */
    private static boolean holdsPin(View v, int depth) {
        if (PinGlass.isDecorated(v)) return true;
        String n = v.getClass().getName();
        if (n.contains("Bouncer") || n.contains("KeyguardSecurity") || n.contains("PINView")) return true;
        if (depth < 14 && v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0, c = g.getChildCount(); i < c; i++) {
                if (holdsPin(g.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    /**
     * El contenedor a mover: parte de la vista del reloj y sube por los padres mientras el subárbol
     * no tenga el teclado (si se moviera el bouncer, el PIN se iría con el reloj) y sin llegar a la
     * raíz de la ventana. Así entran también la fecha y lo que vaya con el reloj.
     */
    private static View findMover(View root) {
        View c = LockClock.clockContainer();
        if (c == null || holdsPin(c, 0)) return null;
        View best = c;
        for (Object p = c.getParent(); p instanceof View; p = ((View) p).getParent()) {
            View pv = (View) p;
            if (pv == root || pv.getParent() == null || !(pv.getParent() instanceof View)) break;   // la raíz no se mueve
            if (holdsPin(pv, 0)) break;
            best = pv;
        }
        return best;
    }

    /** Empieza el gesto del dedo: elige el contenedor y guarda su base (no se acumula nada). */
    private static void beginMove(View root) {
        try {
            restoreMover();
            if (!moveClock) return;
            View m = findMover(root);
            if (m == null) {
                if (!moverNoted) {
                    moverNoted = true;
                    com.icehome.up.telon.Log.i("ficha de cristal: sin vista del reloj, no se mueve el contenido");
                }
                return;
            }
            moverRef = new WeakReference<>(m);
            moverBaseY = m.getTranslationY();
            moverBaseA = m.getAlpha();
            moverSet = false;
            alphaSet = false;
            if (!moverNoted) {
                moverNoted = true;
                com.icehome.up.telon.Log.i("ficha de cristal: muevo " + m.getClass().getName() + " "
                        + m.getWidth() + "x" + m.getHeight());
            }
            if (!recvOn) {
                recvOn = true;                                          // una sola vez; el receptor no retiene ninguna vista
                IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                f.addAction(Intent.ACTION_USER_PRESENT);
                m.getContext().registerReceiver(RECV, f, Context.RECEIVER_NOT_EXPORTED);
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (mover contenido)", t);
        }
    }

    /** Pone el contenido {@code dy} px más arriba que su base; {@code alphaK} < 1 lo desvanece. */
    private static void moveContent(float dy, float alphaK) {
        try {
            View m = moverRef == null ? null : moverRef.get();
            if (m == null) return;
            moverOurY = moverBaseY - dy;
            m.setTranslationY(moverOurY);
            moverSet = true;
            if (alphaK < 1f || alphaSet) {
                moverOurA = moverBaseA * Math.max(0f, Math.min(1f, alphaK));
                m.setAlpha(moverOurA);
                alphaSet = true;
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (subir contenido)", t);
        }
    }

    /**
     * Devuelve el contenedor a su base y opacidad. Solo deshace lo que escribimos nosotros: si
     * HyperOS cambió el valor entre medias, se respeta el suyo. Nunca lanza.
     */
    private static void restoreMover() {
        try {
            releasing = false;
            mh().removeCallbacks(RELEASE_CHECK);
            View m = moverRef == null ? null : moverRef.get();
            if (m != null && moverSet) {
                if (Math.abs(m.getTranslationY() - moverOurY) <= 0.5f) m.setTranslationY(moverBaseY);
                if (alphaSet && Math.abs(m.getAlpha() - moverOurA) <= 0.01f) m.setAlpha(moverBaseA);
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (restaurar contenido)", t);
        } finally {
            moverSet = false;
            alphaSet = false;
            moverRef = null;
        }
    }

    /** La raíz de la ventana del panel: por la vista del controlador, o por una tecla del PIN. */
    private static View rootOf(Object controller) {
        View v = null;
        try {
            v = viewOf(controller);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (vista)", t);
        }
        if (v == null) v = PinGlass.anyKey();                           // reserva: la ventana del teclado
        if (v == null) return null;
        View root = v.getRootView();
        return root != null && root.isAttachedToWindow() ? root : null;
    }

    /** El campo View del controlador ({@code mView} o el primero que haya, también en los padres). */
    private static View viewOf(Object controller) throws Exception {
        if (controller == null) return null;
        if (viewField == null || !viewFieldOwner.isInstance(controller)) {
            if (viewFieldTried && viewFieldOwner != null && viewFieldOwner.isInstance(controller)) return null;
            viewFieldTried = true;
            viewFieldOwner = controller.getClass();
            viewField = null;
            Field first = null;
            for (Class<?> c = controller.getClass(); c != null && c != Object.class && viewField == null; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || !View.class.isAssignableFrom(f.getType())) continue;
                    if (f.getName().equals("mView")) {
                        viewField = f;
                        break;
                    }
                    if (first == null) first = f;
                }
            }
            if (viewField == null) viewField = first;
            if (viewField != null) {
                viewField.setAccessible(true);
                com.icehome.up.telon.Log.i("ficha de cristal: vista del panel en el campo " + viewField.getName());
            } else {
                com.icehome.up.telon.Log.i("ficha de cristal: el controlador no tiene campo View (se usa una tecla del PIN)");
            }
        }
        if (viewField == null) return null;
        Object o = viewField.get(controller);
        return o instanceof View ? (View) o : null;
    }

    // ---------------------------------------------------------------- el dibujo

    /** Ancho (dp) de la banda de cristal grueso del canto de la ficha. */
    private static final float BAND_DP = 48f;

    /** La ficha: un Drawable en el overlay de la raíz. Todo reutilizado entre fotogramas. */
    private static final class Sheet extends Drawable {
        private final WeakReference<View> rootRef;
        private final float dp;
        private float edge = Float.NaN, level;                          // borde inferior en px (0 = arriba del todo, H = en reposo) y opacidad (0..1)
        private int w, h;
        private float r, hs;                                            // radio de esquina y alto del shader (h + 2r: la parte de arriba queda fuera)

        // Versión sencilla (sin fondo capturado): trazo blanco y degradado interior.
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint grad = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF strokeRect = new RectF(), gradRect = new RectF();

        // Cristal de verdad.
        // Solo la lente de borde (sin cuerpo teñido: su anillo era el «cuadrado» de bordes duros).
        // La lente se pinta en una capa y una máscara de alfa (DST_IN) la desvanece hacia dentro
        // sin ningún escalón; las máscaras se construyen una vez por tamaño, no por fotograma.
        private final Paint lensPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);   // aro de luz fino del borde exterior
        private final RectF rimRect = new RectF();
        // Sombra suave bajo la ficha.
        private final Paint shadowPaint = new Paint();
        private float shadowH;
        // Lo que se descubre debajo de la ficha: el fondo desenfocado y oscurecido, como el del
        // teclado PIN. Es lo que hace que la ficha se lea como una tarjeta que se levanta: arriba
        // la pantalla de bloqueo nítida, abajo el cristal esmerilado del bouncer.
        private final Paint revealPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint dimPaint = new Paint();
        private final Matrix revealM = new Matrix();
        private Bitmap revealWall;
        // El mismo hueco, pero con el fondo nítido: se pinta primero y el desenfocado encima con
        // más opacidad cuanto más sube la ficha. Así el desenfoque crece poco a poco, como en iOS.
        private final Paint sharpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Matrix sharpM = new Matrix();
        private Bitmap sharpWall;
        private final Paint mClear = new Paint(), mLeft = new Paint(), mRight = new Paint(), mBottom = new Paint(),
                mCornL = new Paint(), mCornR = new Paint();
        private RuntimeShader lens, body;
        private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private GlassLook.Params params;
        private int glassTune = -1;
        private Bitmap placedWall;
        private float placedScale;
        private boolean broken;
        private long lastAsk;
        private final int[] loc = new int[2];

        Sheet(View root) {
            rootRef = new WeakReference<>(root);
            dp = root.getResources().getDisplayMetrics().density;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(1.5f * dp);
            stroke.setColor(0xFFFFFFFF);
            // Degradado vertical respecto al borde inferior (y = 0 en el borde, negativo hacia arriba):
            // así la geometría no depende de la fracción y no hay que rehacer nada al moverse.
            grad.setShader(new LinearGradient(0f, 0f, 0f, -20f * dp, 0x2EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(1.25f * dp);
            rimPaint.setColor(0xFFFFFFFF);
            PorterDuffXfermode dstIn = new PorterDuffXfermode(PorterDuff.Mode.DST_IN);
            Paint[] ms = {mClear, mLeft, mRight, mBottom, mCornL, mCornR};
            for (Paint m : ms) m.setXfermode(dstIn);                    // la máscara solo multiplica el alfa de la capa
            mClear.setColor(0x00000000);                                // el interior queda del todo transparente
        }

        /**
         * Máscara de la lente: alfa 1 en el borde exterior de la ficha y 0 en el borde interior de
         * la banda, con curva smoothstep (varias paradas) para que no haya escalón. Lados y borde
         * inferior con degradado lineal y las esquinas de abajo con uno radial centrado en el
         * centro de la esquina. Solo se rehace al cambiar el tamaño.
         */
        private void buildMask() {
            float band = Math.min(BAND_DP * dp, r);                     // la banda no puede pasar del radio de la esquina
            int n = 12;
            int[] cols = new int[n];
            float[] pos = new float[n];
            for (int i = 0; i < n; i++) {
                float t = i / (float) (n - 1);                          // 0 = borde interior, 1 = exterior
                // Alfa 1 en el 45 % exterior de la banda y de ahí smoothstep hasta 0 hacia dentro:
                // así la máscara no se come la refracción, que es fuerte justo cerca del borde.
                float u = Math.min(1f, t / 0.55f);
                float sm = u * u * (3f - 2f * u);
                cols[i] = ((int) (sm * 255f + 0.5f) << 24) | 0xFFFFFF;
                pos[i] = t;
            }
            // Lados e inferior: de dentro (alfa 0) a fuera (alfa 1). Fuera de la banda se queda en 0 (CLAMP).
            mLeft.setShader(new LinearGradient(band, 0f, 0f, 0f, cols, pos, Shader.TileMode.CLAMP));
            mRight.setShader(new LinearGradient(w - band, 0f, w, 0f, cols, pos, Shader.TileMode.CLAMP));
            mBottom.setShader(new LinearGradient(0f, hs - band, 0f, hs, cols, pos, Shader.TileMode.CLAMP));
            // Esquinas: radial desde el centro de la esquina. Se alarga 2 px más allá de r y cae a 0
            // para dar un borde suave (antialias) a la forma redondeada, sin clipPath.
            float rad = r + 2f, inner = r - band;
            int[] cc = new int[n + 1];
            float[] cp = new float[n + 1];
            for (int i = 0; i < n; i++) {
                cc[i] = cols[i];
                cp[i] = (inner + band * i / (float) (n - 1)) / rad;
            }
            cc[n] = 0x00FFFFFF;
            cp[n] = 1f;
            cp[n - 1] = Math.min(cp[n - 1], 0.999f);
            mCornL.setShader(new RadialGradient(r, hs - r, rad, cc, cp, Shader.TileMode.CLAMP));
            mCornR.setShader(new RadialGradient(w - r, hs - r, rad, cc, cp, Shader.TileMode.CLAMP));
            float rw = rimPaint.getStrokeWidth();
            rimRect.set(rw / 2f, rw / 2f, w - rw / 2f, hs - rw / 2f);
            // Aro de luz: pleno en el borde de abajo y las esquinas, y se apaga subiendo por los
            // lados (como el canto de una tarjeta de iOS iluminada desde abajo). Antes había dos
            // reflejos redondos en las esquinas, que parecían puntos sueltos.
            rimPaint.setShader(new LinearGradient(0f, hs - 0.55f * h, 0f, hs - r,
                    0x00FFFFFF, 0xFFFFFFFF, Shader.TileMode.CLAMP));
            // Sombra bajo el borde inferior: más ancha y suave, sobre el fondo desenfocado.
            shadowH = 26f * dp;
            shadowPaint.setShader(new LinearGradient(0f, hs, 0f, hs + shadowH,
                    new int[]{0x47000000, 0x1A000000, 0x00000000}, new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP));
        }

        boolean visible() {
            return level > 0f;
        }

        /** Nuevo borde inferior (px): recalcula opacidad y tamaño, y repinta solo si cambió algo. */
        void setEdge(View root, float e) {
            int rw = root.getWidth(), rh = root.getHeight();
            if (rw != w || rh != h) {
                w = rw;
                h = rh;
                setBounds(0, 0, w, h);                                  // el overlay invalida según los bounds
                corner(root);
            }
            // Opacidad plena mientras el borde esté entre el 6 % y el 94 % de la altura; fuera se
            // desvanece (en reposo, p = 1, y arriba del todo, p = 0, no se pinta nada).
            float a = 0f;
            if (h > 0) {
                float p = Math.max(0f, Math.min(1f, e / h));
                a = Math.max(0f, Math.min(1f, Math.min(p, 1f - p) / 0.06f));
            }
            if (e != edge || a != level) {
                edge = e;
                level = a;
                invalidateSelf();
            }
        }

        /** Radio de las esquinas de la pantalla y la geometría que depende de él. */
        private void corner(View root) {
            float rr = 40f * dp;
            try {
                if (Build.VERSION.SDK_INT >= 31) {
                    Display d = root.getDisplay();
                    RoundedCorner rc = d == null ? null : d.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT);
                    if (rc != null && rc.getRadius() > 0) rr = rc.getRadius();
                }
            } catch (Throwable ignored) {
            }
            r = Math.max(1f, Math.min(rr, w / 2f));
            hs = h + 2f * r;
            float sw = stroke.getStrokeWidth();
            // Todo relativo al borde inferior (y = 0): los lados llegan hasta mucho más arriba.
            strokeRect.set(sw / 2f, -hs, w - sw / 2f, -sw / 2f);
            gradRect.set(0f, -(20f * dp + 2f * r), w, 0f);
            lens = null;                                                // el shader depende del tamaño
            body = null;
            buildMask();
        }

        @Override
        public void draw(Canvas c) {
            try {
                View root = rootRef.get();
                if (root == null || level <= 0f || w <= 0 || h <= 0) return;
                float bottom = edge;                                    // lo pone el dedo (o la fracción de reserva)
                int a255 = (int) (level * 255f);
                c.save();
                c.translate(0f, bottom);
                boolean done = false;
                if (Build.VERSION.SDK_INT >= 33 && !broken && c.isHardwareAccelerated()) {
                    try {
                        done = drawGlass(c, root, bottom, a255);
                    } catch (Throwable t) {
                        broken = true;
                        com.icehome.up.telon.Log.e("ficha de cristal (shader)", t);
                    }
                }
                if (!done) {
                    grad.setAlpha(a255);
                    c.drawRoundRect(gradRect, r, r, grad);
                    stroke.setAlpha((int) (level * 0.55f * 255f));
                    c.drawRoundRect(strokeRect, r, r, stroke);
                }
                c.restore();
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("ficha de cristal (dibujo)", t);
            }
        }

        /** Cristal con el fondo capturado. False si aún no hay fondo (se pinta la versión sencilla). */
        private boolean drawGlass(Canvas c, View root, float bottom, int a255) {
            // Fondo NÍTIDO para el cristal del canto. Antes se doblaba la captura desenfocada del
            // centro de control y el canto parecía un halo lechoso, «un fantasma». El cristal de
            // iOS dobla lo que hay detrás tal cual: con la foto casi nítida de LockClock (sin la
            // ventana de SystemUI, o el fondo de bloqueo si sale negra) el borde se lee como una
            // lente de verdad. Ese fondo no se mueve con la ficha: es lo que hay detrás del canto.
            Bitmap sharp = LockClock.pinBackdrop(root);
            float ss = LockClock.pinBackdropScale();
            Bitmap wall = null;
            float bs = 1f;
            if (CcGlass.canCapture()) {
                wall = CcGlass.pinBackdrop(root, since);
                if (wall != null) {
                    bs = CcGlass.backdropScaleNow();
                } else if (CcGlass.pinDark(root, since)) {
                    wall = LockClock.pinBackdrop(root);                 // la captura salió negra: el fondo de bloqueo
                    bs = LockClock.pinBackdropScale();
                } else {
                    long now = SystemClock.uptimeMillis();
                    if (now - lastAsk > 300) {                          // pide captura, sin saturar
                        lastAsk = now;
                        CcGlass.captureFor(root, 300);
                    }
                }
            } else {
                wall = sharp;
                bs = ss;
            }
            if (sharp == null) {                                        // aún sin foto nítida: la desenfocada
                sharp = wall;
                ss = bs;
            }
            if (wall == null) {                                         // y al revés
                wall = sharp;
                bs = ss;
            }
            if (wall == null) return false;

            int tv = PinGlass.tuneVersion;
            if (lens == null || body == null || glassTune != tv) {
                // Solo al cambiar tamaño o ajustes: crear un shader cuesta.
                params = GlassLook.current();
                lens = GlassLook.lens(params, w, hs, r, dp);
                lensPaint.setShader(lens);
                // El cuerpo es el que refracta (la lente solo pone la luz del borde). Se le fuerza
                // un canto grueso propio: con el estilo «limpio» el grosor del ajuste puede ser 0 y
                // entonces no habría ninguna refracción.
                body = GlassLook.body(params, w, hs, r, dp);
                // Cristal líquido «de verdad», como el canto de iOS 26:
                // - color neutro: ni tono, ni saturación, ni blanco, ni oscurecer (eso era el velo);
                // - sin desplazar toda la franja (disp): eso duplicaba la imagen, otro «fantasma»;
                // - bisel de iOS (bevel 1): plano por dentro y la curva pegada al borde, donde el
                //   fondo se dobla mucho de golpe;
                // - aberración cromática de la lente: los colores se separan en el filo (más en
                //   las esquinas), como en un prisma.
                float band = Math.min(BAND_DP * dp, r);
                body.setFloatUniform("band", band);
                body.setFloatUniform("disp", 0f);
                body.setFloatUniform("dispersion", 0f);
                body.setFloatUniform("stretch", 0f);
                body.setFloatUniform("overshoot", 0f);
                body.setFloatUniform("tone", 1f);
                body.setFloatUniform("sat", 1f);
                body.setFloatUniform("darker", 0f);
                body.setFloatUniform("whiteMix", 0f);
                body.setFloatUniform("edgeLift", 0f);
                body.setFloatUniform("edgeSat", 0.25f);                 // un poco más de color en el filo, como el cristal
                body.setFloatUniform("mag", 0f);
                body.setFloatUniform("depth", 0f);
                body.setFloatUniform("bevel", 1f);
                body.setFloatUniform("refrH", band);
                body.setFloatUniform("refrAmt", 34f * dp);
                body.setFloatUniform("chroma", 0.4f);                   // 0,4 en los lados y hasta 1 en las esquinas
                // Luz del canto más intensa que la de las tarjetas normales.
                lens.setFloatUniform("rimGain", Math.max(params.rimGain, 1f) * 1.8f);
                lens.setFloatUniform("fresnel", Math.max(params.fresnel, 1.4f));
                bodyPaint.setShader(body);
                glassTune = tv;
                placedWall = null;
            }
            // El origen de los shaders (0,0) está en la esquina superior izquierda de la ficha
            // alargada: pantalla y = ubicación de la raíz + bottom - hs.
            root.getLocationOnScreen(loc);
            float sx = loc[0] * ss, sy = (loc[1] + bottom - hs) * ss;
            if (placedWall != sharp || placedScale != ss) {
                GlassLook.place(lens, sharp, sx, sy, ss, ss);
                GlassLook.place(body, sharp, sx, sy, ss, ss);
                placedWall = sharp;
                placedScale = ss;
            } else {
                GlassLook.move(lens, sx, sy, ss, ss);
                GlassLook.move(body, sx, sy, ss, ss);
            }
            lensPaint.setAlpha(a255);
            bodyPaint.setAlpha(a255);
            c.translate(0f, -hs);                                       // los shaders van de 0 a hs
            // Debajo de la ficha (del borde hasta abajo de la pantalla): el fondo desenfocado y
            // oscurecido. Aparece poco a poco al empezar a subir.
            float below = h - bottom;                                   // alto de la zona descubierta
            if (below > 0.5f) {
                float p = Math.max(0f, Math.min(1f, below / (0.18f * h)));
                // Cuánto ha subido la ficha (0 abajo, 1 a 2/3 de la pantalla): manda el desenfoque.
                float prog = Math.max(0f, Math.min(1f, below / (0.66f * h)));
                if (sharp != wall) {
                    if (sharpWall != sharp) {
                        sharpWall = sharp;
                        sharpPaint.setShader(new BitmapShader(sharp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                    }
                    sharpM.setScale(1f / ss, 1f / ss);
                    sharpM.postTranslate(-loc[0], -(loc[1] + bottom - hs));
                    sharpPaint.getShader().setLocalMatrix(sharpM);
                    sharpPaint.setAlpha((int) (a255 * p));
                    c.drawRect(0f, hs, w, hs + below, sharpPaint);
                    // Encima, el desenfocado: al principio casi nada, al final del todo.
                    p *= 0.25f + 0.75f * prog;
                }
                if (revealWall != wall) {                               // shader nuevo solo si cambia la captura
                    revealWall = wall;
                    revealPaint.setShader(new BitmapShader(wall, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                }
                // Píxel de la captura = pantalla · bs. Aquí (0,0) está en pantalla
                // (loc[0], loc[1] + bottom - hs): se deshace la escala y se resta ese origen.
                revealM.setScale(1f / bs, 1f / bs);
                revealM.postTranslate(-loc[0], -(loc[1] + bottom - hs));
                revealPaint.getShader().setLocalMatrix(revealM);
                revealPaint.setAlpha((int) (a255 * p));
                c.drawRect(0f, hs, w, hs + below, revealPaint);
                // Velo negro que también crece al subir: del 12 % al 32 %.
                float pv = Math.max(0f, Math.min(1f, below / (0.18f * h)));
                dimPaint.setColor(((int) (a255 * pv * (0.12f + 0.20f * prog)) << 24));
                c.drawRect(0f, hs, w, hs + below, dimPaint);
            }
            // Sombra suave justo por debajo de la ficha para separarla del fondo (se pinta antes
            // que el cristal: el cristal no cubre esa zona, que queda fuera de la ficha).
            shadowPaint.setAlpha(a255);
            c.drawRect(r * 0.5f, hs, w - r * 0.5f, hs + shadowH, shadowPaint);
            // Lente de borde: refracción fuerte en el borde exterior que se desvanece hacia dentro.
            // Solo se pinta la parte visible de la ficha (de la parte alta de la pantalla hacia abajo).
            float top = Math.max(0f, hs - bottom);
            int layer = c.saveLayer(0f, top, w, hs, null);
            // En la capa va el cuerpo (fondo refractado); la máscara lo desvanece hacia dentro.
            c.drawRect(0f, top, w, hs, bodyPaint);
            // Máscara DST_IN que cubre toda la capa: interior a 0, lados y fondo con degradado, esquinas radiales.
            c.drawRect(r, top, w - r, hs - r, mClear);
            c.drawRect(0f, top, r, hs - r, mLeft);
            c.drawRect(w - r, top, w, hs - r, mRight);
            c.drawRect(r, hs - r, w - r, hs, mBottom);
            c.drawRect(0f, hs - r, r, hs, mCornL);
            c.drawRect(w - r, hs - r, w, hs, mCornR);
            c.restoreToCount(layer);
            // Encima, sin máscara, la luz del canto (la lente solo pinta cerca del borde).
            GlassShader.drawRing(c, w, hs, r, GlassLook.lensReach(params, w, hs, dp), lensPaint);
            // Aro de luz fino en el borde exterior (blanco al 45 %), con las esquinas redondeadas.
            rimPaint.setAlpha((int) (level * 0.85f * 255f));
            c.drawRoundRect(rimRect, r, r, rimPaint);
            return true;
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

    private LockSheet() {
    }
}
