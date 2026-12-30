package com.icehome.up.cc;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.os.PowerManager;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.OverScroller;

import com.icehome.up.telon.Log;
import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;

/**
 * La pila de notificaciones en la pantalla de bloqueo (ajuste {@code telon_lock_pile}).
 *
 * HyperOS solo enseña las que caben y hace invisibles las demás. Aquí se colocan a continuación, y la
 * misma pila del centro de notificaciones ({@link NotifSheet}) las recoge abajo. Las placas también
 * las pinta ella: con el desenfoque de HyperOS no se pueden meter unas debajo de otras.
 *
 * <p>Deslizar hacia arriba desbloquea, así que la lista solo se desplaza si el dedo empieza encima de
 * la pila (o de la lista, si ya está desplazada). Con el PIN delante, la pantalla apagada o la
 * pantalla ambiente no se toca nada.
 *
 * <p>Todo corre en el hilo principal. Si algo falla cinco veces, se apaga hasta reiniciar.
 */
final class LockPile {

    /** Ajuste {@code telon_lock_pile} (ya con la pausa). */
    static volatile boolean enabled = true;

    /** ¿Manda la pila ahora mismo? La miran la pila, las placas y el dedo de {@link NotifSheet}. */
    static boolean live;
    /** Tope de abajo y línea de arriba de la lista, en px de la lista. */
    static float limit, top;

    private static boolean installed;
    private static int failures;

    private static float scroll, range;                                 // cuánto se ha desplazado la lista, y hasta dónde llega
    private static float gap;                                           // separación entre tarjetas que usa HyperOS

    private static void fail(String where, Throwable t) {
        failures++;
        Log.e("pila del bloqueo (" + where + ", fallo " + failures + ")", t);
        if (failures == 5) Log.w("pila del bloqueo: apagada hasta reiniciar");
    }

    // ------------------------------------------------------------------ colocar

    private static Field childrenF, stateF, dozingF, dozeF, maxF, yF, heightF, hiddenF, shelfF, clipTopF;
    private static Method stateM, alphaM, intrinsicM, updateM;

