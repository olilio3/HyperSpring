package com.icehome.up.cc;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.Bitmap;
import android.os.Build;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.TextView;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Teclado PIN de cristal en la pantalla de bloqueo, como en iOS (#67): cada tecla lleva detrás un
 * círculo de cristal esmerilado con un canto de luz, y se ilumina al pulsarla y se apaga despacio
 * al soltarla.
 *
 * <p><b>Compatible con los temas (.mtz):</b> no se cambia ningún diseño ni recurso del sistema. El
 * cristal se pone <i>debajo</i> del fondo que ya tuviera la tecla (el del tema, si lo hay), así
 * que las cifras, las letras, los colores y el resto de la pantalla de bloqueo siguen siendo los
 * del tema. Era la queja del módulo de donde viene la idea: cambiaba piezas por las de serie.
 *
 * <p><b>Cómo encuentra las teclas sin saber los nombres de las clases</b> (cambian entre HyperOS
 * 2, 3 y 4 y no se han podido mirar): cuando se añade a la ventana una vista de la pantalla de
 * bloqueo con «PIN», «Pin», «NumPad» o «Numeric» en el nombre, se buscan dentro los textos de una
 * sola cifra (0-9). La tecla es el primer padre pulsable de cada cifra. Si no hay ninguna, se
 * anota en el registro qué vista era, para poder afinarlo con el registro del usuario.
 *
 * <p><b>Toques sin depender de «pulsado»:</b> las teclas de HyperOS (MiuiNumPadKey) no pasan por el
 * estado «pressed» de Android, así que el fondo nunca se enteraba de que las tocabas. Por eso a
 * cada tecla se le pone además un {@code OnTouchListener} propio. Este listener nunca se queda con
 * el toque: mira el evento, mueve su efecto y devuelve lo que devolvía el listener que ya hubiera
 * (o {@code false}), de modo que la tecla sigue escribiendo la cifra, vibrando, etc. El listener
 * anterior se guarda para devolvérselo a la tecla al apagar el módulo.
 *
 * <p><b>Seguir al dedo, con efecto goma:</b> mientras sujetas la tecla y mueves el dedo, la tecla
 * se desplaza hacia él, pero cada vez menos cuanto más lejos vas (d / (1 + d / máximo)), como un
 * muelle que se tensa, y el cristal se estira en esa dirección. Al soltar vuelve a su sitio con un
 * pequeño rebote. Para medir el movimiento se usa {@code getRawX/getRawY} (posición en la
 * pantalla) y no {@code getX/getY} (posición dentro de la vista): como la propia vista se mueve,
 * {@code getX} cambiaría con ella y el movimiento se realimentaría en un bucle.
 *
 * <p><b>Cristal líquido de verdad (Android 13+):</b> cada círculo refracta el fondo de la pantalla
 * de bloqueo con la misma lente que el centro de control ({@link GlassLook}). El fondo sale de la
 * captura privada de {@link LockClock}, no del bouncer: esa captura excluye la ventana de SystemUI,
 * así que es el fondo de pantalla real y no el teclado ya desenfocado. Mientras no haya captura (o
 * si el shader falla) se dibuja el círculo blanco sencillo de antes.
 *
 * <p>Mira su interruptor en cada vez que aparece el teclado: se enciende y se apaga sin reiniciar
 * la interfaz. En pruebas: se ha visto en un Redmi con HyperOS 3.
 */
public final class PinGlass {

    /** Ajustes (los pone telon.Tune.reload). */
    public static volatile boolean enabled;
    /** Cuánto se ilumina la tecla al pulsarla (0 = nada, 1 = como iOS). */
    public static volatile float light = 1f;
    /** Tamaño del círculo respecto al lado corto de la tecla (0.4 a 1). */
    public static volatile float size = 0.8f;
    /** Cuánto sigue la tecla al dedo (0 = quieta). */
    public static volatile float follow = 1f;
    /** Cuánto dobla la gota el fondo (0 = plana, 1 = normal). */
    public static volatile float refr = 1f;
    /** Quitar el desenfoque de HyperOS detrás del teclado (lo usa {@link PinBackdrop}). */
    public static volatile boolean clear = true;
    /** Cuánto se oscurece el fondo detrás del teclado con el fondo nítido (0 a 0,9). */
    public static volatile float dim = 0.35f;

    /** Sube cuando cambian los ajustes del cristal: cada tecla recrea sus shaders. */
    static volatile int tuneVersion;
    /** Si el shader falla una vez, se queda el dibujo sencillo hasta reiniciar la interfaz. */
    private static volatile boolean shaderBroken;
    /** Vistas con cristal, para repintarlas cuando llega un fondo nuevo. Débil: no retiene las vistas. */
    private static final Set<View> DECORATED = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());

    /** Lo llama telon.Tune.reload tras leer los ajustes. */
    public static void retune() {
        tuneVersion++;
    }

    /** Llega una captura de fondo nueva (hilo principal): se repintan las teclas. */
    static void backdropChanged() {
        try {
            for (View v : new java.util.ArrayList<>(DECORATED)) v.invalidate();
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN de cristal (fondo)", t);
        }
    }

    /** Fondo original de cada tecla decorada (para devolverlo al apagar). El valor no retiene la vista. */
    private static final WeakHashMap<View, WeakReference<Drawable>> ORIGINAL = new WeakHashMap<>();
    /**
     * Nuestro listener de toques. Cada tecla lleva el suyo, con el que tenía antes dentro
     * ({@code prev}), para llamarlo después y devolverlo al apagar. Así no hace falta un mapa
     * aparte: si el listener anterior retuviera la tecla, un mapa con vistas como clave no la
     * soltaría nunca. Aquí todo cuelga de la propia tecla y se libera con ella. No captura la
     * vista: usa la que recibe.
     */
    private static final class Wrap implements View.OnTouchListener {
        final View.OnTouchListener prev;

        Wrap(View.OnTouchListener prev) {
            this.prev = prev;
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            try {
                if (enabled) {
                    Key k = keyGlass(v);
                    if (k != null) k.touch(v, e);
                }
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("teclado PIN de cristal (toque)", t);
            }
            // false = la tecla sigue haciendo lo suyo (escribir la cifra, vibrar...).
            return prev != null && prev.onTouch(v, e);
        }
    }
    /** Contenedores ya anotados en el registro (uno por clase). */
    private static final java.util.Set<String> NOTED = new java.util.HashSet<>();

    public static void install(ClassLoader cl) throws Throwable {
        // View.onAttachedToWindow se llama para TODAS las vistas de SystemUI al aparecer (también
        // las notificaciones): el filtro rápido sale sin hacer nada si está apagado o si no es un
        // ViewGroup de la pantalla de bloqueo.
        XposedBridge.hookMethod(View.class.getDeclaredMethod("onAttachedToWindow"), new XC_MethodHook() {
            @Override
            protected boolean skip(Object self) {
                return !(self instanceof ViewGroup) || !candidate(self.getClass().getName());
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                final ViewGroup g = (ViewGroup) p.thisObject;
                try {
                    if (!candidate(g.getClass().getName())) return;
                    decorate(g, true);
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("teclado PIN de cristal", t);
                }
            }
        });
        com.icehome.up.telon.Log.i("teclado PIN de cristal: hook instalado");
    }

    /** ¿Puede ser el teclado PIN (o una tecla) de la pantalla de bloqueo? Sin crear objetos. */
    private static boolean candidate(String n) {
        if (!n.startsWith("com.android.keyguard.") && !n.startsWith("com.android.systemui.keyguard.")
                && !n.startsWith("com.miui.keyguard.") && !n.contains("Keyguard")) return false;
        return n.contains("PIN") || n.contains("Pin") || n.contains("NumPad") || n.contains("Numeric");
    }

    private static void decorate(final ViewGroup g, boolean retry) {
        int n = walk(g, g);
        if (n > 0) {
            String name = g.getClass().getName();
            if (enabled && NOTED.add(name)) {
                com.icehome.up.telon.Log.i("teclado PIN de cristal: " + n + " teclas en " + name);
            }
            return;
        }
        // Las cifras pueden ponerse justo después de añadir la vista: se mira otra vez.
        if (retry) {
            g.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        decorate(g, false);
                    } catch (Throwable t) {
                        com.icehome.up.telon.Log.e("teclado PIN de cristal", t);
                    }
                }
            }, 120);
        } else if (enabled && !g.getClass().getName().contains("TextView")
                && NOTED.add(g.getClass().getName())) {
            com.icehome.up.telon.Log.i("teclado PIN de cristal: sin cifras en " + g.getClass().getName());
        }
    }

    /** Recorre el contenedor y pone (o quita) el cristal en cada tecla de cifra. Devuelve cuántas hay. */
    private static int walk(ViewGroup root, View v) {
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() == 1 && t.charAt(0) >= '0' && t.charAt(0) <= '9') {
                View key = keyOf(root, v);
                if (key != null) {
                    if (enabled) on(key);
                    else off(key);
                    return 1;
                }
            }
            return 0;
        }
        if (!(v instanceof ViewGroup)) return 0;
        ViewGroup g = (ViewGroup) v;
        int n = 0;
        for (int i = 0; i < g.getChildCount(); i++) n += walk(root, g.getChildAt(i));
        return n;
    }

    /**
     * El primer padre pulsable de la cifra (la propia cifra si es pulsable), sin salir del
     * contenedor. Si ninguno es pulsable (teclas que van con un detector de toques propio), el
     * padre directo de la cifra.
     */
    private static View keyOf(ViewGroup root, View digit) {
        for (View v = digit; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            if (v.isClickable()) return v;
            if (v == root) break;
        }
        Object p = digit.getParent();
        return p instanceof View && p != root ? (View) p : digit;
    }

    /** El cristal de la tecla (fondo directo o capa 0 de un LayerDrawable), o null. */
    private static Key keyGlass(View v) {
        Drawable bg = v.getBackground();
        if (bg instanceof Key) return (Key) bg;
        if (bg instanceof LayerDrawable && ((LayerDrawable) bg).getNumberOfLayers() > 0) {
            Drawable d = ((LayerDrawable) bg).getDrawable(0);
            if (d instanceof Key) return (Key) d;
        }
        return null;
    }

    /** Instala nuestro listener de toques conservando el que hubiera. Si no se puede leer, no toca nada. */
    private static void hookTouch(View key) {
        try {
            Object info = XposedHelpers.getObjectField(key, "mListenerInfo");
            Object cur = info == null ? null : XposedHelpers.getObjectField(info, "mOnTouchListener");
            if (cur instanceof Wrap) return;                                // ya lleva el nuestro
            key.setOnTouchListener(new Wrap((View.OnTouchListener) cur));
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN de cristal (listener)", t);
        }
    }

    private static void on(View key) {
        hookTouch(key);
        if (keyGlass(key) != null) return;                              // ya lleva cristal
        Drawable bg = key.getBackground();
        ORIGINAL.put(key, new WeakReference<>(bg));
        Key glass = new Key(key.getResources().getDisplayMetrics().density, key);
        DECORATED.add(key);
        LockClock.pinBackdrop(key);                                     // que la captura del fondo vaya llegando
        // El cristal debajo; el fondo del tema (si lo hay) encima, tal cual.
        key.setBackground(bg == null ? glass : new LayerDrawable(new Drawable[]{glass, bg}));
    }

    private static void off(View key) {
        try {
            Object info = XposedHelpers.getObjectField(key, "mListenerInfo");
            Object cur = info == null ? null : XposedHelpers.getObjectField(info, "mOnTouchListener");
            if (cur instanceof Wrap) key.setOnTouchListener(((Wrap) cur).prev);
        } catch (Throwable ignored) {
        }
        Key k = keyGlass(key);
        if (k != null) k.release(key);
        if (!ORIGINAL.containsKey(key)) return;
        WeakReference<Drawable> r = ORIGINAL.remove(key);
        key.setBackground(r == null ? null : r.get());
    }

    /**
     * El cristal de una tecla: círculo esmerilado (blanco muy suave sobre el fondo, que HyperOS ya
     * desenfoca detrás del teclado) con un canto de luz más fuerte arriba a la izquierda. Al
     * pulsar se enciende de golpe (con una luz bajo el dedo) y al soltar se apaga en 450 ms, como
     * en iOS. Mientras se sujeta, la tecla puede seguir al dedo con efecto goma.
     */
    static final class Key extends Drawable {
        private static final OvershootInterpolator BOUNCE = new OvershootInterpolator(1.6f);
        private static final DecelerateInterpolator DECEL = new DecelerateInterpolator();

        private final float dp;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix lightM = new Matrix();
        private float glow;
        private boolean pressed;
        private ValueAnimator anim;
        private float lastR = -1f;

        // Cristal de verdad: shaders del cuerpo y del canto, y lo que hace falta para colocarlos.
        private final WeakReference<View> host;       // la tecla (no la retiene): da su sitio en pantalla
        private final int[] loc = new int[2];         // reutilizado: nada de objetos nuevos por fotograma
        private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lensPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private RuntimeShader body, lensShader;
        private float glassR = -1f;
        private int glassTune = -1, placedVersion = -1;
        private long lastAsk;                         // última vez que se pidió el fondo desde el fallback

        // Estado del toque (lo mueve el listener)
        private boolean touching;             // hay un dedo encima (el listener manda, no el estado)
        private boolean holding;              // dedo encima o rebote de vuelta (la vista está desplazada)
        private float rawX0, rawY0, baseTx, baseTy;
        private float offX, offY;             // desplazamiento actual sobre la translación original
        private float stretch, angle;         // estiramiento (0 a 0.12) y su ángulo en grados
        private float expand;                 // 0 a 1: el cristal crece un 6 %
        private float lx, ly;                 // luz: punto del dedo en coordenadas de la vista
        private WeakReference<View> viewRef;

        Key(float dp, View host) {
            this.dp = dp;
            this.host = new WeakReference<>(host);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1f, dp));
            lightPaint.setShader(new RadialGradient(0f, 0f, 1f, 0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        }

        private float radius() {
            Rect b = getBounds();
            float sz = Math.max(0.4f, Math.min(1f, size));
            return Math.min(b.width(), b.height()) / 2f * sz;
        }

        // ---- Toques ----

        void touch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down(v, e);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (touching) move(v, e);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (touching) up(v);
                    break;
                default:
                    break;
            }
        }

        private void down(View v, MotionEvent e) {
            if (anim != null) anim.cancel();
            viewRef = new WeakReference<>(v);
            if (!holding) {                                             // si venía de un rebote, la base ya está guardada
                baseTx = v.getTranslationX();
                baseTy = v.getTranslationY();
            }
            holding = true;
            touching = true;
            rawX0 = e.getRawX();
            rawY0 = e.getRawY();
            offX = offY = 0f;
            stretch = 0f;
            lx = e.getX();
            ly = e.getY();
            glow = 1f;                                                  // se enciende al momento
            final float e0 = expand;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(120);
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    expand = e0 + (1f - e0) * va.getAnimatedFraction();
                    invalidateSelf();
                }
            });
            anim.start();
            invalidateSelf();
        }

        private void move(View v, MotionEvent e) {
            lx = e.getX();
            ly = e.getY();
            float fol = follow;
            if (fol > 0f) {
                float max = 0.22f * 2f * radius() * fol;
                if (max > 0f) {
                    // Goma: cuanto más lejos del punto inicial, menos se mueve de más.
                    float dx = e.getRawX() - rawX0, dy = e.getRawY() - rawY0;
                    offX = dx / (1f + Math.abs(dx) / max);
                    offY = dy / (1f + Math.abs(dy) / max);
                    float len = (float) Math.sqrt(offX * offX + offY * offY);
                    stretch = Math.min(1f, len / max) * 0.12f;
                    angle = (float) Math.toDegrees(Math.atan2(offY, offX));
                    v.setTranslationX(baseTx + offX);
                    v.setTranslationY(baseTy + offY);
                }
            }
            invalidateSelf();
        }

        private void up(View v) {
            touching = false;
            if (anim != null) anim.cancel();
            final float ox = offX, oy = offY, s0 = stretch, e0 = expand, g0 = glow;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(450);
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    float f = va.getAnimatedFraction();
                    float k = 1f - BOUNCE.getInterpolation(f);          // pasa de 0 y vuelve: el rebote
                    float d = 1f - DECEL.getInterpolation(f);
                    offX = ox * k;
                    offY = oy * k;
                    stretch = s0 * d;
                    expand = e0 * d;
                    glow = g0 * d;
                    View view = viewRef == null ? null : viewRef.get();
                    if (view != null && (ox != 0f || oy != 0f)) {
                        view.setTranslationX(baseTx + offX);
                        view.setTranslationY(baseTy + offY);
                    }
                    invalidateSelf();
                }
            });
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    if (!touching) settle();                            // fin o cancelado sin dedo nuevo
                }
            });
            anim.start();
        }

        /** Deja la vista exactamente en su translación original. */
        private void settle() {
            View view = viewRef == null ? null : viewRef.get();
            if (view != null && holding) {
                view.setTranslationX(baseTx);
                view.setTranslationY(baseTy);
            }
            offX = offY = 0f;
            stretch = 0f;
            expand = 0f;
            glow = 0f;
            holding = false;
            invalidateSelf();
        }

        /** Al apagar el módulo: corta todo y devuelve la tecla a su sitio. */
        void release(View v) {
            touching = false;
            if (anim != null) anim.cancel();
            viewRef = new WeakReference<>(v);
            settle();
        }

        // ---- Dibujo ----

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            int w = b.width(), h = b.height();
            if (w <= 0 || h <= 0) return;
            float r = radius();
            if (r <= 0f) return;
            float cx = b.exactCenterX(), cy = b.exactCenterY();
            float lt = Math.max(0f, Math.min(1.5f, light));
            float gl = glow * lt;
            if (r != lastR) {                                           // solo si cambia el tamaño
                lastR = r;
                // Canto de luz, en coordenadas locales (centro en 0,0). Los colores van al máximo y
                // la opacidad del Paint los baja: así al pulsar el canto puede subir de intensidad.
                rim.setShader(new LinearGradient(-r, -r, r, r,
                        new int[]{0xFFFFFFFF, 0x38FFFFFF, 0x38FFFFFF, 0xA2FFFFFF},
                        new float[]{0f, 0.4f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            }
            float s = stretch;
            float grow = 1f + 0.06f * expand;
            View hv = host.get();
            Bitmap wall = null;
            if (hv != null) {
                try {
                    wall = LockClock.pinBackdrop(hv);
                } catch (Throwable t) {
                    wall = null;
                }
            }
            boolean real = Build.VERSION.SDK_INT >= 33 && !shaderBroken && wall != null
                    && hv != null && c.isHardwareAccelerated();
            c.save();
            c.translate(cx, cy);
            c.scale(grow, grow);
            if (s > 0f) {
                c.rotate(angle);
                c.scale(1f + s, 1f - s / 2f);
                c.rotate(-angle);
            }
            boolean done = false;
            if (real) {
                try {
                    done = drawGlass(c, hv, wall, r, cx, cy, grow, gl);
                } catch (Throwable t) {
                    shaderBroken = true;
                    com.icehome.up.telon.Log.e("teclado PIN de cristal (shader)", t);
                }
            }
            if (!done) {
                if (hv != null) {
                    // Sin fondo todavía: se pide a LockClock (como mucho una vez por segundo por tecla).
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastAsk > 1000) {
                        lastAsk = now;
                        try {
                            LockClock.pinBackdrop(hv);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                // Dibujo sencillo. Reposo: 16 % de blanco. Pulsada: hasta 16 % + 40 %.
                float a = 0.16f + 0.40f * gl;
                fill.setColor(((int) (Math.min(1f, a) * 255f) << 24) | 0xFFFFFF);
                c.drawCircle(0f, 0f, r, fill);
                drawLight(c, r, cx, cy, grow, s, gl);
                rim.setAlpha((int) (Math.min(1f, 0.85f * (1f + gl)) * 255f));
                c.drawCircle(0f, 0f, r - rim.getStrokeWidth() / 2f, rim);
            }
            c.restore();
        }

        /**
         * Cristal con refracción. Devuelve false si no se pudo (se usa el dibujo sencillo).
         * Ya estamos dentro del save/translate/scale/rotate de draw (centro en 0,0).
         */
        private boolean drawGlass(Canvas c, View hv, Bitmap wall, float r, float cx, float cy,
                                  float grow, float gl) {
            float d = 2f * r;
            GlassLook.Params p = pinParams(r / dp);
            boolean fresh = body == null || r != glassR || glassTune != tuneVersion;
            if (fresh) {
                // Solo al cambiar el tamaño o los ajustes: crear un shader cuesta.
                body = GlassLook.body(p, d, d, r, dp);
                lensShader = GlassLook.lens(p, d, d, r, dp);
                bodyPaint.setShader(body);
                lensPaint.setShader(lensShader);
                glassR = r;
                glassTune = tuneVersion;
                placedVersion = -1;                     // los shaders nuevos aún no tienen fondo
            }
            int ver = LockClock.backdropVersion;
            float scale = LockClock.pinBackdropScale();
            // Se mira la pantalla en cada fotograma, no solo una vez: al arrastrar la tecla (efecto
            // goma) cambia lo que hay detrás, y getLocationOnScreen ya incluye su translación.
            hv.getLocationOnScreen(loc);
            float ox = (loc[0] + cx - r * grow) * scale;
            float oy = (loc[1] + cy - r * grow) * scale;
            float k = scale / grow;                     // al crecer la tecla, cada px cubre menos fondo
            if (placedVersion != ver) {
                GlassLook.place(body, wall, ox, oy, k, k);
                GlassLook.place(lensShader, wall, ox, oy, k, k);
                placedVersion = ver;
            } else {
                GlassLook.move(body, ox, oy, k, k);
                GlassLook.move(lensShader, ox, oy, k, k);
            }
            c.translate(-r, -r);                        // los shaders van de 0 a d: se lleva el origen a la esquina
            c.drawCircle(r, r, r, bodyPaint);
            GlassShader.drawRing(c, d, d, r, GlassLook.lensReach(p, d, d, dp), lensPaint);
            // Brillo al pulsar (en reposo nada: el cristal ya se ve solo).
            if (gl > 0.01f) {
                fill.setColor(((int) (Math.min(1f, 0.35f * gl) * 255f) << 24) | 0xFFFFFF);
                c.drawCircle(r, r, r, fill);
            }
            c.translate(r, r);                          // de vuelta al centro para la luz del dedo
            drawLight(c, r, cx, cy, grow, stretch, gl);
            return true;
        }

        /**
         * Ajustes de la lente de la tecla: una gota de cristal, no la franja del centro de control.
         * Parte de los del cristal y cambia lo que hace falta. {@code rDp} = radio en dp.
         */
        private GlassLook.Params pinParams(float rDp) {
            GlassLook.Params p = GlassLook.current();
            float k = Math.max(0f, refr);
            // Lente hasta el centro: GlassLook.body ya la limita a medio lado, que en un círculo es
            // justo el radio. Así TODO el círculo aumenta y deforma, no solo una franja del borde.
            p.refrH = rDp;
            // Cuánto se toma el fondo desde dentro en el canto: 0,6 del radio. Con más, el canto
            // enseña el fondo muy lejos y la gota parece un agujero; con menos, una lupa plana.
            p.refr = 0.6f * rDp * k;
            // Cúpula: con depth > 0 el shader apaga la lente hacia dentro (fade = 0 en el centro) y
            // abre la dirección desde el centro. Resultado: desplazamiento 0 justo en el centro,
            // sin agujero ni costura, y máximo en el canto, como una canica.
            p.depth = 1f;
            p.bevel = 0f;                       // bisel redondo: la curva reparte por todo el radio
            p.magnify = 0.10f * k;              // lupa leve de todo el interior
            p.chroma = 0.6f;                    // algo de arcoíris en el canto, sin pasarse
            p.white = 0.05f;                    // tinte blanco muy leve
            p.fresnel = 0.6f;                   // reflejo fino en el canto
            p.rim = 0.6f;                       // canto más fino que el del centro de control...
            p.rimGain = 1.4f;                   // ...y más brillante
            p.edge = 2f;                        // franja de canto estrecha: el centro queda limpio
            return p;
        }

        /** Luz radial bajo el dedo, recortada al círculo. Centro del lienzo en 0,0. */
        private void drawLight(Canvas c, float r, float cx, float cy, float grow, float s, float gl) {
            if (gl <= 0.01f) return;
            // Luz bajo el dedo: el degradado es de radio 1 y se escala y mueve.
            float px = lx - cx, py = ly - cy;                       // dedo respecto al centro
            // El lienzo está estirado: se lleva el punto del dedo al sistema local.
            double rad = Math.toRadians(angle);
            float cos = (float) Math.cos(rad), sin = (float) Math.sin(rad);
            float ux = (px / grow) * cos + (py / grow) * sin;       // rotar -ángulo
            float uy = -(px / grow) * sin + (py / grow) * cos;
            if (s > 0f) {
                ux /= 1f + s;
                uy /= 1f - s / 2f;
            }
            float lx2 = ux * cos - uy * sin, ly2 = ux * sin + uy * cos; // volver a girar +ángulo
            if (s <= 0f) {
                lx2 = px / grow;
                ly2 = py / grow;
            }
            float lr = 0.9f * r;
            lightM.setScale(lr, lr);
            lightM.postTranslate(lx2, ly2);
            lightPaint.getShader().setLocalMatrix(lightM);
            lightPaint.setAlpha((int) (Math.min(1f, 0.45f * gl) * 255f));
            c.drawCircle(0f, 0f, r, lightPaint);
        }
        @Override
        public boolean isStateful() {
            return true;
        }

        @Override
        protected boolean onStateChange(int[] state) {
            if (touching || holding) return false;                      // el listener ya maneja este toque
            boolean p = false;
            for (int s : state) if (s == android.R.attr.state_pressed) p = true;
            if (p == pressed) return false;
            pressed = p;
            if (anim != null) anim.cancel();
            if (p) {
                glow = 1f;                                              // se enciende al momento
                invalidateSelf();
            } else {
                anim = ValueAnimator.ofFloat(glow, 0f);
                anim.setDuration(450);
                anim.setInterpolator(DECEL);
                anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator va) {
                        glow = (Float) va.getAnimatedValue();
                        invalidateSelf();
                    }
                });
                anim.start();
            }
            return true;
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

    private PinGlass() {
    }
}
