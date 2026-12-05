package com.icehome.up.cc;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.TextView;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;

import java.lang.ref.WeakReference;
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
 * <p>Mira su interruptor en cada vez que aparece el teclado: se enciende y se apaga sin reiniciar
 * la interfaz. En pruebas: no se ha visto en un móvil.
 */
public final class PinGlass {

    /** Ajustes (los pone telon.Tune.reload). */
    public static volatile boolean enabled;
    /** Cuánto se ilumina la tecla al pulsarla (0 = nada, 1 = como iOS). */
    public static volatile float light = 1f;

    /** Fondo original de cada tecla decorada (para devolverlo al apagar). El valor no retiene la vista. */
    private static final WeakHashMap<View, WeakReference<Drawable>> ORIGINAL = new WeakHashMap<>();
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
        } else if (enabled && NOTED.add(g.getClass().getName())) {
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

    private static void on(View key) {
        Drawable bg = key.getBackground();
        if (bg instanceof Key || (bg instanceof LayerDrawable && ((LayerDrawable) bg).getNumberOfLayers() > 0
                && ((LayerDrawable) bg).getDrawable(0) instanceof Key)) {
            return;                                                     // ya lleva cristal
        }
        ORIGINAL.put(key, new WeakReference<>(bg));
        Key glass = new Key(key.getResources().getDisplayMetrics().density);
        // El cristal debajo; el fondo del tema (si lo hay) encima, tal cual.
        key.setBackground(bg == null ? glass : new LayerDrawable(new Drawable[]{glass, bg}));
    }

    private static void off(View key) {
        if (!ORIGINAL.containsKey(key)) return;
        WeakReference<Drawable> r = ORIGINAL.remove(key);
        key.setBackground(r == null ? null : r.get());
    }

    /**
     * El cristal de una tecla: círculo esmerilado (blanco muy suave sobre el fondo, que HyperOS ya
     * desenfoca detrás del teclado) con un canto de luz más fuerte arriba a la izquierda. Al
     * pulsar se enciende de golpe y al soltar se apaga en 450 ms, como en iOS.
     */
    static final class Key extends Drawable {
        private final float dp;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float glow;
        private boolean pressed;
        private ValueAnimator anim;
        private int lastW = -1, lastH = -1;

        Key(float dp) {
            this.dp = dp;
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1f, dp));
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            int w = b.width(), h = b.height();
            if (w <= 0 || h <= 0) return;
            float r = Math.min(w, h) / 2f - 2f * dp;
            if (r <= 0f) return;
            float cx = b.exactCenterX(), cy = b.exactCenterY();
            if (w != lastW || h != lastH) {
                lastW = w;
                lastH = h;
                rim.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r,
                        new int[]{0x8CFFFFFF, 0x1FFFFFFF, 0x1FFFFFFF, 0x59FFFFFF},
                        new float[]{0f, 0.4f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            }
            // Reposo: 12 % de blanco (cristal esmerilado). Pulsada: hasta 12 % + 38 %.
            float a = 0.12f + 0.38f * glow * Math.max(0f, Math.min(1.5f, light));
            fill.setColor(((int) (Math.min(1f, a) * 255f) << 24) | 0xFFFFFF);
            c.drawCircle(cx, cy, r, fill);
            c.drawCircle(cx, cy, r - rim.getStrokeWidth() / 2f, rim);
        }

        @Override
        public boolean isStateful() {
            return true;
        }

        @Override
        protected boolean onStateChange(int[] state) {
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
                anim.setInterpolator(new DecelerateInterpolator());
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
