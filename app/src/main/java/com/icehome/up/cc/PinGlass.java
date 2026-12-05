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
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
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
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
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
 * estado «pressed» de Android, así que el fondo nunca se enteraba de que las tocabas. Antes se
 * ponía un {@code OnTouchListener}, pero HyperOS (Folme) pone el suyo encima y el nuestro no
 * llegaba a llamarse. Ahora se engancha {@code onTouchEvent} de la clase de la tecla (el más
 * derivado de la jerarquía): ahí no hay listener que nos pise. El hook solo mira el evento, nunca
 * se queda con él, así que la tecla sigue escribiendo la cifra, vibrando, etc.
 *
 * <p><b>Centrado y refresco:</b> el bloque de teclas (el antecesor común de todas) puede
 * centrarse en la pantalla con una {@code translationY} propia, y mientras haya teclas a la vista
 * se vuelve a capturar el fondo varias veces por segundo (fondos animados).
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
 * MISMA captura que los botones del centro de control ({@code CcGlass}: misma foto, mismo
 * desenfoque y misma escala). Esa captura excluye la ventana del bouncer (y las capas de SystemUI),
 * así que es el fondo de pantalla real y no el teclado ya desenfocado. Solo si no se puede capturar
 * (Android &lt; 14, captura rota) o sale negra, se usa la captura privada de {@link LockClock}.
 * Mientras no haya captura (o si el shader falla) se dibuja el círculo blanco sencillo de antes.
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
    public static volatile float size = 0.9f;
    /** Tamaño de todo el bloque de teclas (1 = el de HyperOS), como en iOS. */
    public static volatile float scale = 1.15f;
    /** Cuánto afecta una tecla pulsada a sus vecinas (onda y arrastre; 0 = nada). */
    public static volatile float bloom = 1f;
    /** Cuánto sigue la tecla al dedo (0 = quieta). */
    public static volatile float follow = 1f;
    /** Cuánto dobla la gota el fondo (0 = plana, 1 = normal). */
    public static volatile float refr = 1f;
    /** Quitar el desenfoque de HyperOS detrás del teclado (lo usa {@link PinBackdrop}). */
    public static volatile boolean clear = true;
    /** Cuánto se oscurece el fondo detrás del teclado con el fondo nítido (0 a 0,9). */
    public static volatile float dim = 0.35f;
    /** Centrar el bloque de teclas en la pantalla. */
    public static volatile boolean center = true;
    /** Desplazamiento del teclado centrado, en dp (negativo = sube). */
    public static volatile float offset = 0f;
    /** Capturas del fondo por segundo mientras el teclado está a la vista (0 = una sola). */
    public static volatile float fps = 30f;

    /** Sube cuando cambian los ajustes del cristal: cada tecla recrea sus shaders. */
    static volatile int tuneVersion;
    /** Si el shader falla una vez, se queda el dibujo sencillo hasta reiniciar la interfaz. */
    private static volatile boolean shaderBroken;
    /** Vistas con cristal, para repintarlas cuando llega un fondo nuevo. Débil: no retiene las vistas. */
    private static final Set<View> DECORATED = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());

    /** Lo llama telon.Tune.reload tras leer los ajustes. */
    public static void retune() {
        tuneVersion++;
        // Los ajustes de centrado se aplican a los bloques que ya están en pantalla. Se hace en el
        // hilo principal (retune puede llamarse desde otro) y sin dejar que un fallo se escape.
        try {
            main().post(new Runnable() {
                @Override
                public void run() {
                    try {
                        for (View b : new ArrayList<>(BLOCKS)) applyCenter(b);
                    } catch (Throwable t) {
                        com.icehome.up.telon.Log.e("teclado PIN centrado (ajustes)", t);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static Handler mainHandler;

    private static Handler main() {
        if (mainHandler == null) mainHandler = new Handler(Looper.getMainLooper());
        return mainHandler;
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
     * Listener de toques de versiones anteriores: ya no se pone (HyperOS lo pisaba), pero se
     * conserva la clase para reconocerlo y quitarlo en {@link #off} si alguna vez quedó puesto.
     */
    private static final class Wrap implements View.OnTouchListener {
        final View.OnTouchListener prev;

        Wrap(View.OnTouchListener prev) {
            this.prev = prev;
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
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
        List<View> keys = new ArrayList<>();
        int n = walk(g, g, keys);
        if (n > 0) {
            String name = g.getClass().getName();
            if (enabled && NOTED.add(name)) {
                com.icehome.up.telon.Log.i("teclado PIN de cristal: " + n + " teclas en " + name);
            }
            try {
                View block = commonBlock(g, keys);
                if (block != null) centerBlock(block);
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("teclado PIN centrado", t);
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
    private static int walk(ViewGroup root, View v, List<View> keys) {
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() == 1 && t.charAt(0) >= '0' && t.charAt(0) <= '9') {
                View key = keyOf(root, v);
                if (key != null) {
                    if (enabled) on(key, root);
                    else off(key);
                    keys.add(key);
                    return 1;
                }
            }
            return 0;
        }
        if (!(v instanceof ViewGroup)) return 0;
        ViewGroup g = (ViewGroup) v;
        int n = 0;
        for (int i = 0; i < g.getChildCount(); i++) n += walk(root, g.getChildAt(i), keys);
        return n;
    }

    /**
     * La tecla de una cifra. Si en la cadena de padres (sin salir del contenedor) hay una vista
     * cuya clase lleva «NumPadKey» (MiuiNumPadKey en HyperOS 3), esa es la tecla: es la que
     * recibe los toques de verdad. Si no, el primer padre pulsable de la cifra (la propia cifra
     * si es pulsable), sin salir del contenedor. Si ninguno es pulsable (teclas que van con un detector de toques propio), el
     * padre directo de la cifra.
     */
    private static View keyOf(ViewGroup root, View digit) {
        for (View v = digit; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            if (v.getClass().getName().contains("NumPadKey")) return v;
            if (v == root) break;
        }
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

    /** Clases de tecla ya revisadas, y clases que declaran el onTouchEvent que ya enganchamos. */
    private static final Set<Class<?>> SEEN = new HashSet<>();
    private static final Set<Class<?>> HOOKED = new HashSet<>();

    /**
     * Engancha {@code onTouchEvent(MotionEvent)} de la clase de la tecla (una sola vez por clase).
     * Se busca el más derivado subiendo por la jerarquía; si la tecla no lo sobrescribe sale el de
     * {@code View}, que lo usan todas las vistas: entonces {@link XC_MethodHook#skip} descarta casi
     * todas las llamadas sin crear objetos (solo mira el fondo de la vista).
     *
     * <p>Nota: si HyperOS se quedara con el DOWN antes de {@code onTouchEvent} (en
     * {@code dispatchTouchEvent}) no llegaría aquí; no se ha podido comprobar en el móvil. Por eso
     * {@link Key#touch} no depende de «pressed» y usa solo {@code getRawX/Y} de los eventos.
     */
    private static void hookTouchEvent(View key) {
        Class<?> cls = key.getClass();
        if (!SEEN.add(cls)) return;
        try {
            Method m = null;
            for (Class<?> c = cls; c != null && m == null; c = c.getSuperclass()) {
                try {
                    m = c.getDeclaredMethod("onTouchEvent", MotionEvent.class);
                } catch (NoSuchMethodException ignored) {
                }
                if (c == View.class) break;
            }
            if (m == null || Modifier.isAbstract(m.getModifiers())) {
                com.icehome.up.telon.Log.i("teclado PIN de cristal: sin onTouchEvent en " + cls.getName());
                return;
            }
            if (!HOOKED.add(m.getDeclaringClass())) return;             // otra tecla ya lo enganchó
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected boolean skip(Object self) {
                    // Barato: dos comprobaciones y el fondo. Sale en casi todas las vistas.
                    return !enabled || !(self instanceof View) || keyGlass((View) self) == null;
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!enabled || !(p.thisObject instanceof View) || p.args == null
                                || p.args.length == 0 || !(p.args[0] instanceof MotionEvent)) return;
                        View v = (View) p.thisObject;
                        Key k = keyGlass(v);
                        if (k != null) k.touch(v, (MotionEvent) p.args[0]);   // solo mira: no toca el resultado
                    } catch (Throwable t) {
                        com.icehome.up.telon.Log.e("teclado PIN de cristal (toque)", t);
                    }
                }
            });
            com.icehome.up.telon.Log.i("teclado PIN de cristal: onTouchEvent enganchado en "
                    + m.getDeclaringClass().getName());
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN de cristal (onTouchEvent)", t);
        }
    }

    /**
     * Quita el recorte de los padres de la tecla hasta el contenedor del PIN (incluido): la tecla
     * desplazada por el dedo y el cristal que crece un 6 % se salen de su caja y, con el recorte
     * de serie, se verían cortados.
     */
    private static void unclip(View key, ViewGroup root) {
        try {
            Object p = key.getParent();
            while (p instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) p;
                g.setClipChildren(false);
                g.setClipToPadding(false);
                if (g == root) break;
                p = g.getParent();
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN de cristal (recorte)", t);
        }
    }

    private static void on(View key, ViewGroup root) {
        hookTouchEvent(key);
        unclip(key, root);
        if (keyGlass(key) != null) return;                              // ya lleva cristal
        Drawable bg = key.getBackground();
        ORIGINAL.put(key, new WeakReference<>(bg));
        Key glass = new Key(key.getResources().getDisplayMetrics().density, key);
        DECORATED.add(key);
        // Sin captura del centro de control (Android < 14), la de LockClock empieza a llegar ya.
        if (!CcGlass.canCapture()) LockClock.pinBackdrop(key);
        // El cristal debajo; el fondo del tema (si lo hay) encima, tal cual.
        key.setBackground(bg == null ? glass : new LayerDrawable(new Drawable[]{glass, bg}));
    }

    private static void off(View key) {
        try {
            // Por si una versión anterior dejó su listener puesto.
            Object info = XposedHelpers.getObjectField(key, "mListenerInfo");
            Object cur = info == null ? null : XposedHelpers.getObjectField(info, "mOnTouchListener");
            if (cur instanceof Wrap) key.setOnTouchListener(((Wrap) cur).prev);
        } catch (Throwable ignored) {
        }
        DECORATED.remove(key);
        Key k = keyGlass(key);
        if (k != null) k.release(key);
        if (!ORIGINAL.containsKey(key)) return;
        WeakReference<Drawable> r = ORIGINAL.remove(key);
        key.setBackground(r == null ? null : r.get());
    }

    // ---------------------------------------------------------------- centrado

    /** Bloques centrados. Débil: no retiene la vista. */
    private static final Set<View> BLOCKS = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    /** Bloques que ya llevan nuestro OnLayoutChangeListener. */
    private static final Set<View> LISTENED = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    /** La translationY que pusimos a cada bloque (Float: el valor no retiene la vista). */
    private static final WeakHashMap<View, Float> CENTERED = new WeakHashMap<>();
    /** La escala que pusimos a cada bloque (Float: el valor no retiene la vista). */
    private static final WeakHashMap<View, Float> SCALED = new WeakHashMap<>();
    private static final int[] LOC = new int[2];                       // solo hilo principal
    private static boolean centerNoted;

    /**
     * Sin estado y sin capturar la vista (usa la que recibe): así el listener no retiene nada y
     * un solo objeto vale para todos los bloques.
     */
    private static final View.OnLayoutChangeListener RELAYOUT = new View.OnLayoutChangeListener() {
        @Override
        public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            applyCenter(v);
        }
    };

    /**
     * El bloque de teclas: el antecesor común más bajo de todas las teclas decoradas, sin salir del
     * contenedor. Se mueve él (no las teclas ni las filas) para no pisar lo que HyperOS anima en
     * cada tecla, y porque así todas se desplazan juntas. Null si no hay un ViewGroup que sirva.
     */
    private static View commonBlock(ViewGroup root, List<View> keys) {
        if (keys.isEmpty()) return null;
        List<View> chain = new ArrayList<>();
        for (View v = keys.get(0); v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            chain.add(v);
            if (v == root) break;
        }
        for (int i = 1; i < keys.size(); i++) {
            List<View> up = new ArrayList<>();
            for (View v = keys.get(i); v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
                up.add(v);
                if (v == root) break;
            }
            chain.retainAll(up);
        }
        for (View v : chain) {
            if (v instanceof ViewGroup && !keys.contains(v)) return v;
        }
        return null;
    }

    private static void centerBlock(final View block) {
        BLOCKS.add(block);
        if (LISTENED.add(block)) block.addOnLayoutChangeListener(RELAYOUT);
        applyCenter(block);
        // HyperOS anima la aparición del teclado: se mira otra vez tras el primer reparto y cuando
        // la animación ya ha acabado.
        Runnable again = new Runnable() {
            @Override
            public void run() {
                applyCenter(block);
            }
        };
        block.post(again);
        block.postDelayed(again, 450);
    }

    /**
     * Agranda el bloque de teclas entero (círculos, cifras y separación, como en iOS) con
     * scaleX/Y sobre su centro. Como la translationY, solo se deshace lo que pusimos nosotros.
     * Nunca lanza.
     */
    private static void applyScale(View v) {
        try {
            Float ours = SCALED.get(v);
            float s = Math.max(1f, Math.min(2f, scale));
            if (!enabled || s <= 1.001f) {
                if (ours != null && Math.abs(v.getScaleX() - ours) < 0.001f) {
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    if (Build.VERSION.SDK_INT >= 28) v.resetPivot();    // el pivote vuelve a ser el automático
                }
                SCALED.remove(v);
                return;
            }
            if (!v.isAttachedToWindow() || v.getWidth() <= 0 || v.getHeight() <= 0) return;
            // Pivote explícito en el centro (se repite en cada reparto por si cambia el tamaño).
            v.setPivotX(v.getWidth() / 2f);
            v.setPivotY(v.getHeight() / 2f);
            if (Math.abs(v.getScaleX() - s) > 0.001f || Math.abs(v.getScaleY() - s) > 0.001f) {
                v.setScaleX(s);
                v.setScaleY(s);
            }
            SCALED.put(v, s);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN escala", t);
        }
    }

    /** Escala acumulada de la vista y sus padres, escrita en {@code out} (sin crear objetos). */
    private static void chainScale(View v, float[] out) {
        float sx = 1f, sy = 1f;
        for (View c = v; c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) {
            sx *= c.getScaleX();
            sy *= c.getScaleY();
        }
        out[0] = sx;
        out[1] = sy;
    }

    // ---------------------------------------------------------------- vecinas (bloom)

    /**
     * El bloque al que pertenece una tecla: su antecesor más cercano que sea un bloque de los
     * centrados; si no hay, su padre directo (entonces solo cuentan las que comparten padre).
     */
    private static View blockOf(View v) {
        for (Object p = v.getParent(); p instanceof View; p = ((View) p).getParent()) {
            if (BLOCKS.contains(p)) return (View) p;
        }
        Object p = v.getParent();
        return p instanceof View ? (View) p : null;
    }

    /**
     * Centro de la vista en píxeles del bloque, sumando las posiciones de reparto (left/top) de
     * ella y sus padres hasta el bloque. Sin translaciones ni escalas: así la distancia entre
     * teclas es la del diseño, no la que tengan en ese instante. False si no cuelga del bloque.
     */
    private static boolean centerIn(View v, View block, float[] out) {
        float x = 0f, y = 0f;
        View c = v;
        while (c != block) {
            x += c.getLeft();
            y += c.getTop();
            Object p = c.getParent();
            if (!(p instanceof View)) return false;
            c = (View) p;
        }
        out[0] = x + v.getWidth() / 2f;
        out[1] = y + v.getHeight() / 2f;
        return true;
    }

    /** Una vecina de la tecla pulsada, con lo que se calcula una sola vez por toque. */
    private static final class Nb {
        final WeakReference<View> ref;
        final float dragW;                                              // peso del arrastre sobre ella

        Nb(View v, float dragW) {
            this.ref = new WeakReference<>(v);
            this.dragW = dragW;
        }
    }

    /** Onda retrasada de una vecina. Solo guarda una referencia débil a la vista. */
    private static final class WaveRun implements Runnable {
        final WeakReference<View> ref;
        final float amp, vx, vy;

        WaveRun(View v, float amp, float vx, float vy) {
            this.ref = new WeakReference<>(v);
            this.amp = amp;
            this.vx = vx;
            this.vy = vy;
        }

        @Override
        public void run() {
            try {
                View v = ref.get();
                Key k = v == null ? null : keyGlass(v);
                if (k != null) k.startWave(v, amp, vx, vy);
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("teclado PIN (onda)", t);
            }
        }
    }

    /**
     * Pone (o quita) la translationY del bloque para que su centro quede en el centro de la
     * pantalla más el desplazamiento. La posición se calcula SIN la translationY actual
     * (getLocationOnScreen ya la incluye), si no el cálculo se realimentaría. Nunca lanza.
     */
    private static void applyCenter(View v) {
        // Primero la escala: el centrado se calcula ya con ella puesta.
        applyScale(v);
        try {
            Float ours = CENTERED.get(v);
            float cur = v.getTranslationY();
            if (!enabled || !center) {
                // Solo se deshace lo que pusimos nosotros (y que nadie ha cambiado después).
                if (ours != null && Math.abs(cur - ours) < 0.5f) v.setTranslationY(0f);
                CENTERED.remove(v);
                return;
            }
            if (!v.isAttachedToWindow() || v.getHeight() <= 0) return;
            v.getLocationOnScreen(LOC);
            float dp = v.getResources().getDisplayMetrics().density;
            float screenH = v.getResources().getDisplayMetrics().heightPixels;
            // getLocationOnScreen devuelve la esquina YA transformada. Con la escala sobre su pivote,
            // la esquina de arriba se ha movido pivotY * (1 - escala): se deshace para tener el
            // «top» sin transformar (con el pivote en el centro, la escala no mueve el centro).
            float top = LOC[1] - cur - v.getPivotY() * (1f - v.getScaleY());
            float want = (screenH / 2f + offset * dp) - (top + v.getHeight() / 2f);
            if (Math.abs(want - cur) < 0.5f) {
                CENTERED.put(v, cur);
                return;
            }
            v.setTranslationY(want);
            CENTERED.put(v, want);
            if (!centerNoted) {
                centerNoted = true;
                com.icehome.up.telon.Log.i("teclado PIN centrado: " + v.getClass().getName()
                        + " desplazado " + Math.round(want) + " px");
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN centrado", t);
        }
    }

    // ---------------------------------------------------------------- refresco del fondo

    /** Desde cuándo se quiere el fondo: una captura anterior puede ser de otra pantalla. */
    static volatile long wantSince;
    private static boolean looping, shotDone;                           // solo hilo principal
    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            tick();
        }
    };

    /**
     * Lo llama cada tecla al dibujarse (hilo principal): si no hay bucle de captura en marcha, lo
     * arranca. Así el bucle solo existe mientras hay teclas dibujándose y nunca se queda corriendo
     * con la pantalla bloqueada sin teclado.
     */
    static void wake() {
        if (looping) return;
        looping = true;
        shotDone = false;
        wantSince = SystemClock.uptimeMillis();
        main().post(TICK);
    }

    /** Una vuelta del bucle: pide captura si hace falta y se vuelve a programar, o se para. */
    private static void tick() {
        try {
            View host = null;
            for (View v : DECORATED) {
                if (v.isAttachedToWindow() && v.isShown()) {
                    host = v;
                    break;
                }
            }
            PowerManager pm = host == null ? null : host.getContext().getSystemService(PowerManager.class);
            if (!enabled || host == null || (pm != null && !pm.isInteractive())) {
                looping = false;                                        // el próximo dibujo lo reactiva
                return;
            }
            long delay = 500;
            if (CcGlass.canCapture()) {
                float f = Math.max(0f, Math.min(60f, fps));
                if (f > 0f) {
                    // Se reutiliza la captura del centro de control (en su hilo), con nuestro límite
                    // de fotogramas como tiempo mínimo entre capturas.
                    CcGlass.captureFor(host, (long) (1000f / f));
                    delay = Math.max(16L, (long) (1000f / f));
                } else if (!shotDone) {
                    // Una sola captura: se repite cada poco solo hasta que llegue una buena.
                    CcGlass.captureFor(host, 300);
                    shotDone = CcGlass.pinBackdrop(host, wantSince) != null || CcGlass.pinDark(host, wantSince);
                    delay = 300;
                }
            }
            main().postDelayed(TICK, delay);
        } catch (Throwable t) {
            looping = false;
            com.icehome.up.telon.Log.e("teclado PIN de cristal (refresco)", t);
        }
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
        private static final OvershootInterpolator OVER2 = new OvershootInterpolator(2f);
        /** La onda dura 520 ms: sube en 120 (fracción RISE) y baja en 400 con rebote. */
        private static final float RISE = 120f / 520f;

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
        private int glassTune = -1;
        private Bitmap placedWall;                    // el fondo que ya llevan los shaders (por identidad)
        private float placedScale;
        private long lastEvTime = -1;
        private int lastEvAction = -1;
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

        // Efecto en las vecinas. La translación de la vista es SIEMPRE
        // base + goma propia (offX/Y) + empujón de las vecinas (onda + arrastre), y solo se pone
        // desde applyTranslation: así los tres no se pisan.
        private boolean based;                // baseTx/baseTy guardadas (solo se leen cuando está en reposo)
        private float waveW, waveVx, waveVy;  // onda: valor (sube a 1 y vuelve, con rebote) y empujón máximo en px
        private float waveExp, waveGl;        // lo que la onda hincha y ilumina el cristal (a * 0,5 y a * 0,35)
        private ValueAnimator waveAnim, dragAnim;
        private Runnable pending;             // onda programada que aún no ha empezado
        private float dragX, dragY;           // empujón por el arrastre de otra tecla
        private ArrayList<Nb> nbs;            // vecinas de la tecla mientras se sujeta
        private float pSx = 1f, pSy = 1f;     // escala acumulada de los padres (px de pantalla por px local)
        private final float[] acc = new float[2];
        private final float[] tmp = new float[2];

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
            // Si la clase de la tecla llama a super.onTouchEvent y ambos están enganchados, el
            // mismo evento llegaría dos veces: se ignora el repetido.
            if (e.getEventTime() == lastEvTime && e.getActionMasked() == lastEvAction) return;
            lastEvTime = e.getEventTime();
            lastEvAction = e.getActionMasked();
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
            ensureBase(v);                                              // si venía de un rebote u onda, la base ya está guardada
            // Los padres pueden estar escalados (teclado agrandado): el dedo se mide en px de
            // pantalla y la translación en px del padre, así que se divide por esa escala.
            if (v.getParent() instanceof View) {
                chainScale((View) v.getParent(), acc);
                pSx = acc[0] > 0.01f ? acc[0] : 1f;
                pSy = acc[1] > 0.01f ? acc[1] : 1f;
            } else {
                pSx = pSy = 1f;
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
            try {
                bloomDown(v);
            } catch (Throwable t) {
                nbs = null;
                com.icehome.up.telon.Log.e("teclado PIN (onda al pulsar)", t);
            }
        }

        private void move(View v, MotionEvent e) {
            lx = e.getX();
            ly = e.getY();
            float fol = follow;
            if (fol > 0f) {
                float max = 0.22f * 2f * radius() * fol;
                if (max > 0f) {
                    // Goma: cuanto más lejos del punto inicial, menos se mueve de más.
                    float dx = (e.getRawX() - rawX0) / pSx, dy = (e.getRawY() - rawY0) / pSy;
                    offX = dx / (1f + Math.abs(dx) / max);
                    offY = dy / (1f + Math.abs(dy) / max);
                    float len = (float) Math.sqrt(offX * offX + offY * offY);
                    stretch = Math.min(1f, len / max) * 0.12f;
                    angle = (float) Math.toDegrees(Math.atan2(offY, offX));
                    applyTranslation(v);
                    dragNeighbours();
                }
            }
            invalidateSelf();
        }

        private void up(View v) {
            touching = false;
            releaseNeighbours();                                        // las vecinas vuelven con el mismo rebote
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
                    if (view != null && (ox != 0f || oy != 0f)) applyTranslation(view);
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
            offX = offY = 0f;
            stretch = 0f;
            expand = 0f;
            glow = 0f;
            holding = false;
            idle(view);
            invalidateSelf();
        }

        // ---- Translación: base + goma propia + empujón de las vecinas ----

        /** Guarda la translación original UNA vez, mientras la tecla no esté movida por nosotros. */
        private void ensureBase(View v) {
            if (based) return;
            baseTx = v.getTranslationX();
            baseTy = v.getTranslationY();
            based = true;
        }

        /** El único sitio que pone la translación: así goma, onda y arrastre no se pisan. */
        private void applyTranslation(View v) {
            if (v == null || !based) return;
            v.setTranslationX(baseTx + offX + waveW * waveVx + dragX);
            v.setTranslationY(baseTy + offY + waveW * waveVy + dragY);
        }

        /** Si no queda nada en marcha, devuelve la vista a su base y olvida la base; si no, reaplica. */
        private void idle(View v) {
            if (v == null) return;
            boolean busy = holding || touching || waveAnim != null || dragAnim != null || pending != null
                    || waveW != 0f || dragX != 0f || dragY != 0f;
            if (busy) {
                applyTranslation(v);
            } else if (based) {
                v.setTranslationX(baseTx);
                v.setTranslationY(baseTy);
                based = false;
            }
        }

        // ---- Efecto en las vecinas ----

        /** Al pulsar esta tecla: lista de vecinas y onda hacia cada una. Hilo principal. */
        private void bloomDown(View v) {
            nbs = null;
            float bl = Math.max(0f, Math.min(2f, bloom));
            if (bl <= 0f || !enabled) return;
            View block = blockOf(v);
            float dia = 2f * radius();                                  // diámetro D del círculo
            if (block == null || dia <= 0f || !centerIn(v, block, tmp)) return;
            float tx = tmp[0], ty = tmp[1];
            ArrayList<Nb> list = new ArrayList<>();
            for (View o : DECORATED) {
                if (o == v || !o.isShown() || blockOf(o) != block) continue;
                Key ko = keyGlass(o);
                if (ko == null || !centerIn(o, block, tmp)) continue;
                float dx = tmp[0] - tx, dy = tmp[1] - ty;
                float d = (float) Math.sqrt(dx * dx + dy * dy);
                if (d < 1f) continue;
                // Amplitud: cae con la distancia (1,6 diámetros de alcance). Retraso: la onda tarda
                // 35 ms por diámetro en llegar, así se ve que sale de la tecla pulsada.
                float a = bl * (float) Math.exp(-d / (1.6f * dia));
                float push = a * 0.10f * dia;
                ko.schedule(o, a, dx / d * push, dy / d * push, (long) (d / dia * 35f));
                list.add(new Nb(o, bl * 0.35f * (float) Math.exp(-d / (1.2f * dia))));
            }
            nbs = list;
        }

        /** Mientras se arrastra: cada vecina se deja llevar un poco por la goma de esta tecla. */
        private void dragNeighbours() {
            ArrayList<Nb> l = nbs;
            if (l == null) return;
            for (int i = 0, n = l.size(); i < n; i++) {
                Nb nb = l.get(i);
                View o = nb.ref.get();
                Key ko = o == null ? null : keyGlass(o);
                if (ko != null) ko.setDrag(o, offX * nb.dragW, offY * nb.dragW);
            }
        }

        private void releaseNeighbours() {
            ArrayList<Nb> l = nbs;
            nbs = null;
            if (l == null) return;
            for (int i = 0, n = l.size(); i < n; i++) {
                View o = l.get(i).ref.get();
                Key ko = o == null ? null : keyGlass(o);
                if (ko != null) ko.releaseDrag();
            }
        }

        private void setDrag(View v, float x, float y) {
            if (dragAnim != null) {
                ValueAnimator a = dragAnim;
                dragAnim = null;                                        // así su fin no cuenta
                a.cancel();
            }
            ensureBase(v);
            dragX = x;
            dragY = y;
            applyTranslation(v);
        }

        /** Las vecinas vuelven a empujón 0 con el mismo rebote que la tecla (450 ms). */
        private void releaseDrag() {
            if (dragAnim != null) {
                ValueAnimator a = dragAnim;
                dragAnim = null;
                a.cancel();
            }
            if (dragX == 0f && dragY == 0f) return;
            final float x0 = dragX, y0 = dragY;
            final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
            dragAnim = va;
            va.setDuration(450);
            va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    float k = 1f - BOUNCE.getInterpolation(a.getAnimatedFraction());
                    dragX = x0 * k;
                    dragY = y0 * k;
                    applyTranslation(host.get());
                }
            });
            va.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    if (dragAnim != va) return;                         // cancelada por otra
                    dragAnim = null;
                    dragX = dragY = 0f;
                    idle(host.get());
                }
            });
            va.start();
        }

        /** Programa la onda de esta tecla; si había otra pendiente, se descarta. */
        void schedule(View v, float amp, float vx, float vy, long delay) {
            if (pending != null) v.removeCallbacks(pending);
            WaveRun r = new WaveRun(v, amp, vx, vy);
            pending = r;
            v.postDelayed(r, Math.max(0L, delay));
        }

        /**
         * La onda: un valor w que sube de golpe a 1 (120 ms, DecelerateInterpolator) y baja a 0
         * en 400 ms con OvershootInterpolator(2): pasa de 0 hacia el otro lado y vuelve, que es el
         * rebote de un muelle. Si ya había una onda, empieza desde su valor actual (proyectado en
         * la nueva dirección) para que no haya saltos.
         */
        void startWave(View v, float amp, float vx, float vy) {
            pending = null;
            float len2 = vx * vx + vy * vy;
            float w0 = len2 > 0f ? (waveW * waveVx * vx + waveW * waveVy * vy) / len2 : 0f;
            w0 = Math.max(-1f, Math.min(1f, w0));
            if (waveAnim != null) {
                ValueAnimator a = waveAnim;
                waveAnim = null;
                a.cancel();
            }
            ensureBase(v);
            waveVx = vx;
            waveVy = vy;
            waveExp = amp * 0.5f;
            waveGl = amp * 0.35f;
            waveW = w0;
            final float start = w0;
            final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
            waveAnim = va;
            va.setDuration(520);
            va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    float f = a.getAnimatedFraction();
                    waveW = f < RISE
                            ? start + (1f - start) * DECEL.getInterpolation(f / RISE)
                            : 1f - OVER2.getInterpolation((f - RISE) / (1f - RISE));
                    applyTranslation(host.get());
                    invalidateSelf();
                }
            });
            va.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    if (waveAnim != va) return;                         // cancelada por otra onda
                    waveAnim = null;
                    waveW = 0f;
                    invalidateSelf();
                    idle(host.get());
                }
            });
            va.start();
            invalidateSelf();
        }

        /** Al apagar el módulo: corta todo y devuelve la tecla a su sitio. */
        void release(View v) {
            touching = false;
            if (anim != null) anim.cancel();
            viewRef = new WeakReference<>(v);
            // Fuera onda y arrastre: todo a cero para que settle() devuelva la vista a su base.
            if (pending != null) v.removeCallbacks(pending);
            pending = null;
            if (waveAnim != null) {
                ValueAnimator a = waveAnim;
                waveAnim = null;
                a.cancel();
            }
            if (dragAnim != null) {
                ValueAnimator a = dragAnim;
                dragAnim = null;
                a.cancel();
            }
            waveW = 0f;
            dragX = dragY = 0f;
            releaseNeighbours();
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
            float ww = Math.max(0f, waveW);                             // la onda solo hincha e ilumina al subir
            float glT = glow * lt;                                      // brillo del toque propio (con luz bajo el dedo)
            float gl = Math.max(glow, waveGl * ww) * lt;                // brillo total: el toque o la onda
            if (r != lastR) {                                           // solo si cambia el tamaño
                lastR = r;
                // Canto de luz, en coordenadas locales (centro en 0,0). Los colores van al máximo y
                // la opacidad del Paint los baja: así al pulsar el canto puede subir de intensidad.
                rim.setShader(new LinearGradient(-r, -r, r, r,
                        new int[]{0xFFFFFFFF, 0x38FFFFFF, 0x38FFFFFF, 0xA2FFFFFF},
                        new float[]{0f, 0.4f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            }
            float s = stretch;
            float grow = 1f + 0.06f * (expand + waveExp * ww);
            View hv = host.get();
            Bitmap wall = null;
            float wallScale = 1f;
            if (hv != null) {
                try {
                    if (CcGlass.canCapture()) {
                        wake();                                         // bucle de captura mientras se dibuje
                        // La captura del centro de control: misma foto, desenfoque y escala.
                        wall = CcGlass.pinBackdrop(hv, wantSince);
                        if (wall != null) {
                            wallScale = CcGlass.backdropScaleNow();
                        } else if (CcGlass.pinDark(hv, wantSince)) {
                            // Salió negra (fondo dibujado dentro de SystemUI): la de LockClock lo trae aparte.
                            wall = LockClock.pinBackdrop(hv);
                            wallScale = LockClock.pinBackdropScale();
                        }
                    } else {
                        wall = LockClock.pinBackdrop(hv);               // reserva: Android < 14 o captura rota
                        wallScale = LockClock.pinBackdropScale();
                    }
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
                    done = drawGlass(c, hv, wall, wallScale, r, cx, cy, grow, gl, glT);
                } catch (Throwable t) {
                    shaderBroken = true;
                    com.icehome.up.telon.Log.e("teclado PIN de cristal (shader)", t);
                }
            }
            if (!done) {
                if (hv != null && !CcGlass.canCapture()) {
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
                drawLight(c, r, cx, cy, grow, s, glT);
                rim.setAlpha((int) (Math.min(1f, 0.85f * (1f + gl)) * 255f));
                c.drawCircle(0f, 0f, r - rim.getStrokeWidth() / 2f, rim);
            }
            c.restore();
        }

        /**
         * Cristal con refracción. Devuelve false si no se pudo (se usa el dibujo sencillo).
         * Ya estamos dentro del save/translate/scale/rotate de draw (centro en 0,0).
         */
        private boolean drawGlass(Canvas c, View hv, Bitmap wall, float wallScale, float r, float cx, float cy,
                                  float grow, float gl, float glT) {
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
                placedWall = null;                      // los shaders nuevos aún no tienen fondo
            }
            float bs = wallScale;                       // px de la captura por px de pantalla
            // Se mira la pantalla en cada fotograma, no solo una vez: al arrastrar la tecla (efecto
            // goma) cambia lo que hay detrás, y getLocationOnScreen ya incluye su translación.
            hv.getLocationOnScreen(loc);
            // Con el teclado agrandado, un px local son «escala» px de pantalla. getLocationOnScreen
            // ya cuenta las escalas de los padres para la esquina de la vista, pero el desplazamiento
            // desde esa esquina hasta el círculo y el tamaño del círculo van en px locales: se
            // multiplican por la escala acumulada (la de la vista y todos sus padres).
            chainScale(hv, acc);
            float ox = (loc[0] + (cx - r * grow) * acc[0]) * bs;
            float oy = (loc[1] + (cy - r * grow) * acc[1]) * bs;
            float kx = bs * acc[0] / grow;              // al crecer la tecla, cada px cubre menos fondo
            float ky = bs * acc[1] / grow;
            if (placedWall != wall || placedScale != bs) {
                GlassLook.place(body, wall, ox, oy, kx, ky);
                GlassLook.place(lensShader, wall, ox, oy, kx, ky);
                placedWall = wall;
                placedScale = bs;
            } else {
                GlassLook.move(body, ox, oy, kx, ky);
                GlassLook.move(lensShader, ox, oy, kx, ky);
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
            drawLight(c, r, cx, cy, grow, stretch, glT);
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
