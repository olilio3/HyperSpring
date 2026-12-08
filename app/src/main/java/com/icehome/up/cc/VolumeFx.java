package com.icehome.up.cc;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseIntArray;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;

import com.icehome.up.telon.Log;
import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

import java.lang.ref.WeakReference;

/**
 * Barra de volumen como en el iPhone (ajuste {@code telon_volume_ios}).
 *
 * <p>Cómo se mueve (todo con muelles, sin duraciones fijas; ver docs/DISENO.md 1.1 y 1.2):
 * <ul>
 * <li><b>Entrada:</b> la barra nace pegada al borde, del lado de los botones, estrecha y un poco
 * más baja, y se despega hacia dentro con un muelle que rebota apenas.</li>
 * <li><b>Cada pulsación:</b> el botón la «empuja»: se ensancha un poco y se mete hacia dentro, y
 * una luz blanca suave sale del borde por el lado del botón y se apaga al cruzar la barra.</li>
 * <li><b>En el tope</b> (máximo o mínimo): vibración corta y la barra se estira hacia ese lado
 * como una goma (cada pulsación de más, un poco menos), adelgazando para conservar su
 * «volumen»; al dejar de pulsar vuelve con el muelle.</li>
 * <li><b>Salida:</b> mientras HyperOS la desvanece, se vuelve a meter en el borde al mismo ritmo
 * (se usa su propio desvanecido como avance, así nunca van a destiempo).</li>
 * </ul>
 *
 * <p>Por qué es barato: solo se cambian propiedades de dibujo (escala, posición, pivote) de un
 * contenedor que HyperOS no anima ({@code volume_dialog_container}); nada se vuelve a medir ni a
 * colocar. La luz es un dibujo en la capa de encima de la cápsula, solo mientras dura.
 *
 * <p>Las piezas se buscan por su nombre de recurso (estables), no por el nombre de las clases. Si
 * no aparecen, no se hace nada. Con el panel ampliado (varias barras) no se toca nada.
 */
public final class VolumeFx {

    /** Lo asigna telon.Tune.reload. */
    public static volatile boolean enabled = false;
    /** Vibrar en el tope (ajuste {@code telon_volume_haptic}). */
    public static volatile boolean haptics = true;
    /** Cuánto se estira en el tope (ajuste {@code telon_volume_stretch}; 1 = como iOS). */
    public static volatile float stretch = 1f;
    /** Tamaño respecto a la barra de HyperOS (ajuste {@code telon_volume_size}). */
    public static volatile float size = 0.82f;
    /** Esconder los botones de silencio y no molestar (ajuste {@code telon_volume_hide_buttons}). */
    public static volatile boolean hideButtons = true;
    /**
     * Hasta cuándo (uptime) no se hace nada: los primeros segundos tras arrancar la interfaz son
     * los más delicados (3.10.39, tras dos bucles de reinicio con la 3.10.38).
     */
    private static long armedAt;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static int errors;

    // Piezas del panel (débiles: la ventana puede rehacerse).
    private static WeakReference<View> rootRef, dialogRef, containerRef, columnsRef, columnRef, shadowRef, ringerRef, pillRef;
    /** Lo que había antes de tocarlo, para dejarlo igual al apagar. */
    private static android.view.ViewOutlineProvider pillOld;
    private static boolean pillOldClip, ringerHidden;

