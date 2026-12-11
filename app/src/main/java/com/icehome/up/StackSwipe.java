package com.icehome.up;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Outline;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XC_MethodReplacement;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

/**
 * Pila de widgets estilo HyperOS 4 para el launcher de Kashi V7.5 (com.kx.home.WidgetStack$Layer).
 *
 * BARAJA: detrás de la tarjeta activa se ven las siguientes en diagonal (arriba-derecha),
 * cada una más pequeña, transparente y desenfocada. Cada tarjeta tiene su propio contorno
 * redondeado y ningún contenedor recorta, así la baraja se ve también en reposo.
 *
 * ARRASTRE VERTICAL, como HyperOS 4: la tarjeta sigue al dedo (con goma al final) y se encoge
 * un poco; la de detrás se va adelantando.
 *
 * AL SOLTAR, un solo muelle (progreso 0→1) mueve todo a la par:
 *  - si pasa del 22 % de la altura o hay un tirón, la de delante sigue su camino media altura
 *    mientras se desenfoca y desaparece, y la de detrás crece hasta su sitio;
 *  - si no, vuelve a su sitio sin rebote marcado.
 *
 * Flujo de Kashi: touch() -> layoutPages(dy) -> render(...); al soltar -> release(dy, vy).
 * Sustituimos layoutPages y release y, tras render(), aplicamos nuestras transformaciones.
 */
final class StackSwipe {

    // ---------------------------------------------------------------- ajustes
    // Arrastre (solo vertical)
    static final float RADIUS_DP = 72f;           // hasta aquí sigue al dedo; luego, goma
    static final float RUBBER_K = 0.6f;           // fuerza de la goma logarítmica (× radio)
    static final float FOLLOW = 0.9f;             // la tarjeta se mueve un poco menos que el dedo
    static final float DRAG_SCALE = 0.96f;        // escala al arrastrar
    static final float REVEAL_WHILE_DRAG = 0.35f; // cuánto se adelanta la de detrás al arrastrar
    static final float COMMIT_REVEAL_BOOST = 0.12f;
    static final float PARALLAX = 0.08f;          // las de detrás siguen al dedo (÷ nivel)
    // Decisión al soltar
    static final float COMMIT_FRACTION = 0.22f;   // de la altura del widget
    static final float FLING_DP = 600f;           // dp/s en el sentido del arrastre
    // Cambio (2026-12-03, copiado del vídeo de HyperOS 4): suave, sin lanzar ni inclinar.
    static final float SWAP_TRAVEL = 0.5f;        // recorrido de la que se va (× altura)
    static final float SWAP_SCALE = 0.92f;        // y se encoge un poco mientras se desvanece
    static final float SWAP_RESPONSE = 0.42f, SWAP_DAMPING = 0.92f;
    static final float RETURN_RESPONSE = 0.40f, RETURN_DAMPING = 0.86f;
    static final float SEND_BLUR_DP = 12f;
    // Baraja
    static final int DECK_VISIBLE = 2;
    static final float DECK_DX_DP = 8f, DECK_DY_DP = 10f;   // por nivel: derecha y arriba
    static final float DECK_SCALE = 0.03f, DECK_ALPHA = 0.18f, DECK_BLUR_DP = 7f;
    static final float DECK_SPREAD = 0.5f;        // cuánto se abre al tocar
    static final float SPREAD_RESPONSE = 0.40f, SPREAD_DAMPING = 0.86f;
    static final long SPREAD_DELAY_MS = 60;

    // ------------------------------------------------------------ reflexión
    private static Field fPages, fCur, fKey, fSettle, fFront, fShowAll, fBase, fTracking, fDragging, fDownY, fSlop;
    private static Method mViewsOf, mHeight, mRender, mHideDotsLater, mSave, mCancelChildren, mShowDots;

    // ---------------------------------------------------------------- estado
    static final class St {
        VelocityTracker vt;
        float downRawX, downRawY, anchorX, rawDx;
        float curVx, curVy;
        boolean active;           // nuestro arrastre/física controla las transformaciones
        boolean beyond;           // pasado el umbral de envío
        boolean renderedOnce;     // ya se pidió a Kashi un render en este gesto
        float dx, dy, scale = 1f, stx = 1f, sty = 1f, tilt, alpha = 1f, blur, reveal;
        int frontPage = -1;
        float frontZ;
        float spread;
        ValueAnimator spreadAnim;
        Runnable spreadPending;
    }