    static void hook(ClassLoader cl, StringBuilder found) {
        String base = "com.android.systemui.statusbar.notification.";
        try {
            Class<?> inj = XposedHelpers.findClass(base + "stack.StackScrollAlgorithmInjector", cl);
            Class<?> amb = XposedHelpers.findClass(base + "stack.AmbientState", cl);
            Class<?> st = XposedHelpers.findClass(base + "stack.ExpandableViewState", cl);
            Class<?> item = XposedHelpers.findClass(base + "row.ExpandableView", cl);
            Class<?> list = XposedHelpers.findClass(base + "stack.NotificationStackScrollLayout", cl);
            stateF = XposedHelpers.findField(amb, "mStatusBarState");
            dozingF = XposedHelpers.findField(amb, "mDozing");
            dozeF = XposedHelpers.findField(amb, "mDozeAmount");
            maxF = XposedHelpers.findField(amb, "maxAllowedKeyguardNotifications");
            yF = XposedHelpers.findField(st, "mYTranslation");
            heightF = XposedHelpers.findField(st, "height");
            hiddenF = XposedHelpers.findField(st, "hidden");
            shelfF = XposedHelpers.findField(st, "inShelf");
            clipTopF = XposedHelpers.findField(st, "clipTopAmount");
            stateM = XposedHelpers.findMethodExact(item, "getViewState");
            intrinsicM = XposedHelpers.findMethodExact(item, "getIntrinsicHeight");
            for (Class<?> k = st; k != null && alphaM == null; k = k.getSuperclass()) {
                for (Method m : XposedHelpers.declaredMethods(k)) {
                    if (m.getName().equals("setAlpha") && m.getParameterCount() == 1) alphaM = m;
                }
            }
            for (Method m : XposedHelpers.declaredMethods(list)) {
                if (m.getName().startsWith("requestChildrenUpdate") && m.getParameterCount() == 0) updateM = m;
            }
            Method target = null;
            for (Method m : XposedHelpers.declaredMethods(inj)) {
                if (m.getName().startsWith("updateOutOfMaxDisplayedState") && m.getParameterCount() == 2) target = m;
            }
            if (target == null || alphaM == null || updateM == null) {
                found.append(" [sin pila en el bloqueo]");
                return;
            }
            alphaM.setAccessible(true);
            updateM.setAccessible(true);
            childrenF = XposedHelpers.findField(target.getParameterTypes()[0], "visibleChildren");
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override
                protected boolean skip(Object self) {
                    return !live;
                }

                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!onKeyguard(p.args[1])) return;
                        place((ArrayList<?>) childrenF.get(p.args[0]), maxF.getInt(p.args[1]));
                        p.setResult(null);                              // si no, HyperOS haría invisibles las que sobran
                    } catch (Throwable t) {
                        fail("colocar", t);
                    }
                }
            });
            installed = true;
            found.append(" pila-bloqueo");
        } catch (Throwable t) {
            found.append(" [sin pila en el bloqueo]");
            Log.e("pila del bloqueo", t);
        }
    }

    private static boolean onKeyguard(Object ambient) throws IllegalAccessException {
        return stateF.getInt(ambient) == 1 && !dozingF.getBoolean(ambient) && dozeF.getFloat(ambient) == 0f;
    }

    /**
     * Las {@code max} primeras las deja donde las pone HyperOS; las demás, a continuación con la misma
     * separación. Luego todas se mueven lo que se haya desplazado la lista.
     */
    private static void place(ArrayList<?> children, int max) throws Exception {
        float bottom = Float.NaN, first = Float.NaN, shownBottom = 0f;
        View stack = NotifSheet.stack();
        if (stack == null) return;
        float dp = stack.getResources().getDisplayMetrics().density;
        if (max < 0) max = Integer.MAX_VALUE;
        for (int i = 0, n = children.size(); i < n; i++) {
            View v = (View) children.get(i);
            Object st = stateM.invoke(v);
            boolean row = NotifSheet.isRow(v);
            if (i < max) {
                float y = yF.getFloat(st);
                if (row && !Float.isNaN(bottom) && y > bottom && y - bottom < 40f * dp) gap = y - bottom;
                if (Float.isNaN(first)) first = y;
                bottom = shownBottom = y + heightF.getInt(st);
            } else if (row) {
                int h = (Integer) intrinsicM.invoke(v);
                float y = Float.isNaN(bottom) ? yF.getFloat(st) : bottom + (gap > 0f ? gap : 12f * dp);
                if (Float.isNaN(first)) first = y;
                yF.setFloat(st, y);
                heightF.setInt(st, h);
                hiddenF.setBoolean(st, false);
                shelfF.setBoolean(st, false);
                clipTopF.setInt(st, 0);
                alphaM.invoke(st, 1f);
                bottom = y + h;
            } else {
                hiddenF.setBoolean(st, false);                          // un título suelto: como HyperOS, transparente
                alphaM.invoke(st, 0f);
            }
        }
        if (Float.isNaN(first)) {
            range = 0f;
            return;
        }
        top = first;
        // El tope del centro de notificaciones, salvo que HyperOS ya enseñe una tarjeta más abajo.
        float h = stack.getHeight();
        limit = Math.min(Math.max(NotifSheet.PILE_AT * h, shownBottom), 0.86f * h);
        range = Math.max(0f, bottom - limit);
        if (!dragging && !flinging && scroll > range) scroll = range;
        if (scroll == 0f) return;
        for (int i = 0, n = children.size(); i < n; i++) {
            View v = (View) children.get(i);
            Object st = stateM.invoke(v);
            float y = yF.getFloat(st) - scroll;
            yF.setFloat(st, y);
            // Al llegar arriba se corta en la línea donde empieza la lista (el reloj queda libre), y lo
            // último que queda se desvanece.
            float left = y + heightF.getInt(st) - top;
            if (left < 32f * dp && alphaOf(st) > 0f) alphaM.invoke(st, Math.max(0f, left / (32f * dp)));
        }
    }

    private static Field alphaF;

    private static float alphaOf(Object st) throws IllegalAccessException {
        if (alphaF == null) alphaF = XposedHelpers.findField(st.getClass(), "mAlpha");
        return alphaF.getFloat(st);
    }

    // ------------------------------------------------------------------ encender y apagar

    private static WeakReference<ViewTreeObserver> vtoRef;
    private static PowerManager pm;
    private static NotifSheet.Sheet plates;
    private static boolean backNoted;
    private static int lastSum;

    /** La lista ha entrado en la ventana: a partir de aquí se mira en cada fotograma si toca. */
    static void watch(View root) {
        if (!installed) return;
        ViewTreeObserver vto = root.getViewTreeObserver();
        if (vtoRef != null && vtoRef.get() == vto) return;
        vto.addOnPreDrawListener(PRE);
        vtoRef = new WeakReference<>(vto);
    }

    private static final ViewTreeObserver.OnPreDrawListener PRE = new ViewTreeObserver.OnPreDrawListener() {
        @Override
        public boolean onPreDraw() {
            try {
                frame();
            } catch (Throwable t) {
                fail("fotograma", t);
            }
            return true;
        }
    };

    private static boolean wanted(View stack) throws IllegalAccessException {
        if (!installed || !enabled || failures >= 5 || !NotifSheet.on() || !NotifSheet.idle()) return false;
        Object a = NotifSheet.ambient();
        return a != null && onKeyguard(a) && stack.getHeight() > stack.getWidth();
    }

    private static void frame() throws Exception {
        View s = NotifSheet.stack();
        if (!(s instanceof ViewGroup)) return;
        ViewGroup stack = (ViewGroup) s;
        boolean want = wanted(stack);
        if (want && !live) {
            if (!start(stack)) return;
        } else if (!want && live) {
            stop(stack);
            return;
        }
        if (!live) return;
        int sum = Float.floatToIntBits(limit) + 31 * Float.floatToIntBits(top);
        for (int i = 0, n = stack.getChildCount(); i < n; i++) {
            View row = stack.getChildAt(i);
            if (row.getVisibility() != View.VISIBLE || !NotifSheet.isRow(row)) continue;
            NotifSheet.hideBack(row);
            sum = 31 * sum + Float.floatToIntBits(row.getX() + NotifSheet.rowSlide(row));
            sum = 31 * sum + Float.floatToIntBits(row.getY());
            sum = 31 * sum + Float.floatToIntBits(row.getAlpha());
            sum = 31 * sum + Float.floatToIntBits(row.getScaleX());
            sum = 31 * sum + NotifSheet.rowHeight(row);
        }
        if (sum != lastSum) {                                           // mover una tarjeta no repinta la lista
            lastSum = sum;
            stack.invalidate();
        }
    }

    private static boolean start(ViewGroup stack) throws Exception {
        if (Build.VERSION.SDK_INT < 33) return false;
        View root = stack.getRootView();
        if (!NotifSheet.hasWall()) {                                    // sin el fondo no hay con qué pintar las placas
            NotifSheet.askWall(root);
            return false;
        }
        if (pm == null) pm = stack.getContext().getSystemService(PowerManager.class);
        if (pm != null && pm.isPowerSaveMode()) return false;
        if (plates == null || stack.getBackground() != plates) {
            if (stack.getBackground() != null) {
                if (!backNoted) Log.w("pila del bloqueo: la lista ya tiene fondo, no se enciende");
                backNoted = true;
                return false;
            }
            plates = new NotifSheet.Sheet(stack.getResources().getDisplayMetrics().density);
            plates.lock = true;
            stack.setBackground(plates);
        }
        NotifSheet.askWall(root);                                       // por si ha cambiado el fondo o el cristal
        live = true;
        scroll = 0f;
        lastSum = 0;
        limit = NotifSheet.PILE_AT * stack.getHeight();
        top = 0f;
        update();
        return true;
    }

    private static void stop(ViewGroup stack) throws Exception {
        live = false;
        scroll = range = 0f;
        dragging = flinging = watching = false;
        NotifSheet.unpile();
        if (cutAny) {
            cutAny = false;
            for (int i = 0, n = stack.getChildCount(); i < n; i++) {
                NotifSheet.restore(stack.getChildAt(i));
            }
        }
        NotifSheet.showBacks();
        if (plates != null) plates.release();
        stack.invalidate();
        update();                                                       // HyperOS vuelve a colocarlas a su manera
    }

    private static void update() throws Exception {
        View s = NotifSheet.stack();
        if (s != null) updateM.invoke(s);
    }

    private static final Rect CUT = new Rect();

    /** Corta por arriba lo que pasa de la línea donde empieza la lista. Tras colocar la pila. */
    static void cutTop(ViewGroup stack) {
        if (scroll <= 0f && !cutAny) return;
        cutAny = false;
        for (int i = 0, n = stack.getChildCount(); i < n; i++) {
            View row = stack.getChildAt(i);
            if (row.getVisibility() != View.VISIBLE) continue;    // también «No molestar», que no es una fila
            int over = Math.round(top - row.getY());
            boolean piled = NotifSheet.inPile(row);
            if (over <= 0 || scroll <= 0f) {
                if (!piled) NotifSheet.restore(row);
                continue;
            }
            cutAny = true;
            Rect was = piled ? row.getClipBounds() : null;
            if (was != null) CUT.set(was.left, Math.max(was.top, over), was.right, Math.max(over, was.bottom));
            else CUT.set(-row.getWidth(), over, 2 * row.getWidth(), Math.max(over, row.getHeight()));
            row.setClipBounds(CUT);
        }
    }

    private static boolean cutAny;

    // ------------------------------------------------------------------ el dedo

    private static boolean watching, dragging, flinging, passing;
    private static float startX, startY, startScroll, slop;
    private static VelocityTracker speed;
    private static OverScroller fling;

    /** Cada toque de la ventana, antes que nadie. True si es de la lista y HyperOS no debe verlo. */
    static boolean touch(ViewGroup root, MotionEvent e) {
        if (passing) return false;
        try {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                dragging = false;
                watching = range > 0f && free(root) && inside(e.getX(), e.getY());
                if (!watching) return false;
                flinging = false;                                       // se coge al vuelo
                startX = e.getX();
                startY = e.getY();
                startScroll = scroll;
                if (speed == null) speed = VelocityTracker.obtain();
                else speed.clear();
                speed.addMovement(e);
                slop = ViewConfiguration.get(root.getContext()).getScaledTouchSlop() * 0.75f;   // antes que HyperOS
                return false;
            }
            if (!watching) return false;
            speed.addMovement(e);
            float dy = e.getY() - startY, dx = e.getX() - startX;
            if (!dragging) {
                if (a != MotionEvent.ACTION_MOVE || e.getPointerCount() > 1) {
                    watching = false;
                    if (scroll < 0f || scroll > range) release(0f, root.getContext());
                    return false;
                }
                if (Math.max(Math.abs(dx), Math.abs(dy)) < slop) return false;
                // De lado es de HyperOS (borrar); hacia abajo con la lista en su sitio, también.
                if (Math.abs(dx) > Math.abs(dy) || (dy > 0f && startScroll <= 0f)) {
                    watching = false;
                    // Si se cogió a medio rebote, que termine de volver a su sitio.
                    if (scroll < 0f || scroll > range) release(0f, root.getContext());
                    return false;
                }
                dragging = true;
                // La tarjeta y el desbloqueo sueltan el gesto. Donde empezó, no donde está: en un gesto
                // rápido HyperOS veía el salto como un impulso y desbloqueaba.
                MotionEvent cancel = MotionEvent.obtain(e.getDownTime(), e.getEventTime(),
                        MotionEvent.ACTION_CANCEL, startX, startY, 0);
                cancel.setSource(e.getSource());
                startY = e.getY();
                dy = 0f;
                passing = true;
                try {
                    root.dispatchTouchEvent(cancel);
                } finally {
                    passing = false;
                    cancel.recycle();
                }
            }
            if (a == MotionEvent.ACTION_MOVE) {
                float to = startScroll - dy;
                if (to < 0f) to *= 0.35f;                               // pasado el final, tira como una goma
                else if (to > range) to = range + (to - range) * 0.35f;
                scrollTo(to);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                dragging = watching = false;
                speed.computeCurrentVelocity(1000);
                release(a == MotionEvent.ACTION_UP ? -speed.getYVelocity() : 0f, root.getContext());
            }
            return true;
        } catch (Throwable t) {
            passing = dragging = watching = false;
            fail("dedo", t);
            return false;
        }
    }

    /** ¿Se ve la lista de verdad? Con el PIN delante o a medio desbloquear, el toque no es nuestro. */
    private static boolean free(View root) {
        if (LockSheet.bouncer() > 0.01f) return false;
        View stack = NotifSheet.stack();
        if (stack == null || !stack.isShown()) return false;
        float alpha = 1f;
        for (Object v = stack; v instanceof View; v = ((View) v).getParent()) {
            alpha *= ((View) v).getAlpha() * ((View) v).getTransitionAlpha();
        }
        return alpha > 0.9f && !pinShown(root, 0);
    }

    /** ¿Hay un teclado de desbloqueo a la vista? Solo al apoyar el dedo sobre la pila. */
    private static boolean pinShown(View v, int depth) {
        if (v.getVisibility() != View.VISIBLE || v.getAlpha() < 0.05f || depth > 12) return false;
        String n = v.getClass().getName();
        if (n.contains("KeyguardSecurityContainer") || n.contains("KeyguardPINView") || n.contains("KeyguardPasswordView")
                || n.contains("KeyguardPatternView")) return v.getWidth() > 0;
        if (v instanceof ViewGroup && !NotifSheet.isRow(v)) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0, c = g.getChildCount(); i < c; i++) if (pinShown(g.getChildAt(i), depth + 1)) return true;
        }
        return false;
    }

    /** En reposo, solo la pila; con la lista desplazada, toda la lista. */
    private static boolean inside(float x, float y) {
        View s = NotifSheet.stack();
        if (!(s instanceof ViewGroup)) return false;
        ViewGroup stack = (ViewGroup) s;
        float dp = stack.getResources().getDisplayMetrics().density;
        float from = scroll > 0f ? top : NotifSheet.pileTop(stack);
        if (Float.isNaN(from) || y < from || y > limit + (2f * NotifSheet.PILE_PEEK + 12f) * dp) return false;
        for (int i = 0, n = stack.getChildCount(); i < n; i++) {
            View row = stack.getChildAt(i);
            if (row.getVisibility() == View.VISIBLE && NotifSheet.isRow(row)) {
                return x >= row.getLeft() && x <= row.getRight();
            }
        }
        return false;
    }

    private static void scrollTo(float to) throws Exception {
        if (to == scroll) return;
        scroll = to;
        update();
    }

    private static void release(float v, Context c) {
        if (fling == null) fling = new OverScroller(c);
        fling.forceFinished(true);
        int at = Math.round(scroll), max = Math.round(range);
        float dp = c.getResources().getDisplayMetrics().density;
        if (at < 0 || at > max) fling.springBack(0, at, 0, 0, 0, max);
        else if (Math.abs(v) > 50f * dp) fling.fling(0, at, 0, Math.round(v), 0, 0, 0, max, 0, Math.round(24f * dp));
        else return;
        flinging = true;
        Choreographer.getInstance().removeFrameCallback(FLING);
        Choreographer.getInstance().postFrameCallback(FLING);
    }

    private static final Choreographer.FrameCallback FLING = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long ns) {
            try {
                if (!flinging || !live) return;
                boolean more = fling.computeScrollOffset();
                scrollTo(fling.getCurrY());
                if (more) Choreographer.getInstance().postFrameCallback(this);
                else flinging = false;
            } catch (Throwable t) {
                flinging = false;
                fail("impulso", t);
            }
        }
    };

    private LockPile() {
    }
}
