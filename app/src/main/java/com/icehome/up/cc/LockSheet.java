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
import android.view.Display;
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
            Sheet s = SHEETS.get(root);
            if (s == null) {
                if (f <= 0.01f) return;                                 // sin gesto, no hace falta crear nada
                s = new Sheet(root);
                root.getOverlay().add(s);
                SHEETS.put(root, s);
            }
            s.setFraction(root, f);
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
        private float frac, level;                                      // fracción y opacidad (0..1)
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

        /** Nueva fracción: recalcula opacidad y tamaño, y repinta solo si cambió algo. */
        void setFraction(View root, float f) {
            int rw = root.getWidth(), rh = root.getHeight();
            if (rw != w || rh != h) {
                w = rw;
                h = rh;
                setBounds(0, 0, w, h);                                  // el overlay invalida según los bounds
                corner(root);
            }
            float a = 0f;
            if (f > 0.01f && f < 0.99f) {
                a = Math.min(1f, Math.min(f / 0.08f, (1f - f) / 0.15f));    // sube hasta 0,08 y baja desde 0,85
                if (a < 0f) a = 0f;
            }
            if (f != frac || a != level) {
                frac = f;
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
                float bottom = h * (1f - frac);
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
