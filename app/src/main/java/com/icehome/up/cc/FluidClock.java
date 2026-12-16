package com.icehome.up.cc;

import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.icehome.up.Launchers;
import com.icehome.up.telon.Log;
import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Reloj fluido, como en ColorOS 17: al desbloquear, las cifras del reloj de bloqueo vuelan hasta
 * el widget de reloj del escritorio.
 *
 * <p>El reloj de bloqueo es de SystemUI y el widget es del launcher, así que hablan entre ellos:
 * <ol>
 * <li>Al apagar la pantalla, SystemUI saluda (difusión dirigida; el launcher solo la acepta de
 * quien tenga STATUS_BAR_SERVICE) y el launcher contesta dónde están las cifras de su widget
 * ({@link FluidHome}). No hace falta nada más: cada lado solo habla por el Messenger que le dio el otro.</li>
 * <li>Al desbloquear, SystemUI pinta las cifras volando en una ventana suya, por encima de todo, y el
 * launcher esconde el widget y manda sus cifras, en las que se van convirtiendo.</li>
 * <li>Al llegar, el launcher enseña el widget de verdad y avisa; SystemUI quita la ventana.</li>
 * </ol>
 * Si falta algo (otra app delante, sin widget, distinto número de cifras), no se hace nada.
 */
public final class FluidClock {

    /** Ajuste (lo pone telon.Tune.reload). */
    public static volatile boolean enabled;

    static final String HELLO = "com.icehome.up.FLUID_HELLO";
    static final String GUARD = "android.permission.STATUS_BAR_SERVICE";
    static final int GEOM = 1, START = 2, GLYPHS = 3, LAND = 4, DONE = 5, MOVE = 6;

    // Muelle de cada cifra (amortiguación y frecuencia propia) y lo que tarda en estar quieta.
    private static final float ZETA = 0.78f, OMEGA = (float) (2 * Math.PI / 0.42), WD = OMEGA * (float) Math.sqrt(1 - ZETA * ZETA);
    private static final float REST = 0.62f;

    private static Context ctx;
    private static Handler main;
    private static Messenger home;                          // el launcher
    private static int[] targets;                           // rectángulos de sus cifras (px de pantalla)
    private static Rect colonTarget;
    private static int homeStroke;
    private static Source source;
    private static volatile Flight flight;
    /** Hilo de la ventana: el principal de SystemUI se atasca justo al desbloquear y se veían tres fotogramas. */
    private static Handler ui;
    private static volatile FrameLayout window;

    // ------------------------------------------------------------------ cifras de una imagen

    /** Una cifra suelta: su caja (px de la imagen) y de qué trozos está hecha. */
    static final class Glyph {
        final Rect box = new Rect();
        int area;
        int[] labels;
    }

    /** Las cifras de la hora de una imagen, en orden de lectura, y los dos puntos (o null). */
    static final class Time {
        final List<Glyph> digits = new ArrayList<>();
        Glyph colon;
        private int[] lab;
        private int w;

