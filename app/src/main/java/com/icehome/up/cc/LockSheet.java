package com.icehome.up.cc;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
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
import android.view.animation.DecelerateInterpolator;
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
            lastFrac = f;                                               // la usa el gesto del dedo para saber si el PIN ya está a la vista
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

    private static void initAnim() {
        animInit = true;
        ANIM.setDuration(280);
        ANIM.setInterpolator(new DecelerateInterpolator());
        ANIM.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                try {
                    View root = animRoot == null ? null : animRoot.get();
                    if (root == null) return;
                    Sheet s = SHEETS.get(root);
                    if (s == null) return;
                    s.setEdge(root, animFrom + (animTo - animFrom) * va.getAnimatedFraction());
                    shown = s.visible();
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
            }
        });
    }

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
                tracking = false;
                fingerOn = false;
                if (!enabled || !PinGlass.enabled || Build.VERSION.SDK_INT < 33 || !root.isAttachedToWindow()) return;
                if (kgm == null) kgm = v.getContext().getSystemService(KeyguardManager.class);
                // Solo en la pantalla de bloqueo y con el PIN aún sin asomar.
                if (kgm == null || !kgm.isKeyguardLocked() || lastFrac >= 0.5f) return;
                if (root.getHeight() <= 0) return;
                if (ANIM.isRunning()) ANIM.cancel();
                owned = false;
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
                }
                if (dy > dyMax) dyMax = dy;
                Sheet s = sheetFor(root, true);
                if (s == null) return;
                s.setEdge(root, Math.max(0f, Math.min(h, h - dy)));
                shown = s.visible();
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
                    return;
                }
                if (!animInit) initAnim();
                animFrom = from;
                animTo = up ? 0f : h;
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
        private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lensPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private RuntimeShader body, lens;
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
            body = null;                                                // los shaders dependen del tamaño
            lens = null;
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
                wall = LockClock.pinBackdrop(root);
                bs = LockClock.pinBackdropScale();
            }
            if (wall == null) return false;

            int tv = PinGlass.tuneVersion;
            if (body == null || lens == null || glassTune != tv) {
                // Solo al cambiar tamaño o ajustes: crear un shader cuesta.
                params = GlassLook.current();
                body = GlassLook.body(params, w, hs, r, dp);
                lens = GlassLook.lens(params, w, hs, r, dp);
                bodyPaint.setShader(body);
                lensPaint.setShader(lens);
                glassTune = tv;
                placedWall = null;
            }
            // El origen de los shaders (0,0) está en la esquina superior izquierda de la ficha
            // alargada: pantalla y = ubicación de la raíz + bottom - hs.
            root.getLocationOnScreen(loc);
            float ox = loc[0] * bs, oy = (loc[1] + bottom - hs) * bs;
            if (placedWall != wall || placedScale != bs) {
                GlassLook.place(body, wall, ox, oy, bs, bs);
                GlassLook.place(lens, wall, ox, oy, bs, bs);
                placedWall = wall;
                placedScale = bs;
            } else {
                GlassLook.move(body, ox, oy, bs, bs);
                GlassLook.move(lens, ox, oy, bs, bs);
            }
            bodyPaint.setAlpha(a255);
            lensPaint.setAlpha(a255);
            c.translate(0f, -hs);                                       // los shaders van de 0 a hs
            // Banda de lente de 28 dp por dentro del borde, y encima el aro de luz.
            GlassShader.drawRing(c, w, hs, r, 28f * dp, bodyPaint);
            GlassShader.drawRing(c, w, hs, r, GlassLook.lensReach(params, w, hs, dp), lensPaint);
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
