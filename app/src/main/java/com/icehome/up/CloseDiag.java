package com.icehome.up;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewParent;

import java.lang.ref.WeakReference;

/**
 * Diagnóstico (3.10.28): después de cerrar una app con genio, algunos iconos se ven pequeños
 * casi un segundo y luego vuelven de golpe a su tamaño. Aquí solo se mira qué pasa en ese rato,
 * sin cambiar nada:
 * <ul>
 * <li>cómo está el icono real (tamaño, escala, transparencia, si se ve) al acabar el genio y
 * un poco después;</li>
 * <li>si MIUI sigue enseñando su icono flotante cuando el genio ya acabó, y con qué tamaño;</li>
 * <li>cuándo vuelve a enseñar MIUI el icono real.</li>
 * </ul>
 * Va al registro como «cierre: …». Solo las primeras {@link #MAX} veces tras arrancar.
 */
final class CloseDiag {

    /** Cuánto se vigila tras el fin del genio. */
    private static final long WATCH_MS = 1600;
    private static final int MAX = 8;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static int count;
    /** Fin del último cierre con genio (uptime); 0 si no se vigila nada. */
    private static volatile long endMs;
    private static volatile WeakReference<View> target;
    // Icono flotante visto tras el genio (solo hilo principal / hilos de MIUI: es diagnóstico).
    private static volatile int floatDraws, layerShows;
    private static volatile long floatFirst, floatLast, layerFirst, layerLast;
    private static volatile String floatSize, layerRect, layerRectLast;

    /** Hay un cierre recién acabado que vigilar. Rápido, para los filtros de los hooks. */
    static boolean watching() {
        long e = endMs;
        return e != 0 && SystemClock.uptimeMillis() - e < WATCH_MS;
    }

    /** El genio de cerrar acaba (lo llama Genie.stop, en cualquier hilo). */
    static void closed(WeakReference<View> icon, final boolean shown, final String why) {
        if (count >= MAX) return;
        count++;
        target = icon;
        floatDraws = 0;
        layerShows = 0;
        floatFirst = floatLast = layerFirst = layerLast = 0;
        floatSize = layerRect = layerRectLast = null;
        endMs = SystemClock.uptimeMillis();
        final long start = endMs;
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                Log.i("cierre: fin del genio (" + (shown ? "se vio" : "no se vio") + ", " + why + "); icono " + describe(view()));
            }
        });
        for (final long at : new long[]{150, 500, 1000}) {
            MAIN.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (endMs != start) return;                    // ya empezó otro cierre
                    Log.i("cierre: a " + at + " ms, icono " + describe(view()));
                }
            }, at);
        }
        MAIN.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (endMs != start) return;
                StringBuilder b = new StringBuilder("cierre: icono flotante de MIUI tras el genio: ");
                if (floatDraws == 0 && layerShows == 0) b.append("ninguno");
                if (floatDraws > 0) {
                    b.append("vista dibujada ").append(floatDraws).append(" veces de ").append(floatFirst)
                            .append(" a ").append(floatLast).append(" ms (").append(floatSize).append(')');
                }
                if (layerShows > 0) {
                    b.append(floatDraws > 0 ? "; " : "").append("capa ").append(layerShows).append(" veces de ")
                            .append(layerFirst).append(" a ").append(layerLast).append(" ms (")
                            .append(layerRect).append(" → ").append(layerRectLast).append(')');
                }
                Log.i(b.toString());
                endMs = 0;
            }
        }, WATCH_MS);
    }

    /** MIUI dibuja su icono flotante (FloatingIconView2). */
    static void floatDraw(View v) {
        long t = SystemClock.uptimeMillis() - endMs;
        if (floatDraws++ == 0) {
            floatFirst = t;
            floatSize = v.getWidth() + "×" + v.getHeight() + " escala " + r2(v.getScaleX()) + " transp. " + r2(v.getAlpha());
        }
        floatLast = t;
    }

    /** MIUI coloca su icono flotante como capa (FloatingIconLayer2.showSurfaceControl). */
    static void layerShow(Object rect, Object iconAlpha) {
        long t = SystemClock.uptimeMillis() - endMs;
        String r = String.valueOf(rect) + " a=" + iconAlpha;
        if (layerShows++ == 0) {
            layerFirst = t;
            layerRect = r;
        }
        layerLast = t;
        layerRectLast = r;
    }

    /** MIUI cambia la visibilidad de un icono (ShortcutIcon.setIconVisibility). */
    static void iconVisibility(Object icon, int visibility) {
        View v = view();
        if (v == null || icon != v) return;
        Log.i("cierre: MIUI pone el icono " + (visibility == View.VISIBLE ? "visible" : "oculto")
                + " a " + (SystemClock.uptimeMillis() - endMs) + " ms");
    }

    private static View view() {
        WeakReference<View> r = target;
        return r == null ? null : r.get();
    }

    private static String describe(View v) {
        if (v == null) return "desconocido";
        StringBuilder b = new StringBuilder();
        b.append(v.getClass().getSimpleName()).append(' ').append(v.getWidth()).append('×').append(v.getHeight())
                .append(" escala ").append(r2(v.getScaleX())).append('/').append(r2(v.getScaleY()))
                .append(" transp. ").append(r2(v.getAlpha()))
                .append(v.getVisibility() == View.VISIBLE ? " visible" : " no visible");
        if (v.getTranslationX() != 0f || v.getTranslationY() != 0f) {
            b.append(" desplazado ").append(Math.round(v.getTranslationX())).append(',').append(Math.round(v.getTranslationY()));
        }
        // Padres con escala distinta de 1 (carpeta, celda…), y dónde está.
        ViewParent p = v.getParent();
        String where = null;
        for (int i = 0; p instanceof View && i < 6; i++, p = p.getParent()) {
            View pv = (View) p;
            String n = pv.getClass().getSimpleName();
            if (where == null && (n.contains("Folder") || n.contains("Hotseat") || n.contains("CellLayout"))) where = n;
            if (pv.getScaleX() != 1f) b.append(", padre ").append(n).append(" escala ").append(r2(pv.getScaleX()));
        }
        if (where != null) b.append(", en ").append(where);
        // Hijos encogidos (la imagen del icono dentro de la vista).
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c.getScaleX() != 1f || c.getAlpha() != 1f || c.getVisibility() != View.VISIBLE) {
                    b.append(", hijo ").append(c.getClass().getSimpleName()).append(" escala ").append(r2(c.getScaleX()))
                            .append(" transp. ").append(r2(c.getAlpha()))
                            .append(c.getVisibility() == View.VISIBLE ? "" : " no visible");
                }
            }
        }
        return b.toString();
    }

    private static String r2(float f) {
        return String.valueOf(Math.round(f * 100f) / 100f);
    }

    private CloseDiag() {
    }
}