    public static void install(ClassLoader cl) throws ClassNotFoundException {
        armedAt = SystemClock.uptimeMillis() + 20_000;
        // 1. La ventana del volumen: se reconoce al añadirse (título o pieza «volume_dialog»).
        Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
        XposedBridge.hookAllMethods(wmg, "addView", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (p.args.length < 2 || !(p.args[0] instanceof View)
                            || !(p.args[1] instanceof WindowManager.LayoutParams)) return;
                    String title = String.valueOf(((WindowManager.LayoutParams) p.args[1]).getTitle());
                    // Solo el panel del volumen: el aviso de «volumen alto» y otras ventanas con
                    // «volume» en el título no son la barra (antes se enganchaban también).
                    if (!title.contains("VolumePanel")) return;
                    watch((View) p.args[0], title);
                } catch (Throwable t) {
                    fail("ventana", t);
                }
            }
        });
        // 2. Cada pulsación de las teclas de volumen: el sistema avisa al controlador del panel
        // aunque el volumen no cambie (en el tope). Es la clase de Android de serie.
        boolean keys = false;
        for (String n : new String[]{"com.android.systemui.volume.VolumeDialogControllerImpl$VC",
                "com.android.systemui.miui.volume.MiuiVolumeDialogControllerImpl$VC"}) {
            Class<?> c = XposedHelpers.findClassIfExists(n, cl);
            if (c == null) continue;
            if (!XposedBridge.hookAllMethods(c, "volumeChanged", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!enabled || p.args.length < 1 || !(p.args[0] instanceof Integer)) return;
                        final int stream = (Integer) p.args[0];
                        MAIN.post(new Runnable() {     // llega por binder: al hilo principal
                            @Override
                            public void run() {
                                onKey(stream);
                            }
                        });
                    } catch (Throwable t) {
                        fail("aviso de tecla", t);
                    }
                }
            }).isEmpty()) keys = true;
        }
        Log.i("volumen como iPhone: " + (keys ? "listo" : "listo, pero sin aviso de las teclas (solo entrada y salida)"));
    }

    // ------------------------------------------------------------------ la ventana

    private static void watch(final View root, String title) {
        if (rootRef != null && rootRef.get() == root) return;
        rootRef = new WeakReference<>(root);
        final ViewTreeObserver.OnPreDrawListener pre = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                try {
                    onPreDrawPanel();
                } catch (Throwable t) {
                    fail("fotograma", t);
                }
                return true;
            }
        };
        root.getViewTreeObserver().addOnPreDrawListener(pre);
        // Los listeners del ViewTreeObserver se pierden si la ventana se quita y se vuelve a poner.
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                try {
                    v.getViewTreeObserver().removeOnPreDrawListener(pre);
                    v.getViewTreeObserver().addOnPreDrawListener(pre);
                } catch (Throwable t) {
                    fail("ventana de nuevo", t);
                }
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            hidden();
                        } catch (Throwable t) {
                            fail("ventana quitada", t);
                        }
                    }
                });
            }
        });
        Log.i("volumen como iPhone: ventana «" + title + "»");
    }

    /** Busca las piezas por su nombre de recurso. */
    private static boolean findParts(View root) {
        View dialog = byName(root, "volume_dialog", 0);
        if (dialog == null) return false;
        View container = byName(dialog, "volume_dialog_container", 0);
        if (container == null) container = dialog instanceof ViewGroup && ((ViewGroup) dialog).getChildCount() > 0
                ? ((ViewGroup) dialog).getChildAt(0) : null;
        if (container == null) return false;
        View collapsed = byName(dialog, "volume_dialog_column_collapsed", 0);
        View column = null;
        if (collapsed instanceof ViewGroup) column = visibleByName((ViewGroup) collapsed, "volume_column_view", 0);
        dialogRef = new WeakReference<>(dialog);
        containerRef = new WeakReference<>(container);
        columnsRef = new WeakReference<>(byName(dialog, "volume_dialog_columns", 0));
        columnRef = new WeakReference<>(column);
        shadowRef = new WeakReference<>(byName(root, "shadow", 0));
        ringerRef = new WeakReference<>(byName(dialog, "miui_volume_ringer_layout", 0));
        // La barra entera (cápsula, icono y cristal) es el padre de la cápsula.
        View pill = column != null && column.getParent() instanceof View ? (View) column.getParent() : null;
        View oldPill = pillRef == null ? null : pillRef.get();
        if (oldPill != null && oldPill != pill) unround(oldPill);
        pillRef = new WeakReference<>(pill);
        return true;
    }

    private static View byName(View v, String name, int depth) {
        if (v.getId() != View.NO_ID) {
            try {
                if (name.equals(v.getResources().getResourceEntryName(v.getId()))) return v;
            } catch (Throwable ignored) {
            }
        }
        if (v instanceof ViewGroup && depth < 20) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = byName(g.getChildAt(i), name, depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    /** La primera pieza con ese nombre que se ve y tiene tamaño (hay una por cada tipo de volumen). */
    private static View visibleByName(ViewGroup g, String name, int depth) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            View r = byName(c, name, depth + 1);
            if (r != null && r.getWidth() > 0 && r.isShown()) return r;
        }
        return null;
    }

    // ------------------------------------------------------------------ estado

    private static boolean shown;
    /** Transparencia máxima vista en esta aparición (para saber cuándo empieza a desvanecerse). */
    private static float peak;
    /** Avance de la salida, de 0 (a la vista) a 1 (desvanecida). */
    private static float retract;
    private static long shownAt;
    /** Lado de los botones: +1 derecha, -1 izquierda. */
    private static int side = 1;

    private static void onPreDrawPanel() {
        View root = rootRef == null ? null : rootRef.get();
        if (root == null) return;
        if (!enabled || SystemClock.uptimeMillis() < armedAt) {
            if (shown) hidden();
            restore();
            return;
        }
        View dialog = dialogRef == null ? null : dialogRef.get();
        if (dialog == null || !dialog.isAttachedToWindow() || dialog.getRootView() != root) {
            if (!findParts(root)) return;
            dialog = dialogRef.get();
        }
        View columns = columnsRef.get();
        boolean expanded = columns instanceof ViewGroup && ((ViewGroup) columns).getChildCount() > 0
                && columns.getVisibility() == View.VISIBLE;
        float a = alphaChain(dialog, root);
        boolean now = dialog.isShown() && dialog.getWidth() > 0 && a > 0.02f && !expanded;
        if (now && !shown) {
            shown = true;
            findParts(root);                           // la barra visible puede ser otra (otro tipo de volumen)
            entry();
            dialog = dialogRef.get();
            if (dialog == null) return;
        } else if (!now && shown) {
            hidden();
            return;
        }
        if (!shown) return;
        // Botones de silencio y no molestar: se esconden antes de dibujarse (sin hueco, porque
        // INVISIBLE guarda su sitio y no recibe toques). HyperOS los vuelve a poner visibles.
        View ringer = ringerRef == null ? null : ringerRef.get();
        if (ringer != null) {
            if (hideButtons && ringer.getVisibility() == View.VISIBLE) {
                ringer.setVisibility(View.INVISIBLE);
                ringerHidden = true;
            } else if (!hideButtons && ringerHidden) {
                ringer.setVisibility(View.VISIBLE);
                ringerHidden = false;
            }
        }
        // Salida: HyperOS la desvanece; se usa ese mismo avance para meterla en el borde.
        if (a > peak) peak = a;
        float r = peak > 0.05f && a < peak - 0.02f ? 1f - a / peak : 0f;
        if (r != retract) {
            retract = r;
            apply();
        }
    }

    /** Transparencia efectiva de la pieza (la suya por la de sus padres). */
    private static float alphaChain(View v, View root) {
        float a = 1f;
        for (View x = v; x != null; ) {
            a *= x.getAlpha();
            if (x == root) break;
            x = x.getParent() instanceof View ? (View) x.getParent() : null;
        }
        return a;
    }

    private static void entry() {
        View c = containerRef.get();
        View d = dialogRef.get();
        if (c == null || d == null) return;
        int[] at = new int[2];
        d.getLocationOnScreen(at);
        int sw = d.getResources().getDisplayMetrics().widthPixels;
        side = at[0] + d.getWidth() / 2 > sw / 2 ? 1 : -1;
        shownAt = SystemClock.uptimeMillis();
        peak = 0f;
        retract = 0f;
        round(pillRef == null ? null : pillRef.get());
        float w = Math.max(1, c.getWidth());
        // Nace pegada al borde: estrecha, algo más baja y desplazada hacia fuera.
        SX.set(0.32f, 0f);
        SY.set(0.86f, 0f);
        TX.set(0.5f * w, 0f);
        STR.set(0f, 0f);
        PUSH.set(0f, 0f);
        SX.target = SY.target = 1f;
        TX.target = 0f;
        STR.target = 0f;
        limitPushes = 0;
        glowT = -1f;
        animate();
    }

    private static void hidden() {
        shown = false;
        retract = 0f;
        SX.set(1f, 0f);
        SY.set(1f, 0f);
        TX.set(0f, 0f);
        STR.set(0f, 0f);
        PUSH.set(0f, 0f);
        glowT = -1f;
        running = false;
        Choreographer.getInstance().removeFrameCallback(FRAME);
        reset(containerRef);
        reset(shadowRef);
        View col = columnRef == null ? null : columnRef.get();
        if (col != null) col.getOverlay().remove(GLOW);
    }

    private static void reset(WeakReference<View> r) {
        View v = r == null ? null : r.get();
        if (v == null) return;
        v.setScaleX(1f);
        v.setScaleY(1f);
        v.setTranslationY(0f);
        if (v == (containerRef == null ? null : containerRef.get())) v.setTranslationX(0f);
    }

    /** Bordes redondos del todo (píldora), recortando la barra entera con su cristal. */
    private static final android.view.ViewOutlineProvider PILL = new android.view.ViewOutlineProvider() {
        @Override
        public void getOutline(View v, android.graphics.Outline o) {
            try {
                int w = v.getWidth(), h = v.getHeight();
                o.setRoundRect(0, 0, w, h, Math.min(w, h) / 2f);
            } catch (Throwable t) {
                fail("forma", t);
            }
        }
    };

    private static void round(View pill) {
        if (pill == null || pill.getOutlineProvider() == PILL) return;
        pillOld = pill.getOutlineProvider();
        pillOldClip = pill.getClipToOutline();
        pill.setOutlineProvider(PILL);
        pill.setClipToOutline(true);
    }

    private static void unround(View pill) {
        if (pill == null || pill.getOutlineProvider() != PILL) return;
        pill.setOutlineProvider(pillOld != null ? pillOld : android.view.ViewOutlineProvider.BACKGROUND);
        pill.setClipToOutline(pillOldClip);
    }

    /** Apagado: todo como lo deja HyperOS. */
    private static void restore() {
        unround(pillRef == null ? null : pillRef.get());
        View ringer = ringerRef == null ? null : ringerRef.get();
        if (ringer != null && ringerHidden) ringer.setVisibility(View.VISIBLE);
        ringerHidden = false;
    }

    // ------------------------------------------------------------------ teclas

    private static final SparseIntArray LAST = new SparseIntArray();
    private static int limitPushes, limitDir;
    private static long lastLimitMs;

    /** Última tecla de volumen atendida (para achacar un cierre de SystemUI a la barra). */
    private static volatile long lastKeyMs;

    /** True si la barra atendió una tecla hace menos de 3 s (lo mira el vigilante de cierres). */
    public static boolean busyRecently() {
        return enabled && lastKeyMs > 0 && SystemClock.uptimeMillis() - lastKeyMs < 3000;
    }

    private static void onKey(int stream) {
        lastKeyMs = SystemClock.uptimeMillis();
        try {
            View root = rootRef == null ? null : rootRef.get();
            if (root == null) return;
            AudioManager am = (AudioManager) root.getContext().getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int idx = am.getStreamVolume(stream), max = am.getStreamMaxVolume(stream);
            int min = android.os.Build.VERSION.SDK_INT >= 28 ? am.getStreamMinVolume(stream) : 0;
            int last = LAST.get(stream, Integer.MIN_VALUE);
            LAST.put(stream, idx);
            // La primera pulsación abre el panel: ya se mueve con la entrada.
            if (!shown || SystemClock.uptimeMillis() - shownAt < 160) return;
            if (last == Integer.MIN_VALUE || idx != last) {
                int dir = last == Integer.MIN_VALUE ? 0 : (idx > last ? 1 : -1);
                limitPushes = 0;
                push(dir);
                if ((idx == max && dir > 0) || (idx == min && dir < 0)) haptic();   // acaba de llegar al tope
            } else if (idx >= max || idx <= min) {
                // Una línea por tope y aparición del panel: si SystemUI se cae, el registro dice
                // si llegó hasta aquí (3.10.42, buscando el cierre en el tope).
                if (limitPushes == 0) Log.i("volumen como iPhone: tope " + (idx >= max ? "arriba" : "abajo")
                        + " (flujo " + stream + ", " + idx + " de " + min + "-" + max + ")");
                limit(idx >= max ? 1 : -1);
            } else {
                push(0);
            }
        } catch (Throwable t) {
            fail("tecla", t);
        }
    }

    /** El botón empuja la barra: se ensancha y se mete un poco hacia dentro; luz desde el borde. */
    private static void push(int dir) {
        View c = containerRef == null ? null : containerRef.get();
        if (c == null) return;
        float w = Math.max(1, c.getWidth());
        PUSH.vel += 2.2f;                              // ensanche ≈ 6 % en el pico
        TX.vel -= 3.2f * w;                            // hacia dentro ≈ 10 % del ancho
        glow(dir);
        animate();
    }

    /** Pulsación de más en el tope: se estira como una goma hacia ese lado. */
    private static void limit(int dir) {
        long now = SystemClock.uptimeMillis();
        if (dir != limitDir || now - lastLimitMs > 900) limitPushes = 0;
        limitDir = dir;
        lastLimitMs = now;
        limitPushes++;
        // Goma: cada pulsación estira menos (se acerca a un máximo sin llegar).
        float s = 0.11f * stretch * (1f - (float) Math.exp(-0.75f * limitPushes));
        STR.target = s;
        STR.vel += 1.2f * stretch;
        View c = containerRef == null ? null : containerRef.get();
        if (c != null) TX.vel -= 1.5f * Math.max(1, c.getWidth());
        haptic();
        glow(dir);
        MAIN.removeCallbacks(RELEASE);
        MAIN.postDelayed(RELEASE, 380);
        animate();
    }

    private static final Runnable RELEASE = new Runnable() {
        @Override
        public void run() {
            // Ojo: dentro de un Runnable, «run()» a secas es este mismo método, no el de la
            // clase. Así se llamaba a sí mismo sin fin y SystemUI se cerraba (StackOverflowError)
            // 380 ms después de pulsar en el tope. Por eso el método de la clase se llama animate().
            try {
                STR.target = 0f;
                limitPushes = 0;
                animate();
            } catch (Throwable t) {
                fail("soltar", t);
            }
        }
    };

    private static long lastHapticMs;
    private static android.os.Vibrator vibrator;

    /**
     * Un tic corto en el tope. Antes usaba View.performHapticFeedback desde la ventana del
     * volumen: esa llamada la atiende el núcleo del sistema (system_server) y, al llegar al
     * tope, el móvil se reiniciaba; nuestro try/catch no puede proteger otro proceso. Ahora se
     * pide la vibración directamente al Vibrator, como hace el launcher (Haptics.java), como
     * mucho una vez cada 150 ms y siempre dentro de try/catch.
     */
    private static void haptic() {
        if (!haptics) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastHapticMs < 150) return;
        lastHapticMs = now;
        try {
            View c = rootRef == null ? null : rootRef.get();
            if (c == null) return;
            Context ctx = c.getContext();
            if (android.provider.Settings.System.getInt(ctx.getContentResolver(),
                    android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) return;
            if (vibrator == null) vibrator = ctx.getSystemService(android.os.Vibrator.class);
            android.os.Vibrator v = vibrator;
            if (v == null || !v.hasVibrator()) return;
            v.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_TICK));
        } catch (Throwable t) {
            haptics = false;   // si falla una vez, no se vuelve a intentar hasta recargar ajustes
            Log.e("volumen: vibración", t);
        }
    }

    // ------------------------------------------------------------------ muelles y fotogramas

    /** Muelle sencillo (masa 1). */
    private static final class Spring {
        float value, vel, target;
        final float k, c;

        Spring(float stiffness, float dampingRatio) {
            k = stiffness;
            c = 2f * dampingRatio * (float) Math.sqrt(stiffness);
        }

        void set(float v, float velocity) {
            value = v;
            vel = velocity;
        }

        /** Avanza dt segundos (en pasos pequeños: estable con cualquier refresco). */
        boolean step(float dt) {
            int n = Math.max(1, (int) Math.ceil(dt / 0.004f));
            float h = dt / n;
            for (int i = 0; i < n; i++) {
                float acc = -k * (value - target) - c * vel;
                vel += acc * h;
                value += vel * h;
            }
            if (Math.abs(value - target) < 0.0005f && Math.abs(vel) < 0.005f) {
                value = target;
                vel = 0f;
                return false;
            }
            return true;
        }
    }

    // Entrada: rebote apenas visible (como iOS). Empujón: más vivo. Goma: más blanda.
    private static final Spring SX = new Spring(380f, 0.72f), SY = new Spring(380f, 0.78f), TX = new Spring(380f, 0.74f);
    private static final Spring PUSH = new Spring(520f, 0.55f), STR = new Spring(300f, 0.7f);

    private static boolean running;
    private static long lastFrameNs;

    private static void animate() {
        if (running) return;
        running = true;
        lastFrameNs = 0;
        Choreographer.getInstance().postFrameCallback(FRAME);
    }

    private static final Choreographer.FrameCallback FRAME = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long ns) {
            try {
                if (!running) return;
                float dt = lastFrameNs == 0 ? 1f / 60f : Math.min(1f / 24f, (ns - lastFrameNs) / 1e9f);
                lastFrameNs = ns;
                boolean more = SX.step(dt);
                more |= SY.step(dt);
                more |= TX.step(dt);
                more |= PUSH.step(dt);
                more |= STR.step(dt);
                if (glowT >= 0f) {
                    glowT += dt / GLOW_S;
                    if (glowT >= 1f) {
                        glowT = -1f;
                        View col = columnRef == null ? null : columnRef.get();
                        if (col != null) col.getOverlay().remove(GLOW);
                    } else {
                        GLOW.invalidateSelf();
                        more = true;
                    }
                }
                apply();
                if (more && shown) Choreographer.getInstance().postFrameCallback(this);
                else running = false;
            } catch (Throwable t) {
                running = false;
                fail("muelle", t);
            }
        }
    };

    /** Pone la forma actual en el contenedor (y la sombra). */
    private static void apply() {
        View c = containerRef == null ? null : containerRef.get();
        if (c == null) return;
        float w = c.getWidth(), h = c.getHeight();
        if (w <= 0 || h <= 0) return;
        float r = retract;
        float s = Math.max(-0.05f, STR.value);
        // PUSH llega a ≈ 0,05 en el pico del empujón: un 5 % más ancha.
        float sx = SX.value * (1f + PUSH.value) * (1f - 0.4f * s) * (1f - 0.62f * r);
        float sy = SY.value * (1f + s) * (1f - 0.14f * r);
        float k = Math.max(0.5f, Math.min(1f, size));    // más pequeña, como la de iOS
        sx *= k;
        sy *= k;
        // Pivote en el borde de los botones: crece y se encoge desde ahí.
        float px = side > 0 ? w : 0f, py = h / 2f;
        // La goma estira solo hacia el lado del tope: se compensa con un desplazamiento.
        float ty = -limitDir * s * h / 2f;
        float tx = side * (TX.value + r * 0.42f * w);
        c.setPivotX(px);
        c.setPivotY(py);
        c.setScaleX(sx);
        c.setScaleY(sy);
        c.setTranslationX(tx);
        c.setTranslationY(ty);
        // La sombra (pieza aparte, detrás) sigue la misma forma; su desplazamiento lateral es de HyperOS.
        View sh = shadowRef == null ? null : shadowRef.get();
        if (sh != null && sh.getWidth() > 0) {
            int[] a = new int[2], b = new int[2];
            c.getLocationInWindow(a);
            sh.getLocationInWindow(b);
            // Con escala puesta, la posición en la ventana ya la incluye: se usa la del diseño.
            float cl = c.getLeft(), ct = c.getTop();
            for (View p = (View) c.getParent(); p != null && p != sh.getParent(); p = p.getParent() instanceof View ? (View) p.getParent() : null) {
                cl += p.getLeft();
                ct += p.getTop();
            }
            sh.setPivotX(cl + px - sh.getLeft());
            sh.setPivotY(ct + py - sh.getTop());
            sh.setScaleX(sx);
            sh.setScaleY(sy);
            sh.setTranslationY(ty);
        }
    }

    // ------------------------------------------------------------------ luz del empujón

    private static final float GLOW_S = 0.5f;
    private static float glowT = -1f;
    private static int glowDir;

    private static void glow(int dir) {
        View col = columnRef == null ? null : columnRef.get();
        if (col == null || col.getWidth() <= 0) return;
        glowDir = dir;
        GLOW.setBounds(0, 0, col.getWidth(), col.getHeight());
        if (glowT < 0f) col.getOverlay().add(GLOW);
        glowT = 0f;
    }

    /**
     * Luz blanca que sale del borde de los botones y cruza la cápsula apagándose. Recortada a la
     * forma de píldora para no salirse de la barra.
     */
    private static final Drawable GLOW = new Drawable() {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clip = new Path();
        private final RectF rect = new RectF();

        @Override
        public void draw(Canvas canvas) {
            // Se dibuja dentro del dibujo de HyperOS: un error aquí cerraría SystemUI entera.
            try {
                drawGlow(canvas);
            } catch (Throwable t) {
                glowT = -1f;
                fail("luz", t);
            }
        }

        private void drawGlow(Canvas canvas) {
            float t = glowT;
            if (t < 0f || t >= 1f) return;
            float w = getBounds().width(), h = getBounds().height();
            if (w <= 0 || h <= 0) return;
            float e = 1f - (1f - t) * (1f - t) * (1f - t);        // sale rápido y frena
            float fade = (1f - t) * (1f - t);
            float cx = side > 0 ? w : 0f;
            float cy = glowDir > 0 ? h * 0.3f : glowDir < 0 ? h * 0.7f : h * 0.5f;
            float rad = Math.max(1f, (0.25f + 1.1f * e) * h);
            int a = Math.round(110 * fade);
            paint.setShader(new RadialGradient(cx, cy, rad,
                    new int[]{(a << 24) | 0xFFFFFF, ((a / 3) << 24) | 0xFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            rect.set(0, 0, w, h);
            float rr = Math.min(w, h) / 2f;
            clip.reset();
            clip.addRoundRect(rect, rr, rr, Path.Direction.CW);
            int save = canvas.save();
            canvas.clipPath(clip);
            canvas.drawRect(rect, paint);
            canvas.restoreToCount(save);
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
    };

    // ------------------------------------------------------------------ fallos

    /** Un fallo se anota; si se repite, se apaga sola (nunca debe tumbar SystemUI). */
    private static void fail(String where, Throwable t) {
        errors++;
        if (errors <= 3) Log.e("volumen como iPhone: " + where, t);
        if (errors >= 5 && enabled) {
            enabled = false;
            Log.i("volumen como iPhone: apagado tras varios fallos");
            try {
                hidden();
            } catch (Throwable ignored) {
            }
        }
    }

    private VolumeFx() {
    }
}
