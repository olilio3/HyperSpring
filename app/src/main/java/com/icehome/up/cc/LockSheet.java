package com.icehome.up.cc;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
import android.os.SystemClock;
import android.view.Display;
import android.view.MotionEvent;
import android.view.RoundedCorner;
import android.view.SurfaceControl;
import android.view.VelocityTracker;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/**
 * Ficha de cristal al deslizar hacia arriba en la pantalla de bloqueo (estilo iOS 26).
 *
 * <h3>Qué se ve</h3>
 * Una tarjeta de cristal transparente del tamaño de la pantalla sube pegada al dedo, llevándose
 * el reloj y las notificaciones. A través de ella se ve el fondo de pantalla real, quieto; solo su
 * canto lo dobla (cada vez más al subir), con los colores separados (aberración cromática) y un
 * filo de luz. Debajo de su borde, el fondo se desenfoca y oscurece poco a poco, y así se queda
 * mientras se escribe el PIN.
 *
 * <h3>Cómo está hecho</h3>
 * <ul>
 *   <li><b>Capas.</b> La ficha es un Drawable puesto como <i>fondo</i> de la ventana del panel
 *       ({@code NotificationShadeWindowView}). El fondo de una vista se pinta antes que sus hijas:
 *       queda por encima del fondo de pantalla real (que es otra ventana) y por debajo del reloj,
 *       las notificaciones y el teclado. No se añade ninguna vista al árbol de SystemUI.</li>
 *   <li><b>Contenido.</b> Para doblar el fondo en el canto hace falta tenerlo: es una foto nítida
 *       de lo que hay detrás de la ventana de SystemUI, hecha al tocar ({@link Wall}). El reloj y
 *       lo que va con él son las vistas de verdad, que suben 1:1 con su translación
 *       ({@link #moveContent}).</li>
 *   <li><b>Estados.</b> REPOSO → ARRASTRE (el dedo manda) → MUELLE (arriba o abajo, con la
 *       velocidad del dedo) → ESPERA (arriba del todo, hasta que HyperOS enseña el PIN) →
 *       PIN A LA VISTA (el fondo desenfocado se queda) → FUNDIDO al cerrarse el teclado → REPOSO. Quien decide el final es el sistema: si HyperOS no llega a abrir el
 *       teclado, la ficha vuelve abajo sola. Mientras baja, se puede volver a coger.</li>
 *   <li><b>Nunca lanza.</b> Todo va en try/catch: un fallo aquí no puede romper SystemUI.</li>
 * </ul>
 */
public final class LockSheet {

    /** Interruptor del ajuste {@code telon_pin_sheet}. Lo asigna telon.Tune.reload. */
    public static volatile boolean enabled;
    /** Interruptor de {@code telon_pin_sheet_move}: el reloj y lo que va con él suben con la ficha. */
    public static volatile boolean moveClock = true;

    // ---------------------------------------------------------------- estados

    /**
     * SHOWN: el teclado PIN ya está a la vista y la ficha se ha ido, pero el fondo desenfocado de
     * debajo se queda (iOS no lo quita al pasar al PIN). Se va al cerrarse el teclado.
     */
    private static final int IDLE = 0, DRAG = 1, SETTLE = 2, HOLD = 3, SHOWN = 5, FADE = 4;
    private static int state = IDLE;                                    // solo hilo principal

    /** Cuánto ha subido la ficha (px): 0 en reposo, H arriba del todo. */
    private static float lift;
    private static WeakReference<View> rootRef;
    private static Card card;                                           // la de la raíz actual (no retiene la raíz)

    private static Handler mainHandler;

    private static Handler mh() {
        if (mainHandler == null) mainHandler = new Handler(Looper.getMainLooper());
        return mainHandler;
    }

    // ---------------------------------------------------------------- avisos de PinBackdrop

    /** Lo llama PinBackdrop tras intentar el hook de la fracción. */
    static void hookInstalled(boolean ok) {
        try {
            com.icehome.up.telon.Log.i(ok ? "ficha de cristal: hook de la fracción instalado"
                    : "ficha de cristal: sin hook de la fracción (no está setBouncerShowingFraction$default)");
        } catch (Throwable ignored) {
        }
    }

    /** Última fracción del bouncer (0 = pantalla de bloqueo, 1 = teclado PIN a la vista). */
    private static volatile float lastFrac;

    /** La última fracción, para la pila del bloqueo: con el PIN a la vista no toca nada. */
    static float bouncer() {
        return lastFrac;
    }

