package com.icehome.up;

import android.animation.ValueAnimator;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.PathInterpolator;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * Cajón inmersivo (ajuste {@code icehome_drawer_immersive}):
 * <ul>
 *   <li><b>La lista llega a los bordes de la pantalla.</b> Antes se cortaba encima del buscador y
 *       debajo de las categorías. Ahora la lista se estira hasta abajo del todo (el buscador flota
 *       encima, de cristal líquido) y hasta arriba de las categorías. Su relleno (padding) crece
 *       lo mismo, así que la primera y la última fila se quedan donde estaban y los iconos pasan
 *       por debajo del buscador y de las categorías al desplazarse.</li>
 *   <li><b>Las categorías se esconden al bajar</b> y vuelven al subir (o al llegar arriba), como la
 *       barra de Safari.</li>
 * </ul>
 *
 * <h3>Cómo, sin conocer la disposición del launcher</h3>
 * No se toca el XML ni los parámetros de disposición del launcher: cuando su padre coloca la lista
 * (aviso {@link View.OnLayoutChangeListener}), se vuelve a colocar al momento con los bordes
 * estirados ({@link View#layout}). Para que lo estirado se vea, los padres de la lista dejan de
 * recortar a sus hijas. El buscador y las categorías se suben por encima de la lista con una
 * elevación mínima (sin sombra), solo si estaban debajo en el orden de dibujo.
 *
 * <p>Las categorías se mueven con la <i>matriz de animación</i> y el <i>alfa de transición</i>,
 * dos canales de dibujo que el launcher no usa; escondidas del todo pasan a INVISIBLE para que no
 * reciban toques. Todo se anota una vez en el registro. Hilo principal; nunca lanza.
 */
final class DrawerImmersive {

    /** Lo pone Tune. */
    static volatile boolean enabled = true;

    private static final WeakHashMap<View, St> ST = new WeakHashMap<>();
    private static boolean logged;

    /** Estado de cada lista. No retiene vistas (todo débil o números). */
    private static final class St {
        WeakReference<View> header, bar, headerZ, barZ;
        int natL, natT, natR, natB;                     // donde la puso el launcher
        int ourT = Integer.MIN_VALUE, ourB = Integer.MIN_VALUE;
        int extTop, extBot;
        int padT0 = -1, padB0 = -1, padTset = -1, padBset = -1;
        int lastOff = -1, acc;
        float k;                                        // 0 categorías a la vista, 1 escondidas
        int dir;                                        // hacia dónde va la animación: 1 esconder, -1 enseñar
        boolean weHid;
    }

    private DrawerImmersive() {
    }

    // ------------------------------------------------------------------ preparar

    /** Desde el dibujo de la lista: la primera vez se prepara; luego, solo mira el desplazamiento. */
    static void onDraw(View list, int off) {
        if (!enabled) return;
        St s = ST.get(list);
        if (s == null) {
            if (!list.isAttachedToWindow() || list.getWidth() == 0) return;
            s = new St();
            ST.put(list, s);
            setup(list, s);
        }
        scrolled(list, s, off);
    }

    private static void setup(View list, St s) {
        try {
            View root = list.getRootView();
            View bar = DrawerFx.bar();
            View tabs = findTabs(root);
            if (bar != null && !(bar.isAttachedToWindow() && bar.getRootView() == root)) bar = null;
            View header = tabs == null ? null : highestWithout(tabs, list, bar);
            View barTop = bar == null ? null : highestWithout(bar, list, header);
            s.header = header == null ? null : new WeakReference<>(header);
            s.bar = bar == null ? null : new WeakReference<>(bar);
            // Buscador y categorías por encima de la lista.
            View hz = header == null ? null : raise(header, list);
            View bz = bar == null ? null : raise(bar, list);
            s.headerZ = hz == null ? null : new WeakReference<>(hz);
            s.barZ = bz == null ? null : new WeakReference<>(bz);
            list.addOnLayoutChangeListener(LAYOUT);
            if (list instanceof ViewGroup) ((ViewGroup) list).setClipToPadding(false);
            list.requestLayout();
            if (!logged) {
                logged = true;
                StringBuilder b = new StringBuilder("cajón inmersivo: lista ").append(describe(list)).append(", padres ");
                int n = 0;
                for (ViewParent p = list.getParent(); p instanceof View && n < 8; p = p.getParent(), n++) {
                    b.append(n == 0 ? "" : " < ").append(describe((View) p));
                }
                b.append("; categorías ").append(header == null ? "no encontradas" : describe(header));
                b.append(hz == null ? "" : " (encima: " + hz.getClass().getSimpleName() + ")");
                b.append("; buscador ").append(barTop == null ? "no encontrado" : describe(barTop));
                b.append(bz == null ? "" : " (encima: " + bz.getClass().getSimpleName() + ")");
                Log.i(b.toString());
            }
        } catch (Throwable t) {
            Log.e("cajón inmersivo: preparar", t);
        }
    }

    /** La pestaña de una categoría (lleva la etiqueta de DrawerFx) y, de ella, la tira de pestañas. */
    private static View findTabs(View root) {
        View pill = root.findViewWithTag(DrawerFx.PILL);
        if (pill == null) return null;
        ViewParent p = pill.getParent();
        return p instanceof View ? (View) p : pill;
    }

    /** El antepasado más alto de {@code v} que no contiene a {@code a} ni a {@code b}. */
    private static View highestWithout(View v, View a, View b) {
        View best = v;
        for (ViewParent p = v.getParent(); p instanceof View; p = p.getParent()) {
            View pv = (View) p;
            if (contains(pv, a) || (b != null && contains(pv, b))) break;
            best = pv;
        }
        return best;
    }

    private static boolean contains(View anc, View v) {
        for (View c = v; c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) {
            if (c == anc) return true;
        }
        return false;
    }

    /**
     * Si {@code top} se dibuja antes que la lista (está debajo), se eleva su rama un poco en su
     * padre común con la lista. Devuelve la vista elevada, o null si no hacía falta.
     */
    private static View raise(View top, View list) {
        List<View> la = new ArrayList<>();
        for (View c = list; c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) la.add(c);
        View child = top;
        for (ViewParent p = top.getParent(); p instanceof ViewGroup; p = p.getParent()) {
            ViewGroup g = (ViewGroup) p;
            int i = la.indexOf(g);
            if (i > 0) {
                View listBranch = la.get(i - 1);
                if (g.indexOfChild(child) < g.indexOfChild(listBranch) && child.getZ() <= listBranch.getZ()) {
                    child.setTranslationZ(child.getTranslationZ() + 1f);
                    // Sin sombra: solo queremos el orden de dibujo.
                    child.setOutlineAmbientShadowColor(0);
                    child.setOutlineSpotShadowColor(0);
                    return child;
                }
                return null;
            }
            child = g;
        }
        return null;
    }

    private static String describe(View v) {
        String id = "";
        try {
            if (v.getId() != View.NO_ID) id = "#" + v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable ignored) {
        }
        return v.getClass().getSimpleName() + id + "[" + v.getLeft() + "," + v.getTop() + "," + v.getRight() + ","
                + v.getBottom() + (v instanceof ViewGroup && ((ViewGroup) v).getClipChildren() ? ",recorta" : "")
                + (v.getBackground() != null ? ",fondo " + v.getBackground().getClass().getSimpleName() : "") + "]";
    }

    // ------------------------------------------------------------------ estirar la lista

    private static final int[] LOC = new int[2], LOC2 = new int[2];

    private static final View.OnLayoutChangeListener LAYOUT = new View.OnLayoutChangeListener() {
        @Override
        public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            try {
                stretch(v, l, t, r, b);
            } catch (Throwable e) {
                Log.e("cajón inmersivo: colocar", e);
                v.removeOnLayoutChangeListener(this);
            }
        }
    };

    private static void stretch(View v, int l, int t, int r, int b) {
        St s = ST.get(v);
        if (s == null) return;
        if (!enabled) {
            unstretch(v, s);
            return;
        }
        if (t == s.ourT && b == s.ourB && l == s.natL && r == s.natR) return;    // es la nuestra
        s.natL = l;
        s.natT = t;
        s.natR = r;
        s.natB = b;
        View root = v.getRootView();
        View parent = v.getParent() instanceof View ? (View) v.getParent() : null;
        if (parent == null) return;
        parent.getLocationInWindow(LOC);
        int listTop = LOC[1] + t, listBot = LOC[1] + b;
        // Arriba: hasta lo alto de las categorías (si están encima de la lista).
        int extTop = 0;
        View header = s.header == null ? null : s.header.get();
        if (header != null && header.isAttachedToWindow() && (header.isShown() || s.weHid)) {
            header.getLocationInWindow(LOC2);
            if (LOC2[1] < listTop) extTop = listTop - LOC2[1];
        }
        // Abajo: hasta el final de la ventana.
        int extBot = Math.max(0, root.getHeight() - listBot);
        s.extTop = extTop;
        s.extBot = extBot;
        s.ourT = t - extTop;
        s.ourB = b + extBot;
        if (extTop == 0 && extBot == 0) return;
        // Que no se recorte lo estirado: los padres hasta la ventana dejan de recortar.
        for (ViewParent p = v.getParent(); p instanceof ViewGroup; p = p.getParent()) {
            ViewGroup g = (ViewGroup) p;
            if (g.getClipChildren()) g.setClipChildren(false);
            if (g.getClipToPadding()) g.setClipToPadding(false);
        }
        v.layout(l, s.ourT, r, s.ourB);
        // Relleno: lo que tenía el launcher más lo estirado (la primera y la última fila no se mueven).
        if (v.getPaddingTop() != s.padTset) s.padT0 = v.getPaddingTop();
        if (v.getPaddingBottom() != s.padBset) s.padB0 = v.getPaddingBottom();
        s.padTset = s.padT0 + extTop;
        s.padBset = s.padB0 + extBot;
        if (v.getPaddingTop() != s.padTset || v.getPaddingBottom() != s.padBset) {
            v.setPadding(v.getPaddingLeft(), s.padTset, v.getPaddingRight(), s.padBset);
        }
        if (v instanceof ViewGroup) ((ViewGroup) v).setClipToPadding(false);
        if (!stretchLogged) {
            stretchLogged = true;
            Log.i("cajón inmersivo: lista estirada " + extTop + " px arriba y " + extBot + " px abajo");
        }
    }

    private static boolean stretchLogged;

    /** Ajuste apagado: relleno del launcher y que la vuelva a colocar él. */
    private static void unstretch(View v, St s) {
        if (s.padTset < 0) return;
        if (v.getPaddingTop() == s.padTset && v.getPaddingBottom() == s.padBset) {
            v.setPadding(v.getPaddingLeft(), s.padT0, v.getPaddingRight(), s.padB0);
        }
        s.padTset = s.padBset = -1;
        s.ourT = s.ourB = Integer.MIN_VALUE;
        setK(s, 0f);
        v.requestLayout();
    }

    // ------------------------------------------------------------------ categorías al desplazarse

    private static final ValueAnimator ANIM = ValueAnimator.ofFloat(0f, 1f);
    private static boolean animInit;
    private static WeakReference<View> animList;
    private static float animFrom, animTo;
    private static final Matrix M = new Matrix();
    /** Desplazamiento acumulado (px) en un sentido antes de esconder o enseñar. */
    private static final float SLOP_DP = 12f;

    private static void scrolled(View list, St s, int off) {
        if (off < 0) return;
        int last = s.lastOff;
        s.lastOff = off;
        if (last < 0) return;
        View header = s.header == null ? null : s.header.get();
        if (header == null) return;
        float dp = list.getResources().getDisplayMetrics().density;
        int d = off - last;
        if (d == 0) return;
        // Cerca de arriba, siempre a la vista.
        if (off <= header.getHeight()) {
            animate(list, s, 0f);
            return;
        }
        if ((d > 0) != (s.acc > 0)) s.acc = 0;
        s.acc += d;
        if (s.acc > SLOP_DP * dp) animate(list, s, 1f);
        else if (s.acc < -SLOP_DP * dp) animate(list, s, 0f);
    }

    private static void animate(View list, St s, float to) {
        int dir = to > 0.5f ? 1 : -1;
        if (s.dir == dir || (s.k == to && !ANIM.isRunning())) {
            s.dir = dir;
            return;
        }
        s.dir = dir;
        if (!animInit) {
            animInit = true;
            ANIM.setDuration(280);
            ANIM.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
            ANIM.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    View l = animList == null ? null : animList.get();
                    St st = l == null ? null : ST.get(l);
                    if (st == null) return;
                    float f = va.getAnimatedFraction();
                    setK(st, animFrom + (animTo - animFrom) * f);
                }
            });
        }
        if (ANIM.isRunning()) ANIM.cancel();
        animList = new WeakReference<>(list);
        animFrom = s.k;
        animTo = to;
        ANIM.start();
    }

    /** Pone las categorías en {@code k} (0 a la vista, 1 fuera por arriba). */
    private static void setK(St s, float k) {
        s.k = k;
        View h = s.header == null ? null : s.header.get();
        if (h == null) return;
        try {
            if (k <= 0.001f) {
                h.setAnimationMatrix(null);
                h.setTransitionAlpha(1f);
            } else {
                h.getLocationInWindow(LOC2);
                float dist = LOC2[1] + h.getHeight();           // hasta salir del todo por arriba
                M.setTranslate(0f, -dist * k);
                h.setAnimationMatrix(M);
                h.setTransitionAlpha(1f - k);
            }
            if (k >= 0.999f) {
                if (h.getVisibility() == View.VISIBLE) {
                    h.setVisibility(View.INVISIBLE);            // que no recoja toques escondida
                    s.weHid = true;
                }
            } else if (s.weHid) {
                s.weHid = false;
                if (h.getVisibility() == View.INVISIBLE) h.setVisibility(View.VISIBLE);
            }
        } catch (Throwable t) {
            Log.e("cajón inmersivo: categorías", t);
        }
    }

    /** Cajón cerrado: categorías a la vista para la próxima vez. */
    static void reset() {
        if (ANIM.isRunning()) ANIM.cancel();
        for (St s : ST.values()) {
            s.dir = 0;
            s.acc = 0;
            s.lastOff = -1;
            if (s.k != 0f) setK(s, 0f);
        }
    }

    // ------------------------------------------------------------------ el buscador, para la lente

    /**
     * Dónde está el buscador, en px de la lista, si está a la vista y encima de ella; null si no.
     * {@code out[0]} recibe su transparencia (la suya por la de sus padres).
     */
    static RectF barRect(View list, float[] out) {
        if (!enabled) return null;
        St s = ST.get(list);
        View bar = s == null || s.bar == null ? null : s.bar.get();
        if (bar == null || !bar.isShown() || bar.getWidth() == 0) return null;
        float a = 1f;
        for (View p = bar; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) a *= p.getAlpha();
        if (a <= 0.01f) return null;
        bar.getLocationInWindow(LOC);
        list.getLocationInWindow(LOC2);
        float sx = bar.getScaleX(), sy = bar.getScaleY();
        float l = LOC[0] - LOC2[0], t = LOC[1] - LOC2[1];
        RectF r = new RectF(l, t, l + bar.getWidth() * sx, t + bar.getHeight() * sy);
        if (r.bottom <= 0 || r.top >= list.getHeight()) return null;
        out[0] = a;
        return r;
    }
}
