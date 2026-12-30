package com.icehome.up.cc;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;

import com.icehome.up.xp.XposedHelpers;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Reloj fluido, lado del launcher: encuentra el widget de reloj de la página visible, dice dónde
 * están sus cifras y lo esconde mientras SystemUI las trae volando (ver {@link FluidClock}).
 */
public final class FluidHome {

    private static WeakReference<Activity> launcher;
    private static WeakReference<View> widget;
    private static Messenger systemUi;
    private static View hidden;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Desde Application.onCreate del launcher. Sin SystemUI que salude no hace nada. */
    public static void attach(Context c) {
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        ((Application) app).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityResumed(Activity a) {
                if (a.getClass().getSimpleName().equals("Launcher")) launcher = new WeakReference<>(a);
            }

            @Override
            public void onActivityCreated(Activity a, Bundle b) {
                onActivityResumed(a);
            }

            @Override
            public void onActivityStarted(Activity a) {
            }

            @Override
            public void onActivityPaused(Activity a) {
            }

            @Override
            public void onActivityStopped(Activity a) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity a, Bundle b) {
            }

            @Override
            public void onActivityDestroyed(Activity a) {
            }
        });
        // Solo lo puede mandar quien tenga el permiso de la barra de estado: SystemUI, no otra app.
        app.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                try {
                    Messenger m = i.getParcelableExtra("m");
                    if (m != null) hello(m);
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("reloj fluido: saludo en el launcher", t);
                }
            }
        }, new IntentFilter(FluidClock.HELLO), FluidClock.GUARD, null, Context.RECEIVER_EXPORTED);
    }

    /** ¿Tiene escondido el reloj fluido este widget (o uno de dentro)? Entonces su opacidad es cosa suya. */
    public static boolean hides(View v) {
        for (View c = hidden; c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) if (c == v) return true;
        return false;
    }

    private static void hello(Messenger m) throws Exception {
        systemUi = m;
        widget = null;
        Activity a = launcher != null ? launcher.get() : null;
        if (a == null) return;
        View root = a.getWindow().getDecorView();
        ViewGroup workspace = byName(root, "Workspace");
        if (workspace == null) return;
        Object cell = XposedHelpers.callMethod(workspace, "getCurrentCellLayout");
        if (!(cell instanceof ViewGroup)) return;
        List<View> widgets = new ArrayList<>();
        float dm = a.getResources().getDisplayMetrics().density;
        collect((ViewGroup) cell, widgets, root.getWidth() * 0.28f, 50 * dm);
        int min = Math.round(20 * dm);
        FluidClock.Time best = null;
        View bestView = null;
        for (View v : widgets) {
            FluidClock.Time t = null;
            try {
                t = FluidClock.find(snapshot(v), min);
            } catch (Throwable ignored) {                   // p. ej. una imagen HARDWARE: ese widget no vale
            }
            if (t == null || (best != null && t.digits.get(0).box.height() <= best.digits.get(0).box.height())) continue;
            best = t;
            bestView = v;
        }
        com.icehome.up.telon.Log.i("reloj fluido: " + widgets.size() + " widgets, reloj "
                + (bestView == null ? "no" : bestView.getClass().getSimpleName()));
        if (best == null) return;
        widget = new WeakReference<>(bestView);
        int[] at = restPos(bestView);
        int n = best.digits.size();
        int[] boxes = new int[n * 4];
        for (int i = 0; i < n; i++) put(boxes, i * 4, best.digits.get(i).box, at);
        Message r = Message.obtain(null, FluidClock.GEOM);
        r.getData().putIntArray("boxes", boxes);
        if (best.colon != null) {
            int[] c = new int[4];
            put(c, 0, best.colon.box, at);
            r.getData().putIntArray("colon", c);
        }
        r.getData().putInt("stroke", FluidClock.stroke(best));
        r.replyTo = new Messenger(new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message m) {
                try {
                    if (m.what == FluidClock.START) start();
                    else if (m.what == FluidClock.LAND) land(SystemClock.uptimeMillis());
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("reloj fluido: mensaje de SystemUI", t);
                    show(0);
                }
            }
        });
        m.send(r);
    }

    private static void put(int[] out, int o, Rect b, int[] at) {
        out[o] = b.left + at[0];
        out[o + 1] = b.top + at[1];
        out[o + 2] = b.right + at[0];
        out[o + 3] = b.bottom + at[1];
    }

    private static ViewGroup byName(View v, String name) {
        if (!(v instanceof ViewGroup)) return null;
        if (v.getClass().getSimpleName().equals(name)) return (ViewGroup) v;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            ViewGroup f = byName(g.getChildAt(i), name);
            if (f != null) return f;
        }
        return null;
    }

    /** Widgets de la página: por la clase o por ser de los de Android. No se entra dentro de ellos. */
    private static void collect(ViewGroup g, List<View> out, float minW, float minH) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View v = g.getChildAt(i);
            if (v.getVisibility() != View.VISIBLE || !(v instanceof ViewGroup)) continue;
            boolean w = v instanceof android.appwidget.AppWidgetHostView || v.getClass().getSimpleName().contains("Widget");
            if (w && v.getWidth() >= minW && v.getHeight() >= minH) out.add(v);
            else collect((ViewGroup) v, out, minW, minH);
        }
    }

    private static Bitmap snapshot(View v) {
        Bitmap b = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(b));
        return b;
    }

    /**
     * Dónde queda la vista en reposo, sin las traslaciones ni escalas de la animación de apagar o
     * encender.
     */
    private static int[] restPos(View v) {
        int x = 0, y = 0;
        for (View c = v; c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) {
            x += c.getLeft();
            y += c.getTop();
            if (c != v) {
                x -= c.getScrollX();
                y -= c.getScrollY();
            }
        }
        return new int[]{x, y};
    }

    private static final Runnable SAFETY = new Runnable() {
        @Override
        public void run() {
            show(0);
        }
    };

    private static void start() throws Exception {
        View v = widget != null ? widget.get() : null;
        if (v == null || !v.isAttachedToWindow()) return;
        hidden = v;
        v.setTransitionAlpha(0f);
        MAIN.postDelayed(SAFETY, 2500);                     // pase lo que pase, el widget vuelve
        int[] at = restPos(v);
        rest.set(at[0], at[1], at[0] + v.getWidth(), at[1] + v.getHeight());
        sent[0] = Float.NaN;
        settled = false;
        landWait = false;
        following = v;
        follow.run();
        sendGlyphs(v);
        // El widget cambia la hora al volver a verse: las cifras buenas, un poco después.
        MAIN.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    View w = hidden;
                    if (w != null) sendGlyphs(w);
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("reloj fluido: cifras del widget", t);
                }
            }
        }, 220);
    }

    private static void sendGlyphs(View v) throws Exception {
        Bitmap shot = snapshot(v);
        FluidClock.Time t = FluidClock.find(shot, Math.round(20 * v.getResources().getDisplayMetrics().density));
        if (t == null) return;
        Bitmap[] b = new Bitmap[t.digits.size()];
        for (int i = 0; i < b.length; i++) b[i] = t.cut(t.digits.get(i), shot, 0, 0);
        Message m = Message.obtain(null, FluidClock.GLYPHS);
        m.getData().putParcelableArray("bmps", b);
        if (t.colon != null) m.getData().putParcelable("colon", t.cut(t.colon, shot, 0, 0));
        systemUi.send(m);
    }

    // Seguimiento: mientras vuelan las cifras, el escritorio hace su animación de entrada (zoom,
    // desplazamiento). Como en ColorOS, las cifras van pegadas a él: cada fotograma se manda a
    // SystemUI dónde está el widget ahora respecto a su sitio de reposo (escala y desplazamiento).
    private static final android.graphics.RectF rest = new android.graphics.RectF(), now = new android.graphics.RectF();
    private static final android.graphics.Matrix global = new android.graphics.Matrix();
    private static final float[] sent = new float[4];
    private static View following;
    /** El widget está en su sitio de reposo; las cifras ya llegaron y esperan a que lo esté. */
    private static boolean settled, landWait;
    private static final Runnable LAND_CAP = new Runnable() {
        @Override
        public void run() {
            if (!landWait) return;
            landWait = false;
            show(140);
        }
    };

    private static final Runnable follow = new Runnable() {
        @Override
        public void run() {
            View v = following;
            if (v == null || !v.isAttachedToWindow()) return;
            try {
                global.reset();
                v.transformMatrixToGlobal(global);
                now.set(0, 0, v.getWidth(), v.getHeight());
                global.mapRect(now);
                float sx = now.width() / Math.max(1f, rest.width()), sy = now.height() / Math.max(1f, rest.height());
                float tx = now.left - rest.left * sx, ty = now.top - rest.top * sy;
                // ¿Ya está en su sitio de reposo (menos de 1 px)? Las cifras de SystemUI aterrizan
                // ahí, así que el widget solo se enseña cuando coincide con ellas.
                settled = Math.abs(sx - 1f) * rest.width() < 1f && Math.abs(sy - 1f) * rest.height() < 1f
                        && Math.abs(tx) < 1f && Math.abs(ty) < 1f;
                if (settled && landWait) {
                    landWait = false;
                    show(140);
                    return;
                }
                // Solo si ha cambiado (medio píxel en el borde): quieto, no se manda nada.
                boolean changed = Float.isNaN(sent[0]) || Math.abs(tx - sent[2]) > 0.5f || Math.abs(ty - sent[3]) > 0.5f
                        || Math.abs(sx - sent[0]) * rest.width() > 0.5f || Math.abs(sy - sent[1]) * rest.height() > 0.5f;
                if (changed && systemUi != null) {
                    sent[0] = sx;
                    sent[1] = sy;
                    sent[2] = tx;
                    sent[3] = ty;
                    Message m = Message.obtain(null, FluidClock.MOVE);
                    m.getData().putFloatArray("m", sent.clone());
                    systemUi.send(m);
                }
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("reloj fluido: seguir al widget", t);
                following = null;
                return;
            }
            v.postOnAnimation(this);
        }
    };

    /** Las cifras ya han llegado: van encima del widget aunque el escritorio aún se mueva, así que se enseña ya. */
    private static void land(long since) {
        if (hidden == null) {
            done();
            return;
        }
        com.icehome.up.telon.Log.i("reloj fluido: escritorio al aterrizar, escala " + sent[0] + " desplazado " + sent[2] + "," + sent[3]
                + (following != null && !settled ? " (espera a que se quede quieto)" : ""));
        // Si el escritorio aún hace su zoom, el widget se enseñaría en otro sitio que las cifras:
        // se espera a que se quede quieto (follow lo enseña). SAFETY lo enseña igualmente a los 2,5 s.
        if (following != null && !settled) {
            landWait = true;
            // Como mucho 600 ms: SystemUI quita sus cifras a los 1,9 s, y el widget no puede faltar.
            MAIN.postDelayed(LAND_CAP, 600);
            return;
        }
        show(140);
    }

    /** Devuelve el widget (poco a poco si {@code ms} > 0) y avisa a SystemUI. */
    private static void show(long ms) {
        MAIN.removeCallbacks(SAFETY);
        final View v = hidden;
        hidden = null;
        if (v == null) return;
        if (ms == 0) {
            v.setTransitionAlpha(1f);
            done();
            return;
        }
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0f, 1f).setDuration(ms);
        a.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(android.animation.ValueAnimator x) {
                v.setTransitionAlpha((Float) x.getAnimatedValue());
            }
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator x) {
                v.setTransitionAlpha(1f);
                done();
            }
        });
        a.start();
    }

    private static void done() {
        following = null;
        try {
            if (systemUi != null) systemUi.send(Message.obtain(null, FluidClock.DONE));
        } catch (Throwable t) {                             // SystemUI ha muerto: ya no hay ventana que quitar
        }
    }

    private FluidHome() {
    }
}
