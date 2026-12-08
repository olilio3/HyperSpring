package com.icehome.up.cc;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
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
 * <li><b>Cada pulsación:</b> el botón la «empuja»: se ensancha un poco y se mete hacia dentro.</li>
 * <li><b>En reposo</b> (algo más de un segundo sin pulsar): se queda en una línea fina pegada al
 * borde y el icono se apaga, como en iOS; otra pulsación o arrastrarla la vuelve ancha.</li>
 * <li><b>En el tope</b> (máximo o mínimo): vibración corta, el altavoz tiembla y la barra se
 * estira hacia ese lado como una goma (cada pulsación de más, un poco menos), adelgazando para
 * conservar su «volumen»; al dejar de pulsar vuelve con el muelle.</li>
 * <li><b>Salida:</b> mientras HyperOS la desvanece, se vuelve a meter en el borde al mismo ritmo
 * (se usa su propio desvanecido como avance, así nunca van a destiempo).</li>
 * </ul>
 *
 * <p>Por qué es barato: solo se cambian propiedades de dibujo (escala, posición, pivote) de un
 * contenedor que HyperOS no anima ({@code volume_dialog_container}); nada se vuelve a medir ni a
 * colocar (el icono solo cambia su transparencia y su giro).
 *
 * <p>Las piezas se buscan por su nombre de recurso (estables), no por el nombre de las clases. Si
 * no aparecen, no se hace nada. Con el panel ampliado (varias barras) no se toca nada.
 */
public final class VolumeFx {

    /**
     * Cristal propio de la barra (lo pidió el usuario: bastante saturación, poco desenfoque y poca
     * refracción). Valores fijos, sin deslizadores: el resto del cristal sigue con «Cristal líquido».
     */
    // 3.10.53: más refracción, lupa y dispersión. Con 6/8 dp el usuario veía «un desenfoque
    // ligero, no cristal líquido»: en una cápsula de unos 50 dp esa lente casi no doblaba nada.
    // 3.10.55: aún «se nota poco»: más lente y lupa, y algo menos de desenfoque.
    static final float GLASS_SAT = 1.85f, GLASS_BLUR_DP = 1.5f, GLASS_REFR = 28f, GLASS_REFR_H = 20f,
            GLASS_CHROMA = 1f, GLASS_MAG = 0.07f;
    /**
     * Opacidad del relleno blanco del deslizador (0-255). Como en iOS, el relleno es una capa
     * blanca translúcida: debajo se sigue viendo el cristal y lo que dobla, también en la parte llena.
     */
    static final int FILL_ALPHA = 140;

    /** ¿Es esta la ventana del volumen y está encendida la barra como iPhone? */
    static boolean ownWindow(View root) {
        View r = rootRef == null ? null : rootRef.get();
        return enabled && r != null && r == root;
    }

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
    /** Sale como una gota pegada al borde (ajuste {@code telon_volume_drop}). */
    public static volatile boolean drop = true;
    /** Ola de luz al aparecer (ajuste {@code telon_volume_wave}, en «Experimental»). */
    public static volatile boolean wave = false;
    /**
     * Hasta cuándo (uptime) no se hace nada: los primeros segundos tras arrancar la interfaz son
     * los más delicados (3.10.39, tras dos bucles de reinicio con la 3.10.38).
     */
    private static long armedAt;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static int errors;

