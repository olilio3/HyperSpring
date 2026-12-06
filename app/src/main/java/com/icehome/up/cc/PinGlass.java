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
import android.view.ViewTreeObserver;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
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
    /**
     * Con {@link #ios}: tamaño de los círculos (1 = 20 % del ancho de pantalla, como iOS). Sin él:
     * tamaño de todo el bloque de teclas (1 = el de HyperOS).
     */
    public static volatile float scale = 1f;
    /** Colocar las teclas en la rejilla de iOS (círculos grandes, 3 columnas, el 0 centrado). */
    public static volatile boolean ios = true;
    /** Cuánta luz del dedo llega a las teclas vecinas (0 = nada). */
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

    /** Las teclas entran con escala y rebote al aparecer el teclado (ajuste {@code telon_pin_appear}). */
    public static volatile boolean appear = true;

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
        try {
            hookAppear(cl);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN: no se pudo enganchar su animación de entrada", t);
        }
    }

    /** True si se enganchó la animación de entrada de HyperOS: entonces la nuestra se lanza desde ahí. */
    private static volatile boolean appearHooked;

    /**
     * La animación de entrada de HyperOS ({@code MiuiKeyguardPINView.startAppearAnimation}) mueve
     * y escala las teclas a su manera; con la nuestra encima se peleaban (las cifras se hacían
     * enormes y luego saltaban a su sitio). Con «Teclas que aparecen con rebote» encendido se
     * sustituye entera por la nuestra; apagado, se deja la de HyperOS como siempre.
     * Idea tomada de cómo lo hace el módulo HyperiOS (sin copiar su código).
     */
    private static void hookAppear(ClassLoader cl) {
        Class<?> pin = XposedHelpers.findClassIfExists("com.android.keyguard.widget.MiuiKeyguardPINView", cl);
        if (pin == null) {
            com.icehome.up.telon.Log.i("teclado PIN: sin MiuiKeyguardPINView, entrada por detección");
            return;
        }
        // El método puede estar declarado en la propia clase o en una madre: se engancha el más
        // cercano, y dentro del hook se comprueba que la vista es de verdad el teclado PIN.
        Method m = null;
        for (Class<?> c = pin; c != null && m == null && c != View.class; c = c.getSuperclass()) {
            for (Method d : XposedHelpers.declaredMethods(c)) {
                if (d.getName().equals("startAppearAnimation") && d.getParameterCount() == 0
                        && !Modifier.isAbstract(d.getModifiers())) {
                    m = d;
                    break;
                }
            }
        }
        if (m == null) {
            com.icehome.up.telon.Log.i("teclado PIN: sin startAppearAnimation, entrada por detección");
            return;
        }
        final Class<?> pinCls = pin;
        XposedBridge.hookMethod(m, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!enabled || !appear || !pinCls.isInstance(p.thisObject)) return;
                    View v = (View) p.thisObject;
                    if (!hasKeys(v)) return;                            // sin teclas decoradas: la de HyperOS
                    p.setResult(null);                                  // no se ejecuta la de HyperOS
                    ownAppear(v);
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("teclado PIN (entrada)", t);
                }
            }
        });
        appearHooked = true;
        com.icehome.up.telon.Log.i("teclado PIN: entrada propia en " + m.getDeclaringClass().getSimpleName() + ".startAppearAnimation");
    }

    /** ¿Hay teclas decoradas dentro de {@code v}? */
    private static boolean hasKeys(View v) {
        for (View o : DECORATED) if (inside(o, v)) return true;
        return false;
    }

    private static boolean inside(View o, View anc) {
        for (Object q = o; q instanceof View; q = ((View) q).getParent()) if (q == anc) return true;
        return false;
    }

    /**
     * Lo que hace la animación de HyperOS que sí hace falta (la vista entera visible y en su
     * sitio, la fila de los puntos de la contraseña entrando) y luego nuestra entrada con rebote.
     */
    private static void ownAppear(final View pinView) {
        pinView.setAlpha(1f);
        pinView.setTranslationY(0f);
        // Que la animación de HyperOS, si se lee en otro sitio, no desplace nada: todos los
        // puntos de partida de las teclas a (0,0).
        try {
            java.lang.reflect.Field f = pinView.getClass().getField("keysAnimStartState");
            if (f.getType() == android.util.Pair[][].class) {
                Integer z = 0;
                android.util.Pair[][] st = new android.util.Pair[4][3];
                for (android.util.Pair[] row : st) for (int i = 0; i < row.length; i++) row[i] = new android.util.Pair<>(z, z);
                f.setAccessible(true);
                f.set(pinView, st);
            }
        } catch (Throwable ignored) {
            // Otra versión de HyperOS: no pasa nada, la suya no se ejecuta igualmente.
        }
        // La fila de arriba (título y puntos) entra con un fundido corto.
        try {
            int id = pinView.getResources().getIdentifier("row0", "id", "com.android.systemui");
            View row0 = id != 0 ? pinView.findViewById(id) : null;
            if (row0 != null) {
                row0.animate().cancel();
                row0.setAlpha(0f);
                row0.setTranslationY(12f * pinView.getResources().getDisplayMetrics().density);
                row0.animate().alpha(1f).translationY(0f).setDuration(300)
                        .setInterpolator(new DecelerateInterpolator(1.5f)).start();
            }
        } catch (Throwable ignored) {
        }
        // Los puntos de la contraseña (para el «pop» y la sacudida), aunque no haya rejilla de iOS.
        try {
            View dots = findDots(pinView, null);
            if (dots != null) PinDots.seen(dots);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN (puntos)", t);
        }
        // Estado inicial ya (antes del siguiente dibujo), sin restos de una animación anterior.
        finishAppear();
        for (View o : DECORATED) {
            if (!inside(o, pinView)) continue;
            o.animate().cancel();
            applyAppear(o, -1f);
        }
        // Las teclas pueden no estar repartidas aún: se lanza en el siguiente paso del hilo.
        pinView.post(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean started = false;
                    for (View b : BLOCKS) {
                        if (inside(b, pinView) && b.isAttachedToWindow()) started |= startAppear(b, true);
                    }
                    if (!started) {
                        // No se pudo (sin reparto): las teclas nunca se quedan escondidas.
                        for (View o : DECORATED) if (inside(o, pinView)) applyAppear(o, 2f);
                    }
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("teclado PIN (entrada)", t);
                }
            }
        });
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
    /** ¿Es una tecla del PIN con cristal? Lo usa LockSheet para no mover una zona que contenga el teclado. */
    static boolean isDecorated(View v) {
        return DECORATED.contains(v);
    }

    /** Una tecla decorada y puesta en pantalla (para encontrar la ventana del teclado). Null si no hay. */
    static View anyKey() {
        for (View v : DECORATED) {
            if (v.isAttachedToWindow()) return v;
        }
        return null;
    }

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

    // ---------------------------------------------------------------- reparto de toques por círculos

    /** Clases cuyo dispatchTouchEvent ya enganchamos (una vez por clase). */
    private static final Set<Class<?>> HOOKED_DISPATCH = new HashSet<>();
    /** Gesto en curso: la tecla objetivo y su bloque. Débiles: nunca retienen la vista. */
    private static WeakReference<View> dispKey, dispBlock;
    private static final int[] DISP_LOC = new int[2];                  // reutilizados: solo hilo principal
    private static final float[] DISP_S = new float[2];
    private static final float[] DISP_C = new float[2];

    /**
     * Engancha {@code dispatchTouchEvent} del bloque de teclas para repartir los toques por
     * círculos. Por qué: en modo iOS cada círculo es mayor que la vista de su tecla y está
     * desplazado, así que tocar el borde del círculo caía fuera de la tecla (o en una vecina cuya
     * vista se solapa) y costaba «pillar el sitio». Aquí el toque se manda a la tecla cuyo círculo
     * está más cerca. Si el bloque no lo sobrescribe sale el de {@code ViewGroup}; {@code skip}
     * descarta casi todas las llamadas sin crear objetos.
     */
    private static void hookDispatch(View block) {
        try {
            Class<?> cls = block.getClass();
            Method m = null;
            for (Class<?> c = cls; c != null && m == null; c = c.getSuperclass()) {
                try {
                    m = c.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
                } catch (NoSuchMethodException ignored) {
                }
                if (c == ViewGroup.class) break;
            }
            if (m == null || Modifier.isAbstract(m.getModifiers())) return;
            if (!HOOKED_DISPATCH.add(m.getDeclaringClass())) return;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected boolean skip(Object self) {
                    return !enabled || !(self instanceof View) || !BLOCKS.contains(self);
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!enabled || !(p.thisObject instanceof View) || p.args == null
                                || p.args.length == 0 || !(p.args[0] instanceof MotionEvent)) return;
                        if (routeTouch((View) p.thisObject, (MotionEvent) p.args[0])) p.setResult(true);
                    } catch (Throwable t) {
                        dispKey = null;
                        com.icehome.up.telon.Log.e("teclado PIN de cristal (reparto de toques)", t);
                    }
                }
            });
            com.icehome.up.telon.Log.i("teclado PIN de cristal: dispatchTouchEvent enganchado en "
                    + m.getDeclaringClass().getName());
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN de cristal (dispatchTouchEvent)", t);
        }
    }

    /**
     * Centro del círculo de la tecla en píxeles de pantalla (en {@code c}) y su diámetro en pantalla
     * (valor devuelto; 0 si no se puede). Incluye translación y escala de la tecla y sus padres.
     */
    private static float circleOnScreen(View k, Key g, float[] c) {
        float r = g.radius();
        if (r <= 0f || !k.isAttachedToWindow() || k.getVisibility() != View.VISIBLE) return 0f;
        Rect b = g.getBounds();
        k.getLocationOnScreen(DISP_LOC);
        chainScale(k, DISP_S);
        float sx = DISP_S[0] > 0.01f ? DISP_S[0] : 1f, sy = DISP_S[1] > 0.01f ? DISP_S[1] : 1f;
        c[0] = DISP_LOC[0] + b.exactCenterX() * sx;
        c[1] = DISP_LOC[1] + b.exactCenterY() * sy;
        return 2f * r * (sx + sy) * 0.5f;
    }

    /**
     * Devuelve true si el toque lo ha repartido a una tecla (entonces el bloque no debe hacerlo).
     * DOWN: elige la tecla de círculo más cercano (a menos de 0,6·D) y desde ahí todo el gesto se
     * le manda a ella, en coordenadas locales. Los dedos extra se ignoran. Hilo principal.
     */
    private static boolean routeTouch(View block, MotionEvent ev) {
        int a = ev.getActionMasked();
        View key = dispKey == null ? null : dispKey.get();
        View blk = dispBlock == null ? null : dispBlock.get();
        float[] c = DISP_C;
        if (a == MotionEvent.ACTION_DOWN) {
            finishAppear();                                             // tocar durante la entrada la corta
            dispKey = null;
            dispBlock = null;
            View best = null;
            float bestD = Float.MAX_VALUE, bestDia = 0f;
            for (View o : DECORATED) {
                Key g = keyGlass(o);
                if (g == null || blockOf(o) != block) continue;
                float dia = circleOnScreen(o, g, c);
                if (dia <= 0f) continue;
                float dx = ev.getRawX() - c[0], dy = ev.getRawY() - c[1];
                float d = (float) Math.sqrt(dx * dx + dy * dy);
                if (d < bestD) {
                    bestD = d;
                    best = o;
                    bestDia = dia;
                }
            }
            if (best == null || bestD > 0.6f * bestDia) return false;   // lejos de todo círculo: reparto normal
            dispKey = new WeakReference<>(best);
            dispBlock = new WeakReference<>(block);
            key = best;
        } else if (key == null || blk != block) {
            if (key == null && blk == block) dispBlock = null;           // la tecla desapareció a mitad
            return false;
        }
        Key g = keyGlass(key);
        boolean end = a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL;
        MotionEvent cp = MotionEvent.obtain(ev);
        try {
            if (g == null || !key.isAttachedToWindow()) {
                // La tecla ya no está: se cancela el gesto y se suelta el objetivo.
                if (g != null || key.isAttachedToWindow()) {
                    cp.setAction(MotionEvent.ACTION_CANCEL);
                    key.dispatchTouchEvent(cp);
                }
                dispKey = null;
                dispBlock = null;
                return true;
            }
            if (a == MotionEvent.ACTION_POINTER_DOWN || a == MotionEvent.ACTION_POINTER_UP) return true;
            float dia = circleOnScreen(key, g, c);
            chainScale(key, DISP_S);
            float sx = DISP_S[0] > 0.01f ? DISP_S[0] : 1f, sy = DISP_S[1] > 0.01f ? DISP_S[1] : 1f;
            key.getLocationOnScreen(DISP_LOC);
            float lx = (ev.getRawX() - DISP_LOC[0]) / sx, ly = (ev.getRawY() - DISP_LOC[1]) / sy;
            // Mientras el dedo esté dentro del círculo, el toque se queda dentro de la vista:
            // View.onTouchEvent anula el clic si el punto sale de sus límites (más una holgura).
            float dx = ev.getRawX() - c[0], dy = ev.getRawY() - c[1];
            if (dia > 0f && Math.sqrt(dx * dx + dy * dy) <= 0.6f * dia) {
                lx = Math.max(1f, Math.min(key.getWidth() - 1f, lx));
                ly = Math.max(1f, Math.min(key.getHeight() - 1f, ly));
            }
            cp.setLocation(lx, ly);
            key.dispatchTouchEvent(cp);
        } finally {
            cp.recycle();
        }
        if (end) {
            dispKey = null;
            dispBlock = null;
        }
        return true;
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

    /**
     * Antes de cada fotograma: si HyperOS (Folme, la animación de entrada del bouncer) ha vuelto a
     * escribir la translación de una tecla sin hacer un nuevo reparto, nuestro desplazamiento de
     * rejilla se habría perdido y las cifras saldrían juntas hasta tocar una. Aquí se vuelve a
     * sumar encima de lo que anime HyperOS. Un único objeto sin estado (no retiene vistas) vale
     * para todas las ventanas. Cuando nada ha cambiado no hace nada (sin objetos ni logs).
     */
    private static final ViewTreeObserver.OnPreDrawListener PREDRAW = new ViewTreeObserver.OnPreDrawListener() {
        @Override
        public boolean onPreDraw() {
            try {
                for (View o : DECORATED) {
                    Key k = keyGlass(o);
                    if (k != null) k.followForeign(o);
                }
                if (appear && enabled && !appearHooked) checkShown();
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("teclado PIN como iOS (antes de dibujar)", t);
            }
            return true;
        }
    };

    // ------------------------------------------------------------ aparición con rebote

    /** Último estado visible de cada bloque. Boolean cacheado: cambiar el valor no crea objetos. */
    private static final WeakHashMap<View, Boolean> SHOWN = new WeakHashMap<>();
    private static long appearAt;                                       // cuándo empezó la última entrada (para no repetirla)
    private static final long APPEAR_MS = 620;                          // duración de cada tecla
    private static final ValueAnimator APPEAR = ValueAnimator.ofFloat(0f, 1f);   // un solo animador para todas las teclas
    private static boolean appearInit;
    private static ArrayList<WeakReference<View>> apKeys;               // débiles: el animador no retiene las teclas
    private static float[] apDelay;
    private static float[] apPx, apPy;                                  // punto fijo de la escala de cada tecla (el centro del teclado)
    private static float[] apCx, apCy;                                  // centro de layout de cada tecla (px del bloque)

    /** En cada PREDRAW: ¿algún bloque de teclas ha pasado de no visible a visible? Sin crear objetos. */
    private static void checkShown() {
        for (View b : BLOCKS) {
            boolean sh = b.isShown() && b.getWidth() > 0;
            Boolean prev = SHOWN.get(b);
            if (prev != null && prev == sh) continue;
            SHOWN.put(b, sh ? Boolean.TRUE : Boolean.FALSE);
            if (sh) startAppear(b, false);
        }
    }

    /** Lo llama LockSheet cuando la fracción del bouncer cruza 0,5 hacia arriba (reserva del PREDRAW). */
    static void bouncerShown() {
        try {
            if (!appear || !enabled || appearHooked) return;
            if (Looper.myLooper() == Looper.getMainLooper()) {
                APPEAR_NOW.run();
            } else {
                main().post(APPEAR_NOW);
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN (aparición)", t);
        }
    }

    private static final Runnable APPEAR_NOW = new Runnable() {
        @Override
        public void run() {
            try {
                for (View b : BLOCKS) {
                    if (b.isAttachedToWindow() && b.isShown()) startAppear(b, false);
                }
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("teclado PIN (aparición)", t);
            }
        }
    };

    /** Estado de una tecla en el instante {@code t} (0..1 = progreso de su muelle; t <= 0 = aún no entra). */
    private static void applyAppear(View v, float t) {
        applyAppear(v, t, v.getWidth() / 2f, v.getHeight() / 2f);
    }

    /**
     * Igual, escalando alrededor del punto {@code px, py} (px de la tecla). Si ese punto es el
     * centro del teclado, al crecer la tecla no solo se agranda: se desplaza desde el centro hasta
     * su sitio (una escala alrededor de un punto lejano mueve la vista hacia ese punto). Así salen
     * todas del centro sin tocar su translación, que es de HyperOS y de la rejilla de iOS.
     */
    private static void applyAppear(View v, float t, float px, float py) {
        float sc, al;
        if (t >= 1f) {
            sc = 1f;
            al = 1f;
        } else if (t <= 0f) {
            sc = APPEAR_FROM;
            al = 0f;
        } else {
            // Muelle subamortiguado p = 1 - e^(-6,5·t)·cos(9·t): se pasa un ~10 % hacia el 35 %
            // del tiempo (la tecla sale un poco más allá de su sitio) y vuelve. Escala 0,15 a 1.
            double e = Math.exp(-6.5 * t) * Math.cos(9.0 * t);
            float p = (float) (1.0 - e);
            sc = APPEAR_FROM + (1f - APPEAR_FROM) * p;
            al = Math.min(1f, p * 2.5f);
        }
        v.setPivotX(px);
        v.setPivotY(py);
        v.setScaleX(sc);
        v.setScaleY(sc);
        v.setAlpha(al);
    }

    /**
     * Rellena {@code px, py} con el punto fijo de la escala de cada tecla: el centro del teclado
     * (media de los centros visibles = layout + translación) en px de la tecla. Sin crear objetos.
     */
    private static void appearPivots(ArrayList<WeakReference<View>> ks, float[] cx, float[] cy, float[] px, float[] py) {
        if (cx == null || cy == null) return;
        int n = ks.size(), m = 0;
        float mx = 0f, my = 0f;
        for (int i = 0; i < n; i++) {
            View v = ks.get(i).get();
            if (v == null) continue;
            mx += cx[i] + v.getTranslationX();
            my += cy[i] + v.getTranslationY();
            m++;
        }
        if (m == 0) return;
        mx /= m;
        my /= m;
        for (int i = 0; i < n; i++) {
            View v = ks.get(i).get();
            if (v == null) continue;
            px[i] = v.getWidth() / 2f + (mx - cx[i] - v.getTranslationX());
            py[i] = v.getHeight() / 2f + (my - cy[i] - v.getTranslationY());
        }
    }

    /** Escala de partida: casi un punto en el centro del teclado. */
    private static final float APPEAR_FROM = 0.15f;

    /** Lanza la entrada de las teclas del bloque. {@code force}: desde el hook de HyperOS (sin la espera de 800 ms). */
    private static boolean startAppear(View block, boolean force) {
        try {
            long now = SystemClock.uptimeMillis();
            if (!force && (APPEAR.isRunning() || now - appearAt < 800)) return false;
            if (force && APPEAR.isRunning()) APPEAR.cancel();
            ArrayList<View> keys = new ArrayList<>();
            for (View o : DECORATED) {
                if (o.isAttachedToWindow() && blockOf(o) == block && keyGlass(o) != null) keys.add(o);
            }
            int n = keys.size();
            if (n == 0) return false;
            // Fila y columna de cada tecla: se ordenan por el centro Y y se juntan las que distan
            // menos de media altura; dentro de la fila, por el centro X.
            final float[] cx = new float[n], cy = new float[n];
            Integer[] ord = new Integer[n];
            float[] pos = new float[2];
            for (int i = 0; i < n; i++) {
                if (!centerIn(keys.get(i), block, pos)) return false;
                cx[i] = pos[0];
                cy[i] = pos[1];
                ord[i] = i;
            }
            java.util.Arrays.sort(ord, new java.util.Comparator<Integer>() {
                @Override
                public int compare(Integer a, Integer b) {
                    return Float.compare(cy[a], cy[b]);
                }
            });
            float[] delay = new float[n];
            float maxDelay = 0f;
            // Dónde se ve cada tecla: centerIn da su sitio de layout, y la rejilla de iOS (y
            // HyperOS) la mueven con su translación; hay que sumarla.
            final float[] vx = new float[n], vy = new float[n];
            // Centro del teclado: la media de los centros visibles de las teclas (cae en el 5).
            float mcx = 0f, mcy = 0f;
            for (int i = 0; i < n; i++) {
                vx[i] = cx[i] + keys.get(i).getTranslationX();
                vy[i] = cy[i] + keys.get(i).getTranslationY();
                mcx += vx[i];
                mcy += vy[i];
            }
            mcx /= n;
            mcy /= n;
            // Punto fijo de la escala de cada tecla = el centro del teclado, en px de la tecla
            // (la tecla no está escalada: su escala es nuestra y empieza en 1).
            final float[] pvx = new float[n], pvy = new float[n];
            float maxDist = 1f;
            for (int i = 0; i < n; i++) {
                View k = keys.get(i);
                pvx[i] = k.getWidth() / 2f + (mcx - vx[i]);
                pvy[i] = k.getHeight() / 2f + (mcy - vy[i]);
                maxDist = Math.max(maxDist, (float) Math.hypot(vx[i] - mcx, vy[i] - mcy));
            }
            ArrayList<ArrayList<Integer>> rows = new ArrayList<>();
            float rowY = 0f;
            for (int k = 0; k < n; k++) {
                int i = ord[k];
                if (rows.isEmpty() || Math.abs(cy[i] - rowY) > keys.get(i).getHeight() * 0.5f) {
                    rows.add(new ArrayList<Integer>());
                    rowY = cy[i];
                }
                rows.get(rows.size() - 1).add(i);
            }
            for (int r = 0; r < rows.size(); r++) {
                ArrayList<Integer> rw = rows.get(r);
                java.util.Collections.sort(rw, new java.util.Comparator<Integer>() {
                    @Override
                    public int compare(Integer a, Integer b) {
                        return Float.compare(cx[a], cx[b]);
                    }
                });
                for (int q = 0; q < rw.size(); q++) {
                    int i = rw.get(q);
                    // Como una onda desde el centro: las de fuera salen hasta 70 ms después.
                    float d = 70f * (float) Math.hypot(vx[i] - mcx, vy[i] - mcy) / maxDist;
                    delay[i] = d;
                    if (d > maxDelay) maxDelay = d;
                }
            }
            if (!appearInit) {
                appearInit = true;
                APPEAR.setInterpolator(new android.view.animation.LinearInterpolator());
                APPEAR.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator va) {
                        try {
                            ArrayList<WeakReference<View>> ks = apKeys;
                            float[] dl = apDelay, px = apPx, py = apPy;
                            if (ks == null || dl == null || px == null || py == null) return;
                            long el = va.getCurrentPlayTime();
                            // La rejilla de iOS puede colocar las teclas (su translación) después de
                            // empezar: el centro se recalcula en cada fotograma, sin crear objetos.
                            appearPivots(ks, apCx, apCy, px, py);
                            for (int i = 0; i < ks.size(); i++) {
                                View v = ks.get(i).get();
                                if (v != null) applyAppear(v, (el - dl[i]) / (float) APPEAR_MS, px[i], py[i]);
                            }
                        } catch (Throwable t) {
                            com.icehome.up.telon.Log.e("teclado PIN (aparición, fotograma)", t);
                        }
                    }
                });
                APPEAR.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(android.animation.Animator a) {
                        // También salta al cancelar (toque durante la entrada): siempre se deja
                        // escala 1 y alfa 1 exactos para no interferir con la goma de la tecla.
                        try {
                            ArrayList<WeakReference<View>> ks = apKeys;
                            apKeys = null;
                            apDelay = null;
                            apPx = null;
                            apPy = null;
                            apCx = null;
                            apCy = null;
                            if (ks == null) return;
                            for (int i = 0; i < ks.size(); i++) {
                                View v = ks.get(i).get();
                                if (v == null) continue;
                                v.setScaleX(1f);
                                v.setScaleY(1f);
                                v.setAlpha(1f);
                                if (Build.VERSION.SDK_INT >= 28) v.resetPivot();
                            }
                        } catch (Throwable t) {
                            com.icehome.up.telon.Log.e("teclado PIN (aparición, fin)", t);
                        }
                    }
                });
            }
            ArrayList<WeakReference<View>> refs = new ArrayList<>(n);
            for (int i = 0; i < n; i++) refs.add(new WeakReference<>(keys.get(i)));
            apKeys = refs;
            apDelay = delay;
            apPx = pvx;
            apPy = pvy;
            apCx = cx;
            apCy = cy;
            appearAt = now;
            APPEAR.setDuration((long) (APPEAR_MS + maxDelay));
            // Estado inicial ya, antes de que se dibuje: si no, un fotograma con las teclas enteras.
            for (int i = 0; i < n; i++) applyAppear(keys.get(i), -1f, pvx[i], pvy[i]);
            APPEAR.start();
            return true;
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN (aparición)", t);
            return false;
        }
    }

    /** Si hay una entrada en curso, la termina al instante (escala 1, alfa 1). Hilo principal. */
    private static void finishAppear() {
        try {
            if (APPEAR.isRunning()) APPEAR.cancel();
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN (aparición, cortar)", t);
        }
    }

    /** Bloques con el listener de ventana (débil). Al reponer la ventana se vuelve a registrar el PREDRAW. */
    private static final Set<View> PREDRAWN = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final View.OnAttachStateChangeListener REATTACH = new View.OnAttachStateChangeListener() {
        @Override
        public void onViewAttachedToWindow(View v) {
            watchPreDraw(v);
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
        }
    };

    /** Registra el PREDRAW en el observador actual del bloque (quita antes el suyo: sin duplicados). */
    private static void watchPreDraw(View block) {
        try {
            ViewTreeObserver o = block.getViewTreeObserver();
            if (o == null || !o.isAlive()) return;
            o.removeOnPreDrawListener(PREDRAW);
            o.addOnPreDrawListener(PREDRAW);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN como iOS (registro)", t);
        }
    }

    private static void centerBlock(final View block) {
        BLOCKS.add(block);
        hookDispatch(block);
        if (LISTENED.add(block)) block.addOnLayoutChangeListener(RELAYOUT);
        if (PREDRAWN.add(block)) block.addOnAttachStateChangeListener(REATTACH);
        watchPreDraw(block);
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
            // En modo iOS no se escala el bloque: se recolocan las teclas (applyIos).
            // El ajuste va de 0,8 a 1,3: con Math.max(1f, …) no se podía encoger. Solo vale 1 como
            // "sin escala" (entonces se deshace lo nuestro).
            float s = ios ? 1f : Math.max(0.8f, Math.min(2f, scale));
            if (!enabled || Math.abs(s - 1f) <= 0.001f) {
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

    // ---- Luz del dedo en las vecinas: un único estado para todo el teclado ----

    /** Posición del dedo en la pantalla (rawX/rawY). Solo hilo principal. */
    private static float touchX, touchY;
    /** 0 a 1: sube al pulsar (80 ms) y baja al soltar (350 ms). Lo leen las teclas vecinas al dibujar. */
    private static float touchLight;
    /** Vecinas de la tecla pulsada (calculadas una vez al pulsar). Débiles: no retienen vistas. */
    private static ArrayList<WeakReference<View>> litKeys;
    /** El bloque de la tecla pulsada: solo se ilumina lo que cuelga de él. */
    private static WeakReference<View> litBlock;
    private static ValueAnimator lightAnim;

    /** Sin estado ni capturas: un solo objeto para todas las animaciones de luz. */
    private static final ValueAnimator.AnimatorUpdateListener LIGHT_UPD = new ValueAnimator.AnimatorUpdateListener() {
        @Override
        public void onAnimationUpdate(ValueAnimator a) {
            touchLight = (Float) a.getAnimatedValue();
            invalidateLit();
        }
    };

    private static final android.animation.AnimatorListenerAdapter LIGHT_END = new android.animation.AnimatorListenerAdapter() {
        @Override
        public void onAnimationEnd(android.animation.Animator a) {
            // Al apagarse del todo se olvida la lista (así no se retiene nada). Si la animación se
            // cancela a medias porque llega otro toque, touchLight no es 0 y la lista se conserva.
            if (touchLight <= 0.001f) {
                touchLight = 0f;
                litKeys = null;
                litBlock = null;
            }
        }
    };

    /** Anima la luz del dedo hasta {@code target}. Hilo principal; se crea un animador por toque, no por fotograma. */
    private static void lightTo(float target, long ms) {
        if (lightAnim != null) {
            ValueAnimator old = lightAnim;
            lightAnim = null;
            old.cancel();
        }
        ValueAnimator a = ValueAnimator.ofFloat(touchLight, target);
        a.setDuration(ms);
        a.addUpdateListener(LIGHT_UPD);
        a.addListener(LIGHT_END);
        lightAnim = a;
        a.start();
    }

    /** Repinta las vecinas (al mover el dedo y en cada paso de la animación). Sin crear objetos. */
    private static void invalidateLit() {
        ArrayList<WeakReference<View>> l = litKeys;
        if (l == null) return;
        for (int i = 0, n = l.size(); i < n; i++) {
            View o = l.get(i).get();
            if (o != null) o.invalidate();
        }
    }

    /** Corta la luz de golpe (al apagar el módulo). */
    private static void lightOff() {
        if (lightAnim != null) {
            ValueAnimator a = lightAnim;
            lightAnim = null;
            a.cancel();
        }
        touchLight = 0f;
        invalidateLit();
        litKeys = null;
        litBlock = null;
    }

    // ---- Distribución como iOS ----

    private static boolean iosNoted;
    private static final float[] IOS_S = new float[2];                 // solo hilo principal
    private static final float[] IOS_P = new float[2];

    /** Escala acumulada de los padres de la vista hasta el bloque (sin incluirlo). */
    private static void pathScale(View v, View block, float[] out) {
        float sx = 1f, sy = 1f;
        for (Object p = v.getParent(); p instanceof View && p != block; p = ((View) p).getParent()) {
            sx *= ((View) p).getScaleX();
            sy *= ((View) p).getScaleY();
        }
        out[0] = sx > 0.01f ? sx : 1f;
        out[1] = sy > 0.01f ? sy : 1f;
    }

    /** Columna (0 a 2) de la tecla {@code q} de una fila de {@code n} teclas ya ordenadas por X. */
    private static int gridCol(List<Integer> row, int q, float[] cx, View o, int bw) {
        int n = row.size();
        if (n == 1) return 1;                                           // el 0: columna central
        if (n != 2) return q;
        // Dos teclas (p. ej. borrar y emergencia): por su posición respecto al centro del bloque.
        float cell = Math.max(1f, o.getWidth());
        int a = Math.max(0, Math.min(2, Math.round((cx[row.get(0)] - bw / 2f) / cell) + 1));
        int b = Math.max(0, Math.min(2, Math.round((cx[row.get(1)] - bw / 2f) / cell) + 1));
        if (a == b) {                                                   // chocan en la misma columna: izquierda y derecha
            a = 0;
            b = 2;
        }
        return q == 0 ? a : b;
    }

    /**
     * Recoloca las teclas del bloque en la rejilla de iOS (o las devuelve a su sitio si el modo
     * está apagado). En vez de escalar el bloque, cada tecla recibe una translación propia (su
     * «desplazamiento de rejilla») que se suma a la base: así la goma del dedo sigue funcionando
     * encima. Todo se calcula con las posiciones de reparto (left/top), nunca con las
     * translaciones actuales, para que repetirlo en cada reparto no se realimente. Nunca lanza.
     */
    private static void applyIos(View block) {
        try {
            boolean on = enabled && ios;
            List<View> keys = new ArrayList<>();
            for (View o : DECORATED) {
                if (o.isAttachedToWindow() && blockOf(o) == block && keyGlass(o) != null) keys.add(o);
            }
            if (keys.isEmpty()) return;
            if (!on) {
                for (View o : keys) keyGlass(o).setGridShift(o, 0f, 0f, 0f);
                return;
            }
            int bw = block.getWidth(), bh = block.getHeight();
            if (bw <= 0 || bh <= 0) return;
            // Filas: se ordenan por el centro Y y se juntan las que distan menos de media altura.
            final float[] cy = new float[keys.size()];
            final float[] cx = new float[keys.size()];
            Integer[] ord = new Integer[keys.size()];
            for (int i = 0; i < keys.size(); i++) {
                if (!centerIn(keys.get(i), block, IOS_P)) return;
                cx[i] = IOS_P[0];
                cy[i] = IOS_P[1];
                ord[i] = i;
            }
            java.util.Arrays.sort(ord, new java.util.Comparator<Integer>() {
                @Override
                public int compare(Integer a, Integer b) {
                    return Float.compare(cy[a], cy[b]);
                }
            });
            List<List<Integer>> rows = new ArrayList<>();
            float rowY = 0f;
            for (Integer i : ord) {
                float half = keys.get(i).getHeight() * 0.5f;
                if (rows.isEmpty() || Math.abs(cy[i] - rowY) > half) {
                    rows.add(new ArrayList<Integer>());
                    rowY = cy[i];
                }
                rows.get(rows.size() - 1).add(i);
            }
            // Tamaños en px de pantalla, pasados a px del bloque (que puede estar escalado por los padres).
            chainScale(block, IOS_S);
            float sbx = IOS_S[0] > 0.01f ? IOS_S[0] : 1f, sby = IOS_S[1] > 0.01f ? IOS_S[1] : 1f;
            float screenW = block.getResources().getDisplayMetrics().widthPixels;
            float dScreen = 0.20f * screenW * Math.max(0.8f, Math.min(1.3f, scale));
            float stepX = 1.28f * dScreen / sbx, stepY = 1.24f * dScreen / sby;
            int nRows = rows.size();
            // Toda la rejilla baja 0,35·D: la fila de arriba quedaba justo bajo los puntos de la
            // contraseña y estos se comían los toques de la parte alta de esas teclas.
            float down = 0.35f * dScreen / sby;
            float y0 = bh / 2f - (nRows - 1) / 2f * stepY + down;       // centro de la primera fila
            // Y si aun así los círculos de la primera fila se meten bajo los puntos, baja lo que falte.
            down += dotsExtra(block, y0, sby, dScreen);
            for (int r = 0; r < nRows; r++) {
                List<Integer> row = rows.get(r);
                java.util.Collections.sort(row, new java.util.Comparator<Integer>() {
                    @Override
                    public int compare(Integer a, Integer b) {
                        return Float.compare(cx[a], cx[b]);
                    }
                });
                for (int q = 0; q < row.size(); q++) {
                    int i = row.get(q);
                    View o = keys.get(i);
                    int col = gridCol(row, q, cx, o, bw);
                    float destX = bw / 2f + (col - 1) * stepX;
                    float destY = bh / 2f + (r - (nRows - 1) / 2f) * stepY + down;
                    pathScale(o, block, IOS_P);
                    float tx = (destX - cx[i]) / IOS_P[0], ty = (destY - cy[i]) / IOS_P[1];
                    // Radio del círculo en px locales de la tecla: D fijo, sin depender de la celda.
                    chainScale(o, IOS_S);
                    float rLocal = dScreen / 2f / (IOS_S[0] > 0.01f ? IOS_S[0] : 1f);
                    keyGlass(o).setGridShift(o, tx, ty, rLocal);
                }
            }
            if (!iosNoted) {
                iosNoted = true;
                com.icehome.up.telon.Log.i("teclado PIN como iOS: " + nRows + " filas, D=" + Math.round(dScreen) + "px");
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN como iOS", t);
        }
    }

    // ---- Vista de los puntos de la contraseña (para no tapar las teclas de arriba) ----

    private static final class DotsRef {
        WeakReference<View> ref;                                        // débil: el valor nunca retiene la vista
        long tried;                                                     // última búsqueda (para no recorrer el árbol a cada reparto)
    }

    private static final WeakHashMap<View, DotsRef> DOTS = new WeakHashMap<>();
    private static final int[] DOT_LOC = new int[2];

    /** Busca en el subárbol una vista cuya clase se llame «PasswordText…» (puntos de longitud del PIN). */
    static View findDots(View v, View skipView) {
        if (v == skipView) return null;
        if (v.getClass().getName().contains("PasswordText")) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0, n = g.getChildCount(); i < n; i++) {
                View f = findDots(g.getChildAt(i), skipView);
                if (f != null) return f;
            }
        }
        return null;
    }

    /**
     * Cuánto hay que bajar la rejilla (px del bloque) para que el borde de arriba de los círculos
     * de la primera fila quede al menos 0,2·D por debajo de los puntos. Todo en coordenadas de
     * pantalla SIN las translaciones propias (la del centrado se sustituye por la que le tocará),
     * como hace applyCenter: así repetirlo en cada reparto no se realimenta. 0 si no hay puntos.
     */
    private static float dotsExtra(View block, float y0, float sby, float dScreen) {
        try {
            DotsRef d = DOTS.get(block);
            if (d == null) {
                d = new DotsRef();
                DOTS.put(block, d);
            }
            View dots = d.ref == null ? null : d.ref.get();
            if (dots == null || !dots.isAttachedToWindow()) {
                long now = SystemClock.uptimeMillis();
                if (now - d.tried < 1000) return 0f;
                d.tried = now;
                // Desde el padre del bloque hacia arriba, hasta 3 niveles.
                View found = null;
                Object p = block.getParent();
                for (int i = 0; i < 3 && found == null && p instanceof View; i++, p = ((View) p).getParent()) {
                    found = findDots((View) p, null);
                }
                if (found == null) return 0f;
                d.ref = new WeakReference<>(found);
                dots = found;
                com.icehome.up.telon.Log.i("teclado PIN: puntos de la contraseña en " + found.getClass().getName());
                PinDots.seen(found);                                    // el «pop» y la sacudida de los puntos
            }
            if (!dots.isShown() || dots.getHeight() <= 0) return 0f;
            float cur = block.getTranslationY();
            float want = centerWant(block);                             // deja la ubicación del bloque en LOC
            if (Float.isNaN(want)) {
                block.getLocationOnScreen(LOC);
                want = cur;
            }
            float base = LOC[1] - cur;                                  // «top» de pantalla sin la translación del bloque
            dots.getLocationOnScreen(DOT_LOC);
            float bottom = DOT_LOC[1] + dots.getHeight();
            for (Object p = dots.getParent(); p instanceof View; p = ((View) p).getParent()) {
                if (p == block) {                                       // los puntos cuelgan del bloque: se mueven con él
                    bottom += want - cur;
                    break;
                }
            }
            float circleTop = base + want + y0 * sby - dScreen / 2f;
            float need = bottom + 0.2f * dScreen - circleTop;
            return need > 0f ? need / sby : 0f;
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN (puntos)", t);
            return 0f;
        }
    }

    /**
     * La translationY que debe tener el bloque para quedar centrado (más el desplazamiento), o NaN
     * si el centrado no aplica. Calculada SIN la translationY actual. Deja la ubicación en pantalla
     * del bloque en LOC.
     */
    private static float centerWant(View v) {
        if (!enabled || !center || !v.isAttachedToWindow() || v.getHeight() <= 0) return Float.NaN;
        float cur = v.getTranslationY();
        v.getLocationOnScreen(LOC);
        float dp = v.getResources().getDisplayMetrics().density;
        float screenH = v.getResources().getDisplayMetrics().heightPixels;
        // getLocationOnScreen devuelve la esquina YA transformada. Con la escala sobre su pivote,
        // la esquina de arriba se ha movido pivotY * (1 - escala): se deshace para tener el
        // «top» sin transformar (con el pivote en el centro, la escala no mueve el centro).
        float top = LOC[1] - cur - v.getPivotY() * (1f - v.getScaleY());
        return (screenH / 2f + offset * dp) - (top + v.getHeight() / 2f);
    }

    /**
     * Pone (o quita) la translationY del bloque para que su centro quede en el centro de la
     * pantalla más el desplazamiento. La posición se calcula SIN la translationY actual
     * (getLocationOnScreen ya la incluye), si no el cálculo se realimentaría. Nunca lanza.
     */
    private static void applyCenter(View v) {
        // Primero la escala (o la rejilla de iOS): el centrado se calcula ya con ella puesta.
        applyScale(v);
        applyIos(v);
        try {
            Float ours = CENTERED.get(v);
            float cur = v.getTranslationY();
            if (!enabled || !center) {
                // Solo se deshace lo que pusimos nosotros (y que nadie ha cambiado después).
                if (ours != null && Math.abs(cur - ours) < 0.5f) v.setTranslationY(0f);
                CENTERED.remove(v);
                return;
            }
            float want = centerWant(v);
            if (Float.isNaN(want)) return;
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
        private float stretch, angle;         // estiramiento de la gota (0 a 0,6; negativo un instante en el bamboleo) y su ángulo en grados
        private float expand;                 // 0 a 1: el cristal crece un 6 %
        private float lx, ly;                 // luz: punto del dedo en coordenadas de la vista
        private WeakReference<View> viewRef;

        // La translación de la vista es SIEMPRE base + goma propia (offX/Y), y solo se pone desde
        // applyTranslation. La base incluye el desplazamiento de rejilla del modo iOS (lsX/lsY).
        private boolean based;                // baseTx/baseTy guardadas (solo se leen cuando está en reposo)
        private float lsX, lsY;               // desplazamiento de rejilla que pusimos (modo iOS)
        private float lastTx = Float.NaN, lastTy = Float.NaN;   // translación que dejamos en reposo (para saber si la tocó otro)
        private float iosR;                   // radio fijo del círculo en modo iOS (0 = el normal)
        private final float[] acc = new float[2];
        private final float[] tmp = new float[2];
        // Luz del dedo sobre esta tecla cuando es vecina de la pulsada: un solo shader (radio 1,
        // centrado en 0,0) que se coloca con una matriz, sin crear objetos por fotograma.
        private final Paint nbFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nbRing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Shader nbShader = new RadialGradient(0f, 0f, 1f, 0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
        private final Matrix nbM = new Matrix();
        private float pSx = 1f, pSy = 1f;     // escala acumulada de los padres (px de pantalla por px local)

        Key(float dp, View host) {
            this.dp = dp;
            this.host = new WeakReference<>(host);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1f, dp));
            lightPaint.setShader(new RadialGradient(0f, 0f, 1f, 0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            nbFill.setShader(nbShader);
            nbRing.setShader(nbShader);
            nbRing.setStyle(Paint.Style.STROKE);
            nbRing.setStrokeWidth(Math.max(1f, 1.5f * dp));
        }

        private float radius() {
            if (iosR > 0f) return iosR;                                 // modo iOS: diámetro fijo, no limitado por la celda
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
                    finishAppear();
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
            // touching ANTES de cancelar: cancel() llama a onAnimationEnd, que con touching=false
            // hacía settle() y devolvía la tecla de golpe en mitad de su rebote.
            touching = true;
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
                lightDown(v, e);
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("teclado PIN (luz en las vecinas)", t);
            }
        }

        private void move(View v, MotionEvent e) {
            lx = e.getX();
            ly = e.getY();
            float fol = follow;
            if (fol > 0f) {
                float dia = 2f * radius();
                float lim = 0.75f * dia * fol;                          // L: hasta donde llega la goma
                if (lim > 0f) {
                    // Goma de iOS: f(d) = (1 - 1/(|d|*0,55/L + 1))*L. Casi 1:1 al empezar y satura
                    // en L, así el frente de la gota sigue al dedo y la resistencia crece poco a poco.
                    float dx = (e.getRawX() - rawX0) / pSx, dy = (e.getRawY() - rawY0) / pSy;
                    float dl = (float) Math.sqrt(dx * dx + dy * dy);
                    if (dl > 0.01f) {
                        float f = (1f - 1f / (dl * 0.55f / lim + 1f)) * lim;
                        // El borde delantero llega a f y el trasero solo a 0,3·f: el centro de la
                        // gota (la vista) se mueve 0,65·f y el eje del dedo crece 0,7·f. Así
                        // desplazamiento y deformación son coherentes y el frente queda bajo el dedo.
                        offX = 0.65f * f * dx / dl;
                        offY = 0.65f * f * dy / dl;
                        stretch = Math.min(0.6f, 0.7f * f / dia);
                        angle = (float) Math.toDegrees(Math.atan2(dy, dx));
                    } else {
                        offX = offY = 0f;
                        stretch = 0f;
                    }
                    applyTranslation(v);
                }
            }
            touchX = e.getRawX();                                       // la luz de las vecinas sigue al dedo
            touchY = e.getRawY();
            invalidateLit();
            invalidateSelf();
        }

        private void up(View v) {
            touching = false;
            if (touchLight > 0f) lightTo(0f, 350);                      // la luz de las vecinas se apaga despacio
            if (anim != null) anim.cancel();
            final float ox = offX, oy = offY, s0 = stretch, e0 = expand, g0 = glow;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(550);
            anim.setInterpolator(new android.view.animation.LinearInterpolator());   // el tiempo es lineal: la física la pone la fórmula
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    float f = va.getAnimatedFraction();
                    // Muelle amortiguado con bamboleo: 1 - progreso = e^(-6t)·cos(4πt). Parte de 1,
                    // cruza el 0 y pasa al otro lado (2 oscilaciones visibles) mientras se apaga.
                    // Mismo factor para el desplazamiento y el estiramiento; sin objetos por fotograma.
                    float k = (float) (Math.exp(-6.0 * f) * Math.cos(4.0 * Math.PI * f));
                    float d = 1f - DECEL.getInterpolation(Math.min(1f, f * 1.22f));   // hinchado y brillo se apagan como antes (450 ms)
                    offX = ox * k;
                    offY = oy * k;
                    stretch = s0 * k;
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
            // Si otro (HyperOS) cambió la translación después de nuestro desplazamiento de rejilla,
            // la base es la suya más el nuestro.
            if ((lsX != 0f || lsY != 0f) && !(Math.abs(baseTx - lastTx) < 0.5f && Math.abs(baseTy - lastTy) < 0.5f)) {
                baseTx += lsX;
                baseTy += lsY;
            }
            based = true;
        }

        /** El único sitio que pone la translación mientras hay toque: base + goma propia. */
        private void applyTranslation(View v) {
            if (v == null || !based) return;
            v.setTranslationX(baseTx + offX);
            v.setTranslationY(baseTy + offY);
        }

        /** Si no queda nada en marcha, devuelve la vista a su base y olvida la base; si no, reaplica. */
        private void idle(View v) {
            if (v == null) return;
            if (holding || touching) {
                applyTranslation(v);
            } else if (based) {
                v.setTranslationX(baseTx);
                v.setTranslationY(baseTy);
                lastTx = baseTx;
                lastTy = baseTy;
                based = false;
            }
        }

        /**
         * Si otro (HyperOS) ha cambiado la translación de la tecla en reposo, se vuelve a sumar
         * nuestro desplazamiento de rejilla encima de la suya. Con toque en curso no se hace nada
         * (ensureBase/applyTranslation ya llevan la cuenta), así no se suma dos veces. Barato:
         * dos comparaciones cuando no hay cambios. Hilo principal.
         */
        void followForeign(View v) {
            if (based || (lsX == 0f && lsY == 0f) || Float.isNaN(lastTx)) return;
            float cx = v.getTranslationX(), cy = v.getTranslationY();
            if (Math.abs(cx - lastTx) < 0.5f && Math.abs(cy - lastTy) < 0.5f) return;
            lastTx = cx + lsX;
            lastTy = cy + lsY;
            v.setTranslationX(lastTx);
            v.setTranslationY(lastTy);
        }

        /**
         * Modo iOS: pone el desplazamiento de rejilla de la tecla (su translación extra para caer en
         * la rejilla) y el radio fijo de su círculo. Solo se deshace lo que pusimos nosotros: si la
         * translación ya no es la que dejamos, se toma la actual como original. (0, 0, 0) lo quita
         * todo. Hilo principal.
         */
        void setGridShift(View v, float tx, float ty, float rLocal) {
            boolean grew = iosR != rLocal;
            iosR = rLocal;
            if (rLocal > 0f) {
                // El círculo sobresale de la celda: ni la tecla ni sus hijos deben recortarlo.
                v.setClipToOutline(false);
                if (v instanceof ViewGroup) ((ViewGroup) v).setClipChildren(false);
            }
            if (based) {
                baseTx += tx - lsX;
                baseTy += ty - lsY;
                lsX = tx;
                lsY = ty;
                applyTranslation(v);
            } else {
                float cx = v.getTranslationX(), cy = v.getTranslationY();
                boolean ours = (lsX != 0f || lsY != 0f) && Math.abs(cx - lastTx) < 0.5f && Math.abs(cy - lastTy) < 0.5f;
                float ox = ours ? cx - lsX : cx, oy = ours ? cy - lsY : cy;
                if (Math.abs(ox + tx - cx) > 0.01f) v.setTranslationX(ox + tx);
                if (Math.abs(oy + ty - cy) > 0.01f) v.setTranslationY(oy + ty);
                lastTx = ox + tx;
                lastTy = oy + ty;
                lsX = tx;
                lsY = ty;
            }
            if (grew) invalidateSelf();
        }

        // ---- Luz en las vecinas ----

        /**
         * Al pulsar esta tecla: se calcula una sola vez la lista de vecinas (las del mismo bloque,
         * con referencia débil) y la luz del dedo sube en 80 ms. Hilo principal.
         */
        private void lightDown(View v, MotionEvent e) {
            if (bloom <= 0f || !enabled) return;
            View block = blockOf(v);
            if (block == null) return;
            touchX = e.getRawX();
            touchY = e.getRawY();
            lightTo(1f, 80);                                            // primero: cancelar una luz anterior puede vaciar la lista
            ArrayList<WeakReference<View>> list = new ArrayList<>();
            for (View o : DECORATED) {
                if (o != v && o.isShown() && blockOf(o) == block && keyGlass(o) != null) {
                    list.add(new WeakReference<>(o));
                }
            }
            litKeys = list;
            litBlock = new WeakReference<>(block);
        }

        /** Al apagar el módulo: corta todo y devuelve la tecla a su sitio. */
        void release(View v) {
            touching = false;
            if (anim != null) anim.cancel();
            viewRef = new WeakReference<>(v);
            lightOff();
            settle();
            setGridShift(v, 0f, 0f, 0f);                                // fuera la rejilla de iOS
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
            float gl = glow * lt;                                       // brillo del toque propio (con luz bajo el dedo)
            float glT = gl;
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
            if (Math.abs(s) > 0.001f) {
                // Gota de cristal líquido: eje del dedo × (1+s), perpendicular × 1/√(1+s) (el área
                // se conserva). La translación de la vista ya adelanta el centro 0,65·f, así que
                // aquí solo se escala sobre el centro. Se gira al ángulo del dedo, se transforma y
                // se des-gira para que el resto del dibujo siga con los ejes de la pantalla.
                float sc = Math.max(0.5f, 1f + s);
                c.rotate(angle);
                c.scale(sc, (float) (1.0 / Math.sqrt(sc)));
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
                float a = 0.16f + 0.28f * gl;                          // 0,40 - 30 %
                fill.setColor(((int) (Math.min(1f, a) * 255f) << 24) | 0xFFFFFF);
                c.drawCircle(0f, 0f, r, fill);
                drawLight(c, r, cx, cy, grow, s, glT);
                rim.setAlpha((int) (Math.min(1f, 0.85f * (1f + gl)) * 255f));
                c.drawCircle(0f, 0f, r - rim.getStrokeWidth() / 2f, rim);
            }
            drawNeighbourLight(c, hv, r, cx, cy, grow);
            c.restore();
        }

        /**
         * Luz del dedo de OTRA tecla sobre esta: un degradado radial blanco centrado en el dedo
         * (radio 2,2 diámetros), recortado al círculo, más un anillo fino en el borde con el mismo
         * degradado. Así la tecla se ilumina más por el lado que mira al dedo, y su canto brilla
         * cerca de él, como en iOS. Sin objetos nuevos: un shader fijo movido con una matriz.
         * Canvas ya en el centro del círculo.
         */
        private void drawNeighbourLight(Canvas c, View hv, float r, float cx, float cy, float grow) {
            float tl = touchLight;
            if (tl <= 0.001f || bloom <= 0f || !enabled || hv == null || touching || holding) return;
            WeakReference<View> lb = litBlock;
            View blk = lb == null ? null : lb.get();
            if (blk == null || blockOf(hv) != blk) return;              // solo las del mismo bloque
            // El dedo (pantalla) a coordenadas locales de la vista, deshaciendo la escala acumulada.
            hv.getLocationOnScreen(loc);
            chainScale(hv, acc);
            float sx = acc[0] > 0.01f ? acc[0] : 1f, sy = acc[1] > 0.01f ? acc[1] : 1f;
            float fx = ((touchX - loc[0]) / sx - cx) / grow;
            float fy = ((touchY - loc[1]) / sy - cy) / grow;
            float k = tl * Math.max(0f, Math.min(1.5f, bloom));
            float lr = 2.2f * 2f * r;                                   // alcance: 2,2 diámetros
            nbM.setScale(lr, lr);
            nbM.postTranslate(fx, fy);
            nbShader.setLocalMatrix(nbM);
            nbFill.setAlpha((int) (Math.min(1f, 0.34f * k) * 255f));            // vecinas: 0,45 - 25 %
            c.drawCircle(0f, 0f, r, nbFill);
            nbRing.setAlpha((int) (Math.min(1f, 0.675f * k) * 255f));
            c.drawCircle(0f, 0f, r - nbRing.getStrokeWidth() / 2f, nbRing);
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
                fill.setColor(((int) (Math.min(1f, 0.245f * gl) * 255f) << 24) | 0xFFFFFF);   // brillo del toque: 0,35 - 30 %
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
            // Se llama en cada fotograma de cada tecla, y GlassLook.current() crea un objeto:
            // se guarda el resultado y solo se rehace si cambian los ajustes, el radio o la refracción.
            if (cachedParams != null && cachedParamsVer == tuneVersion && cachedParamsR == rDp && cachedParamsRefr == refr) {
                return cachedParams;
            }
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
            cachedParams = p;
            cachedParamsVer = tuneVersion;
            cachedParamsR = rDp;
            cachedParamsRefr = refr;
            return p;
        }

        private GlassLook.Params cachedParams;
        private int cachedParamsVer;
        private float cachedParamsR, cachedParamsRefr;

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
            boolean deformed = Math.abs(s) > 0.001f;
            if (deformed) {
                // Inversa de la gota: la escala de cada eje (el centro ya no se adelanta aquí).
                float sc = Math.max(0.5f, 1f + s);
                ux = ux / sc;
                uy *= (float) Math.sqrt(sc);
            }
            float lx2 = ux * cos - uy * sin, ly2 = ux * sin + uy * cos; // volver a girar +ángulo
            if (!deformed) {
                lx2 = px / grow;
                ly2 = py / grow;
            }
            float lr = 0.9f * r;
            lightM.setScale(lr, lr);
            lightM.postTranslate(lx2, ly2);
            lightPaint.getShader().setLocalMatrix(lightM);
            lightPaint.setAlpha((int) (Math.min(1f, 0.315f * gl) * 255f));       // 0,45 - 30 %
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