    private static final float[] POSE = new float[5];   // reutilizado por deck() en el hilo de UI
    private static final Map<View, St> STATE = new WeakHashMap<>();
    private static final Map<View, Float> BLUR = new WeakHashMap<>();
    private static final Map<View, Integer> HW = new WeakHashMap<>();
    private static final Map<View, Float> RADIUS = new WeakHashMap<>();
    /** Estado original (clipChildren, clipToPadding, clipToOutline, Z) de los contenedores tocados. */
    private static final Map<View, float[]> SAVED = new WeakHashMap<>();
    private static final Map<View, List<ViewGroup>> RAISED = new WeakHashMap<>();

    static St st(View layer) {
        St s = STATE.get(layer);
        if (s == null) {
            s = new St();
            STATE.put(layer, s);
        }
        return s;
    }

    // --------------------------------------------------------------- instalar

    static void install(ClassLoader cl) {
        Class<?> layer = XposedHelpers.findClassIfExists("com.kx.home.WidgetStack$Layer", cl);
        Class<?> stack = XposedHelpers.findClassIfExists("com.kx.home.WidgetStack", cl);
        if (layer == null || stack == null) {
            XposedBridge.log("IceHome: no se encuentra WidgetStack (¿no es el launcher de Kashi V7.5?)");
            return;
        }
        try {
            fPages = field(layer, "pages");
            fCur = field(layer, "cur");
            fKey = field(layer, "key");
            fSettle = field(layer, "settle");
            fFront = field(layer, "front");
            fShowAll = field(layer, "showAll");
            fBase = field(layer, "base");
            fTracking = field(layer, "tracking");
            fDragging = field(layer, "dragging");
            fDownY = field(layer, "downY");
            fSlop = field(layer, "slop");
            mViewsOf = method(layer, "viewsOf", int.class);
            mHeight = method(layer, "height");
            mRender = method(layer, "render", int.class, int.class, float.class, boolean.class, float.class);
            mHideDotsLater = method(layer, "hideDotsLater");
            mCancelChildren = method(layer, "cancelChildren", MotionEvent.class);
            mShowDots = method(layer, "showDots");
            mSave = method(stack, "save", long.class, List.class, int.class);
            method(layer, "layoutPages", float.class);
            method(layer, "touch", MotionEvent.class);
        } catch (Throwable t) {
            XposedBridge.log("IceHome: la estructura de WidgetStack ha cambiado, no se aplica la animación");
            XposedBridge.log(t);
            return;
        }

        XposedHelpers.findAndHookMethod(layer, "render",
                int.class, int.class, float.class, boolean.class, float.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            afterRender((View) p.thisObject, (Integer) p.args[0]);
                        } catch (Throwable t) {
                            XposedBridge.log(t);
                        }
                    }
                });
        XposedHelpers.findAndHookMethod(layer, "layoutPages", float.class, new XC_MethodReplacement() {
            @Override
            protected Object replaceHookedMethod(MethodHookParam p) throws Throwable {
                try {
                    layoutPages((View) p.thisObject, (Float) p.args[0]);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                    XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
                }
                return null;
            }
        });
        XposedHelpers.findAndHookMethod(layer, "release", float.class, float.class, new XC_MethodReplacement() {
            @Override
            protected Object replaceHookedMethod(MethodHookParam p) throws Throwable {
                try {
                    release((View) p.thisObject);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                    XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
                }
                return null;
            }
        });
        XposedHelpers.findAndHookMethod(layer, "touch", MotionEvent.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    beforeTouch((View) p.thisObject, (MotionEvent) p.args[0]);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    afterTouch((View) p.thisObject, (MotionEvent) p.args[0]);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        });
        XposedBridge.log("IceHome: pila de widgets HyperOS 4 (v13, vertical) activa");
    }

    // ------------------------------------------------------------- arrastre

    static int next(int cur, int n) {
        return n >= 2 ? (cur + 1) % n : -1;
    }

    static void layoutPages(View layer, float dy) throws Throwable {
        St st = st(layer);
        boolean dragging = fDragging.getBoolean(layer);
        int cur = fCur.getInt(layer);
        if (!dragging) {
            if (!st.active) render(layer, cur, -1, 0f, false, 0f);   // reposo (o la física manda)
            return;
        }
        List<Integer> pages = pages(layer);
        int n = pages.size();
        float h = Math.max(1f, layer.getHeight());
        float R = dp(layer, RADIUS_DP);
        rubber(st, 0f, dy * FOLLOW, R);
        float ady = Math.abs(st.dy);
        float k = clamp01(ady / (h * 0.5f));
        st.scale = lerp(1f, DRAG_SCALE, clamp01(ady / R));
        st.stx = st.sty = 1f;
        st.tilt = 0f;
        st.alpha = 1f;
        st.blur = 0f;
        boolean beyond = ady >= COMMIT_FRACTION * h;
        if (beyond && !st.beyond) layer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        st.beyond = beyond;
        float targetReveal = REVEAL_WHILE_DRAG * k + (beyond ? COMMIT_REVEAL_BOOST : 0f);
        st.reveal += (targetReveal - st.reveal) * 0.35f;
        st.frontPage = cur;
        st.active = true;
        if (!st.renderedOnce) {
            st.renderedOnce = true;
            render(layer, cur, next(cur, n), k, true, 0f);   // Kashi prepara visibilidad y puntos
        } else {
            fastFrame(layer);
        }
    }

    /** Goma: lineal hasta R, logarítmica a partir de ahí. Escribe en st.dx/dy (sin arrays nuevos por fotograma). */
    static void rubber(St st, float x, float y, float R) {
        float m = (float) Math.hypot(x, y);
        float f = 1f;
        if (m > R && m != 0f) {
            float c = RUBBER_K * R;
            f = (R + c * (float) Math.log(1.0 + (m - R) / c)) / m;
        }
        st.dx = x * f;
        st.dy = y * f;
    }

    // ---------------------------------------------------------------- dibujo

    /** Tras cada render de Kashi: si el gesto manda, nuestras transformaciones; si no, reposo. */
    static void afterRender(View layer, int i) throws Throwable {
        if (fShowAll.getBoolean(layer)) return;
        St st = st(layer);
        if (st.active) {
            fastFrame(layer);
            return;
        }
        List<Integer> pages = pages(layer);
        if (i < 0 || i >= pages.size()) return;
        for (View v : viewsOf(layer, i)) {
            set(v, 0f, 0f, 1f, 1f, 1f, 0f, 0f);
            v.setTranslationZ(0f);
        }
        deck(layer, pages, i, 0f, st);
        setFront(layer, pages, i);
        if (!busy(layer)) raise(layer, false);
        unclip(layer);
    }

    /** Un fotograma sin pasar por el render de Kashi: tarjeta de delante + baraja. */
    static void fastFrame(View layer) {
        try {
            St st = st(layer);
            List<Integer> pages = pages(layer);
            int cur = fCur.getInt(layer);
            if (cur < 0 || cur >= pages.size()) return;
            boolean base = isBase(pages, cur);
            for (View v : viewsOf(layer, cur)) {
                if (!base && v.getVisibility() != View.VISIBLE) v.setVisibility(View.VISIBLE);
                set(v, st.dx, st.dy, st.scale * st.stx, st.scale * st.sty, st.alpha, st.blur, st.tilt);
                v.setTranslationZ(st.frontZ);
                hwLayer(v, true);
            }
            deck(layer, pages, cur, st.reveal, st);
            setFront(layer, pages, st.frontPage >= 0 ? st.frontPage : cur);
            raise(layer, true);
            unclip(layer);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    /** Baraja: las siguientes detrás, en diagonal. reveal (0..1) la adelanta un nivel. */
    private static void deck(View layer, List<Integer> pages, int cur, float reveal, St st) throws Throwable {
        int n = pages.size();
        if (n < 2) return;
        float spreadMul = 1f + DECK_SPREAD * st.spread;
        boolean dragging = fDragging.getBoolean(layer);
        float radius = cornerRadius(layer);
        int last = Math.min(n - 1, DECK_VISIBLE + 1);
        for (int d = 1; d <= last; d++) {
            int page = (cur + d) % n;
            float depth = d - reveal;
            float[] p = pose(layer, depth, spreadMul, POSE);
            if (st.active && dragging && depth > 0.05f) {
                p[0] += st.dx * PARALLAX / depth;
                p[1] += st.dy * PARALLAX / depth;
            }
            boolean base = isBase(pages, page);
            for (View v : viewsOf(layer, page)) {
                if (!base && v.getVisibility() != View.VISIBLE && p[3] > 0.003f) v.setVisibility(View.VISIBLE);
                set(v, p[0], p[1], p[2], p[2], p[3], p[4], 0f);
                v.setTranslationZ(-0.01f * Math.max(0f, depth));
                roundCard(v, radius);
                if (st.active) hwLayer(v, true);
            }
        }
        for (View v : viewsOf(layer, cur)) roundCard(v, radius);
    }

    /** Pose de un nivel: {tx, ty, escala, opacidad, blur}. Profundidad < 0 = se pasa hacia delante. */
    static float[] pose(View v, float depth, float spreadMul) {
        return pose(v, depth, spreadMul, new float[5]);
    }

    /** Igual, pero escribe en out (la baraja lo reutiliza cada fotograma: cero basura). Solo hilo de UI. */
    static float[] pose(View v, float depth, float spreadMul, float[] out) {
        float dens = v.getResources().getDisplayMetrics().density;
        float dd = Math.max(-0.4f, depth);
        float pos = Math.max(0f, dd);
        float alpha = 1f - DECK_ALPHA * pos;
        if (pos > DECK_VISIBLE) alpha *= clamp01(DECK_VISIBLE + 1f - pos);
        out[0] = DECK_DX_DP * dens * dd * spreadMul;
        out[1] = -DECK_DY_DP * dens * dd * spreadMul;
        out[2] = 1f - DECK_SCALE * dd;
        out[3] = clamp01(alpha);
        out[4] = DECK_BLUR_DP * dens * pos;
        return out;
    }

    static void set(View v, float tx, float ty, float sx, float sy, float a, float blurPx, float rot) {
        v.setClipBounds(null);
        v.setTranslationX(tx);
        v.setTranslationY(ty);
        v.setScaleX(sx);
        v.setScaleY(sy);
        v.setRotation(rot);
        v.setAlpha(clamp01(a));
        blur(v, blurPx);
    }

    static void blur(View v, float r) {
        if (Build.VERSION.SDK_INT < 31) return;
        // Escalones de 3 dp: crear un desenfoque nuevo cuesta, y con pasos de 1 px se rehacía
        // casi en cada fotograma (tirones en GPU modestas). A simple vista no se nota el salto.
        float step = 3f * v.getResources().getDisplayMetrics().density;
        r = Math.round(r / step) * step;
        if (r < 1f) r = 0f;
        Float last = BLUR.get(v);
        if ((last == null && r == 0f) || (last != null && last == r)) return;
        try {
            v.setRenderEffect(r == 0f ? null : RenderEffect.createBlurEffect(r, r, Shader.TileMode.DECAL));
            if (r == 0f) BLUR.remove(v);
            else BLUR.put(v, r);
        } catch (Throwable ignored) {
        }
    }

    private static void setFront(View layer, List<Integer> pages, int page) throws Throwable {
        if (fFront.getInt(layer) != page) fFront.setInt(layer, page);
        // Página base (el widget original) = Integer.MIN_VALUE: Kashi la pone encima con Z −1 en el Layer.
        layer.setTranslationZ(isBase(pages, page) ? -1f : 0f);
        layer.invalidate();
    }

    /** Capa por hardware durante el gesto: mover/escalar/fundir no redibuja el widget. */
    static void hwLayer(View v, boolean on) {
        if (on) {
            if (HW.containsKey(v)) return;
            HW.put(v, v.getLayerType());
            if (v.getLayerType() != View.LAYER_TYPE_HARDWARE) v.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        } else {
            Integer t = HW.remove(v);
            if (t != null && v.getLayerType() != t) v.setLayerType(t, null);
        }
    }

    // ------------------------------------------------------ recortes y orden

    /**
     * Ningún contenedor recorta las tarjetas: desde el Layer hasta la página (CellLayout)
     * se quitan clipChildren, clipToPadding y clipToOutline. Las esquinas las pone cada
     * tarjeta con su propio contorno (roundCard). Se mantiene también en reposo.
     */
    private static void unclip(View layer) {
        for (View v = layer; v != null; ) {
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                if (!SAVED.containsKey(g)) {
                    SAVED.put(g, new float[]{g.getClipChildren() ? 1 : 0, g.getClipToPadding() ? 1 : 0,
                            g.getClipToOutline() ? 1 : 0, g.getTranslationZ()});
                }
                if (g.getClipChildren()) g.setClipChildren(false);
                if (g.getClipToPadding()) g.setClipToPadding(false);
                if (g.getClipToOutline()) g.setClipToOutline(false);
                if (isPage(g)) break;
            }
            ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
    }

    /**
     * Durante el gesto, además, toda la jerarquía (hasta la raíz) deja de recortar y sube su
     * Z para que la tarjeta pase por encima de iconos, dock y buscador. Se restaura al acabar.
     */
    private static void raise(View layer, boolean on) {
        if (on) {
            if (RAISED.containsKey(layer)) return;
            List<ViewGroup> chain = new ArrayList<>();
            View root = layer.getRootView();
            for (View v = layer.getParent() instanceof View ? (View) layer.getParent() : null; v != null; ) {
                if (v instanceof ViewGroup && v != root && v.getId() != android.R.id.content) {
                    ViewGroup g = (ViewGroup) v;
                    if (!SAVED.containsKey(g)) {
                        SAVED.put(g, new float[]{g.getClipChildren() ? 1 : 0, g.getClipToPadding() ? 1 : 0,
                                g.getClipToOutline() ? 1 : 0, g.getTranslationZ()});
                    }
                    g.setClipChildren(false);
                    g.setClipToPadding(false);
                    g.setClipToOutline(false);
                    g.setTranslationZ(SAVED.get(g)[3] + 1f);
                    chain.add(g);
                }
                if (v == root) break;
                ViewParent p = v.getParent();
                v = p instanceof View ? (View) p : null;
            }
            RAISED.put(layer, chain);
        } else {
            for (View v : new ArrayList<>(HW.keySet())) hwLayer(v, false);
            List<ViewGroup> chain = RAISED.remove(layer);
            if (chain == null) return;
            boolean belowPage = true;
            for (ViewGroup g : chain) {
                float[] s = SAVED.get(g);
                if (s == null) continue;
                g.setTranslationZ(s[3]);
                if (!belowPage) {           // por encima de la página: recorte original
                    g.setClipChildren(s[0] != 0);
                    g.setClipToPadding(s[1] != 0);
                    g.setClipToOutline(s[2] != 0);
                }
                if (isPage(g)) belowPage = false;
            }
        }
    }

    private static boolean isPage(View v) {
        for (Class<?> c = v.getClass(); c != null && c != View.class; c = c.getSuperclass()) {
            if (c.getName().endsWith(".CellLayout")) return true;
        }
        return false;
    }

    /** Radio de las esquinas del widget (del contorno original del contenedor). */
    private static float cornerRadius(View layer) {
        Float r = RADIUS.get(layer);
        if (r != null) return r;
        float rad = 0f;
        try {   // el mismo radio que usa MIUI para los widgets (20 dp estándar, 16 dp compacto)
            Class<?> rc = Class.forName("com.miui.home.common.widget.RoundedCornerEnforcement", false,
                    layer.getClass().getClassLoader());
            rad = (Float) rc.getMethod("computeEnforcedRadius", android.content.Context.class)
                    .invoke(null, layer.getContext());
        } catch (Throwable ignored) {
        }
        if (rad <= 0f) try {
            View base = (View) fBase.get(layer);
            if (base != null && base.getOutlineProvider() != null && !(base.getOutlineProvider() instanceof CardOutline)) {
                Outline o = new Outline();
                base.getOutlineProvider().getOutline(base, o);
                rad = o.getRadius();
            }
        } catch (Throwable ignored) {
        }
        if (rad <= 0f) rad = dp(layer, 20f);
        RADIUS.put(layer, rad);
        return rad;
    }

    private static void roundCard(View v, float radius) {
        ViewOutlineProvider p = v.getOutlineProvider();
        if (!(p instanceof CardOutline) || ((CardOutline) p).radius != radius) v.setOutlineProvider(new CardOutline(radius));
        if (!v.getClipToOutline()) v.setClipToOutline(true);
    }

    static final class CardOutline extends ViewOutlineProvider {
        final float radius;

        CardOutline(float radius) {
            this.radius = radius;
        }

        @Override
        public void getOutline(View view, Outline outline) {
            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
        }
    }

    private static boolean busy(View layer) throws Throwable {
        ValueAnimator s = (ValueAnimator) fSettle.get(layer);
        St st = STATE.get(layer);
        return (s != null && s.isRunning()) || fTracking.getBoolean(layer) || fDragging.getBoolean(layer)
                || (st != null && (st.active || (st.spreadAnim != null && st.spreadAnim.isRunning())));
    }

    // ---------------------------------------------------------------- toque

    static void beforeTouch(View layer, MotionEvent e) throws Throwable {
        St st = st(layer);
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            if (st.vt == null) st.vt = VelocityTracker.obtain();
            else st.vt.clear();
            st.rawDx = 0f;
            st.tilt = 0f;
            st.curVx = st.curVy = 0f;
            st.beyond = false;
            st.renderedOnce = false;
            st.downRawX = e.getRawX();
            st.downRawY = e.getRawY();
        }
        if (st.vt != null) {
            MotionEvent raw = MotionEvent.obtain(e);
            raw.setLocation(e.getRawX(), e.getRawY());
            st.vt.addMovement(raw);
            raw.recycle();
        }
    }

    /** Al tocar la baraja se abre un poco; al soltar (o al empezar a arrastrar) se cierra. */
    static void afterTouch(final View layer, MotionEvent e) throws Throwable {
        final St st = st(layer);
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            List<Integer> pages = pages(layer);
            if (pages == null || pages.size() < 2 || fShowAll.getBoolean(layer)) return;
            if (st.spreadPending != null) layer.removeCallbacks(st.spreadPending);
            st.spreadPending = new Runnable() {
                @Override
                public void run() {
                    st.spreadPending = null;
                    try {
                        if (fTracking.getBoolean(layer) && !fDragging.getBoolean(layer)) spread(layer, 1f);
                    } catch (Throwable t) {
                        XposedBridge.log(t);
                    }
                }
            };
            layer.postDelayed(st.spreadPending, SPREAD_DELAY_MS);
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL || !fTracking.getBoolean(layer)) {
            if (st.spreadPending != null) {
                layer.removeCallbacks(st.spreadPending);
                st.spreadPending = null;
            }
            if (st.spread > 0f || (st.spreadAnim != null && st.spreadAnim.isRunning())) spread(layer, 0f);
        }
    }

    private static void spread(final View layer, float to) {
        final St st = st(layer);
        if (st.spreadAnim != null) {
            st.spreadAnim.removeAllListeners();
            st.spreadAnim.cancel();
        }
        final ValueAnimator va = ValueAnimator.ofFloat(st.spread, to);
        Spring.apply(va, st.spread, to, 0f, SPREAD_RESPONSE, SPREAD_DAMPING);
        va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                st.spread = (Float) a.getAnimatedValue();
                try {
                    if (!st.active && !fDragging.getBoolean(layer)) render(layer, fCur.getInt(layer), -1, 0f, false, 0f);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        });
        va.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                // Último render ya sin animación en marcha: restaura el orden/recorte de la jerarquía.
                try {
                    if (st.spreadAnim == va && !st.active && !fDragging.getBoolean(layer)) {
                        render(layer, fCur.getInt(layer), -1, 0f, false, 0f);
                    }
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        });
        st.spreadAnim = va;
        va.start();
    }

    // --------------------------------------------------------------- soltar

    static void release(View layer) throws Throwable {
        St st = st(layer);
        if (!st.active) {
            render(layer, fCur.getInt(layer), -1, 0f, false, 0f);
            mHideDotsLater.invoke(layer);
            return;
        }
        List<Integer> pages = pages(layer);
        int n = pages.size();
        int cur = fCur.getInt(layer);
        int nb = next(cur, n);
        float vy = 0f;
        if (st.vt != null) {
            st.vt.computeCurrentVelocity(1000);
            vy = st.vt.getYVelocity();
        }
        float h = Math.max(1f, layer.getHeight());
        float dir = st.dy != 0f ? Math.signum(st.dy) : Math.signum(vy);
        boolean fling = Math.abs(vy) > dp(layer, FLING_DP) && vy * dir > 0f;
        boolean commit = nb >= 0 && dir != 0f && (Math.abs(st.dy) >= COMMIT_FRACTION * h || fling);

        ValueAnimator old = (ValueAnimator) fSettle.get(layer);
        if (old != null) old.cancel();
        physics(layer, pages, cur, nb, commit, dir, vy);
        mHideDotsLater.invoke(layer);
    }

    /**
     * Un solo muelle de progreso (0→1) que arranca con la velocidad del dedo. Con cambio: la de
     * delante sigue media altura, se encoge, se desenfoca y desaparece; la de detrás crece a su
     * sitio. Sin cambio: todo vuelve a reposo.
     */
    private static void physics(final View layer, final List<Integer> pages, final int cur, final int nb,
                                final boolean commit, float dir, float vy) {
        final St st = st(layer);
        final float dens = layer.getResources().getDisplayMetrics().density;
        final float h = Math.max(1f, layer.getHeight());
        final float y0 = st.dy, s0 = st.scale, r0 = st.reveal;
        final float yEnd = commit ? dir * SWAP_TRAVEL * h : 0f;
        final float sEnd = commit ? SWAP_SCALE : 1f, rEnd = commit ? 1f : 0f;
        final float blurEnd = SEND_BLUR_DP * dens;
        final float resp = commit ? SWAP_RESPONSE : RETURN_RESPONSE, damp = commit ? SWAP_DAMPING : RETURN_DAMPING;
        // Velocidad inicial del progreso = la del dedo en el mismo sentido (tope: que no salga disparado).
        float span = yEnd - y0;
        final float[] pr = {0f, Math.abs(span) > 1f ? Math.max(0f, Math.min(6f, vy / span)) : 0f};
        if (commit) layer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);

        final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);   // solo como reloj cancelable por Kashi
        va.setDuration(4000);
        va.setInterpolator(null);
        final long[] last = {0L};
        final long[] stats = {System.nanoTime(), 0L, 0L};   // inicio, fotogramas, tirones
        final float frameS = frameSeconds(layer);
        final float[] clock = {0f};
        final boolean[] finished = {false};
        va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                if (finished[0]) return;       // end() vuelve a llamar aquí: evita la recursión
                long now = System.nanoTime();
                float dt = last[0] == 0L ? 1f / 120f : Math.min(1f / 30f, (now - last[0]) / 1e9f);
                if (last[0] != 0L && (now - last[0]) / 1e9f > frameS * 1.5f) stats[2]++;
                stats[1]++;
                last[0] = now;
                clock[0] += dt;
                springStep(pr, 1f, resp, damp, dt);
                float q = pr[0];
                st.dx = 0f;
                st.dy = lerp(y0, yEnd, q);
                st.scale = lerp(s0, sEnd, q);
                st.reveal = lerp(r0, rEnd, q);
                st.tilt = 0f;
                st.stx = st.sty = 1f;
                // La que se va desaparece algo antes de acabar el recorrido.
                float f = commit ? smooth(clamp01(q / 0.8f)) : 0f;
                st.alpha = 1f - f;
                st.blur = blurEnd * f;
                st.frontPage = cur;
                st.frontZ = 0f;
                fastFrame(layer);

                boolean settled = Math.abs(1f - q) < 0.002f && Math.abs(pr[1]) < 0.02f;
                if (settled || clock[0] > 1.5f) {
                    finished[0] = true;
                    final ValueAnimator self = a;
                    layer.post(new Runnable() {
                        @Override
                        public void run() {
                            if (self.isRunning()) self.end();
                        }
                    });
                }
            }
        });
        va.addListener(new AnimatorListenerAdapter() {
            boolean done;

            @Override
            public void onAnimationCancel(Animator a) {
                end();
            }

            @Override
            public void onAnimationEnd(Animator a) {
                end();
            }

            private void end() {
                if (done) return;
                done = true;
                finished[0] = true;
                if (commit) settle(layer, pages, nb);
                reset(layer, cur, nb);
                render(layer, commit ? nb : cur, -1, 0f, false, 0f);
                XposedBridge.log("IceHome: pila " + stats[1] + " fotogramas en "
                        + (System.nanoTime() - stats[0]) / 1_000_000L + " ms (" + stats[2] + " tirones)");
            }
        });
        try {
            fSettle.set(layer, va);
        } catch (Throwable ignored) {
        }
        va.start();
    }

    /** Duración de un fotograma de la pantalla (s). */
    private static float frameSeconds(View v) {
        android.view.Display d = v.getDisplay();
        float hz = d != null ? d.getRefreshRate() : 60f;
        return 1f / Math.max(30f, hz);
    }

    /** Muelle semi-implícito con subpasos de 1/240 s. s = {posición, velocidad}. */
    static void springStep(float[] s, float target, float response, float damping, float dt) {
        float w = (float) (2 * Math.PI) / response, k = w * w;
        float c = 2f * damping * (float) Math.sqrt(k);
        int n = Math.max(1, (int) Math.ceil(dt * 240f));
        float h = dt / n;
        for (int i = 0; i < n; i++) {
            s[1] += (-k * (s[0] - target) - c * s[1]) * h;
            s[0] += s[1] * h;
        }
    }

    private static void reset(View layer, int a, int b) {
        St st = st(layer);
        st.active = false;
        st.beyond = false;
        st.renderedOnce = false;
        st.dx = st.dy = st.tilt = st.blur = st.reveal = st.frontZ = 0f;
        st.scale = st.alpha = st.stx = st.sty = 1f;
        st.frontPage = -1;
        try {
            if (a >= 0) for (View v : viewsOf(layer, a)) set(v, 0f, 0f, 1f, 1f, 1f, 0f, 0f);
            if (b >= 0) for (View v : viewsOf(layer, b)) set(v, 0f, 0f, 1f, 1f, 1f, 0f, 0f);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void settle(View layer, List<Integer> pages, int target) {
        try {
            fCur.setInt(layer, target);
            mSave.invoke(null, fKey.getLong(layer), pages, target);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    // ------------------------------------------------------------- utilidades

    @SuppressWarnings("unchecked")
    static List<Integer> pages(View layer) throws Throwable {
        return (List<Integer>) fPages.get(layer);
    }

    @SuppressWarnings("unchecked")
    static List<View> viewsOf(View layer, int page) throws Throwable {
        return (List<View>) mViewsOf.invoke(layer, page);
    }

    private static boolean isBase(List<Integer> pages, int page) {
        Integer id = pages.get(page);
        return id != null && id == Integer.MIN_VALUE;
    }

    private static void render(View layer, int i, int i2, float f, boolean up, float f2) {
        try {
            mRender.invoke(layer, i, i2, f, up, f2);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    static float dp(View v, float dp) {
        return dp * v.getResources().getDisplayMetrics().density;
    }

    static Field field(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    static Method method(Class<?> c, String name, Class<?>... types) throws NoSuchMethodException {
        Method m = c.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m;
    }

    static float clamp01(float x) {
        return x < 0f ? 0f : (x > 1f ? 1f : x);
    }

    static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    static float smooth(float t) {
        return t * t * (3f - 2f * t);
    }

    private StackSwipe() {
    }
}