    // Piezas del panel (débiles: la ventana puede rehacerse).
    private static WeakReference<View> rootRef, dialogRef, containerRef, columnsRef, columnRef, shadowRef, ringerRef, pillRef, iconRef;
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
                        final int flags = p.args.length > 1 && p.args[1] instanceof Integer ? (Integer) p.args[1] : -1;
                        final int active = activeStream(p.thisObject);
                        MAIN.post(new Runnable() {     // llega por binder: al hilo principal
                            @Override
                            public void run() {
                                onKey(stream, flags, active);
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
        View oldIcon = iconRef == null ? null : iconRef.get();
        View icon = pill != null ? byName(pill, "volume_column_icon", 0) : null;
        if (oldIcon != null && oldIcon != icon) oldIcon.setRotation(0f);
        iconRef = new WeakReference<>(icon);
        // Lo que se apaga con la barra fina: el icono y lo que cuelga del contenedor sin ser la
        // cápsula (hermanos de la cápsula y de sus padres hasta el contenedor), menos los botones
        // de silencio, que ya se esconden aparte.
        for (Fade f : fades) f.restore();
        fades.clear();
        if (icon != null) fades.add(new Fade(icon));
        // Hasta el panel entero (no solo el contenedor): no se sabe en cuál de los dos van los puntos.
        View ringer = ringerRef.get(), cols = columnsRef.get();
        StringBuilder names = new StringBuilder();
        for (View n = pill; n != null && n != dialog && n.getParent() instanceof ViewGroup; n = (View) n.getParent()) {
            ViewGroup g = (ViewGroup) n.getParent();
            for (int i = 0; i < g.getChildCount(); i++) {
                View ch = g.getChildAt(i);
                if (ch == n || ch == ringer || ch == cols || ch.getVisibility() != View.VISIBLE) continue;
                fades.add(new Fade(ch));
                names.append(names.length() == 0 ? "" : ", ").append(nameOf(ch));
            }
            if (g == dialog) break;
        }
        // Los tres puntos (ampliar el panel): se buscan por su nombre (volume_expand_button, visto
        // en el registro de la 3.10.48; no tiene OnClickListener, así que buscarlos por eso fallaba).
        // Se esconden del todo; el panel completo se abre manteniendo pulsada la barra.
        View expand = byName(dialog, "volume_expand_button", 0);
        for (int i = 0; i < fades.size(); i++) {
            if (fades.get(i).ref.get() == expand) {
                fades.get(i).restore();
                fades.remove(i);
                break;
            }
        }
        View oldExpand = expandRef == null ? null : expandRef.get();
        if (oldExpand != null && oldExpand != expand) showExpand(oldExpand);
        expandRef = new WeakReference<>(expand);
        if (expand != null) names.append(" (botón de ampliar: ").append(nameOf(expand)).append(')');
        // El toque largo puede empezar en el deslizador o en el icono (el icono es otra pieza que
        // se lleva sus toques: al soltar silencia).
        View slider = pill != null ? byName(pill, "volume_column_slider", 0) : null;
        watchLongPress(slider, icon);
        glassFill(slider);
        String list = names.toString();
        if (!list.equals(fadeNames)) {
            fadeNames = list;
            Log.i("volumen como iPhone: piezas que se apagan con la barra fina: " + (list.isEmpty() ? "ninguna" : list));
        }
        return true;
    }

    private static WeakReference<Drawable> fillRef;
    private static int fillOldAlpha = 255;
    private static String fillNote;

    private static WeakReference<View> sliderRef;
    /** El relleno no hace caso de setAlpha: se usa la transparencia de toda la barra deslizante. */
    private static boolean fillByView;
    private static float sliderOldAlpha = 1f;

    /**
     * Relleno del deslizador translúcido (iOS): la capa «progress» del dibujo de la barra se deja
     * al {@link #FILL_ALPHA}. Se hace mutate() antes, para no cambiar otras barras que compartan
     * el mismo dibujo. En la 3.10.53 no se vio translúcido: ahora se vuelve a poner en cada
     * fotograma (HyperOS puede devolverle la opacidad al dibujar), y si el dibujo no hace caso
     * de setAlpha, se baja la de toda la barra deslizante. El registro describe el dibujo entero.
     */
    private static void glassFill(View slider) {
        try {
            sliderRef = new WeakReference<>(slider);
            Drawable fill = null;
            StringBuilder what = new StringBuilder();
            if (slider instanceof android.widget.ProgressBar) {
                Drawable pd = ((android.widget.ProgressBar) slider).getProgressDrawable();
                if (pd != null) pd = pd.mutate();
                if (pd instanceof android.graphics.drawable.LayerDrawable) {
                    fill = ((android.graphics.drawable.LayerDrawable) pd).findDrawableByLayerId(android.R.id.progress);
                }
                what.append(slider.getClass().getSimpleName()).append(": ");
                describe(pd, what, 0);
            } else {
                what.append(slider == null ? "sin deslizador" : "no es una barra: " + slider.getClass().getName());
            }
            Drawable old = fillRef == null ? null : fillRef.get();
            if (old != null && old != fill) old.setAlpha(fillOldAlpha);
            if (fill != null && old != fill) {
                fillOldAlpha = fill.getAlpha();
                fillRef = new WeakReference<>(fill);
            } else if (fill == null) {
                fillRef = null;
            }
            keepFill();
            if (fill != null) what.append(" | capa de progreso ").append(fill.getClass().getSimpleName())
                    .append(" alfa ").append(fillOldAlpha).append(" → ").append(fill.getAlpha());
            if (fillByView) what.append(" | no hace caso: transparencia de toda la barra");
            String w = what.toString();
            if (!w.equals(fillNote)) {
                fillNote = w;
                Log.i("volumen como iPhone: relleno " + w);
            }
        } catch (Throwable t) {
            fail("relleno", t);
        }
    }

    /** Cada fotograma: el relleno sigue translúcido aunque HyperOS le cambie la opacidad. */
    private static void keepFill() {
        View slider = sliderRef == null ? null : sliderRef.get();
        if (slider == null) return;
        Drawable fill = fillRef == null ? null : fillRef.get();
        if (fill != null && !fillByView) {
            if (fill.getAlpha() != FILL_ALPHA) {
                fill.setAlpha(FILL_ALPHA);
                if (fill.getAlpha() != FILL_ALPHA) {
                    fillByView = true;           // getAlpha no cambia: este dibujo no la usa
                    sliderOldAlpha = slider.getAlpha();
                }
                slider.invalidate();
            }
        } else if (fill == null && !fillByView) {
            fillByView = true;
            sliderOldAlpha = slider.getAlpha();
        }
        if (fillByView && slider.getAlpha() != FILL_ALPHA / 255f) slider.setAlpha(FILL_ALPHA / 255f);
    }

    /** Árbol de un dibujo (clase y opacidad), para el registro. */
    private static void describe(Drawable d, StringBuilder sb, int depth) {
        if (d == null) {
            sb.append("nada");
            return;
        }
        sb.append(d.getClass().getSimpleName()).append('(').append(d.getAlpha());
        if (d instanceof android.graphics.drawable.LayerDrawable && depth < 3) {
            android.graphics.drawable.LayerDrawable l = (android.graphics.drawable.LayerDrawable) d;
            for (int i = 0; i < l.getNumberOfLayers(); i++) {
                sb.append(i == 0 ? ": " : ", ");
                int id = l.getId(i);
                if (id == android.R.id.progress) sb.append("progress=");
                else if (id == android.R.id.background) sb.append("background=");
                else if (id == android.R.id.secondaryProgress) sb.append("secondary=");
                describe(l.getDrawable(i), sb, depth + 1);
            }
        } else if (d instanceof android.graphics.drawable.DrawableWrapper && depth < 3) {
            sb.append(": ");
            describe(((android.graphics.drawable.DrawableWrapper) d).getDrawable(), sb, depth + 1);
        }
        sb.append(')');
    }

    private static void unfill() {
        Drawable f = fillRef == null ? null : fillRef.get();
        if (f != null) f.setAlpha(fillOldAlpha);
        fillRef = null;
        View sl = sliderRef == null ? null : sliderRef.get();
        if (sl != null && fillByView) sl.setAlpha(sliderOldAlpha);
        fillByView = false;
    }

    private static String fadeNames;
    private static WeakReference<View> expandRef;
    private static boolean expandHidden, expandTapping;
    private static volatile boolean touching;
    /** El toque largo ya abrió el panel: el resto de ese toque no llega a HyperOS. */
    private static boolean longFired;
    private static float downX, downY;
    /** Piezas con nuestro listener de toque y el que tenían antes (para devolvérselo). */
    private static final java.util.ArrayList<WeakReference<View>> touchViews = new java.util.ArrayList<>();
    private static final java.util.ArrayList<View.OnTouchListener> touchOld = new java.util.ArrayList<>();

    private static void showExpand(View v) {
        if (expandHidden && v.getVisibility() == View.INVISIBLE) v.setVisibility(View.VISIBLE);
        expandHidden = false;
    }

    /**
     * Mantener pulsada la barra abre el panel completo (en lugar de los tres puntos). Se escucha
     * el toque sin quedárselo: se le pasa a HyperOS igual que antes (y al listener que ya
     * tuviera). Mientras se toca, la barra no se va. Sin piezas, se quita todo.
     */
    private static void watchLongPress(View... views) {
        boolean same = views.length == touchViews.size();
        for (int i = 0; same && i < views.length; i++) same = touchViews.get(i).get() == views[i];
        if (same) return;
        for (int i = 0; i < touchViews.size(); i++) {
            View old = touchViews.get(i).get();
            if (old != null) old.setOnTouchListener(touchOld.get(i));
        }
        touchViews.clear();
        touchOld.clear();
        for (View v : views) {
            touchViews.add(new WeakReference<>(v));
            touchOld.add(listen(v));
        }
    }

    /** Pone el listener del toque largo en la pieza; devuelve el que tenía (o null). */
    private static View.OnTouchListener listen(View view) {
        if (view == null) return null;
        View.OnTouchListener old = null;
        try {
            Object li = XposedHelpers.getObjectField(view, "mListenerInfo");
            if (li != null) old = (View.OnTouchListener) XposedHelpers.getObjectField(li, "mOnTouchListener");
        } catch (Throwable ignored) {
        }
        final View.OnTouchListener prev = old;
        final float slop = android.view.ViewConfiguration.get(view.getContext()).getScaledTouchSlop() * 1.5f;
        view.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                try {
                    switch (e.getActionMasked()) {
                        case android.view.MotionEvent.ACTION_DOWN:
                            touching = true;
                            longFired = false;
                            // Tocar la línea fina la vuelve grande mientras el dedo está encima
                            // (como en iOS), para poder arrastrar el volumen con comodidad.
                            if (shown) {
                                SLIM.target = 0f;
                                OUT.target = 0f;       // si ya se iba, vuelve
                                animate();
                            }
                            downX = e.getRawX();
                            downY = e.getRawY();
                            MAIN.removeCallbacks(EXIT_LATER);
                            MAIN.removeCallbacks(LONG_PRESS);
                            if (enabled && shown) MAIN.postDelayed(LONG_PRESS, android.view.ViewConfiguration.getLongPressTimeout());
                            break;
                        case android.view.MotionEvent.ACTION_MOVE:
                            if (Math.abs(e.getRawX() - downX) > slop || Math.abs(e.getRawY() - downY) > slop) {
                                MAIN.removeCallbacks(LONG_PRESS);
                            }
                            break;
                        case android.view.MotionEvent.ACTION_UP:
                        case android.view.MotionEvent.ACTION_CANCEL:
                            touching = false;
                            MAIN.removeCallbacks(LONG_PRESS);
                            if (shown && !longFired) {
                                // Al soltar vuelve a la línea fina y luego se va.
                                SLIM.target = 1f;
                                animate();
                            }
                            if (shown) scheduleExit(EXIT_AFTER_KEY_MS);
                            break;
                    }
                    if (longFired && e.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL) {
                        // El toque de mentira del toque largo cancela este: HyperOS tiene que
                        // recibir el «cancelar» para soltar la barra.
                        longFired = false;
                    } else if (longFired) {
                        // El panel ya se abrió: HyperOS recibe un «cancelar» en vez del soltar, para
                        // que el toque no acabe en un clic (en el icono, silenciaba el volumen).
                        if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                            android.view.MotionEvent c = android.view.MotionEvent.obtain(e);
                            c.setAction(android.view.MotionEvent.ACTION_CANCEL);
                            if (prev != null) prev.onTouch(v, c);
                            v.onTouchEvent(c);
                            c.recycle();
                            longFired = false;
                        }
                        return true;
                    }
                } catch (Throwable t) {
                    fail("toque", t);
                }
                return prev != null && prev.onTouch(v, e);
            }
        });
        return old;
    }

    private static final Runnable LONG_PRESS = new Runnable() {
        @Override
        public void run() {
            try {
                View ex = expandRef == null ? null : expandRef.get();
                if (!shown) return;
                if (ex == null) {
                    Log.i("volumen como iPhone: toque largo, pero no se encontró el botón de ampliar");
                    return;
                }
                longFired = true;
                haptic();
                String how;
                if (ex.hasOnClickListeners()) {
                    ex.performClick();                  // no mira si se ve
                    how = "clic";
                } else {
                    // Sin OnClickListener: en la 3.10.52 un toque directo al botón no abría nada
                    // (HyperOS lo atiende más arriba, en la ventana). Ahora el toque de mentira va
                    // a la ventana entera, en el sitio del botón, como uno de verdad. Mientras, el
                    // botón se pone visible (transparente): los escondidos no reciben toques.
                    View root = ex.getRootView();
                    int[] at = new int[2], ra = new int[2];
                    ex.getLocationInWindow(at);
                    root.getLocationInWindow(ra);
                    float cx = at[0] - ra[0] + ex.getWidth() / 2f, cy = at[1] - ra[1] + ex.getHeight() / 2f;
                    float oldAlpha = ex.getAlpha();
                    int oldVis = ex.getVisibility();
                    expandTapping = true;
                    ex.setAlpha(0f);
                    ex.setVisibility(View.VISIBLE);
                    long t = SystemClock.uptimeMillis();
                    android.view.MotionEvent down = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, cx, cy, 0);
                    android.view.MotionEvent up = android.view.MotionEvent.obtain(t, t + 40, android.view.MotionEvent.ACTION_UP, cx, cy, 0);
                    boolean took = root.dispatchTouchEvent(down);
                    root.dispatchTouchEvent(up);
                    down.recycle();
                    up.recycle();
                    expandTapping = false;
                    ex.setVisibility(oldVis);
                    ex.setAlpha(oldAlpha);
                    how = "toque en la ventana en " + Math.round(cx) + "," + Math.round(cy)
                            + (took ? ", atendido" : ", nadie lo atendió")
                            + (ex.isClickable() ? "" : ", botón no pulsable") + (touchListener(ex) ? ", con listener de toque" : "");
                }
                Log.i("volumen como iPhone: panel completo por toque largo (" + how + ")");
            } catch (Throwable t) {
                fail("toque largo", t);
            }
        }
    };

    private static boolean touchListener(View v) {
        try {
            Object li = XposedHelpers.getObjectField(v, "mListenerInfo");
            return li != null && XposedHelpers.getObjectField(li, "mOnTouchListener") != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String nameOf(View v) {
        String n = v.getClass().getSimpleName();
        try {
            if (v.getId() != View.NO_ID) n += "/" + v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable ignored) {
        }
        return n;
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
    /** Parte del ancho de la cápsula que se ve (1 = entera); el resto se recorta por el lado de dentro. */
    private static volatile float clipFrac = 1f;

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
        keepFill();
        View expand = expandRef == null ? null : expandRef.get();
        if (expand != null && expand.getVisibility() == View.VISIBLE && !expandTapping) {
            expand.setVisibility(View.INVISIBLE);
            expandHidden = true;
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
        // Distancia de la barra al borde de la pantalla: la pastilla nace pegada a ese borde (en
        // la tecla) y de ahí se despega al crecer.
        // Con el sitio del diseño (sin escalas ni desplazamientos, que pueden ser de la vez anterior).
        View root = c.getRootView();
        int[] ra = new int[2];
        root.getLocationOnScreen(ra);
        float left = ra[0];
        for (View v = c; v != null && v != root; v = v.getParent() instanceof View ? (View) v.getParent() : null) left += v.getLeft();
        edgeGap = Math.max(0f, side > 0 ? sw - (left + c.getWidth()) : left);
        pop();
        if (drop && edgeGap > 2f) {
            NECK.set(1f, 0f);
            NECK.target = 1f;
            neckHeld = true;
            startDrop(c, root, ra[0], sw);
        }
        if (wave) startWave();
        STR.set(0f, 0f);
        PUSH.set(0f, 0f);
        STR.target = 0f;
        limitPushes = 0;
        ROT.set(0f, 0f);
        scheduleExit(EXIT_AFTER_SHOW_MS);
        animate();
        MAIN.removeCallbacks(GLASS_CHECK);
        MAIN.postDelayed(GLASS_CHECK, 800);
    }

    private static String lastGlass;
    private static int glassChecks;

    /**
     * Comprobación del cristal (3.10.51): el usuario no veía cristal en la barra. Se anota cómo
     * está el cristal de esta ventana las 3 primeras veces y luego solo cuando cambia.
     */
    private static final Runnable GLASS_CHECK = new Runnable() {
        @Override
        public void run() {
            try {
                View root = rootRef == null ? null : rootRef.get();
                if (root == null || !shown) return;
                String d = CcGlass.describe(root);
                if (glassChecks < 3 || !d.equals(lastGlass)) {
                    glassChecks++;
                    lastGlass = d;
                    Log.i("volumen como iPhone: cristal " + d);
                }
            } catch (Throwable t) {
                fail("comprobar cristal", t);
            }
        }
    };

    /** Distancia de la barra al borde de la pantalla por el lado de los botones. */
    private static float edgeGap;

    /** Pastilla pequeña y borrosa pegada a la tecla, que crece hasta la barra grande. */
    private static void pop() {
        SX.set(SEED, 0f);
        SY.set(SEED, 0f);
        SX.target = SY.target = 1f;
        TX.set(edgeGap, 0f);
        TX.target = 0f;
        OUT.set(0f, 0f);
        OUT.target = 0f;
        SLIM.set(0f, 0f);
        SLIM.target = 0f;                              // sale grande
        NECK.set(0f, 0f);
        NECK.target = 0f;
        neckHeld = false;
        stopDrop();
        touchable(true);
    }

    private static void hidden() {
        shown = false;
        retract = 0f;
        SX.set(1f, 0f);
        SY.set(1f, 0f);
        TX.set(0f, 0f);
        STR.set(0f, 0f);
        PUSH.set(0f, 0f);
        SLIM.set(0f, 0f);
        SLIM.target = 0f;
        OUT.set(0f, 0f);
        OUT.target = 0f;
        ROT.set(0f, 0f);
        NECK.set(0f, 0f);
        NECK.target = 0f;
        neckHeld = false;
        stopWave();
        stopDrop();
        touchable(true);                               // HyperOS la vuelve a usar la próxima vez
        MAIN.removeCallbacks(EXIT_LATER);
        MAIN.removeCallbacks(LONG_PRESS);
        MAIN.removeCallbacks(GLASS_CHECK);
        touching = false;
        View ex = expandRef == null ? null : expandRef.get();
        if (ex != null) showExpand(ex);                // el panel ampliado usa los puntos para cerrarse
        clipFrac = 1f;
        View pl = pillRef == null ? null : pillRef.get();
        if (pl != null && pl.getOutlineProvider() == PILL) pl.invalidateOutline();
        running = false;
        Choreographer.getInstance().removeFrameCallback(FRAME);
        reset(containerRef);
        reset(shadowRef);
        View icon = iconRef == null ? null : iconRef.get();
        if (icon != null) {
            icon.setRotation(0f);
            icon.setScaleX(1f);
        }
        for (Fade f : fades) f.restore();
        if (containerFade != null) containerFade.restore();
        setBlur(0f);
    }

    /**
     * Transparencia que se pone por encima de la de HyperOS: si HyperOS cambia la suya, se toma
     * como nueva base, y al terminar se devuelve la base (no un 1 fijo).
     */
    private static final class Fade {
        final WeakReference<View> ref;
        float base, lastSet = -1f;

        Fade(View v) {
            ref = new WeakReference<>(v);
            base = v.getAlpha();
        }

        void set(float f) {
            View v = ref.get();
            if (v == null) return;
            float cur = v.getAlpha();
            if (lastSet >= 0f && Math.abs(cur - lastSet) > 0.001f) base = cur;
            float a = base * f;
            if (a != cur) v.setAlpha(a);
            lastSet = a;
        }

        void restore() {
            View v = ref.get();
            if (v != null && lastSet >= 0f && Math.abs(v.getAlpha() - lastSet) <= 0.001f) v.setAlpha(base);
            lastSet = -1f;
        }
    }

    private static final java.util.ArrayList<Fade> fades = new java.util.ArrayList<>();
    private static Fade containerFade;
    private static float lastBlur = -1f;

    /** Desenfoque de la barra entera (Android 12 o más). */
    private static void setBlur(float px) {
        if (android.os.Build.VERSION.SDK_INT < 31) return;
        float r = Math.round(px);
        if (r == lastBlur) return;
        View c = containerRef == null ? null : containerRef.get();
        if (c == null) return;
        lastBlur = r;
        c.setRenderEffect(r < 1f ? null
                : android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP));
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
                // Solo la parte del lado de los botones (clipFrac del ancho), con puntas redondas.
                int cw = Math.max(1, Math.round(w * clipFrac));
                // El trozo que se ve va en el CENTRO de la cápsula, no pegado a su borde: la cápsula
                // de HyperOS ya tiene puntas redondas muy grandes, y un trozo pegado al borde quedaba
                // cortado por ellas, con puntas torcidas que parecían cuadradas (lo vio el usuario).
                // En el centro, las puntas que se ven son las nuestras. Luego apply() lo desplaza
                // hacia el borde de la pantalla.
                int left = (w - cw) / 2;
                float rx = Math.min(cw, h) / 2f;
                // Siempre redondeado normal: recortar con un Path (3.10.47) no suaviza el borde y en
                // el vídeo de la 3.10.48 salían dientes de sierra en los lados.
                o.setRoundRect(left, 0, left + cw, h, rx);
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
        try {
            pill.getOverlay().remove(RIM);
            pill.getOverlay().add(RIM);
        } catch (Throwable t) {
            fail("brillo", t);
        }
    }

    private static void unround(View pill) {
        if (pill == null || pill.getOutlineProvider() != PILL) return;
        pill.setOutlineProvider(pillOld != null ? pillOld : android.view.ViewOutlineProvider.BACKGROUND);
        pill.setClipToOutline(pillOldClip);
        try {
            pill.getOverlay().remove(RIM);
        } catch (Throwable ignored) {
        }
    }

    /** Cuánto se nota el brillo del borde: más cuando la barra se mueve. */
    private static volatile float rimMotion;

    /**
     * Borde de luz del cristal: una línea fina y clara alrededor de la cápsula, más viva arriba
     * (de donde viene la luz) que en los lados. Sigue el trozo que se ve (clipFrac) y se aviva
     * con el movimiento, como el canto del cristal de iOS al moverse. Va en el overlay de la
     * cápsula, así queda encima del cristal y el recorte redondo también le afecta.
     */
    private static final Drawable RIM = new Drawable() {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private int shaderH = -1;

        @Override
        public void draw(Canvas c) {
            try {
                if (!shown) return;
                android.graphics.Rect b = getBounds();
                int w = b.width(), h = b.height();
                if (w <= 0 || h <= 0) return;
                float d = Resources.getSystem().getDisplayMetrics().density;
                if (h != shaderH) {
                    shaderH = h;
                    // Degradado vertical: arriba más claro, en medio casi nada, abajo un reflejo suave.
                    paint.setShader(new LinearGradient(0, 0, 0, h,
                            new int[]{0xFFFFFFFF, 0x30FFFFFF, 0x1EFFFFFF, 0x80FFFFFF},
                            new float[]{0f, 0.3f, 0.7f, 1f}, Shader.TileMode.CLAMP));
                    paint.setStyle(Paint.Style.STROKE);
                }
                float stroke = 1.2f * d;
                paint.setStrokeWidth(stroke);
                float m = rimMotion;
                paint.setAlpha(Math.round(255 * (0.6f + 0.4f * m)));
                float cw = Math.max(1f, w * clipFrac);
                float left = (w - cw) / 2f;
                float in = stroke / 2f;
                rect.set(left + in, in, left + cw - in, h - in);
                float r = Math.min(rect.width(), rect.height()) / 2f;
                c.drawRoundRect(rect, r, r, paint);
            } catch (Throwable t) {
                fail("brillo", t);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    };

    /** Apagado: todo como lo deja HyperOS. */
    private static void restore() {
        unround(pillRef == null ? null : pillRef.get());
        unfill();
        touchable(true);
        stopWave();
        stopDrop();
        View ringer = ringerRef == null ? null : ringerRef.get();
        if (ringer != null && ringerHidden) ringer.setVisibility(View.VISIBLE);
        ringerHidden = false;
        View ex = expandRef == null ? null : expandRef.get();
        if (ex != null) showExpand(ex);
        watchLongPress();                              // devuelve los listeners que hubiera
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

    /**
     * El volumen que enseña el panel (VolumeDialogControllerImpl.mState.activeStream), o -1.
     * Al pulsar, Android avisa también de otros volúmenes que van ligados (sistema, avisos…);
     * algunos ya están al máximo y se tomaban por «pulsación en el tope»: la barra se estiraba
     * muchísimo, temblaba el icono y vibraba sin estar en el tope (se vio en un vídeo, 3.10.46).
     */
    private static int activeStream(Object vc) {
        try {
            Object ctrl = XposedHelpers.getObjectField(vc, "this$0");
            Object state = XposedHelpers.getObjectField(ctrl, "mState");
            return XposedHelpers.getIntField(state, "activeStream");
        } catch (Throwable t) {
            return -1;
        }
    }

    private static long lastEventMs;
    private static int lastEventStream = -1, lastEventIdx = -1;

    private static void onKey(int stream, int flags, int active) {
        // Solo el volumen de la barra. Si no se sabe cuál es, solo los avisos que piden enseñar
        // el panel (FLAG_SHOW_UI = 1), que son los de las teclas.
        if (active >= 0 ? stream != active : (flags >= 0 && (flags & 1) == 0)) return;
        lastKeyMs = SystemClock.uptimeMillis();
        try {
            boolean back = false;
            if (shown) {
                if (OUT.target > 0f) {
                    if (OUT.value < 0.35f) {
                        OUT.target = 0f;               // se estaba yendo: vuelve sin saltos
                        touchable(true);
                    } else {
                        pop();                         // ya se había ido: vuelve a salir de la tecla
                        back = true;
                    }
                    animate();
                }
                scheduleExit(EXIT_AFTER_KEY_MS);
            }
            View root = rootRef == null ? null : rootRef.get();
            if (root == null) return;
            AudioManager am = (AudioManager) root.getContext().getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int idx = am.getStreamVolume(stream), max = am.getStreamMaxVolume(stream);
            int min = android.os.Build.VERSION.SDK_INT >= 28 ? am.getStreamMinVolume(stream) : 0;
            int last = LAST.get(stream, Integer.MIN_VALUE);
            LAST.put(stream, idx);
            // Un mismo cambio puede llegar dos veces seguidas: un solo empujón por pulsación.
            long nowMs = SystemClock.uptimeMillis();
            boolean dup = stream == lastEventStream && idx == lastEventIdx && nowMs - lastEventMs < 45;
            lastEventMs = nowMs;
            lastEventStream = stream;
            lastEventIdx = idx;
            if (dup || back) return;
            // La primera pulsación abre el panel: ya se mueve con la entrada.
            if (!shown || SystemClock.uptimeMillis() - shownAt < 160) return;
            if (last == Integer.MIN_VALUE || idx != last) {
                int dir = last == Integer.MIN_VALUE ? 0 : (idx > last ? 1 : -1);
                limitPushes = 0;
                // Cambiando el volumen con las teclas: versión chica. Con el dedo encima no: arrastrar
                // la barra también avisa de cambios, y se quedaría fina bajo el dedo.
                if (!touching) SLIM.target = 1f;
                push(dir);
                if ((idx == max && dir > 0) || (idx == min && dir < 0)) haptic();   // acaba de llegar al tope
            } else if (idx >= max || idx <= min) {
                // Una línea por tope y aparición del panel: si SystemUI se cae, el registro dice
                // si llegó hasta aquí (3.10.42, buscando el cierre en el tope).
                if (limitPushes == 0) Log.i("volumen como iPhone: tope " + (idx >= max ? "arriba" : "abajo")
                        + " (flujo " + stream + ", " + idx + " de " + min + "-" + max + ")");
                if (!touching) SLIM.target = 1f;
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
        // El altavoz tiembla, como en iOS al querer pasar del máximo o del mínimo.
        ROT.vel += (limitDir > 0 ? 1f : -1f) * 420f;
        haptic();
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
    // Entrada como las notificaciones iOS 27: nace como una pastilla pequeña y borrosa en la tecla
    // y crece con un muelle. El mismo para el ancho y el alto: con uno más suelto en el ancho se
    // pasaba un 37 % y se salía por el borde de la pantalla (vídeo de la 3.10.48), y las puntas
    // se deformaban.
    private static final Spring SX = new Spring(170f, 0.66f), SY = new Spring(170f, 0.66f), TX = new Spring(170f, 0.8f);
    /** Salida propia (0 = a la vista, 1 = metida en la tecla), sin rebote. */
    private static final Spring OUT = new Spring(170f, 1f);
    private static final Spring PUSH = new Spring(520f, 0.55f), STR = new Spring(300f, 0.7f);
    // Versión chica mientras se cambia el volumen: sin rebote. Temblor del icono: rápido.
    private static final Spring SLIM = new Spring(260f, 0.85f), ROT = new Spring(900f, 0.28f);
    /**
     * Gota (3.10.57): 1 = el lado de la pared sigue pegado al borde de la pantalla, 0 = suelta.
     * Al soltarse pasa un poco de 0 (blando): la barra se encoge y tiembla un momento.
     */
    private static final Spring NECK = new Spring(380f, 0.32f);
    /** La gota sigue pegada (aún no se ha despegado en esta aparición). */
    private static boolean neckHeld;
    /** Bulto pegado a la pared del que sale la barra: 0 = metido en la pared, 1 = fuera. */
    private static final Spring NUB = new Spring(420f, 0.55f);
    /** Cuánto se estrecha la versión chica (0,7 = queda al 30 % de su ancho; antes 45 %). */
    private static final float SLIM_AMOUNT = 0.7f;
    /** Sin tocar nada, se va: tras aparecer y tras la última pulsación. */
    private static final long EXIT_AFTER_SHOW_MS = 1500, EXIT_AFTER_KEY_MS = 1200;
    /** Escala de la pastilla en la tecla (al nacer y al irse), como la de las notificaciones. */
    private static final float SEED = 0.14f;

    private static void scheduleExit(long ms) {
        MAIN.removeCallbacks(EXIT_LATER);
        MAIN.postDelayed(EXIT_LATER, ms);
    }

    private static final Runnable EXIT_LATER = new Runnable() {
        @Override
        public void run() {
            try {
                if (!shown || touching) return;
                OUT.target = 1f;
                animate();                             // el de la clase (no run(): ver RELEASE)
            } catch (Throwable t) {
                fail("irse", t);
            }
        }
    };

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
                more |= SLIM.step(dt);
                more |= OUT.step(dt);
                more |= ROT.step(dt);
                more |= NECK.step(dt);
                more |= NUB.step(dt);
                apply();
                more |= waveFrame();
                more |= dropFrame();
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
        // La goma nunca pasa de un 16 % (por mucho que se pulse): más largo ya no parece una goma.
        float s = Math.max(-0.05f, Math.min(0.16f * Math.max(0.1f, stretch), STR.value));
        // PUSH llega a ≈ 0,05 en el pico del empujón: un 5 % más ancha.
        // SLIM: tras un momento sin pulsar se queda en una línea fina pegada al borde (iOS).
        float slim = Math.max(0f, Math.min(1.1f, SLIM.value));
        // Estrecharse mucho (entrada, reposo, salida) se hace RECORTANDO la cápsula, no con escala:
        // con escala las puntas redondas quedaban aplastadas como un óvalo (se vio en la maqueta).
        // La escala solo lleva los cambios pequeños (empujón, goma), que no deforman a la vista.
        float clip = (1f - 0.62f * r) * (1f - SLIM_AMOUNT * slim) * (1f - 0.4f * Math.max(0f, s));
        clip = Math.max(0.06f, Math.min(1f, clip));
        // Al irse vuelve a la pastilla pequeña de la tecla, borrosa y transparente.
        float out = Math.max(0f, Math.min(1f, OUT.value));
        float shrink = 1f - (1f - SEED) * out;
        float qx = Math.max(0.02f, SX.value * shrink), qy = Math.max(0.02f, SY.value * shrink);
        // La goma ya no adelgaza con escala (deformaba las puntas): adelgaza con el recorte.
        float sx = qx * (1f + PUSH.value);
        float sy = qy * (1f + s) * (1f - 0.14f * r);
        float k = Math.max(0.5f, Math.min(1f, size));    // más pequeña, como la de iOS
        sx *= k;
        sy *= k;
        // Pivote en el borde de los botones: crece y se encoge desde ahí.
        float px = side > 0 ? w : 0f, py = h / 2f;
        // La goma estira solo hacia el lado del tope: se compensa con un desplazamiento.
        float ty = -limitDir * s * h / 2f;
        // Como el trozo visible va en el centro de la cápsula, se lleva todo hacia el borde lo que
        // le sobra a cada lado: así la línea fina sigue pegada al borde de la pantalla.
        View pl = pillRef == null ? null : pillRef.get();
        float pw = pl != null && pl.getWidth() > 0 ? pl.getWidth() : w;
        // Gota: el lado de la pared se queda pegado al borde de la pantalla mientras la barra sale,
        // estirándose hacia él; al pasar el 80 % del camino se despega y tiembla (NECK pasa de 0).
        // El estirón se hace con escala desde el lado de la pared, y luego se lleva todo hacia la
        // pared lo mismo que creció: así el lado de fuera no se mueve y el de la pared llega al borde.
        if (neckHeld && TX.value < edgeGap * 0.2f) {
            neckHeld = false;
            NECK.target = 0f;
            NUB.target = 0f;                           // el bulto de la pared vuelve a entrar
        }
        float vw = pw * clip * sx;                     // ancho visible en pantalla, sin la gota
        float ex = 1f;
        if (NECK.value != 0f && vw > 1f) {
            // Se estira hacia la punta del bulto de la pared (no hasta la pared): el resto lo
            // une el cuello que dibuja DROP. Solo un 60 %, para que el cuello se vea.
            float gap = Math.max(0f, edgeGap - TX.value - nubDepth * Math.max(0f, NUB.value)) * 0.6f;
            ex = Math.max(0.85f, Math.min(2.5f, 1f + NECK.value * gap / vw));
            sx *= ex;
            // Como un líquido: al estirarse adelgaza un poco, al encogerse engorda.
            sy *= Math.max(0.8f, Math.min(1.06f, 1f - 0.3f * (ex - 1f)));
        }
        float centerShift = pw * (1f - clip) / 2f * sx;
        float tx = side * (TX.value + r * 0.42f * w + out * edgeGap + centerShift + vw * (ex - 1f));
        c.setPivotX(px);
        c.setPivotY(py);
        c.setScaleX(sx);
        c.setScaleY(sy);
        c.setTranslationX(tx);
        c.setTranslationY(ty);
        if (dropOn) {
            // Dónde está el extremo de la barra que da a la pared, en la ventana: el mismo cálculo
            // que hace Android con la escala (desde el pivote) y el desplazamiento del contenedor.
            float ph = pl != null && pl.getHeight() > 0 ? pl.getHeight() : h;
            float xEnd = side > 0 ? pillLeft + pw * (1f + clip) / 2f : pillLeft + pw * (1f - clip) / 2f;
            barEdgeX = contLeft + px + (xEnd - px) * sx + tx;
            barCy = contTop + py + (pillTop + ph / 2f - py) * sy + ty;
            barHalfH = ph * sy / 2f;
            barCapR = Math.min(pw * clip * sx, ph * sy) / 2f;
            DROP.invalidateSelf();
        }
        // Borrosa mientras es pequeña (como las notificaciones iOS 27); nítida a su tamaño.
        // Solo cuando es de verdad pequeña (por debajo del 75 %), y menos que antes: con 24 px la
        // pastilla se veía como un borrón cuadrado.
        setBlur(14f * Math.max(0f, Math.min(1f, (0.75f - Math.min(qx, qy)) / (0.75f - SEED))));
        if (containerFade == null || containerFade.ref.get() != c) containerFade = new Fade(c);
        containerFade.set(Math.max(0f, Math.min(1f, (1f - out) * 1.2f)));
        // Brillo del borde según lo rápido que cambia la forma (adelgazar, empujón, goma, crecer).
        float motion = Math.min(1f, Math.abs(SLIM.vel) * 0.5f + Math.abs(PUSH.vel) * 0.3f
                + Math.abs(STR.vel) + Math.abs(SX.vel) * 0.3f);
        // Sube rápido y baja despacio: el destello se ve aunque el movimiento sea corto.
        rimMotion = motion > rimMotion ? motion : rimMotion * 0.9f + motion * 0.1f;
        // El overlay no le da tamaño a sus dibujos: se le pone el de la cápsula.
        View pr = pillRef == null ? null : pillRef.get();
        if (pr != null && (RIM.getBounds().width() != pr.getWidth() || RIM.getBounds().height() != pr.getHeight())) {
            RIM.setBounds(0, 0, pr.getWidth(), pr.getHeight());
        }
        RIM.invalidateSelf();
        if (clip != clipFrac) {
            clipFrac = clip;
            View pill = pillRef == null ? null : pillRef.get();
            if (pill != null && pill.getOutlineProvider() == PILL) pill.invalidateOutline();
        }
        // El icono y las piezas que van sueltas encima de la cápsula (los tres puntos de arriba,
        // que el recorte no tapa) se apagan cuando la barra se estrecha: si no, los puntos se
        // quedaban flotando junto a la línea fina.
        float vis = Math.max(0f, Math.min(1f, (clip - 0.55f) / 0.35f));
        for (Fade f : fades) f.set(vis);
        View icon = iconRef == null ? null : iconRef.get();
        if (icon != null) {
            icon.setRotation(ROT.value);
            icon.setScaleX(1f / ex);                   // el icono no se deforma con la gota
        }
        // Ya se ha ido del todo: la ventana de HyperOS sigue ahí un rato, invisible, y se comía
        // los toques en ese sitio. Se deja pasar los toques hasta que vuelva a salir.
        if (OUT.target >= 1f && out > 0.9f) touchable(false);
        // La sombra (pieza aparte, detrás) sigue la misma forma; su desplazamiento lateral es de HyperOS.
        View sh = shadowRef == null ? null : shadowRef.get();
        if (sh != null && sh.getWidth() > 0) {
            // Con escala puesta, la posición en la ventana ya la incluye: se usa la del diseño.
            float cl = c.getLeft(), ct = c.getTop();
            for (View p = (View) c.getParent(); p != null && p != sh.getParent(); p = p.getParent() instanceof View ? (View) p.getParent() : null) {
                cl += p.getLeft();
                ct += p.getTop();
            }
            sh.setPivotX(cl + px - sh.getLeft());
            sh.setPivotY(ct + py - sh.getTop());
            sh.setScaleX(sx * clip);                   // la sombra no tiene recorte: se estrecha igual
            sh.setScaleY(sy);
            sh.setTranslationY(ty);
        }
    }

    // ------------------------------------------------------------------ toques tras irse

    private static boolean untouchable;

    /**
     * Deja pasar (false) o no (true) los toques a través de la ventana del volumen. Se cambian las
     * propias medidas de la ventana (las mismas que usa HyperOS), así cuando HyperOS las vuelva a
     * poner no queda nada nuestro.
     */
    private static void touchable(boolean on) {
        if (on != untouchable) return;                // ya está así
        try {
            View root = rootRef == null ? null : rootRef.get();
            if (root == null || !(root.getLayoutParams() instanceof WindowManager.LayoutParams)) {
                untouchable = false;
                return;
            }
            if (!on && !root.isAttachedToWindow()) return;
            // Las medidas se cambian siempre (también con la ventana ya quitada: HyperOS las vuelve
            // a usar al ponerla), y solo se avisa al sistema si la ventana está puesta.
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) root.getLayoutParams();
            if (on) lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            else lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            untouchable = !on;
            if (root.isAttachedToWindow()) {
                WindowManager wm = (WindowManager) root.getContext().getSystemService(Context.WINDOW_SERVICE);
                wm.updateViewLayout(root, lp);
            }
            if (!on && !loggedPass) {
                loggedPass = true;
                Log.i("volumen como iPhone: tras irse, los toques pasan a la app de debajo");
            }
        } catch (Throwable t) {
            untouchable = false;
            fail("toques", t);
        }
    }

    private static boolean loggedPass;

    // ------------------------------------------------------------------ gota de la pared

    /*
     * Gota (3.10.58, como la describió el usuario): al pulsar, junto a las teclas sale de la pared
     * la mitad de un rectángulo redondeado (un bulto pegado al borde de la pantalla). La barra sale
     * de él estirada, unida por un cuello que se va adelgazando; al despegarse, el cuello se rompe,
     * la barra tiembla y el bulto vuelve a meterse en la pared. El bulto y el cuello se dibujan en
     * la capa de encima de la ventana (overlay), con el mismo blanco translúcido que el borde.
     */
    private static boolean dropOn;
    private static float wallX, nubCy, nubDepth, nubH;
    private static float contLeft, contTop, pillLeft, pillTop;
    private static volatile float barEdgeX, barCy, barHalfH, barCapR;

    private static void startDrop(View c, View root, int rootScreenX, int sw) {
        try {
            View pill = pillRef == null ? null : pillRef.get();
            if (pill == null || root.getWidth() <= 0) return;
            float d = root.getResources().getDisplayMetrics().density;
            // Posiciones de diseño (sin escalas ni desplazamientos): contenedor en la ventana y
            // cápsula dentro del contenedor.
            contLeft = 0f;
            contTop = 0f;
            for (View v = c; v != null && v != root; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
                contLeft += v.getLeft() - (v == c ? 0 : v.getScrollX());
                contTop += v.getTop() - (v == c ? 0 : v.getScrollY());
            }
            pillLeft = 0f;
            pillTop = 0f;
            for (View v = pill; v != null && v != c; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
                pillLeft += v.getLeft();
                pillTop += v.getTop();
            }
            wallX = side > 0 ? sw - rootScreenX : -rootScreenX;
            float k = Math.max(0.5f, Math.min(1f, size));
            nubCy = contTop + pillTop + pill.getHeight() / 2f;
            nubH = Math.min(pill.getHeight() * k * 0.55f, 160f * d);
            nubDepth = Math.max(5f * d, Math.min(11f * d, edgeGap * 0.5f));
            barEdgeX = wallX;
            barCy = nubCy;
            barHalfH = 0f;
            barCapR = 0f;
            NUB.set(0f, 0f);
            NUB.target = 1f;
            DROP.setBounds(0, 0, root.getWidth(), root.getHeight());
            root.getOverlay().remove(DROP);
            root.getOverlay().add(DROP);
            dropOn = true;
        } catch (Throwable t) {
            fail("gota", t);
        }
    }

    private static void stopDrop() {
        if (!dropOn) return;
        dropOn = false;
        NUB.set(0f, 0f);
        NUB.target = 0f;
        try {
            View root = rootRef == null ? null : rootRef.get();
            if (root != null) root.getOverlay().remove(DROP);
        } catch (Throwable ignored) {
        }
    }

    /** Un fotograma de la gota; true si sigue. */
    private static boolean dropFrame() {
        if (!dropOn) return false;
        if (!neckHeld && NUB.target == 0f && Math.abs(NUB.value) < 0.01f && Math.abs(NUB.vel) < 0.05f) {
            stopDrop();
            return false;
        }
        DROP.invalidateSelf();
        return true;
    }

    private static final Drawable DROP = new Drawable() {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path neck = new android.graphics.Path();
        private final RectF nub = new RectF();

        @Override
        public void draw(Canvas c) {
            try {
                if (!dropOn) return;
                float d = Resources.getSystem().getDisplayMetrics().density;
                float n = Math.max(0f, NUB.value);
                fill.setColor(0x4DFFFFFF);
                edge.setStyle(Paint.Style.STROKE);
                edge.setStrokeWidth(1f * d);
                edge.setColor(0x73FFFFFF);
                // El bulto: un rectángulo redondeado centrado en la pared (la mitad queda fuera).
                float depth = nubDepth * n;
                float hh = nubH * (0.45f + 0.55f * Math.min(1f, n)) / 2f;
                if (depth > 0.5f) {
                    nub.set(wallX - depth, nubCy - hh, wallX + depth, nubCy + hh);
                    float rr = Math.min(depth, hh);
                    c.drawRoundRect(nub, rr, rr, fill);
                    c.drawRoundRect(nub, rr, rr, edge);
                }
                // El cuello, mientras sigue pegada: de la punta del bulto al extremo de la barra.
                float dist = side * (wallX - barEdgeX);  // de la pared a la barra, hacia dentro
                if (neckHeld && depth > 0.5f && dist > depth * 0.6f && barCapR > 0.5f) {
                    float k = edgeGap > 1f ? Math.max(0f, Math.min(1f, (1f - TX.value / edgeGap) / 0.8f)) : 1f;
                    float a = hh * 0.7f;
                    float b = Math.min(barHalfH, barCapR) * 0.8f;
                    float t = Math.min(a, b) * (1f - 0.85f * k);   // cada vez más fino
                    float us = depth * 0.5f, ue = dist + 2f * d;   // un poco dentro de la barra
                    float x0 = wallX - side * us, x1 = wallX - side * ue;
                    float xm0 = wallX - side * (us + (ue - us) * 0.45f), xm1 = wallX - side * (us + (ue - us) * 0.55f);
                    float midY = (nubCy + barCy) / 2f;
                    neck.rewind();
                    neck.moveTo(x0, nubCy - a);
                    neck.cubicTo(xm0, midY - t, xm1, midY - t, x1, barCy - b);
                    neck.lineTo(x1, barCy + b);
                    neck.cubicTo(xm1, midY + t, xm0, midY + t, x0, nubCy + a);
                    neck.close();
                    c.drawPath(neck, fill);
                }
            } catch (Throwable t) {
                fail("gota", t);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    };

    // ------------------------------------------------------------------ ola de luz

    private static final long WAVE_MS = 750;
    private static long waveStart;
    private static boolean waveOn;
    private static float waveX, waveY, waveR;
    private static boolean waveLogged;

    /**
     * Ola de luz (experimental): un anillo de luz suave que sale del borde de la pantalla junto a
     * la barra y se apaga. Se queda dentro de la ventana del volumen, y su radio nunca llega a
     * sus bordes (si no, se vería cortada en recto).
     */
    private static void startWave() {
        try {
            View root = rootRef == null ? null : rootRef.get();
            View pill = pillRef == null ? null : pillRef.get();
            if (root == null || pill == null || root.getWidth() <= 0) return;
            float d = root.getResources().getDisplayMetrics().density;
            int sw = root.getResources().getDisplayMetrics().widthPixels;
            int[] ra = new int[2], pa = new int[2];
            root.getLocationOnScreen(ra);
            pill.getLocationInWindow(pa);
            int[] rw = new int[2];
            root.getLocationInWindow(rw);
            float rwid = root.getWidth(), rh = root.getHeight();
            waveX = side > 0 ? sw - ra[0] : -ra[0];    // el borde de la pantalla, en la ventana
            waveY = pa[1] - rw[1] + pill.getHeight() / 2f;
            float room = Math.min(Math.min(waveY, rh - waveY), side > 0 ? waveX : rwid - waveX);
            waveR = Math.min(200f * d, room);
            if (!waveLogged) {
                waveLogged = true;
                Log.i("volumen como iPhone: ola de luz en ventana " + Math.round(rwid) + "x" + Math.round(rh)
                        + ", radio " + Math.round(waveR) + " px" + (waveR < 60f * d ? " (poco sitio: sin ola)" : ""));
            }
            if (waveR < 60f * d) return;
            WAVE.setBounds(0, 0, Math.round(rwid), Math.round(rh));
            root.getOverlay().remove(WAVE);
            root.getOverlay().add(WAVE);
            waveStart = SystemClock.uptimeMillis();
            waveOn = true;
        } catch (Throwable t) {
            fail("ola", t);
        }
    }

    private static void stopWave() {
        if (!waveOn) return;
        waveOn = false;
        try {
            View root = rootRef == null ? null : rootRef.get();
            if (root != null) root.getOverlay().remove(WAVE);
        } catch (Throwable ignored) {
        }
    }

    /** Un fotograma de la ola; true si sigue. */
    private static boolean waveFrame() {
        if (!waveOn) return false;
        if (SystemClock.uptimeMillis() - waveStart > WAVE_MS) {
            stopWave();
            return false;
        }
        WAVE.invalidateSelf();
        return true;
    }

    private static final Drawable WAVE = new Drawable() {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override
        public void draw(Canvas c) {
            try {
                if (!waveOn) return;
                float t = Math.min(1f, (SystemClock.uptimeMillis() - waveStart) / (float) WAVE_MS);
                float d = Resources.getSystem().getDisplayMetrics().density;
                float thick = 26f * d * (0.6f + 0.4f * t);
                float e = 1f - (1f - t) * (1f - t) * (1f - t);   // sale deprisa y frena
                float rr = Math.max(1f, (waveR - thick) * e);
                // Entra en 90 ms y se apaga mientras crece.
                float a = Math.min(1f, t * 750f / 90f) * (float) Math.pow(1f - t, 1.6f) * 0.34f;
                if (a <= 0.003f) return;
                float outer = rr + thick, inner = Math.max(0f, rr - thick);
                int white = Math.round(255 * a);
                paint.setShader(new android.graphics.RadialGradient(waveX, waveY, outer,
                        new int[]{0x00FFFFFF, 0x00FFFFFF, (white << 24) | 0xFFFFFF, 0x00FFFFFF},
                        new float[]{0f, inner / outer, rr / outer, 1f}, Shader.TileMode.CLAMP));
                c.drawCircle(waveX, waveY, outer, paint);
            } catch (Throwable t) {
                fail("ola", t);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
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
