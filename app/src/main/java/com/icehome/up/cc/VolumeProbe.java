package com.icehome.up.cc;

import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.icehome.up.telon.Log;
import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;

import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Diagnóstico (3.10.37), solo mira: cómo es por dentro el panel de volumen en este móvil, para
 * montar luego la animación estilo iPhone (la barra que sale del botón, se estira en el tope y
 * vibra) buscando las piezas por su forma y no por nombres de clase que cambian con HyperOS.
 * <ul>
 * <li>Anota el título de cada ventana nueva de SystemUI (una vez cada uno), para saber cuál es
 * la del volumen.</li>
 * <li>De la ventana del volumen, cada vez que cambia su estructura (se abre, se amplía…),
 * apunta el árbol de vistas: clase y sus padres, id, posición en pantalla, tamaño,
 * visibilidad, transparencia, escala, fondo, textos y el valor de las barras.</li>
 * </ul>
 * Va al registro como «volumen: …», con un límite para no llenarlo.
 */
public final class VolumeProbe {

    private static final int MAX_TITLES = 40, MAX_DUMPS = 4, MAX_NODES = 160, MAX_DEPTH = 24;
    private static final Set<String> TITLES = new HashSet<>();
    private static final Map<View, Boolean> WATCHED = new WeakHashMap<>();
    private static int dumps;
    private static String lastShape;

    public static void install() throws ClassNotFoundException {
        Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
        XposedBridge.hookAllMethods(wmg, "addView", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (p.args.length < 2 || !(p.args[0] instanceof View)
                            || !(p.args[1] instanceof WindowManager.LayoutParams)) return;
                    View root = (View) p.args[0];
                    WindowManager.LayoutParams lp = (WindowManager.LayoutParams) p.args[1];
                    String title = String.valueOf(lp.getTitle());
                    if (TITLES.size() < MAX_TITLES && TITLES.add(title)) {
                        Log.i("volumen: ventana nueva «" + title + "» (" + root.getClass().getName() + ", tipo " + lp.type + ")");
                    }
                    String t = title.toLowerCase(java.util.Locale.ROOT);
                    String n = root.getClass().getName().toLowerCase(java.util.Locale.ROOT);
                    if (t.contains("volume") || n.contains("volume")) watch(root, title);
                } catch (Throwable t) {
                    Log.e("volumen: ventana", t);
                }
            }
        });
        Log.i("volumen: diagnóstico del panel activo (solo mira)");
    }

    /** Vigila la ventana del volumen: cada vez que cambia su forma, se apunta el árbol. */
    private static void watch(View root, final String title) {
        if (WATCHED.containsKey(root)) return;
        WATCHED.put(root, Boolean.TRUE);
        Log.i("volumen: vigilo la ventana «" + title + "»");
        final WeakReference<View> ref = new WeakReference<>(root);
        final ViewTreeObserver.OnGlobalLayoutListener l = new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                View r = ref.get();
                if (r != null) check(r, title);
            }
        };
        root.getViewTreeObserver().addOnGlobalLayoutListener(l);
        // Los listeners del ViewTreeObserver se pierden si la ventana se quita y se vuelve a poner.
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                v.getViewTreeObserver().removeOnGlobalLayoutListener(l);
                v.getViewTreeObserver().addOnGlobalLayoutListener(l);
                Log.i("volumen: la ventana aparece");
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                Log.i("volumen: la ventana se quita");
            }
        });
    }

    private static void check(View root, String title) {
        try {
            if (dumps >= MAX_DUMPS || !root.isShown() || root.getWidth() == 0) return;
            StringBuilder shape = new StringBuilder();
            shape(root, shape, 0);
            String s = shape.toString();
            if (s.equals(lastShape)) return;
            lastShape = s;
            dumps++;
            Log.i("volumen: árbol " + dumps + " de «" + title + "» (" + root.getWidth() + "×" + root.getHeight() + ")");
            int[] count = {0};
            dump(root, 0, count);
            if (count[0] >= MAX_NODES) Log.i("volumen: … (árbol cortado en " + MAX_NODES + " vistas)");
        } catch (Throwable t) {
            Log.e("volumen: árbol", t);
        }
    }

    /** Huella de la estructura (clases y visibilidad), sin tamaños: cambia al abrir o ampliar. */
    private static void shape(View v, StringBuilder b, int depth) {
        b.append(v.getClass().getSimpleName()).append(v.getVisibility()).append('(');
        if (v instanceof ViewGroup && depth < MAX_DEPTH) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) shape(g.getChildAt(i), b, depth + 1);
        }
        b.append(')');
    }

    private static void dump(View v, int depth, int[] count) {
        if (count[0]++ >= MAX_NODES) return;
        StringBuilder b = new StringBuilder("volumen: ");
        for (int i = 0; i < depth; i++) b.append("  ");
        b.append(v.getClass().getSimpleName());
        // Los padres de la clase hasta Android: dicen qué es una vista propia del plugin.
        StringBuilder sup = new StringBuilder();
        for (Class<?> c = v.getClass().getSuperclass(); c != null && c != Object.class; c = c.getSuperclass()) {
            if (sup.length() > 0) sup.append('<');
            sup.append(c.getSimpleName());
            if (c.getName().startsWith("android.")) break;
        }
        if (sup.length() > 0) b.append(" <").append(sup);
        if (depth == 0 || !v.getClass().getName().startsWith("android.")) b.append(" {").append(v.getClass().getName()).append('}');
        if (v.getId() != View.NO_ID) {
            try {
                b.append(" #").append(v.getResources().getResourceEntryName(v.getId()));
            } catch (Throwable t) {
                b.append(" #").append(Integer.toHexString(v.getId()));
            }
        }
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        b.append(" [").append(at[0]).append(',').append(at[1]).append(' ').append(v.getWidth()).append('×').append(v.getHeight()).append(']');
        if (v.getVisibility() != View.VISIBLE) b.append(v.getVisibility() == View.GONE ? " oculta" : " invisible");
        if (v.getAlpha() != 1f) b.append(" a").append(r2(v.getAlpha()));
        if (v.getScaleX() != 1f || v.getScaleY() != 1f) b.append(" escala ").append(r2(v.getScaleX())).append('/').append(r2(v.getScaleY()));
        if (v.getTranslationX() != 0f || v.getTranslationY() != 0f) {
            b.append(" mov ").append(Math.round(v.getTranslationX())).append(',').append(Math.round(v.getTranslationY()));
        }
        if (v.getTranslationZ() != 0f || v.getElevation() != 0f) b.append(" z").append(Math.round(v.getElevation() + v.getTranslationZ()));
        Drawable bg = v.getBackground();
        if (bg != null) b.append(" fondo ").append(bg.getClass().getSimpleName());
        if (v instanceof TextView) {
            CharSequence tx = ((TextView) v).getText();
            if (tx != null && tx.length() > 0) b.append(" «").append(tx.length() > 20 ? tx.subSequence(0, 20) + "…" : tx).append('»');
        }
        if (v instanceof ProgressBar) {
            ProgressBar pb = (ProgressBar) v;
            b.append(" valor ").append(pb.getProgress()).append('/').append(pb.getMax());
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            b.append(" hijos ").append(g.getChildCount());
            if (!g.getClipChildren()) b.append(" sin recorte");
        }
        Log.i(b.toString());
        if (v instanceof ViewGroup && depth < MAX_DEPTH) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) dump(g.getChildAt(i), depth + 1, count);
        }
    }

    private static String r2(float f) {
        return String.valueOf(Math.round(f * 100f) / 100f);
    }

    private VolumeProbe() {
    }
}