        /** Recorta de {@code from} (esquina fx,fy en px de esta imagen) solo esta cifra. */
        Bitmap cut(Glyph g, Bitmap from, int fx, int fy) {
            int gw = g.box.width(), gh = g.box.height();
            Bitmap out = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888);
            new Canvas(out).drawBitmap(from, fx - g.box.left, fy - g.box.top, null);
            int[] p = new int[gw * gh];
            out.getPixels(p, 0, gw, 0, 0, gw, gh);
            for (int y = 0; y < gh; y++) {
                for (int x = 0; x < gw; x++) {
                    int l = lab[(g.box.top + y) * w + g.box.left + x];
                    if (l == 0) continue;                   // borde suavizado
                    boolean mine = false;
                    for (int id : g.labels) mine |= id == l;
                    if (!mine) p[y * gw + x] = 0;           // un trozo de la cifra de al lado
                }
            }
            out.setPixels(p, 0, gw, 0, 0, gw, gh);
            return out;
        }
    }

    /**
     * Busca la hora: 4 (o 3) trozos sueltos de altura parecida, más altos que anchos, que son los más
     * grandes de su tamaño. Iconos (cuadrados), fecha (muchas letras) y cajas no pasan el filtro.
     * Devuelve null si no hay hora que se pueda separar.
     */
    static Time find(Bitmap img, int minHeight) {
        int w = img.getWidth(), h = img.getHeight();
        int[] px = new int[w * h];
        img.getPixels(px, 0, w, 0, 0, w, h);
        Time t = new Time();
        t.w = w;
        t.lab = new int[w * h];
        int[] queue = new int[w * h];
        List<Glyph> all = new ArrayList<>();
        for (int s = 0; s < px.length; s++) {
            if ((px[s] >>> 24) < 100 || t.lab[s] != 0) continue;
            Glyph g = new Glyph();
            int id = all.size() + 1, head = 0, end = 0;
            int l = w, r = 0, top = h, b = 0;
            queue[end++] = s;
            t.lab[s] = id;
            while (head < end) {
                int i = queue[head++], x = i % w, y = i / w;
                l = Math.min(l, x);
                r = Math.max(r, x + 1);
                top = Math.min(top, y);
                b = Math.max(b, y + 1);
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
                        int j = yy * w + xx;
                        if (t.lab[j] == 0 && (px[j] >>> 24) >= 100) {
                            t.lab[j] = id;
                            queue[end++] = j;
                        }
                    }
                }
            }
            g.box.set(l, top, r, b);
            g.labels = new int[]{id};
            g.area = end;
            all.add(g);
        }
        List<Glyph> tall = new ArrayList<>();
        for (Glyph g : all) {
            if (g.box.height() >= minHeight && g.box.height() >= g.box.width() * 1.1f) tall.add(g);
        }
        Collections.sort(tall, new Comparator<Glyph>() {
            @Override
            public int compare(Glyph a, Glyph b) {
                return b.box.height() - a.box.height();
            }
        });
        for (int i = 0; i < tall.size(); ) {
            int j = i, top = tall.get(i).box.height();
            while (j < tall.size() && tall.get(j).box.height() >= top * 0.72f) j++;
            if (j - i == 4 || j - i == 3) {
                t.digits.addAll(tall.subList(i, j));
                break;
            }
            i = j;
        }
        // Con 3 cifras, solo a horas de una cifra (9:05).
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        if (t.digits.isEmpty() || (t.digits.size() == 3 && hour >= 10 && (hour % 12 == 0 || hour % 12 >= 10))) return null;
        // Orden de lectura: por filas (hay relojes con la hora encima de los minutos) y de izquierda a derecha.
        Collections.sort(t.digits, new Comparator<Glyph>() {
            @Override
            public int compare(Glyph a, Glyph b) {
                if (Math.abs(a.box.centerY() - b.box.centerY()) > a.box.height() / 2) return a.box.centerY() - b.box.centerY();
                return a.box.left - b.box.left;
            }
        });
        // Dos puntos: lo pequeño que hay entre la hora y los minutos, si van en la misma fila.
        int n = t.digits.size();
        // Las cifras de una pareja miden lo mismo y van alineadas; un dibujo o un icono, casi nunca.
        if (!level(t.digits.get(n - 2).box, t.digits.get(n - 1).box)
                || (n == 4 && !level(t.digits.get(0).box, t.digits.get(1).box))) return null;
        Rect hr = t.digits.get(n - 3).box, mn = t.digits.get(n - 2).box;
        if (mn.left > hr.right) {
            List<Integer> ids = new ArrayList<>();
            Glyph c = new Glyph();
            for (Glyph g : all) {
                if (t.digits.contains(g) || g.box.centerX() <= hr.right || g.box.centerX() >= mn.left
                        || g.box.centerY() < hr.top || g.box.centerY() > hr.bottom || g.box.height() > hr.height()) continue;
                c.box.union(g.box);
                c.area += g.area;
                ids.add(g.labels[0]);
            }
            if (!ids.isEmpty()) {
                c.labels = new int[ids.size()];
                for (int i = 0; i < c.labels.length; i++) c.labels[i] = ids.get(i);
                t.colon = c;
            }
        }
        // Un píxel más por lado: el borde suavizado.
        for (Glyph g : t.digits) grow(g.box, w, h);
        if (t.colon != null) grow(t.colon.box, w, h);
        return t;
    }

    private static boolean level(Rect a, Rect b) {
        int tol = Math.max(3, a.height() * 7 / 100);
        return Math.abs(a.top - b.top) <= tol && Math.abs(a.bottom - b.bottom) <= tol && b.left > a.centerX()
                && b.left - a.right < a.height();
    }

    private static void grow(Rect r, int w, int h) {
        r.inset(-1, -1);
        r.intersect(0, 0, w, h);
    }

    /** Grosor aproximado del trazo más fino de las cifras (px). */
    static int stroke(Time t) {
        float min = Float.MAX_VALUE;
        for (Glyph g : t.digits) min = Math.min(min, g.area / (float) (g.box.width() + g.box.height()));
        return Math.max(1, Math.round(min));
    }

    // ------------------------------------------------------------------ SystemUI

    /** Cifras del reloj de bloqueo, preparadas mientras se ve (al desbloquear no hay tiempo). */
    private static final class Source {
        long minute;
        Rect[] boxes;
        Bitmap[] bmps;
        int stroke;
        LockClock.ClockView view;
        View anchor;
        final Matrix rest = new Matrix();                   // dónde estaba el reloj al prepararlas
    }

    public static void install(ClassLoader cl) throws Throwable {
        Class<?> c = cl.loadClass("com.android.systemui.statusbar.policy.KeyguardStateControllerImpl");
        XposedBridge.hookMethod(c.getDeclaredMethod("notifyKeyguardGoingAway", boolean.class), new XC_MethodHook() {
            @Override
            protected boolean skip(Object self) {
                return !enabled;
            }

            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (!Boolean.TRUE.equals(p.args[0]) || main == null) return;
                if (Looper.myLooper() == Looper.getMainLooper()) goingAway();
                else main.post(new Runnable() {
                    @Override
                    public void run() {
                        goingAway();
                    }
                });
            }
        });
        Log.i("reloj fluido: hook instalado");
    }

    /** Con el contexto de SystemUI: escucha el apagado de pantalla. */
    public static void attach(Context c) {
        ctx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        main = new Handler(Looper.getMainLooper());
        ctx.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (!enabled) return;
                try {
                    hello();
                } catch (Throwable t) {
                    Log.e("reloj fluido: saludo", t);
                }
            }
        }, new IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED);
    }

    /** Pide al launcher, si es lo que hay delante, dónde está su reloj. */
    private static void hello() {
        targets = null;
        home = null;
        String top = topPackage();
        if (!Launchers.is(top)) return;
        Messenger me = new Messenger(new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message m) {
                try {
                    fromHome(m);
                } catch (Throwable t) {
                    Log.e("reloj fluido: mensaje del launcher", t);
                }
            }
        });
        ctx.sendBroadcast(new Intent(HELLO).setPackage(top).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("m", me));
        if (ui == null) {                                   // ya puesta (invisible) para no tardar al desbloquear
            ui = com.icehome.up.Threads.start("HyperSpring-fluid", android.os.Process.THREAD_PRIORITY_DISPLAY);
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        addWindow();
                        show(true);
                    } catch (Throwable t) {
                        Log.e("reloj fluido: ventana", t);
                    }
                }
            });
        } else show(true);
    }

    /**
     * La ventana se abre ya al apagar la pantalla (vacía, no se dibuja nada): abrirla en pleno
     * desbloqueo tardaba un cuarto de segundo. Se cierra al desbloquear.
     */
    private static void show(final boolean on) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (window != null && flight == null) window.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
            }
        });
    }

    private static String topPackage() {
        List<ActivityManager.RunningTaskInfo> l = ctx.getSystemService(ActivityManager.class).getRunningTasks(1);
        return l.isEmpty() || l.get(0).topActivity == null ? null : l.get(0).topActivity.getPackageName();
    }

    private static void fromHome(Message m) {
        Bundle b = m.getData();
        if (m.what == GEOM) {
            int[] t = b.getIntArray("boxes");
            if (t == null || m.replyTo == null || (t.length != 16 && t.length != 12)) return;
            targets = t;
            home = m.replyTo;
            int[] c = b.getIntArray("colon");
            colonTarget = c != null && c.length == 4 ? new Rect(c[0], c[1], c[2], c[3]) : null;
            homeStroke = b.getInt("stroke", 4);
            Log.i("reloj fluido: widget localizado, " + t.length / 4 + " cifras en " + t[0] + "," + t[1]);
        } else if (m.what == GLYPHS && flight != null) {
            b.setClassLoader(Bitmap.class.getClassLoader());
            flight.arrived(b, SystemClock.uptimeMillis());
        } else if (m.what == MOVE) {
            // Ya no se sigue al escritorio mientras vuelan las cifras: sus posiciones llegaban del
            // launcher por mensaje, tarde y a saltos (su hilo está muy ocupado al desbloquear), y
            // las cifras iban a tirones detrás de la animación de HyperOS (16/12). Ahora vuelan con
            // su propio muelle hasta el sitio de reposo del widget, y el launcher espera a que el
            // escritorio se quede quieto para enseñarlo (FluidHome.land).
        } else if (m.what == DONE && flight != null) {
            flight.finish();
        }
    }

    /** Prepara las cifras del reloj de bloqueo (hilo principal: pintar; el resto, en el hilo del reloj). */
    static void prepare(LockClock.ClockView v) {
        if (!enabled || main == null || flight != null || !v.isShown()) return;
        final int[] at = new int[2];
        final Bitmap full = v.stockImage(at);
        if (full == null) return;
        final Bitmap glass = v.glassImage();
        final int gx = v.glassX(), gy = v.glassY();
        final Source s = new Source();
        s.minute = System.currentTimeMillis() / 60000;
        s.view = v;
        s.anchor = v.biggest();
        if (s.anchor != null) s.anchor.transformMatrixToGlobal(s.rest);
        final int min = Math.round(28 * v.getResources().getDisplayMetrics().density);
        LockClock.worker().post(new Runnable() {
            @Override
            public void run() {
                try {
                    Time t = find(full, min);
                    if (t == null) {
                        Log.i("reloj fluido: las cifras del reloj de bloqueo no se pueden separar");
                        return;
                    }
                    int n = t.digits.size();
                    s.boxes = new Rect[n];
                    s.bmps = new Bitmap[n];
                    s.stroke = stroke(t);
                    for (int i = 0; i < n; i++) {
                        Glyph g = t.digits.get(i);
                        s.bmps[i] = glass != null ? t.cut(g, glass, gx, gy) : t.cut(g, full, 0, 0);
                        s.boxes[i] = new Rect(g.box);
                        s.boxes[i].offset(at[0], at[1]);
                    }
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            source = s;
                        }
                    });
                } catch (Throwable t) {
                    Log.e("reloj fluido: cifras", t);
                }
            }
        });
    }

    private static void goingAway() {
        try {
            if (flight != null) return;
            if (home == null || targets == null || source == null || window == null
                    || source.boxes.length * 4 != targets.length
                    || !ValueAnimator.areAnimatorsEnabled() || !Launchers.is(topPackage())) {
                if (ui != null) show(false);
                Log.i("reloj fluido: sin vuelo (widget " + (targets != null) + ", cifras " + (source != null) + ")");
                return;
            }
            final Flight f = flight = new Flight(source);
            if (f.fresh) f.hideLock(true);                  // ya mismo: esperando al primer fotograma se veían dos relojes
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        f.open();
                    } catch (Throwable t) {
                        Log.e("reloj fluido: ventana", t);
                        f.remove();
                    }
                }
            });
            home.send(Message.obtain(null, START));
        } catch (Throwable t) {
            Log.e("reloj fluido: no pudo empezar", t);
            Flight f = flight;
            if (f != null) f.finish();
        }
    }

    private static void land() {
        try {
            home.send(Message.obtain(null, LAND));
        } catch (Throwable t) {                             // el launcher ha muerto: la ventana se quita sola
            Log.e("reloj fluido: aviso al launcher", t);
        }
    }

    private static void addWindow() {
        // Como la de la captura que encoge (Squeeze): por encima del bloqueo, sin tocar ni foco.
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-1, -1, 2024,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
        lp.setFitInsetsTypes(0);
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setTitle("HyperSpringFluidClock");
        FrameLayout f = new FrameLayout(ctx);
        f.setVisibility(View.INVISIBLE);
        ctx.getSystemService(WindowManager.class).addView(f, lp);
        window = f;
    }

    private static float smooth(float a, float b, float x) {
        float t = Math.max(0f, Math.min(1f, (x - a) / (b - a)));
        return t * t * (3 - 2 * t);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** Un vuelo: del reloj de bloqueo al widget. */
    private static final class Flight extends View {
        private final Source src;
        private final int n;
        private final RectF[] from, to;
        private final boolean fresh;                        // las cifras preparadas son las de este minuto
        private final float startAlpha;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF(), hourEnd = new RectF();
        private final Rect area = new Rect();
        private final float blurMax, density;
        private final ColorMatrixColorFilter contrast;
        private Bitmap[] dst;
        private Bitmap colon;
        private long lastFrame, arrivedAt;
        private float time;
        private int frames;
        private boolean landed, hiding, blurred;
        /** Dónde está ahora el widget respecto a su reposo: escala x, y y desplazamiento x, y (lo manda el launcher). */
        private volatile float[] moved = {1f, 1f, 0f, 0f};
        private final RectF goal = new RectF();
        private final Runnable timeout = new Runnable() {
            @Override
            public void run() {
                finish();
            }
        };

        Flight(Source s) {
            super(ctx);
            src = s;
            n = s.boxes.length;
            fresh = s.minute == System.currentTimeMillis() / 60000;
            density = getResources().getDisplayMetrics().density;
            // Desde donde esté ahora el reloj: al deslizar para desbloquear ya se ha movido.
            Matrix move = new Matrix();
            if (s.anchor != null && s.anchor.isAttachedToWindow() && s.rest.invert(move)) {
                Matrix at = new Matrix();
                s.anchor.transformMatrixToGlobal(at);
                move.postConcat(at);
            } else move.reset();
            startAlpha = Math.max(0f, Math.min(1f, s.view.shownAlpha()));
            from = new RectF[n];
            to = new RectF[n];
            RectF u = new RectF();
            for (int i = 0; i < n; i++) {
                from[i] = new RectF(s.boxes[i]);
                move.mapRect(from[i]);
                to[i] = new RectF(targets[i * 4], targets[i * 4 + 1], targets[i * 4 + 2], targets[i * 4 + 3]);
                u.union(from[i]);
                u.union(to[i]);
            }
            // La vista solo cubre el recorrido (con aire para el rebote): el desenfoque cuesta por píxel.
            u.inset(-40 * density, -60 * density);
            u.roundOut(area);
            // Contacto líquido: se desenfoca y se vuelve a endurecer el borde; lo que está cerca se une.
            blurMax = Math.min(3.5f * density, 0.22f * Math.min(s.stroke, homeStroke));
            contrast = new ColorMatrixColorFilter(new ColorMatrix(new float[]{
                    1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 10, -4.5f * 255}));
        }

        /** En el hilo de la ventana. */
        void open() {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(area.width(), area.height());
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT;
            lp.leftMargin = area.left;
            lp.topMargin = area.top;
            window.removeAllViews();
            window.animate().cancel();
            window.setAlpha(1f);
            window.addView(this, lp);
            window.setVisibility(VISIBLE);
            ui.postDelayed(timeout, 1900);                // pase lo que pase, la ventana se quita
        }

        void arrived(Bundle b, final long when) {
            android.os.Parcelable[] p = b.getParcelableArray("bmps");
            if (p == null || p.length != n) return;
            final Bitmap[] d = new Bitmap[n];
            for (int i = 0; i < n; i++) d[i] = (Bitmap) p[i];
            final Bitmap dots = b.getParcelable("colon");
            ui.post(new Runnable() {
                @Override
                public void run() {
                    colon = dots;
                    if (arrivedAt == 0) arrivedAt = when;
                    dst = d;
                    invalidate();
                }
            });
        }

        /** El escritorio se ha movido: las cifras van a donde esté ahora el widget. */
        void follow(float[] m) {
            moved = m;
            ui.post(new Runnable() {
                @Override
                public void run() {
                    invalidate();                           // también con el vuelo ya parado
                }
            });
        }

        private RectF onDesk(RectF rest, float[] m) {
            goal.set(rest.left * m[0] + m[2], rest.top * m[1] + m[3], rest.right * m[0] + m[2], rest.bottom * m[1] + m[3]);
            return goal;
        }

        /** Esconde o devuelve el reloj de bloqueo (hilo principal). */
        private void hideLock(boolean hide) {
            if (hiding == hide) return;
            hiding = hide;
            src.view.fluidHide(hide);
        }

        @Override
        protected void onDraw(Canvas c) {
            try {
                frame(c);
            } catch (Throwable t) {
                Log.e("reloj fluido: fotograma", t);
                ui.post(timeout);
            }
        }

        private void frame(Canvas c) {
            // Sin cifras que valgan (móvil recién encendido con la huella): se espera a las del widget.
            if (!fresh && dst == null) return;
            long now = SystemClock.uptimeMillis();
            // Si un fotograma tarda (el desbloqueo lo hace), el vuelo espera en vez de dar un salto.
            if (lastFrame != 0) time += Math.min(32, now - lastFrame) / 1000f;
            if (lastFrame == 0) {
                if (!fresh) main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (flight == Flight.this) hideLock(true);
                    }
                });
            }
            lastFrame = now;
            frames++;
            float t = time;
            float last = 0f;
            float in = startAlpha + (1 - startAlpha) * smooth(0f, 0.12f, t);
            final float[] m = moved;
            int back = c.save();
            c.translate(-area.left, -area.top);
            for (int i = 0; i < n; i++) {
                int k = n - 1 - i;                          // 0 = último minuto: los minutos van delante
                float delay = k * 0.02f + (k >= 2 ? 0.02f : 0f);
                last = Math.max(last, delay);
                float tt = Math.max(0f, t - delay);
                float e = (float) Math.exp(-ZETA * OMEGA * tt);
                float cos = (float) Math.cos(WD * tt), sin = (float) Math.sin(WD * tt);
                float p = 1f - e * (cos + ZETA * OMEGA / WD * sin);
                float v = e * OMEGA * OMEGA / WD * sin;     // velocidad (recorridos por segundo)
                if (tt > REST) {
                    p = 1f;
                    v = 0f;
                }
                float q = Math.max(0f, Math.min(1f, p));
                // A lo ancho va por delante (x llega antes): la trayectoria sale curva.
                float px = 1f - (1f - p) * (1f - 0.35f * (float) Math.sin(Math.PI * q));
                float dist = Math.min(1f, Math.abs(to[i].centerY() - from[i].centerY()) / (90f * density));
                float st = Math.min(0.28f, 0.035f * Math.abs(v) * dist);
                RectF g = onDesk(to[i], m);
                float w = lerp(from[i].width(), g.width(), p) * (1f - 0.5f * st);
                float h = lerp(from[i].height(), g.height(), p) * (1f + st);
                float cx = lerp(from[i].centerX(), g.centerX(), px), cy = lerp(from[i].centerY(), g.centerY(), p);
                r.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
                if (i == n - 3) hourEnd.set(r);
                // La cifra del widget aparece debajo antes de que se vaya la del bloqueo: nunca hay hueco.
                float late = arrivedAt == 0 ? 0f : smooth(0f, 0.12f, (now - arrivedAt) / 1000f);
                float d = dst == null ? 0f : fresh ? Math.min(late, smooth(0.05f, 0.35f, q)) : 1f;
                float s = !fresh ? 0f : dst == null ? 1f : 1f - smooth(0.3f, 0.65f, q) * late;
                if (d > 0f) draw(c, dst[i], d * in);
                if (s > 0f) draw(c, src.bmps[i], s * in);
            }
            // Los dos puntos salen como gotas de la hora, ya cerca del final.
            if (colon != null && colonTarget != null) {
                float g = smooth(0.16f, 0.4f, t);
                if (g > 0f) {
                    RectF ct = new RectF(onDesk(new RectF(colonTarget), m)), hr = new RectF(onDesk(to[n - 3], m));
                    float w = ct.width() * g, h = ct.height() * (0.4f + 0.6f * g);
                    float offX = hr.centerX() - hourEnd.centerX(), offY = hr.centerY() - hourEnd.centerY();
                    float cx = lerp(hr.right - w / 2, ct.centerX(), g) - offX, cy = ct.centerY() - offY;
                    r.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
                    draw(c, colon, 1f);
                }
            }
            c.restoreToCount(back);
            // El desenfoque sube y baja durante el vuelo; quieto, el dibujo es exacto.
            float b = blurMax * (float) Math.sin(Math.PI * Math.max(0f, Math.min(1f, t / 0.45f)));
            if (b > 0.6f && in > 0.99f) {
                setRenderEffect(RenderEffect.createColorFilterEffect(contrast,
                        RenderEffect.createBlurEffect(b, b, Shader.TileMode.DECAL)));
                blurred = true;
            } else if (blurred) {
                setRenderEffect(null);
                blurred = false;
            }
            // Ya casi quieto (menos de 2 px): el launcher puede ir enseñando el widget.
            if (t > 0.42f + last && !landed) {
                landed = true;
                Log.i("reloj fluido: llegada, fotogramas " + frames);
                land();
            }
            if (t < REST + last) postInvalidateOnAnimation();
        }

        private void draw(Canvas c, Bitmap b, float a) {
            paint.setAlpha(Math.round(255 * Math.max(0f, Math.min(1f, a))));
            c.drawBitmap(b, null, r, paint);
        }

        /** El widget ya se ve (o se acabó el tiempo): fuera la ventana. */
        void finish() {
            if (flight != this) return;
            ui.removeCallbacks(timeout);
            ui.post(new Runnable() {
                @Override
                public void run() {
                    window.animate().alpha(0f).setDuration(80);
                }
            });
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    remove();
                }
            }, 100);
        }

        /** En el hilo de la ventana. */
        void remove() {
            if (flight != this) return;
            flight = null;
            ui.removeCallbacks(timeout);
            main.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        hideLock(false);
                    } catch (Throwable t) {
                        Log.e("reloj fluido: reloj de bloqueo", t);
                    }
                }
            });
            window.removeAllViews();
            window.setVisibility(INVISIBLE);
        }
    }

    private FluidClock() {
    }
}