    /**
     * Cada cambio de fracción del bouncer. Solo sirve para saber cuándo el teclado ya está a la
     * vista (o se ha cerrado): la ficha la mueve el dedo, nunca la fracción (antes sí, y la ficha
     * salía también al cerrar las notificaciones).
     */
    static void onFraction(Object controller, float f) {
        try {
            float prev = lastFrac;
            lastFrac = f;
            if (prev < 0.5f && f >= 0.5f) PinGlass.bouncerShown();      // las teclas entran
            if (state == IDLE) return;
            if (Looper.myLooper() == Looper.getMainLooper()) {
                fractionChanged();
            } else {
                mh().post(FRACTION);
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (fracción)", t);
        }
    }

    private static final Runnable FRACTION = new Runnable() {
        @Override
        public void run() {
            fractionChanged();
        }
    };

    /** Hilo principal. Si el teclado se ha cerrado, lo nuestro se va. */
    private static void fractionChanged() {
        try {
            if (lastFrac <= 0.01f && SystemClock.uptimeMillis() - holdAt > 300) {
                if (state == SHOWN) fadeOut();                          // se cerró el teclado: el fondo se desvanece
                else if (state == HOLD) reset("el teclado se cerró");
            } else if (card != null) {
                card.invalidateSelf();                                  // el velo depende de la fracción
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (fracción)", t);
        }
    }

    // ---------------------------------------------------------------- el dedo

    private static boolean tracking;                                    // DOWN aceptado, aún sin decidir si es nuestro
    private static float y0, x0;
    private static KeyguardManager kgm;
    private static VelocityTracker vt;                                  // uno solo, reutilizado
    private static volatile boolean fallbackHook;                       // el gancho está en ViewGroup: solo vale para la raíz conocida

    /** El gancho del toque se instaló sobre ViewGroup: solo debe actuar en la raíz conocida. */
    static void setFallbackHook(boolean on) {
        fallbackHook = on;
    }

    /** Para {@code XC_MethodHook.skip}: true = no hacer nada (apagado, o no es la raíz en modo reserva). */
    static boolean skipTouch(Object self) {
        if (!enabled || !PinGlass.enabled) return true;
        if (!fallbackHook) return false;
        WeakReference<View> r = rootRef;
        if (r != null && r.get() == self) return false;
        // rootRef solo se pone en down(), que llega por aquí: sin esto, en modo reserva no se
        // aceptaba nunca el primer toque y la ficha no salía. La raíz del panel se reconoce por su
        // clase (getName() no crea objetos: vale en un método tan frecuente).
        return self == null || !self.getClass().getName().endsWith("NotificationShadeWindowView");
    }

    /**
     * Observa el toque de la ventana del panel (solo lee: nunca lo consume ni lo cambia).
     * Hilo principal. Nunca lanza.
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
                down(root, e);
                return;
            }
            if (!tracking) return;
            if (vt != null) vt.addMovement(e);
            if (act == MotionEvent.ACTION_MOVE) {
                move(root, e);
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                up(root, act == MotionEvent.ACTION_CANCEL);
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (toque)", t);
            reset("fallo");
        }
    }

    private static void down(View root, MotionEvent e) {
        tracking = false;
        // Con el teclado ya a la vista (o yendo a él) el toque es para las teclas: no se toca nada.
        if (state == HOLD || state == SHOWN || state == FADE) return;
        if (state == SETTLE && springTarget > 0f) return;               // subiendo: que termine
        if (state == DRAG) reset("toque nuevo sin soltar el anterior");
        if (!enabled || !PinGlass.enabled || Build.VERSION.SDK_INT < 33 || !root.isAttachedToWindow()) return;
        if (root.getHeight() <= 0) return;
        if (kgm == null) kgm = root.getContext().getSystemService(KeyguardManager.class);
        if (kgm == null || !kgm.isKeyguardLocked() || lastFrac >= 0.5f) return;
        rootRef = new WeakReference<>(root);
        card = Card.attach(root);
        Wall.request(root);                                             // la foto del fondo, ya
        if (vt == null) vt = VelocityTracker.obtain();
        vt.clear();
        vt.addMovement(e);
        x0 = e.getRawX();
        tracking = true;
        if (state == SETTLE) {
            // La ficha estaba bajando: se coge al vuelo, donde esté (sin saltos).
            stopSpring();
            y0 = e.getRawY() + lift;
            state = DRAG;
            return;
        }
        y0 = e.getRawY();
    }

    private static void move(View root, MotionEvent e) {
        float h = root.getHeight();
        float dy = y0 - e.getRawY();
        if (state != DRAG) {
            float dp = root.getResources().getDisplayMetrics().density;
            // Empieza al pasar 8 dp hacia arriba y más en vertical que en horizontal (así no se
            // mezcla con los deslizamientos laterales de la pantalla de bloqueo).
            if (dy <= 8f * dp || dy <= Math.abs(e.getRawX() - x0)) return;
            state = DRAG;
            beginMove(root);
        }
        setLift(Math.max(0f, Math.min(h, dy)), h);
    }

    private static void up(View root, boolean cancel) {
        tracking = false;
        if (state != DRAG) return;
        float h = root.getHeight();
        float vy = 0f;
        if (vt != null) {
            vt.computeCurrentVelocity(1000);
            vy = -vt.getYVelocity();                                    // positivo = hacia arriba
        }
        // Arriba si ha subido casi una quinta parte o se lanzó hacia arriba; un lanzamiento claro
        // hacia abajo siempre la devuelve.
        boolean upward = !cancel && vy > -500f && (lift > 0.18f * h || vy > 1000f);
        com.icehome.up.telon.Log.i("ficha de cristal: suelta en " + Math.round(lift) + " px, v=" + Math.round(vy)
                + " px/s, va " + (upward ? "arriba" : "abajo"));
        spring(upward ? h : 0f, vy);
    }

    /** Pone la ficha y el contenido a la altura {@code l}. */
    private static void setLift(float l, float h) {
        lift = l;
        if (card != null) card.invalidateSelf();
        // Subiendo hacia el teclado, el contenido se desvanece en el último tramo (el teclado lo
        // tapará); en el resto del camino va entero y pegado a la ficha.
        float a = 1f;
        if (state == SETTLE && springTarget > 0f) a = Math.max(0f, Math.min(1f, (h - l) / (0.3f * h)));
        moveContent(l, a);
        syncBlur();
    }

    // ---------------------------------------------------------------- el muelle

    /** Segundos que tarda el muelle en hacer casi todo el camino (como los de iOS). */
    private static final float RESPONSE = 0.4f;
    /** Amortiguación: subiendo, casi sin rebote; volviendo abajo, un rebote pequeño. */
    private static final float ZETA_UP = 0.88f, ZETA_DOWN = 0.74f;

    private static final ValueAnimator SPRING = ValueAnimator.ofFloat(0f, 1f);
    private static boolean springInit;
    private static float springFrom, springTarget, springV0;
    private static boolean springDone;

    /**
     * Muelle amortiguado, fórmula cerrada. Devuelve lo que le falta para llegar a los {@code t} s:
     * x(t) = e^(-ζωt)·(x0·cos(ωd·t) + (v0 + ζω·x0)/ωd·sin(ωd·t)), con ω = 2π/respuesta y
     * ωd = ω·√(1-ζ²). x0 = distancia inicial; v0 = su velocidad inicial (px/s).
     */
    private static float springAt(float x0, float v0, float t, float zeta) {
        double w = 2.0 * Math.PI / RESPONSE;
        double wd = w * Math.sqrt(1.0 - zeta * zeta);
        double e = Math.exp(-zeta * w * t);
        return (float) (e * (x0 * Math.cos(wd * t) + (v0 + zeta * w * x0) / wd * Math.sin(wd * t)));
    }

    /** Lleva la ficha a {@code target} (0 o H) con un muelle que parte con la velocidad del dedo. */
    private static void spring(float target, float fingerV) {
        if (!springInit) {
            springInit = true;
            SPRING.setDuration(2000);                                   // de sobra: termina él solo al asentarse
            SPRING.setInterpolator(new LinearInterpolator());
            SPRING.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    try {
                        View root = rootRef == null ? null : rootRef.get();
                        if (root == null || state != SETTLE) return;
                        float h = root.getHeight();
                        float t = va.getCurrentPlayTime() / 1000f;
                        float zeta = springTarget > 0f ? ZETA_UP : ZETA_DOWN;
                        float x0 = springFrom - springTarget;
                        float x = springAt(x0, springV0, t, zeta);
                        float v = (x - springAt(x0, springV0, Math.max(0f, t - 0.008f), zeta)) / 0.008f;
                        // El rebote no puede sacar la ficha de la pantalla: se recorta.
                        setLift(Math.max(0f, Math.min(h, springTarget + x)), h);
                        if (!springDone && t > 0.05f && Math.abs(x) < 0.5f && Math.abs(v) < 30f) {
                            springDone = true;
                            mh().post(SPRING_DONE);                     // terminar fuera de su propio fotograma
                        }
                    } catch (Throwable t) {
                        com.icehome.up.telon.Log.e("ficha de cristal (muelle)", t);
                    }
                }
            });
        }
        stopSpring();
        springFrom = lift;
        springTarget = target;
        // x = lift - destino, así que su velocidad es la de la ficha: la del dedo (positiva hacia arriba).
        springV0 = Math.max(-9000f, Math.min(9000f, fingerV));
        springDone = false;
        state = SETTLE;
        SPRING.start();
    }

    private static void stopSpring() {
        mh().removeCallbacks(SPRING_DONE);
        if (SPRING.isRunning()) SPRING.cancel();
    }

    private static final Runnable SPRING_DONE = new Runnable() {
        @Override
        public void run() {
            try {
                if (SPRING.isRunning()) SPRING.cancel();
                View root = rootRef == null ? null : rootRef.get();
                if (root == null) {
                    reset("sin ventana");
                    return;
                }
                if (springTarget > 0f) {
                    setLift(root.getHeight(), root.getHeight());
                    state = HOLD;
                    holdAt = SystemClock.uptimeMillis();
                    mh().postDelayed(HOLD_CHECK, 30);
                } else {
                    reset(null);                                        // de vuelta abajo: reposo
                }
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("ficha de cristal (fin del muelle)", t);
                reset("fallo");
            }
        }
    };

    // ---------------------------------------------------------------- espera y fundido

    private static long holdAt;
    private static final long HOLD_MAX = 700;                           // si HyperOS no abre el PIN en este tiempo, se vuelve

    private static final Runnable HOLD_CHECK = new Runnable() {
        @Override
        public void run() {
            try {
                if (state != HOLD) return;
                if (lastFrac >= 0.99f) {
                    // El teclado ya está: el contenido (oculto bajo él) vuelve a su sitio y el
                    // fondo desenfocado se queda mientras se escribe el PIN.
                    state = SHOWN;
                    syncBlur();
                    restoreMover();
                    if (card != null) card.invalidateSelf();
                } else if (SystemClock.uptimeMillis() - holdAt > HOLD_MAX && lastFrac < 0.5f) {
                    // HyperOS ha decidido no enseñar el teclado: la ficha baja a su sitio.
                    com.icehome.up.telon.Log.i("ficha de cristal: HyperOS no abrió el PIN, vuelve abajo");
                    spring(0f, 0f);
                } else if (SystemClock.uptimeMillis() - holdAt > 3000) {
                    reset("el teclado no termina de aparecer");
                } else {
                    mh().postDelayed(this, 30);
                }
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("ficha de cristal (espera)", t);
                reset("fallo");
            }
        }
    };

    private static final ValueAnimator FADE_ANIM = ValueAnimator.ofFloat(1f, 0f);
    private static boolean fadeInit;
    private static float fadeAlpha = 1f;

    /** El teclado se ha cerrado (o no llegó): lo nuestro se desvanece y todo vuelve a su sitio. */
    private static void fadeOut() {
        if (!fadeInit) {
            fadeInit = true;
            FADE_ANIM.setDuration(220);
            FADE_ANIM.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    fadeAlpha = (Float) va.getAnimatedValue();
                    if (card != null) card.invalidateSelf();
                    syncBlur();
                }
            });
            FADE_ANIM.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator a) {
                    if (state == FADE) reset(null);
                }
            });
        }
        state = FADE;
        restoreMover();
        FADE_ANIM.start();
    }

    /** Vuelta al reposo desde cualquier estado. {@code why} != null se anota en el registro. */
    private static void reset(String why) {
        try {
            mh().removeCallbacks(HOLD_CHECK);
            stopSpring();
            if (FADE_ANIM.isRunning()) {
                state = IDLE;                                           // su onAnimationEnd ya no hará nada
                FADE_ANIM.cancel();
            }
        } catch (Throwable ignored) {
        }
        state = IDLE;
        tracking = false;
        lift = 0f;
        fadeAlpha = 1f;
        restoreMover();
        syncBlur();
        if (card != null) card.invalidateSelf();
        if (why != null) com.icehome.up.telon.Log.i("ficha de cristal: reposo (" + why + ")");
    }

    // ---------------------------------------------------------------- desenfoque de Xiaomi debajo

    /** Radio del desenfoque de Xiaomi con la ficha arriba del todo (y con el PIN a la vista). */
    private static final float MI_RADIUS = 70f;
    private static WeakReference<View> miRef;
    private static int miR;
    private static boolean miFailed;

    /**
     * Lo descubierto bajo la ficha, con el material de HyperOS (texturas avanzadas): una vista
     * vacía con el desenfoque de Xiaomi, la primera hija de la ventana del panel (por debajo del
     * reloj, las notificaciones y el teclado; por encima de la ficha y del fondo de pantalla, que
     * desenfoca). Su borde de arriba va pegado al de la ficha y su radio crece al subir, así que
     * el desenfoque aparece poco a poco sin mezclar una imagen nítida con otra borrosa. Con el
     * teclado a la vista se queda; al cerrarse, baja a 0 y la vista se oculta (GONE: no dibuja).
     * Sin el desenfoque de Xiaomi, la ficha pinta el suyo ({@link Card#drawBlur}).
     */
    private static void syncBlur() {
        try {
            View root = rootRef == null ? null : rootRef.get();
            View b = miRef == null ? null : miRef.get();
            if (state == IDLE || root == null || card == null) {
                if (b != null) {
                    miR = com.icehome.up.MiBlur.set(b, 0, miR);
                    if (b.getVisibility() != View.GONE) b.setVisibility(View.GONE);
                }
                return;
            }
            if (miFailed || !(root instanceof android.view.ViewGroup)) return;
            com.icehome.up.MiBlur.systemUi = true;
            if (!com.icehome.up.MiBlur.ok()) return;
            int h = root.getHeight();
            if (h <= 0) return;
            if (b == null || b.getParent() != root) {
                b = new View(root.getContext());
                b.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                ((android.view.ViewGroup) root).addView(b, 0, new android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT));
                miRef = new WeakReference<>(b);
                miR = 0;
                com.icehome.up.telon.Log.i("ficha de cristal: debajo, desenfoque de Xiaomi (texturas avanzadas)");
            }
            float l = Math.max(0f, Math.min(h, lift));
            float prog = state == SHOWN || state == FADE ? 1f : Math.min(1f, l / (0.6f * h));
            b.setTranslationY(h - l);
            if (b.getVisibility() != View.VISIBLE) b.setVisibility(View.VISIBLE);
            miR = com.icehome.up.MiBlur.set(b, Math.round(MI_RADIUS * prog * fadeAlpha * blurKeep()), miR);
        } catch (Throwable t) {
            miFailed = true;                                            // la ficha vuelve a su desenfoque propio
            com.icehome.up.telon.Log.e("ficha de cristal (desenfoque de Xiaomi)", t);
        }
    }

    /**
     * Cuánto desenfoque deja la ficha (0 a 1). Con «Fondo nítido» (PinGlass.clear) el ajuste promete
     * quitar el desenfoque detrás del teclado, pero en móviles con texturas avanzadas el MiBlur de
     * la ficha lo volvía a poner mientras el PIN estaba a la vista. Así que, con el ajuste, el
     * desenfoque se va a 0 a medida que aparece el teclado (HOLD, con su avance) y es 0 en SHOWN y
     * FADE. Durante el arrastre sigue como siempre. Sin el ajuste, siempre 1.
     */
    private static float blurKeep() {
        if (!PinGlass.enabled || !PinGlass.clear) return 1f;
        if (state == SHOWN || state == FADE) return 0f;
        if (state == HOLD) return 1f - Math.max(0f, Math.min(1f, lastFrac));
        return 1f;
    }

    /** ¿Está puesto el desenfoque de Xiaomi debajo de la ficha? */
    private static boolean miOn() {
        return !miFailed && miRef != null && miRef.get() != null && miR > 0;
    }

    // ---------------------------------------------------------------- el contenido sube con la ficha

    /**
     * Lo que sube con la ficha (débil). Se mueve con la <i>matriz de animación</i> de cada vista
     * ({@link View#setAnimationMatrix}) y se desvanece con su <i>alfa de transición</i>
     * ({@link View#setTransitionAlpha}): son dos canales de dibujo que HyperOS no usa. Antes se
     * usaba la translación, que HyperOS también cambia (sobre todo en la lista de notificaciones),
     * y por eso no todo subía con la ficha. Quitar la matriz y poner el alfa a 1 lo deja todo como
     * estaba, sin tener que recordar nada.
     */
    private static final java.util.ArrayList<WeakReference<View>> MOVERS = new java.util.ArrayList<>();
    private static final Matrix MOVE_M = new Matrix();                  // Android copia sus valores: se reutiliza
    private static boolean moverNoted, recvOn;

    /** Piezas de la pantalla de bloqueo que deben subir con la ficha, además del reloj. */
    private static final String[] MOVE_CLASSES = {"NotificationStackScrollLayout", "BottomArea",
            "LockIcon", "KeyguardIndication", "NotificationShelf", "KeyguardMedia"};

    /** Pantalla apagada o desbloqueada: pase lo que pase, todo vuelve al reposo. */
    private static final BroadcastReceiver RECV = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            try {
                if (state != IDLE) reset(i.getAction());
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("ficha de cristal (aviso)", t);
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
     * El contenedor del reloj: parte de la vista del reloj y sube por los padres mientras el
     * subárbol no tenga el teclado (si se moviera el bouncer, el PIN se iría con el reloj) y sin
     * llegar a la raíz de la ventana. Así entran también la fecha y lo que vaya con el reloj.
     */
    private static View findClockMover(View root) {
        View c = LockClock.clockContainer();
        if (c == null || holdsPin(c, 0)) return null;
        View best = c;
        for (Object p = c.getParent(); p instanceof View; p = ((View) p).getParent()) {
            View pv = (View) p;
            if (pv == root || pv.getParent() == null || !(pv.getParent() instanceof View)) break;
            if (holdsPin(pv, 0)) break;
            best = pv;
        }
        return best;
    }

    /** ¿{@code a} es {@code b} o está dentro de ella? */
    private static boolean within(View a, View b) {
        for (Object p = a; p instanceof View; p = ((View) p).getParent()) if (p == b) return true;
        return false;
    }

    /** ¿La vista ya está en la lista, dentro de una de la lista o contiene alguna? */
    private static boolean overlaps(View v) {
        for (WeakReference<View> r : MOVERS) {
            View m = r.get();
            if (m != null && (within(v, m) || within(m, v))) return true;
        }
        return false;
    }

    /** Busca en el árbol las piezas de MOVE_CLASSES (notificaciones, zona de abajo…). */
    private static void collect(View v, View root, int depth) {
        if (depth > 10 || v.getVisibility() != View.VISIBLE) return;
        String n = v.getClass().getName();
        for (String k : MOVE_CLASSES) {
            if (n.contains(k) && v != root && !overlaps(v) && !holdsPin(v, 0)) {
                MOVERS.add(new WeakReference<>(v));
                return;                                                 // sus hijas ya van con ella
            }
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0, c = g.getChildCount(); i < c; i++) collect(g.getChildAt(i), root, depth + 1);
        }
    }

    /** Empieza el arrastre: elige lo que sube con la ficha. */
    private static void beginMove(View root) {
        try {
            restoreMover();
            if (!recvOn) {
                recvOn = true;                                          // una sola vez; el receptor no retiene ninguna vista
                IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                f.addAction(Intent.ACTION_USER_PRESENT);
                root.getContext().registerReceiver(RECV, f, Context.RECEIVER_NOT_EXPORTED);
            }
            if (!moveClock) return;
            View clock = findClockMover(root);
            if (clock != null) MOVERS.add(new WeakReference<>(clock));
            collect(root, root, 0);
            if (!moverNoted) {
                moverNoted = true;
                StringBuilder b = new StringBuilder("ficha de cristal: suben con ella");
                for (WeakReference<View> r : MOVERS) {
                    View m = r.get();
                    if (m != null) b.append(' ').append(m.getClass().getSimpleName()).append('(').append(m.getHeight()).append(')');
                }
                if (clock == null) b.append(" (sin vista del reloj)");
                com.icehome.up.telon.Log.i(b.toString());
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (mover contenido)", t);
        }
    }

    /** Sube el contenido {@code dy} px; {@code alphaK} < 1 lo desvanece. */
    private static void moveContent(float dy, float alphaK) {
        try {
            MOVE_M.setTranslate(0f, -dy);
            float a = Math.max(0f, Math.min(1f, alphaK));
            for (int i = 0; i < MOVERS.size(); i++) {
                View m = MOVERS.get(i).get();
                if (m == null) continue;
                m.setAnimationMatrix(MOVE_M);
                if (m.getTransitionAlpha() != a) m.setTransitionAlpha(a);
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (subir contenido)", t);
        }
    }

    /** Todo lo que subía vuelve a su sitio y a su opacidad. Nunca lanza. */
    private static void restoreMover() {
        try {
            for (int i = 0; i < MOVERS.size(); i++) {
                View m = MOVERS.get(i).get();
                if (m == null) continue;
                m.setAnimationMatrix(null);
                m.setTransitionAlpha(1f);
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("ficha de cristal (restaurar contenido)", t);
        } finally {
            MOVERS.clear();
        }
    }

    // ---------------------------------------------------------------- la foto del fondo

    /**
     * El fondo de pantalla nítido de la tarjeta: foto de la pantalla sin la ventana de SystemUI
     * (Android 14+), a resolución completa. Si sale negra (el fondo lo pinta SystemUI) o no se
     * puede, el fondo de bloqueo de WallpaperManager. Se hace en un hilo propio al tocar, antes de
     * que el dedo pase el umbral, y se reutiliza 3 s (con fondos animados, cada gesto trae la suya).
     */
    private static final class Wall {
        static Bitmap bitmap;                                           // software ARGB_8888, px de pantalla (solo hilo principal)
        static Bitmap blurred;                                          // copia pequeña y desenfocada (lo de debajo de la ficha)
        static float blurPx = 1f;                                       // px de pantalla por px de blurred
        private static long at;
        private static boolean busy;
        private static Handler worker;
        private static boolean noted, darkNoted;

        static void request(View root) {
            long now = SystemClock.uptimeMillis();
            if (busy || (bitmap != null && now - at < 3000)) return;
            final SurfaceControl own = CcGlass.surfaceOf(root);
            Display d = root.getDisplay();
            final int display = d != null ? d.getDisplayId() : 0;
            final int w = root.getResources().getDisplayMetrics().widthPixels;
            final int h = root.getResources().getDisplayMetrics().heightPixels;
            final Context ctx = root.getContext();
            final float density = root.getResources().getDisplayMetrics().density;
            busy = true;
            if (worker == null) {
                // Desde la semilla: con todas las CPU (ver com.icehome.up.Threads).
                worker = com.icehome.up.Threads.start("HyperSpring-lockcard", android.os.Process.THREAD_PRIORITY_DISPLAY);
            }
            worker.post(new Runnable() {
                @Override
                public void run() {
                    Bitmap out = null;
                    String src = "captura";
                    try {
                        if (Build.VERSION.SDK_INT >= 34 && own != null) {
                            Bitmap shot = CcGlass.screenshot(display, own, 1f);
                            if (shot != null) {
                                // Copia en memoria normal: una de hardware no se puede leer
                                // (LockClock.dark) y algunos drivers la muestrean mal en un shader.
                                out = shot.getConfig() == Bitmap.Config.HARDWARE ? shot.copy(Bitmap.Config.ARGB_8888, false) : shot;
                                if (out != null && LockClock.dark(out)) {
                                    if (!darkNoted) {
                                        darkNoted = true;
                                        com.icehome.up.telon.Log.i("ficha de cristal: la captura sale negra (el fondo lo pinta SystemUI), uso el fondo de bloqueo");
                                    }
                                    out = null;
                                }
                            }
                        }
                    } catch (Throwable t) {
                        com.icehome.up.telon.Log.e("ficha de cristal: captura del fondo", t);
                    }
                    if (out == null) {
                        src = "fondo de bloqueo";
                        try {
                            out = LockClock.lockWallpaper(ctx, w, h);
                        } catch (Throwable t) {
                            com.icehome.up.telon.Log.e("ficha de cristal: fondo de bloqueo", t);
                        }
                    }
                    // El desenfocado se hace aquí una sola vez (pequeño: 4 dp por píxel), y no en
                    // la GPU en cada fotograma: con el teclado a la vista se repinta a menudo.
                    Bitmap bl = null;
                    final float per = 4f * density;
                    if (out != null) {
                        try {
                            bl = GlassShader.shrinkBlur(out, 1f, per, BLUR_DP * density);
                        } catch (Throwable t) {
                            com.icehome.up.telon.Log.e("ficha de cristal: desenfoque", t);
                        }
                    }
                    final Bitmap b = out, blb = bl;
                    final String from = src;
                    mh().post(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            if (b == null) return;
                            bitmap = b;
                            blurred = blb;
                            blurPx = per;
                            at = SystemClock.uptimeMillis();
                            if (!noted) {
                                noted = true;
                                com.icehome.up.telon.Log.i("ficha de cristal: fondo " + b.getWidth() + "x" + b.getHeight() + " (" + from + ")");
                            }
                            if (card != null) card.invalidateSelf();
                        }
                    });
                }
            });
        }
    }

    // ---------------------------------------------------------------- el dibujo

    /**
     * El canto de la tarjeta de cristal, en AGSL. La tarjeta es transparente: la forma (un
     * rectángulo redondeado del tamaño de la pantalla) sube {@code lift} px, pero lo que se ve a
     * través es el fondo real, quieto. Para cada píxel de la pantalla:
     * <ul>
     *   <li>fuera de la tarjeta y en su interior, transparente (se ve lo de debajo);</li>
     *   <li>en la franja del canto ({@code bevel} px desde el borde), el fondo de detrás se toma
     *       desplazado hacia dentro {@code refr·x²} (x = 0 al empezar la franja, 1 en el filo): se
     *       comprime y se curva hacia el borde, como a través del canto de un cristal grueso. La
     *       franja se funde con el fondo real hacia dentro, sin escalón. Con
     *       refr < bevel/2 la imagen nunca se da la vuelta (con un bisel circular, pegado al filo
     *       se veía como en un espejo). Rojo y azul se desplazan distinto ({@code chroma}): la
     *       aberración cromática de un prisma;</li>
     *   <li>un filo de luz fino en el borde, más fuerte abajo, donde da la luz.</li>
     * </ul>
     */
    static final String CARD =
            "uniform shader img;\n"
            + "uniform float2 size;\n"
            + "uniform float radius;\n"
            + "uniform float lift;\n"
            + "uniform float bevel;\n"
            + "uniform float refr;\n"
            + "uniform float chroma;\n"
            + "uniform float rim;\n"
            + "uniform float alpha;\n"
            + "float sdRR(float2 p, float2 hs, float r) {\n"
            + "  float2 q = abs(p) - hs + r;\n"
            + "  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;\n"
            + "}\n"
            + "half4 main(float2 xy) {\n"
            + "  float2 q = float2(xy.x, xy.y + lift);\n"
            + "  float2 hs = size * 0.5;\n"
            + "  float2 p = q - hs;\n"
            + "  float sd = sdRR(p, hs, radius);\n"
            + "  if (sd > 0.5) return half4(0.0);\n"
            + "  float d = -sd;\n"
            + "  if (d >= bevel) return half4(0.0);\n"
            + "  float cov = clamp(0.5 - sd, 0.0, 1.0);\n"
            + "  float2 qn = abs(p) - hs + radius;\n"
            + "  float2 n = (qn.x > 0.0 && qn.y > 0.0) ? sign(p) * normalize(qn)\n"
            + "      : (qn.x > qn.y ? float2(sign(p.x), 0.0) : float2(0.0, sign(p.y)));\n"
            + "  float x = 1.0 - max(d, 0.0) / bevel;\n"
            + "  float k = x * x;\n"
            + "  float2 off = -n * refr * k;\n"
            + "  half3 col;\n"
            + "  col.r = img.eval(xy + off * (1.0 + chroma)).r;\n"
            + "  col.g = img.eval(xy + off).g;\n"
            + "  col.b = img.eval(xy + off * (1.0 - chroma)).b;\n"
            + "  col = mix(col, half3(1.0), half(0.04 * k));\n"
            + "  float line = 1.0 - smoothstep(0.75, 2.25, d);\n"
            + "  float lit = 0.45 + 0.55 * max(n.y, 0.0);\n"
            + "  col = mix(col, half3(1.0), half(clamp(line * rim * lit, 0.0, 1.0)));\n"
            + "  float a = alpha * cov * smoothstep(0.0, 0.75, x);\n"
            + "  return half4(col * half(a), half(a));\n"
            + "}\n";

    /** Desenfoque de lo que queda debajo de la ficha (dp). */
    private static final float BLUR_DP = 24f;

    /** Ancho del canto de cristal (dp) y cuánto dobla el contenido justo en el filo (dp, < la mitad del canto). */
    static final float BEVEL_DP = 36f, REFR_DP = 17f;
    /** Separación de colores del canto (0 = ninguna): en el filo, rojo y azul ±2 dp. */
    static final float CHROMA = 0.12f;

    /** Radio de las esquinas de la pantalla en px (40 dp si el sistema no lo dice). */
    static float screenRadius(View root, float dp) {
        float rr = 40f * dp;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                Display d = root.getDisplay();
                RoundedCorner rc = d == null ? null : d.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT);
                if (rc != null && rc.getRadius() > 0) rr = rc.getRadius();
            }
        } catch (Throwable ignored) {
        }
        return rr;
    }

    /** La ficha: Drawable de fondo de la ventana del panel. No retiene la ventana. */
    private static final class Card extends Drawable {
        private static final WeakHashMap<View, Card> CARDS = new WeakHashMap<>();
        private static boolean placeNoted;
        private static final int[] LOC = new int[2];

        private final float dp;
        private float r = -1f;                                          // radio de las esquinas de la pantalla
        private RuntimeShader shader;
        private final Paint cardPaint = new Paint();
        private final Paint plainPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint dimPaint = new Paint();
        private final Matrix plainM = new Matrix();
        private final Path cardPath = new Path();
        private final RectF cardRect = new RectF();
        private Bitmap shaderWall, plainWall, blurWall;
        private final Paint blurPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Matrix blurM = new Matrix();
        private boolean broken;

        private Card(float dp) {
            this.dp = dp;
        }

        /**
         * La ficha de esa raíz, puesta como su fondo. Hilo principal. Si la ventana ya tiene un
         * fondo propio no se toca (SystemUI podría esperar su tipo) y se devuelve null: entonces
         * no hay ficha, pero el contenido sigue subiendo con el dedo.
         */
        static Card attach(View root) {
            Card c = CARDS.get(root);
            if (c == null) {
                c = new Card(root.getResources().getDisplayMetrics().density);
                CARDS.put(root, c);
            }
            Drawable bg = root.getBackground();
            if (bg == c) return c;
            if (bg != null) {
                if (!placeNoted) {
                    placeNoted = true;
                    com.icehome.up.telon.Log.i("ficha de cristal: " + root.getClass().getName() + " ya tiene fondo ("
                            + bg.getClass().getName() + "), no se dibuja la ficha");
                }
                return null;
            }
            root.setBackground(c);
            if (!placeNoted) {
                placeNoted = true;
                com.icehome.up.telon.Log.i("ficha de cristal: dibujo en el fondo de " + root.getClass().getName());
            }
            return c;
        }

        private float radius(View root) {
            if (r <= 0f) r = screenRadius(root, dp);
            return r;
        }

        @Override
        public void draw(Canvas c) {
            if (state == IDLE || broken) return;                        // en reposo no pinta nada
            try {
                View root = rootRef == null ? null : rootRef.get();
                Bitmap wall = Wall.bitmap;
                if (root == null || wall == null) return;
                int w = getBounds().width(), h = getBounds().height();
                if (w <= 0 || h <= 0) return;
                float l = Math.max(0f, Math.min(h, lift));
                float edge = h - l;                                     // borde inferior de la tarjeta
                float rad = Math.min(radius(root), w / 2f);
                int a255 = (int) (255f * fadeAlpha);
                // Píxel de la foto = píxel de pantalla · bs.
                float bs = wall.getWidth() / (float) Math.max(1, root.getResources().getDisplayMetrics().widthPixels);
                root.getLocationOnScreen(LOC);

                // 1. Lo descubierto: el fondo como lo dejará el teclado PIN.
                if (edge < h) {
                    float top = Math.max(0f, edge - rad);               // también detrás de las esquinas redondeadas
                    // 0 abajo, 1 a 3/5 de la pantalla; con el teclado ya a la vista, del todo.
                    float prog = state == SHOWN || state == FADE ? 1f : Math.min(1f, l / (0.6f * h));
                    // Solo fuera de la tarjeta: dentro de ella, por sus esquinas, se ve el fondo real.
                    cardRect.set(0f, edge - h, w, edge);
                    cardPath.rewind();
                    cardPath.addRoundRect(cardRect, rad, rad, Path.Direction.CW);
                    int clip = c.save();
                    c.clipOutPath(cardPath);
                    // El fondo nítido y, encima, el desenfocado cada vez más opaco: el desenfoque
                    // crece al subir, como en iOS, y se queda al pasar al PIN.
                    drawPlain(c, wall, bs, top, w, h, a255);
                    // Con el desenfoque de Xiaomi debajo (desde el borde), el nuestro solo hace
                    // falta junto a las esquinas redondeadas, donde no llega su vista recta.
                    drawBlur(c, (int) top, w, miOn() ? (int) Math.ceil(edge) : h, (int) (a255 * prog * blurKeep()));
                    // Velo: crece al subir y deja paso al oscurecimiento del propio teclado a
                    // medida que este aparece (si no, se oscurecería dos veces).
                    // Con «Fondo nítido» el oscurecimiento es el del ajuste del teclado (PinGlass.dim),
                    // el mismo que lleva el fondo nítido detrás de las teclas.
                    float dimMax = PinGlass.enabled && PinGlass.clear
                            ? Math.max(0f, Math.min(0.9f, PinGlass.dim)) : 0.25f;
                    float dim = dimMax * prog * (1f - Math.max(0f, Math.min(1f, lastFrac)));
                    if (dim > 0.002f) {
                        dimPaint.setColor(((int) (dim * a255)) << 24);
                        c.drawRect(0f, top, w, h, dimPaint);
                    }
                    c.restoreToCount(clip);
                }

                // 2. La tarjeta con su canto de cristal.
                if (edge > 0f && fadeAlpha > 0f) {
                    if (shader == null) shader = new RuntimeShader(CARD);
                    if (shaderWall != wall) {
                        shaderWall = wall;
                        BitmapShader bsh = new BitmapShader(wall, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                        if (Build.VERSION.SDK_INT >= 33) bsh.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
                        // Coordenadas de la tarjeta (px de la ventana) → px de la foto.
                        Matrix inv = new Matrix();
                        inv.setScale(1f / bs, 1f / bs);
                        inv.postTranslate(-LOC[0], -LOC[1]);
                        bsh.setLocalMatrix(inv);
                        shader.setInputShader("img", bsh);
                    }
                    shader.setFloatUniform("size", w, h);
                    shader.setFloatUniform("radius", rad);
                    shader.setFloatUniform("lift", l);
                    shader.setFloatUniform("bevel", BEVEL_DP * dp);
                    // El canto dobla más cuanto más sube (lleno a 1/4 de la pantalla).
                    shader.setFloatUniform("refr", REFR_DP * dp * Math.min(1f, l / (0.25f * h)));
                    shader.setFloatUniform("chroma", CHROMA);
                    shader.setFloatUniform("rim", 0.9f);
                    shader.setFloatUniform("alpha", fadeAlpha);
                    cardPaint.setShader(shader);
                    c.drawRect(0f, 0f, w, edge, cardPaint);
                }
            } catch (Throwable t) {
                broken = true;                                          // una sola vez: no inundar el registro
                com.icehome.up.telon.Log.e("ficha de cristal (dibujo)", t);
            }
        }

        /** El fondo tal cual, de {@code top} hacia abajo. */
        private void drawPlain(Canvas c, Bitmap wall, float bs, float top, int w, int h, int alpha) {
            if (plainWall != wall) {
                plainWall = wall;
                plainPaint.setShader(new BitmapShader(wall, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            }
            plainM.setScale(1f / bs, 1f / bs);
            plainM.postTranslate(-LOC[0], -LOC[1]);
            plainPaint.getShader().setLocalMatrix(plainM);
            plainPaint.setAlpha(alpha);
            c.drawRect(0f, top, w, h, plainPaint);
        }

        /** El fondo desenfocado, de {@code top} a {@code h}, encima del nítido con {@code alpha}. */
        private void drawBlur(Canvas c, int top, int w, int h, int alpha) {
            Bitmap bl = Wall.blurred;
            if (alpha <= 0 || bl == null) return;
            if (blurWall != bl) {
                blurWall = bl;
                blurPaint.setShader(new BitmapShader(bl, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            }
            // Píxel de la copia → píxel de pantalla (× blurPx) → px de la ventana (- su posición).
            blurM.setScale(Wall.blurPx, Wall.blurPx);
            blurM.postTranslate(-LOC[0], -LOC[1]);
            blurPaint.getShader().setLocalMatrix(blurM);
            blurPaint.setAlpha(alpha);
            c.drawRect(0f, top, w, h, blurPaint);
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
