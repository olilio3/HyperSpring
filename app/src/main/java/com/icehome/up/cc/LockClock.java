package com.icehome.up.cc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Reloj de la pantalla de bloqueo en cristal líquido, al estilo iOS 26 / HyperOS 4.
 *
 * <p>Por qué no se usa el de HyperOS 4: allí el cristal lo pinta el sistema
 * ({@code View.setMiGlass}), y el framework de HyperOS 3 no lo tiene.
 *
 * <p>Qué hace: el reloj que tengas puesto en HyperOS (cualquier estilo del editor) sirve de
 * molde. Se pinta aparte en una imagen y de ella sale la forma de sus letras; esa forma se
 * convierte en cristal en un hilo aparte ({@link #render}) y se pega encima, con el reloj de
 * serie escondido. Solo se rehace cuando el reloj cambia (cada minuto, o si se mueve): con la
 * pantalla quieta no gasta nada.
 *
 * <p>El cristal ({@link #glassify}): la forma desenfocada es la "altura" del cristal (plana dentro
 * de la letra, curva en el borde). Su pendiente dobla lo de detrás (foto del fondo de bloqueo,
 * desenfocada) y da la luz del canto, desde arriba a la izquierda.
 *
 * <p>Se engancha {@code KeyguardClockContainer}: ahí se añade la vista del cristal. El reloj de
 * serie puede estar en ese contenedor o, con el efecto de profundidad, en
 * {@code miui_keyguard_foreground_clock_container}.
 */
public final class LockClock {

    /** Ajustes (los pone telon.Tune.reload). */
    public static volatile boolean enabled;
    public static volatile float glass = 1f;
    /** Cristal: ancho de la franja que refracta y cuánto desvía el fondo (dp), y opacidad del color del reloj. */
    public static volatile float edge = 8f, refr = 30f, opacity = 0.15f;

    private static final Set<ClockView> VIEWS = Collections.newSetFromMap(new WeakHashMap<ClockView, Boolean>());
    private static Handler worker;
    private static Handler main;

    // Foto del fondo de bloqueo (desenfocada) y px de la foto por px de pantalla.
    private static volatile Bitmap backdrop;
    private static volatile float backdropScale = 1f;
    /** Sube con cada captura nueva: así el teclado PIN sabe que debe volver a poner el fondo en su cristal. */
    static volatile int backdropVersion;
    /** Hora (uptime) de la última captura buena; si es muy vieja, el teclado PIN pide otra. */
    private static volatile long backdropTime;
    private static boolean captureBusy;
    private static long lastCapture;

    public static void install(ClassLoader cl) throws Throwable {
        Class<?> c = cl.loadClass("com.android.keyguard.clock.KeyguardClockContainer");
        XposedBridge.hookMethod(c.getDeclaredMethod("onAttachedToWindow"), new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    attach((FrameLayout) p.thisObject);
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("reloj de cristal: no se pudo añadir", t);
                }
            }
        });
        com.icehome.up.telon.Log.i("reloj de cristal: hook instalado");
    }

    /** Ajustes cambiados desde la app: se rehace la imagen al momento. */
    public static void retune() {
        mainHandler().post(new Runnable() {
            @Override
            public void run() {
                for (ClockView v : new ArrayList<>(VIEWS)) v.settingsChanged();
            }
        });
    }

    private static Handler mainHandler() {
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }

    static Handler worker() {
        // Prioridad normal: con BACKGROUND, al arrancar y al desbloquear (sistema ocupado) el
        // cristal tardaba hasta 2 s en hacerse y el reloj no salía. Ya no se hace sin necesidad
        // (ver bake), así que no le quita CPU a nadie mientras se usa el móvil.
        if (worker == null) worker = com.icehome.up.Threads.start("HyperSpring-lockclock",
                android.os.Process.THREAD_PRIORITY_DEFAULT);
        return worker;
    }

    /** El contenedor del reloj de serie (débil): LockSheet sube por sus padres para mover la pantalla con la ficha. */
    private static volatile java.lang.ref.WeakReference<View> clockRef;

    /** El contenedor del reloj, si sigue en pantalla. Null si no se conoce. */
    static View clockContainer() {
        java.lang.ref.WeakReference<View> r = clockRef;
        View v = r == null ? null : r.get();
        return v != null && v.isAttachedToWindow() ? v : null;
    }

    private static void attach(FrameLayout container) {
        clockRef = new java.lang.ref.WeakReference<View>(container);
        for (int i = 0; i < container.getChildCount(); i++) {
            if (container.getChildAt(i) instanceof ClockView) return;
        }
        container.addView(new ClockView(container.getContext(), container), new FrameLayout.LayoutParams(-1, -1));
    }

    // ------------------------------------------------------------------ captura del fondo

    /**
     * Foto de lo que hay detrás de la pantalla de bloqueo (el fondo), sin la ventana de SystemUI.
     * Solo con la pantalla encendida: apagada sale negra.
     */
    private static void capture(final View host) {
        if (captureBusy || android.os.SystemClock.uptimeMillis() - lastCapture < 800) return;
        android.os.PowerManager pm = host.getContext().getSystemService(android.os.PowerManager.class);
        if (pm != null && !pm.isInteractive()) return;
        final SurfaceControl own = CcGlass.surfaceOf(host);
        final int display = host.getDisplay() != null ? host.getDisplay().getDisplayId() : 0;
        final android.util.DisplayMetrics dm = host.getResources().getDisplayMetrics();
        final Context ctx = host.getContext();
        captureBusy = true;
        lastCapture = android.os.SystemClock.uptimeMillis();
        worker().post(new Runnable() {
            @Override
            public void run() {
                Bitmap small = null;
                final float pxPerSample = 1f * dm.density;     // fondo nítido, como el cristal de iOS
                try {
                    if (android.os.Build.VERSION.SDK_INT >= 34 && own != null) {
                        float frame = 0.5f;   // media resolución: el fondo se ve nítido a través
                        Bitmap shot = CcGlass.screenshot(display, own, frame);
                        if (shot != null) small = GlassShader.shrinkBlur(shot, 1f / frame, pxPerSample, 1.5f * dm.density);
                    }
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("reloj de cristal: captura", t);
                }
                // Negra (fondo dibujado dentro de SystemUI o pantalla apagándose): el fondo de bloqueo.
                if (small == null || dark(small)) {
                    try {
                        Bitmap w = lockWallpaper(ctx, dm.widthPixels, dm.heightPixels);
                        if (w != null) small = GlassShader.shrinkBlur(w, 1f, pxPerSample, 1.5f * dm.density);
                    } catch (Throwable t) {
                        com.icehome.up.telon.Log.e("reloj de cristal: fondo de bloqueo", t);
                    }
                }
                final Bitmap b = small;
                mainHandler().post(new Runnable() {
                    @Override
                    public void run() {
                        captureBusy = false;
                        if (b == null) return;
                        backdrop = b;
                        backdropScale = 1f / pxPerSample;
                        backdropTime = android.os.SystemClock.uptimeMillis();
                        backdropVersion++;
                        PinGlass.backdropChanged();     // las teclas del PIN se repintan con el fondo nuevo
                        for (ClockView v : new ArrayList<>(VIEWS)) v.requestBake(0);
                    }
                });
            }
        });
    }

    /**
     * El fondo de bloqueo para el cristal del teclado PIN. Se usa esta captura (y no la del propio
     * bouncer) porque deja fuera la ventana de SystemUI: lo que sale es el fondo de pantalla real,
     * sin el teclado ya desenfocado encima. Si no hay captura (o tiene más de 30 s) pide otra, y
     * devuelve la que haya (puede ser null: entonces la tecla usa el dibujo sencillo).
     */
    static Bitmap pinBackdrop(View host) {
        if (backdrop == null || android.os.SystemClock.uptimeMillis() - backdropTime > 30000) capture(host);
        return backdrop;
    }

    /** Píxeles del fondo por píxel de pantalla (para {@link #pinBackdrop}). */
    static float pinBackdropScale() {
        return backdropScale;
    }

    /**
     * El reloj de la pantalla de bloqueo pintado con la hora de ahora, con el móvil desbloqueado
     * (lo usa el centro de notificaciones). Su contenedor está oculto (GONE) y no se vuelve a
     * colocar solo, así que se pone en hora y se coloca cada pieza a mano, sin tocar visibilidades.
     * Hilo principal. Null si no hay reloj en ventana o el móvil está bloqueado.
     *
     * <p>Sale ya al tamaño que se va a usar, cabiendo en {@code maxW} x {@code maxH}: con
     * notificaciones, HyperOS encoge las cifras, y estirar esa imagen las dejaba borrosas. Como son
     * dibujos vectoriales, pintarlas con el lienzo ampliado las saca nítidas.
     */
    static Bitmap stockFor(float maxW, float maxH) {
        for (ClockView v : new ArrayList<>(VIEWS)) {
            if (!v.isAttachedToWindow() || v.getWidth() <= 0 || v.getHeight() <= 0) continue;
            android.app.KeyguardManager km = v.getContext().getSystemService(android.app.KeyguardManager.class);
            if (km == null || km.isKeyguardLocked()) return null;
            List<View> pieces = v.stock();
            if (pieces.isEmpty()) continue;
            for (View p : pieces) {
                try {
                    p.getClass().getMethod("updateTime").invoke(p);
                } catch (NoSuchMethodException ignored) {
                    // no es una pieza con hora (la fecha, un icono…)
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("reloj de cristal: poner en hora", t);
                }
                int w = p.getWidth(), h = p.getHeight();
                if (w <= 0 || h <= 0) continue;
                p.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
                p.layout(p.getLeft(), p.getTop(), p.getRight(), p.getBottom());
            }
            Bitmap b = v.stockFit(maxW, maxH);
            if (b != null) return b;
        }
        return null;
    }

    static boolean dark(Bitmap b) {
        long sum = 0;
        int n = 0;
        for (int y = 0; y < b.getHeight(); y += 4) {
            for (int x = 0; x < b.getWidth(); x += 4) {
                int c = b.getPixel(x, y);
                sum += ((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255);
                n++;
            }
        }
        return n == 0 || sum / (3 * n) < 3;
    }

    /** El fondo de bloqueo a tamaño de pantalla (recortado al centro). */
    static Bitmap lockWallpaper(Context c, int w, int h) {
        android.app.WallpaperManager wm = android.app.WallpaperManager.getInstance(c);
        android.graphics.drawable.Drawable d = null;
        if (android.os.Build.VERSION.SDK_INT >= 34) d = wm.getDrawable(android.app.WallpaperManager.FLAG_LOCK);
        if (d == null) d = wm.getDrawable();
        if (d == null) return null;
        int iw = Math.max(1, d.getIntrinsicWidth()), ih = Math.max(1, d.getIntrinsicHeight());
        float s = Math.max(w / (float) iw, h / (float) ih);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        cv.translate((w - iw * s) / 2f, (h - ih * s) / 2f);
        cv.scale(s, s);
        d.setBounds(0, 0, iw, ih);
        d.draw(cv);
        return out;
    }

    // ------------------------------------------------------------------ la vista

    static final class ClockView extends View {
        private final FrameLayout container;
        private final Set<View> hidden = Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
        private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final int[] loc = new int[2], tmpLoc = new int[2];
        private int fgId;

        // Cristal ya hecho: la imagen y su esquina (px de esta vista).
        private Bitmap baked;
        private int bakedX, bakedY;
        private String lastSig = "";
        // Pieza del reloj de serie que se sigue (posición y transparencia) y dónde estaba al hacer el cristal.
        private java.lang.ref.WeakReference<View> anchor;
        private int anchorX, anchorY;
        private volatile int bakeGen;
        private boolean bakePending;

        private static java.lang.reflect.Field toAod;

        private final ViewTreeObserver.OnPreDrawListener preDraw = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                // Corre en cada fotograma de SystemUI: un fallo aquí no puede salir del hook.
                try {
                    follow();
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("reloj de cristal: fotograma", t);
                }
                return true;
            }
        };

        private void follow() {
                // Fuera de pantalla (pantalla apagada, otra app encima) no hay nada que seguir: esto
                // corre en cada fotograma de SystemUI y así no gasta. El bloque de drawnActive de
                // abajo se pone al día en el primer fotograma en que vuelva a verse (compara con active()).
                if (!isShown() && introAt == 0 && fadeAt == 0) return;
                // El texto del reloj de serie, una sola vez por fotograma: de él depende isStale().
                textHashNow = textHash();
                // De camino al AOD (o de vuelta), active() cambia sin que nadie repinte esta vista:
                // Android reutilizaba su último dibujo. Al apagar se veía el cristal encima del reloj
                // de serie (unos números blancos y otros transparentes) y al encender no se veía
                // nada hasta el siguiente cristal (~1 s, «a los 1,5 s aún no se ve… molde true»).
                boolean on = active();
                long now = android.os.SystemClock.uptimeMillis();
                if (on != drawnActive) {
                    drawnActive = on;
                    if (on) {                               // vuelve del AOD: que se vea la animación de HyperOS
                        // Sin piezas que seguir no hay cristal estirable: sin intro ni fundido, como antes.
                        if (!pieces.isEmpty()) introAt = now;
                        sigChangedAt = now;
                    } else {
                        introAt = fadeAt = 0;
                        stockFade(1f);
                    }
                    invalidate();
                }
                // Al encender, HyperOS estira el reloj de serie y lo devuelve a su sitio. El cristal no
                // se puede rehacer a cada fotograma (medio segundo cada uno), pero sí moverse y
                // estirarse con cada pieza del reloj (ver drawPieces). Así que se deja empezar la
                // animación, y a los 150 ms el cristal aparece encima, ya estirado igual, mientras el
                // de serie se desvanece: el cambio a cristal se hace a media animación, en las dos
                // piezas a la vez.
                if (awaitingOn) {
                    // Apagada aún (o el primer fotograma al encender): la entrada cuenta desde aquí.
                    if (!interactive()) return;
                    awaitingOn = false;
                    introAt = now;
                    sigChangedAt = now;
                }
                if (introAt != 0) {
                    if (now - introAt >= INTRO_MS) {
                        introAt = 0;
                        fadeAt = now;
                        animFrom = now;                     // para anotar cuánto sigue la animación
                    }
                    postInvalidateOnAnimation();            // fotogramas aunque HyperOS no anime nada
                }
                if (fadeAt != 0) {
                    float f = Math.min(1f, (now - fadeAt) / (float) FADE_MS);
                    if (baked == null || isStale() || !on) {
                        // Sin cristal que enseñar: el de serie no se puede quedar medio borrado.
                        fadeAt = 0;
                        stockFade(1f);
                    } else if (f >= 1f) {
                        fadeAt = 0;
                        syncStock();                        // primero se esconde del todo…
                        stockFade(1f);                      // …y luego se le devuelve su transparencia
                    } else {
                        stockFade(1f - f);
                    }
                    invalidate();
                }
                // syncStock va DESPUÉS del intro y el fundido: si fuera antes, al volver del AOD
                // escondía el reloj de serie y enseguida introAt hacía que onDraw no dibujara nada
                // (un fotograma sin reloj).
                syncStock();
                // Que la hora de serie cambie (minuto nuevo) deja el cristal viejo: se repinta para que
                // se vea el reloj de serie hasta que llegue el molde nuevo.
                boolean st = isStale();
                if (st != lastStale) {
                    lastStale = st;
                    invalidate();
                    // Cambió un texto del reloj que no avisa con el minuto (la fecha, otro texto del
                    // contenedor): sin esto, el de serie se quedaba a la vista hasta el siguiente minuto.
                    if (st && on) requestBake(250);
                }
                if (animFrom != 0 && !introNoted && now - sigChangedAt > 300) {
                    introNoted = true;
                    com.icehome.up.telon.Log.i("reloj de cristal: el de serie siguió moviéndose "
                            + Math.max(0, sigChangedAt - animFrom) + " ms después de empezar a aparecer el cristal; piezas seguidas "
                            + pieces.size());
                }
                // Se saltó un cristal porque el reloj de serie estaba medio transparente (animación
                // del desbloqueo): cuando vuelve a verse entero, se hace.
                // keyguardLocked() es una llamada binder: va la última, tras las comprobaciones baratas.
                if (fadedSkip && isShown() && stockAlpha() >= 0.5f && keyguardLocked()) {
                    fadedSkip = false;
                    requestBake(0);
                }
                if (staleHidden && isShown() && keyguardLocked()) {
                    staleHidden = false;
                    requestBake(0);                         // cambió algo mientras no se veía
                }
                // El reloj de serie se ha movido o ha cambiado de tamaño: cristal nuevo.
                if (active()) {
                    String s = signature();
                    if (!s.equals(lastSig)) {
                        lastSig = s;
                        sigChangedAt = now;
                        // Al encender y al desbloquear HyperOS anima el reloj y la firma cambia en
                        // cada fotograma: con 60 ms salían ráfagas de cristales. Se espera a que pare.
                        requestBake(250);
                    }
                    // Las piezas se mueven o se estiran: el cristal las sigue sin rehacerse.
                    float ps = piecesState();
                    if (ps != lastPieces) {
                        lastPieces = ps;
                        invalidate();
                    }
                    // Solo se ha movido (desbloqueo, notificaciones): el cristal lo sigue sin rehacerse.
                    View a = anchor != null ? anchor.get() : null;
                    if (a != null) {
                        // Posición RELATIVA a esta vista: si un ancestro entero se mueve (la ficha de
                        // la pantalla de bloqueo sube con el dedo), esta vista se mueve con él y
                        // sumarle además el movimiento de la pieza lo contaría dos veces.
                        getLocationOnScreen(loc);
                        a.getLocationOnScreen(tmpLoc);
                        int dx = tmpLoc[0] - loc[0] - anchorX, dy = tmpLoc[1] - loc[1] - anchorY;
                        int al = Math.round(255 * effectiveAlpha(a));
                        if (dx != followX || dy != followY || al != followA) {
                            followX = dx;
                            followY = dy;
                            followA = al;
                            invalidate();
                        }
                    }
                }
        }

        private final BroadcastReceiver ticks = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                String a = i.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(a) && !pieces.isEmpty()) {
                    // Sin AOD, HyperOS no avisa con mToAod y el cristal salía en grande desde el primer
                    // fotograma, tapando el reloj de serie que viene de la zona del AOD. Se deja ya el de
                    // serie a la vista; la entrada empieza con el primer fotograma encendido (follow).
                    awaitingOn = true;
                    introAt = android.os.SystemClock.uptimeMillis();
                    fadeAt = 0;
                    stockFade(1f);
                    syncStock();
                    invalidate();
                }
                if (Intent.ACTION_SCREEN_ON.equals(a)) watchStart("encender");
                if (Intent.ACTION_SCREEN_ON.equals(a) || Intent.ACTION_WALLPAPER_CHANGED.equals(a)) {
                    if (Intent.ACTION_WALLPAPER_CHANGED.equals(a)) backdrop = null;
                    postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (active()) capture(ClockView.this);
                        }
                    }, 350);                                // que el fondo ya esté en pantalla
                }
                // El reloj de serie también recibe el aviso y cambia la hora: después, el molde nuevo.
                requestBake(400);
                if (FluidClock.enabled) {
                    // Y las cifras del reloj fluido; otra vez con la animación de encender acabada.
                    postDelayed(fluid, 500);
                    postDelayed(fluid, 1300);
                }
            }
        };

        private final Runnable fluid = new Runnable() {
            @Override
            public void run() {
                try {
                    FluidClock.prepare(ClockView.this);
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("reloj fluido: preparar", t);
                }
            }
        };

        // ---- para el reloj fluido (FluidClock)

        Bitmap glassImage() {
            return active() ? baked : null;
        }

        // Dónde está el cristal dentro de la imagen que da stockImage.
        int glassX() {
            return bakedX + followX;
        }

        int glassY() {
            return bakedY + followY;
        }

        /** El reloj de serie pintado en una imagen del tamaño de esta vista; {@code at}, su esquina en pantalla. */
        Bitmap stockImage(int[] at) {
            if (getWidth() == 0 || getHeight() == 0) return null;
            getLocationOnScreen(at);
            Bitmap mask = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.ARGB_8888);
            return paintStock(mask, at) ? mask : null;
        }

        /** El reloj de serie recortado a lo que tiene tinta y a la escala que quepa en maxW x maxH (hasta el doble). */
        Bitmap stockFit(float maxW, float maxH) {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return null;
            int[] at = new int[2];
            getLocationOnScreen(at);
            // Primero en pequeño (un cuarto), solo para saber dónde hay tinta: es 16 veces menos que mirar.
            final int q = 4;
            int pw = w / q + 1, ph = h / q + 1;
            Bitmap probe = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
            Canvas pc = new Canvas(probe);
            pc.scale(1f / q, 1f / q);
            if (!paintStock(pc, at)) return null;
            int[] px = new int[pw * ph];
            probe.getPixels(px, 0, pw, 0, 0, pw, ph);
            int l = pw, r = -1, t = ph, b = -1;
            for (int y = 0; y < ph; y++) {
                for (int x = 0; x < pw; x++) {
                    if ((px[y * pw + x] >>> 24) <= 8) continue;
                    if (x < l) l = x;
                    if (x > r) r = x;
                    if (y < t) t = y;
                    b = y;
                }
            }
            if (r < 0) return null;
            // Un punto de más por cada lado: en el cuarto de tamaño el borde no es exacto.
            float x0 = (l - 1) * q, y0 = (t - 1) * q, iw = (r - l + 3) * q, ih = (b - t + 3) * q;
            float k = Math.min(2f, Math.min(maxW / iw, maxH / ih));
            Bitmap out = Bitmap.createBitmap(Math.max(1, Math.round(iw * k)), Math.max(1, Math.round(ih * k)),
                    Bitmap.Config.ARGB_8888);
            Canvas oc = new Canvas(out);
            oc.scale(k, k);
            oc.translate(-x0, -y0);
            return paintStock(oc, at) ? out : null;
        }

        /** Pinta el reloj de serie en {@code mask} (esquina {@code at} en pantalla). */
        private boolean paintStock(Bitmap mask, int[] at) {
            return paintStock(new Canvas(mask), at);
        }

        private boolean paintStock(Canvas mc, int[] at) {
            boolean drawn = false;
            for (View ch : stock()) {
                ch.getLocationOnScreen(tmpLoc);
                // getLocationOnScreen ya incluye su desplazamiento (translation); draw() no lo aplica.
                int save = mc.save();
                mc.translate(tmpLoc[0] - at[0], tmpLoc[1] - at[1]);
                try {
                    ch.draw(mc);                            // dibuja aunque esté escondida
                    drawn = true;
                } catch (Throwable t) {
                    // p. ej. una imagen HARDWARE, que no se puede pintar en una imagen normal
                }
                mc.restoreToCount(save);
            }
            return drawn;
        }

        /** La pieza más grande del reloj de serie (la que se sigue). */
        View biggest() {
            View big = null;
            for (View ch : stock()) if (big == null || ch.getWidth() * ch.getHeight() > big.getWidth() * big.getHeight()) big = ch;
            return big;
        }

        /** Cuánto se ve ahora el reloj (contando a todos sus padres). */
        float shownAlpha() {
            View a = biggest();
            float al = 1f;
            for (View p = a != null ? a : this; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) {
                al *= p.getAlpha();
            }
            return al;
        }

        /** Esconde el reloj sin tocar su alfa, que la lleva HyperOS. */
        void fluidHide(boolean hide) {
            for (ViewGroup g : groups()) g.setTransitionAlpha(hide ? 0f : 1f);
        }

        ClockView(Context c, FrameLayout container) {
            super(c);
            this.container = container;
            setWillNotDraw(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            VIEWS.add(this);
            watchStart("crear el reloj");                   // al arrancar SystemUI
        }

        // ---- Diagnóstico: cuánto tarda el reloj en verse (el usuario nota segundos al principio).
        // Al encender (o al crearse) se apunta la hora; el primer dibujo con el cristal visible
        // anota cuánto tardó, y si a los 1,5 s aún no se ve, se anota qué falta. Solo registro.
        private long watchAt;
        private String watchWhy;

        private void watchStart(String why) {
            watchAt = android.os.SystemClock.uptimeMillis();
            watchWhy = why;
            postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (watchAt == 0) return;               // ya se vio
                    watchAt = 0;
                    com.icehome.up.telon.Log.i("reloj de cristal: a los 1,5 s de " + watchWhy + " aún no se ve: activo "
                            + active() + ", fondo " + (backdrop != null) + ", molde " + (baked != null)
                            + ", alfa " + followA + ", tamaño " + getWidth() + "x" + getHeight()
                            + ", capturando " + captureBusy + ", en ventana " + isAttachedToWindow()
                            + ", relojes de serie " + stock().size());
                }
            }, 1500);
        }

        private void watchSeen() {
            if (watchAt == 0) return;
            com.icehome.up.telon.Log.i("reloj de cristal: se ve a los " + (android.os.SystemClock.uptimeMillis() - watchAt)
                    + " ms de " + watchWhy);
            watchAt = 0;
        }

        boolean active() {
            if (!enabled) return false;
            // De camino al AOD: se deja el reloj de serie, que es el que sabe animarse hacia allí.
            try {
                if (toAod == null) {
                    toAod = container.getClass().getDeclaredField("mToAod");
                    toAod.setAccessible(true);
                }
                if (toAod.getBoolean(container)) return false;
            } catch (Throwable ignored) {
            }
            return true;
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            VIEWS.add(this);
            getViewTreeObserver().addOnPreDrawListener(preDraw);
            IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
            f.addAction(Intent.ACTION_TIME_CHANGED);
            f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SCREEN_OFF);          // se bloquea: tenerlo listo para el encendido
            f.addAction(Intent.ACTION_WALLPAPER_CHANGED);
            f.addAction(Intent.ACTION_LOCALE_CHANGED);
            try {
                getContext().registerReceiver(ticks, f, Context.RECEIVER_EXPORTED);
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("reloj de cristal: receptor", t);
            }
            // Al bloquearse (aunque sea con retraso tras apagar la pantalla, por la opción de
            // bloqueo diferido): si la hora cambió mientras estaba desbloqueado, cristal nuevo ya,
            // para que esté listo al encender.
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                try {
                    android.app.KeyguardManager km = getContext().getSystemService(android.app.KeyguardManager.class);
                    if (km != null) km.addKeyguardLockedStateListener(getContext().getMainExecutor(), lockListener());
                } catch (Throwable t) {
                    com.icehome.up.telon.Log.e("reloj de cristal: aviso de bloqueo", t);
                }
            }
            requestBake(0);
        }

        private Object lockListener;

        /** El oyente del bloqueo (como Object: la interfaz solo existe en Android 13+). */
        private android.app.KeyguardManager.KeyguardLockedStateListener lockListener() {
            if (lockListener == null) lockListener = new android.app.KeyguardManager.KeyguardLockedStateListener() {
                @Override
                public void onKeyguardLockedStateChanged(boolean locked) {
                    try {
                        if (locked && staleHidden) {
                            staleHidden = false;
                            requestBake(0);
                        }
                    } catch (Throwable t) {
                        com.icehome.up.telon.Log.e("reloj de cristal: bloqueo", t);
                    }
                }
            };
            return (android.app.KeyguardManager.KeyguardLockedStateListener) lockListener;
        }

        @Override
        protected void onDetachedFromWindow() {
            getViewTreeObserver().removeOnPreDrawListener(preDraw);
            if (fadeAt != 0) {                              // que el de serie no se quede medio borrado
                fadeAt = 0;
                try {
                    stockFade(1f);
                } catch (Throwable ignored) {
                }
            }
            try {
                getContext().unregisterReceiver(ticks);
            } catch (Throwable ignored) {
            }
            if (android.os.Build.VERSION.SDK_INT >= 33 && lockListener != null) {
                try {
                    android.app.KeyguardManager km = getContext().getSystemService(android.app.KeyguardManager.class);
                    if (km != null) km.removeKeyguardLockedStateListener(lockListener());
                } catch (Throwable ignored) {
                }
            }
            super.onDetachedFromWindow();
        }

        /** Contenedores con el reloj de serie: el nuestro y, con profundidad, la capa de delante. */
        private List<ViewGroup> groups() {
            List<ViewGroup> g = new ArrayList<>(2);
            g.add(container);
            if (fgId == 0) fgId = getResources().getIdentifier("miui_keyguard_foreground_clock_container", "id", "com.android.systemui");
            View parent = container.getParent() instanceof View ? (View) container.getParent() : null;
            View fg = fgId != 0 && parent != null ? parent.findViewById(fgId) : null;
            if (fg instanceof ViewGroup) g.add((ViewGroup) fg);
            return g;
        }

        /** Hijos que forman el reloj de serie: los visibles y los que hemos escondido nosotros. */
        private List<View> stock() {
            List<View> out = new ArrayList<>();
            for (ViewGroup g : groups()) {
                for (int i = 0; i < g.getChildCount(); i++) {
                    View ch = g.getChildAt(i);
                    if (ch != this && (ch.getVisibility() == VISIBLE || hidden.contains(ch))) out.add(ch);
                }
            }
            return out;
        }

        /**
         * Esconde el reloj de serie solo cuando ya está el cristal (si no, se quedaría sin hora) y
         * lo devuelve al apagar la función o al ir al AOD.
         */
        private void syncStock() {
            // Con un cristal viejo (la hora cambió con el móvil desbloqueado), mejor el reloj de
            // serie hasta que esté el nuevo que una hora equivocada.
            boolean hide = active() && baked != null && !isStale() && introAt == 0 && fadeAt == 0;
            for (ViewGroup g : groups()) {
                for (int i = 0; i < g.getChildCount(); i++) {
                    View ch = g.getChildAt(i);
                    if (ch == this) continue;
                    if (hide) {
                        if (ch.getVisibility() == VISIBLE) {
                            ch.setVisibility(INVISIBLE);
                            hidden.add(ch);
                        }
                    } else if (hidden.remove(ch) && ch.getVisibility() == INVISIBLE) {
                        ch.setVisibility(VISIBLE);
                    }
                }
            }
        }

        /** Dónde está y qué tamaño tiene cada pieza del reloj de serie. */
        private int followX, followY, followA = 255;

        private final android.graphics.Matrix mine = new android.graphics.Matrix(), its = new android.graphics.Matrix();
        private final float[] pt = new float[2];

        /**
         * Dónde está la pieza dentro de esta vista (en tmpLoc). No en pantalla: al deslizar para
         * desbloquear, HyperOS encoge el contenedor de las dos y el cristal se movía el doble.
         */
        private void place(View a) {
            mine.reset();
            its.reset();
            transformMatrixToGlobal(mine);
            a.transformMatrixToGlobal(its);
            pt[0] = pt[1] = 0f;
            its.mapPoints(pt);
            if (mine.invert(its)) its.mapPoints(pt);
            tmpLoc[0] = Math.round(pt[0]);
            tmpLoc[1] = Math.round(pt[1]);
        }

        /** Transparencia de la pieza contando la de sus padres hasta el contenedor. */
        private float effectiveAlpha(View v) {
            float a = 1f;
            for (View p = v; p != null && p != container && p != container.getParent(); ) {
                a *= p.getAlpha();
                p = p.getParent() instanceof View ? (View) p.getParent() : null;
            }
            return a;
        }

        private String signature() {
            StringBuilder b = new StringBuilder();
            for (View ch : stock()) sign(b, ch, 0, true);
            return b.toString();
        }

        /**
         * Tamaño, sitio, escala y tamaño de letra de una vista y de lo que lleva dentro. Al
         * encender, HyperOS agranda la hora por dentro (escala o tamaño de letra) y la encoge
         * después: si eso no cuenta, el molde se queda con el reloj gigante a medio animar.
         */
        private static void sign(StringBuilder b, View v, int depth, boolean root) {
            b.append(v.getLeft()).append(',').append(v.getTop()).append(',').append(v.getWidth()).append(',')
                    .append(v.getHeight());
            if (!root) {                                    // la escala del hijo directo ya la seguimos aparte
                b.append(',').append(Math.round(v.getScaleX() * 100)).append(',').append(Math.round(v.getScaleY() * 100));
            }
            if (v instanceof android.widget.TextView) b.append(',').append(Math.round(((android.widget.TextView) v).getTextSize()));
            b.append(';');
            if (v instanceof ViewGroup && depth < 4) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) sign(b, vg.getChildAt(i), depth + 1, false);
            }
        }

        void settingsChanged() {
            try {
                if (!active()) {
                    baked = null;
                    bakeGen++;                              // la imagen que se esté haciendo ya no vale
                }
                syncStock();
                requestBake(0);
                invalidate();
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("reloj de cristal: ajustes", t);
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            if (!active()) return;
            try {
                if (backdrop == null) capture(this);        // la foto del fondo hace falta para el cristal
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("reloj de cristal: captura", t);
            }
            if (baked == null || isStale()) return;
            if (introAt != 0) return;                       // aún se ve el principio de la animación
            if (followA > 0) watchSeen();                   // solo cuenta cuando el cristal de verdad se pinta
            float fade = fadeAt == 0 ? 1f
                    : Math.min(1f, (android.os.SystemClock.uptimeMillis() - fadeAt) / (float) FADE_MS);
            try {
                if (drawPieces(c, fade)) return;
            } catch (Throwable t) {                         // nunca un fallo desde onDraw de SystemUI
                pieces.clear();
                com.icehome.up.telon.Log.e("reloj de cristal: seguir las piezas", t);
            }
            bmpPaint.setAlpha(Math.round(followA * fade));
            c.drawBitmap(baked, bakedX + followX, bakedY + followY, bmpPaint);
        }

        /**
         * Pide un cristal nuevo dentro de {@code delay} ms. Es una espera de verdad: cada aviso
         * nuevo retrasa el pendiente, así que una ráfaga (HyperOS animando el reloj) acaba en una
         * sola imagen cuando para. Pasados 1,5 s desde el primer aviso ya no se aplaza más, para que
         * una animación larga no lo deje esperando para siempre.
         */
        void requestBake(long delay) {
            if (!isAttachedToWindow()) return;
            long now = android.os.SystemClock.uptimeMillis();
            if (bakePending) {
                if (now - bakeFirstAt >= 1500) return;
                removeCallbacks(bakeRun);
            } else {
                bakePending = true;
                bakeFirstAt = now;
            }
            postDelayed(bakeRun, Math.max(delay, 16));
        }

        /** Pinta el reloj de serie en una imagen (hilo principal) y hace el cristal en el hilo del reloj. */
        /** Algo cambió (la hora, el reloj) mientras el móvil estaba desbloqueado: rehacer al volver. */
        private boolean staleHidden;
        /** El cristal que hay es de antes de ese cambio: no se enseña hasta tener uno nuevo. */
        private boolean outdated;
        // Minuto de reloj de la imagen de cristal que se ve. Con «outdated» solo no bastaba: al
        // encender, HyperOS mueve el reloj y cada cristal nuevo se tiraba porque venía otro detrás,
        // así que el de serie seguía a la vista segundos (3.10.12). Si la hora no ha cambiado, el
        // cristal viejo sigue diciendo lo mismo y se puede enseñar.
        private long bakedMin = -1;
        // Hash del texto del reloj de serie al hacer el cristal que se ve, y el de ahora (se
        // actualiza una vez por fotograma en follow). Si difieren, el cristal dice otra hora.
        private long bakedText, textHashNow;
        private boolean lastStale;
        private boolean hashSeen;
        private long bakeFirstAt;
        private final Runnable bakeRun = new Runnable() {
            @Override
            public void run() {
                bakePending = false;
                try {
                    bake();
                } catch (Throwable t) {                     // p. ej. sin memoria para el molde
                    com.icehome.up.telon.Log.e("reloj de cristal: molde", t);
                }
            }
        };
        /** Un cristal se dejó sin hacer porque el reloj de serie se estaba desvaneciendo. */
        private boolean fadedSkip;
        /** El valor de active() la última vez que se pidió repintar por él. */
        private boolean drawnActive;
        /** Encendido: desde cuándo se deja ver la animación del reloj de serie (0: no). */
        private long introAt, sigChangedAt;
        /** Desde cuándo aparece el cristal encima del de serie (0: no). */
        private long fadeAt;
        private static final long FADE_MS = 300, INTRO_MS = 150;
        private static boolean introNoted;
        private long animFrom;

        // ---- Seguir cada pieza del reloj de serie (horas, minutos, la capa de delante…).
        // Al hacer el cristal se apunta dónde estaba la tinta de cada pieza; al dibujar, cada trozo
        // del cristal se lleva y se estira hasta donde está ahora esa tinta.
        private final ArrayList<java.lang.ref.WeakReference<View>> pieces = new ArrayList<>();
        private final ArrayList<android.graphics.RectF> pieceAt = new ArrayList<>();
        private final android.graphics.RectF selfR = new android.graphics.RectF(),
                curR = new android.graphics.RectF(), inkTmp = new android.graphics.RectF();
        private float lastPieces = Float.NaN;
        private float pieceMargin;

        /** Rectángulo (l,t,r,b en px locales de v) llevado a px de la ventana con escalas y desplazamientos. */
        private static void toWindow(View v, android.graphics.RectF r) {
            for (View p = v; p != null; ) {
                android.graphics.Matrix m = p.getMatrix();
                if (!m.isIdentity()) m.mapRect(r);
                r.offset(p.getLeft(), p.getTop());
                if (!(p.getParent() instanceof View)) break;
                View pp = (View) p.getParent();
                r.offset(-pp.getScrollX(), -pp.getScrollY());
                p = pp;
            }
        }

        /**
         * Dónde está la tinta de una pieza: la unión de sus hojas visibles (en un texto, solo las
         * letras), en px de la ventana. Sin objetos nuevos. Devuelve false si no hay nada.
         */
        private boolean ink(View v, android.graphics.RectF out, int depth) {
            boolean any = false;
            if (v instanceof ViewGroup && depth < 4) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (c.getVisibility() != VISIBLE || c.getWidth() == 0 || c.getHeight() == 0) continue;
                    if (ink(c, out, depth + 1)) any = true;
                }
            }
            if (any || v.getWidth() == 0 || v.getHeight() == 0) return any;
            android.text.Layout l = v instanceof android.widget.TextView ? ((android.widget.TextView) v).getLayout() : null;
            if (l != null && l.getLineCount() > 0) {
                // Un texto ocupa a veces todo el ancho: lo que se estira son las letras.
                android.widget.TextView tv = (android.widget.TextView) v;
                float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
                for (int i = 0; i < l.getLineCount(); i++) {
                    lo = Math.min(lo, l.getLineLeft(i));
                    hi = Math.max(hi, l.getLineRight(i));
                }
                float x0 = tv.getCompoundPaddingLeft(), y0 = tv.getExtendedPaddingTop();
                inkTmp.set(x0 + lo, y0 + l.getLineTop(0), x0 + hi, y0 + l.getLineBottom(l.getLineCount() - 1));
            } else {
                inkTmp.set(0, 0, v.getWidth(), v.getHeight());
            }
            if (inkTmp.width() <= 0 || inkTmp.height() <= 0) return false;
            toWindow(v, inkTmp);
            out.union(inkTmp);
            return true;
        }

        /** La tinta de una pieza relativa a esta vista (en curR). */
        private boolean pieceNow(View v) {
            curR.setEmpty();
            if (!ink(v, curR, 0)) return false;
            selfR.set(0, 0, getWidth(), getHeight());
            toWindow(this, selfR);
            curR.offset(-selfR.left, -selfR.top);
            return true;
        }

        /** Apunta las piezas y su tinta al hacer el cristal; si se solapan, no se siguen por separado. */
        private void notePieces(List<View> views, List<android.graphics.RectF> rects) {
            pieceMargin = 24 * getResources().getDisplayMetrics().density;
            for (View ch : stock()) {
                if (!pieceNow(ch)) continue;
                views.add(ch);
                rects.add(new android.graphics.RectF(curR));
            }
            for (int i = 0; i < rects.size(); i++) {
                for (int j = i + 1; j < rects.size(); j++) {
                    android.graphics.RectF a = new android.graphics.RectF(rects.get(i));
                    a.inset(-pieceMargin, -pieceMargin);
                    android.graphics.RectF b = new android.graphics.RectF(rects.get(j));
                    b.inset(-pieceMargin, -pieceMargin);
                    if (android.graphics.RectF.intersects(a, b)) {      // un trozo se pintaría dos veces
                        views.clear();
                        rects.clear();
                        return;
                    }
                }
            }
        }

        /** Un número que cambia si alguna pieza se mueve, se estira o cambia de transparencia. */
        private float piecesState() {
            float sum = 0f;
            for (int i = 0; i < pieces.size(); i++) {
                View v = pieces.get(i).get();
                if (v == null || !pieceNow(v)) continue;
                sum += curR.left * 3f + curR.top * 5f + curR.right * 7f + curR.bottom * 11f + effectiveAlpha(v) * 13f;
            }
            return sum;
        }

        /**
         * Dibuja cada trozo del cristal sobre su pieza, movido y estirado como ella. Devuelve false
         * si no hay piezas que seguir (entonces se dibuja entero, como antes).
         */
        private boolean drawPieces(Canvas c, float fade) {
            if (pieces.isEmpty()) return false;
            List<ViewGroup> gs = groups();                  // una vez por dibujo
            boolean drew = false;
            for (int i = 0; i < pieces.size(); i++) {
                View v = pieces.get(i).get();
                if (v == null || !v.isAttachedToWindow()) continue;
                // Si HyperOS recreó el reloj, la pieza viva ya no cuelga de ningún contenedor: las
                // piezas apuntadas no valen y se dibuja entero hasta el próximo molde.
                boolean child = false;
                for (int k = 0; k < gs.size() && !child; k++) child = v.getParent() == gs.get(k);
                if (!child) {
                    pieces.clear();
                    pieceAt.clear();
                    lastPieces = Float.NaN;
                    return false;
                }
                android.graphics.RectF b = pieceAt.get(i);
                if (!pieceNow(v) || b.width() <= 0 || b.height() <= 0) continue;
                float sx = curR.width() / b.width(), sy = curR.height() / b.height();
                int save = c.save();
                c.translate(curR.left, curR.top);
                c.scale(sx, sy);
                c.translate(-b.left, -b.top);
                c.clipRect(b.left - pieceMargin, b.top - pieceMargin, b.right + pieceMargin, b.bottom + pieceMargin);
                bmpPaint.setAlpha(Math.round(255 * effectiveAlpha(v) * fade));
                c.drawBitmap(baked, bakedX, bakedY, bmpPaint);
                c.restoreToCount(save);
                drew = true;
            }
            return drew;
        }

        /**
         * Desvanece el reloj de serie mientras aparece el cristal. Con la «transparencia de
         * transición», que se multiplica aparte: la transparencia normal es de HyperOS y la anima él.
         */
        private void stockFade(float a) {
            for (View ch : stock()) if (ch.getTransitionAlpha() != a) ch.setTransitionAlpha(a);
        }

        /** La transparencia del reloj de serie (la pieza más opaca, contando la de sus padres). */
        private float stockAlpha() {
            float a = 0f;
            for (View ch : stock()) if (ch.getVisibility() != GONE) a = Math.max(a, effectiveAlpha(ch));
            return a;
        }

        private boolean isStale() {
            // Primero el texto de serie (lo que de verdad dice el reloj: al volver del AOD puede ser
            // una hora vieja); después el minuto, para cuando se sabe que cambió algo sin texto que mirar.
            return (bakedText != 0 && textHashNow != bakedText) || (outdated && localMinute() != bakedMin);
        }

        /** Minuto de reloj LOCAL (el UTC solo cambia a la vez en zonas de hora entera; con +5:30 no). */
        private long localMinute() {
            long t = System.currentTimeMillis();
            return (t + java.util.TimeZone.getDefault().getOffset(t)) / 60000L;
        }

        /**
         * Un número que resume el texto que enseña el reloj de serie (carácter a carácter, sin crear
         * Strings). 0 si no hay ningún texto. Se llama como mucho una vez por fotograma.
         */
        private long textHash() {
            hashSeen = false;
            long h = 7;
            List<ViewGroup> gs = groups();
            for (int k = 0; k < gs.size(); k++) {
                ViewGroup g = gs.get(k);
                for (int i = 0; i < g.getChildCount(); i++) {
                    View ch = g.getChildAt(i);
                    // Igual que stock(): el que hemos escondido nosotros también cuenta.
                    if (ch != this && (ch.getVisibility() == VISIBLE || hidden.contains(ch))) h = hashText(ch, 0, h);
                }
            }
            return hashSeen ? h : 0;
        }

        private long hashText(View v, int depth, long h) {
            if (v instanceof android.widget.TextView) {
                CharSequence t = ((android.widget.TextView) v).getText();
                if (t != null) {
                    hashSeen = true;
                    for (int i = 0; i < t.length(); i++) h = h * 31 + t.charAt(i);
                    h = h * 31 + 1;                         // separa un texto del siguiente
                }
            } else if (v instanceof ViewGroup && depth < 4) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View c = vg.getChildAt(i);
                    if (c.getVisibility() == VISIBLE) h = hashText(c, depth + 1, h);
                }
            }
            return h;
        }

        /** Apagada la pantalla: la entrada al encender espera a que se encienda (ver ticks). */
        private boolean awaitingOn;

        private boolean interactive() {
            try {
                android.os.PowerManager pm = getContext().getSystemService(android.os.PowerManager.class);
                return pm == null || pm.isInteractive();
            } catch (Throwable t) {
                return true;
            }
        }

        private boolean keyguardLocked() {
            try {
                android.app.KeyguardManager km = getContext().getSystemService(android.app.KeyguardManager.class);
                return km == null || km.isKeyguardLocked();
            } catch (Throwable t) {
                return true;
            }
        }

        private void bake() {
            if (!active()) {
                // Vamos al AOD (o se apagó la función): no se hace molde, y el cristal que hay
                // quedará viejo cuando cambie la hora.
                outdated = true;
                return;
            }
            if (getWidth() == 0 || getHeight() == 0) return;
            // Con el móvil desbloqueado no se ve: antes se hacía igual cada minuto (cambio de hora)
            // y gastaba de 0,4 a 1,5 s de CPU para nada. Se apunta y se hace al bloquear o al verse.
            if (!keyguardLocked()) {
                staleHidden = true;
                outdated = true;
                return;
            }
            final Bitmap bd = backdrop;
            final float bs = backdropScale;
            if (bd == null) {
                capture(this);
                return;
            }
            getLocationOnScreen(loc);
            // Solo la zona del reloj de serie (con margen), no toda la pantalla: antes era una
            // imagen de 720x1640 (4,7 MB) por cristal, creada en el hilo principal y recorrida
            // entera después para encontrar el reloj.
            final float dpx = getResources().getDisplayMetrics().density;
            int m = Math.round(24 * dpx);
            int rl = Integer.MAX_VALUE, rt = Integer.MAX_VALUE, rr = Integer.MIN_VALUE, rb = Integer.MIN_VALUE;
            for (View ch : stock()) {
                ch.getLocationOnScreen(tmpLoc);
                int x0 = tmpLoc[0] - loc[0], y0 = tmpLoc[1] - loc[1];
                rl = Math.min(rl, x0);
                rt = Math.min(rt, y0);
                rr = Math.max(rr, x0 + Math.round(ch.getWidth() * Math.max(1f, Math.abs(ch.getScaleX()))));
                rb = Math.max(rb, y0 + Math.round(ch.getHeight() * Math.max(1f, Math.abs(ch.getScaleY()))));
            }
            if (rl == Integer.MAX_VALUE) return;
            // Al desbloquear con la huella, HyperOS desvanece y mueve el reloj mientras el móvil aún
            // cuenta como bloqueado. Un molde hecho entonces salía vacío o deformado, y el cristal
            // bueno se cambiaba por nada: al volver a bloquear no había reloj hasta rehacerlo
            // (~1 s). Con el reloj casi transparente no se hace; se hace al volver a verse.
            if (stockAlpha() < 0.5f) {
                if (!fadedSkip) com.icehome.up.telon.Log.i("reloj de cristal: el de serie se está desvaneciendo, se espera");
                fadedSkip = true;
                return;
            }
            final int cx = Math.max(0, rl - m), cy = Math.max(0, rt - m);
            int cw = Math.min(getWidth(), rr + m) - cx, chh = Math.min(getHeight(), rb + m) - cy;
            if (cw <= 0 || chh <= 0) return;
            final Bitmap mask = Bitmap.createBitmap(cw, chh, Bitmap.Config.ARGB_8888);
            Canvas mc = new Canvas(mask);
            int drawn = 0;
            for (View ch : stock()) {
                ch.getLocationOnScreen(tmpLoc);
                // getLocationOnScreen ya incluye su desplazamiento (translation); draw() no lo aplica.
                int save = mc.save();
                mc.translate(tmpLoc[0] - loc[0] - cx, tmpLoc[1] - loc[1] - cy);
                try {
                    ch.draw(mc);                            // dibuja aunque esté escondida
                    drawn++;
                } catch (Throwable t) {
                    // p. ej. una imagen HARDWARE, que no se puede pintar en una imagen normal
                }
                mc.restoreToCount(save);
            }
            if (drawn == 0) {                              // no se pudo pintar: vuelve el reloj de serie
                baked = null;
                syncStock();
                return;
            }
            // La pieza que se seguirá: la más grande (el reloj), con su posición de ahora.
            final View big = biggest();
            final View anchorNow = big;
            final int ax, ay;
            if (big != null) {
                big.getLocationOnScreen(tmpLoc);
                ax = tmpLoc[0] - loc[0];                    // relativa a esta vista (ver follow)
                ay = tmpLoc[1] - loc[1];
            } else {
                ax = ay = 0;
            }
            final int sx = loc[0] + cx, sy = loc[1] + cy;      // esquina del molde en la pantalla
            final List<View> pv = new ArrayList<>();
            final List<android.graphics.RectF> pr = new ArrayList<>();
            notePieces(pv, pr);
            final float density = getResources().getDisplayMetrics().density;
            final float g = glass;
            final int gen = ++bakeGen;
            final long min = localMinute();
            final long txt = textHash();                   // el texto de serie con el que se pinta este molde
            textHashNow = txt;
            worker().post(new Runnable() {
                @Override
                public void run() {
                    // Al encender, HyperOS anima el reloj y se piden muchos cristales seguidos: los
                    // que ya tienen uno más nuevo detrás no se hacen (si no, se apilaban segundos).
                    if (gen != bakeGen) return;
                    try {
                        final int[] at = new int[2];
                        long t0 = android.os.SystemClock.uptimeMillis();
                        final Bitmap out = render(mask, bd, bs, sx, sy, density, g, at);
                        com.icehome.up.telon.Log.i("reloj de cristal: hecho en " + (android.os.SystemClock.uptimeMillis() - t0) + " ms");
                        mainHandler().post(new Runnable() {
                            @Override
                            public void run() {
                                // Si ya hay una más nueva en camino, esta sobra... salvo que aún no haya
                                // ningún cristal: al arrancar, HyperOS mueve el reloj sin parar y cada
                                // cristal terminado se tiraba esperando al siguiente, que también se
                                // tiraba. Mejor uno casi bueno ya que el perfecto dentro de segundos.
                                if (gen != bakeGen && baked != null && !isStale()) return;
                                // Molde vacío (el reloj no se veía): mejor el cristal que había que ninguno.
                                if (out == null && baked != null) {
                                    com.icehome.up.telon.Log.i("reloj de cristal: molde vacío, se queda el anterior");
                                    return;
                                }
                                baked = out;
                                outdated = false;
                                bakedMin = min;
                                bakedText = txt;
                                bakedX = at[0] + cx;                // del molde recortado a esta vista
                                bakedY = at[1] + cy;
                                anchor = anchorNow != null ? new java.lang.ref.WeakReference<>(anchorNow) : null;
                                pieces.clear();
                                for (View v : pv) pieces.add(new java.lang.ref.WeakReference<>(v));
                                pieceAt.clear();
                                pieceAt.addAll(pr);
                                lastPieces = Float.NaN;
                                anchorX = ax;
                                anchorY = ay;
                                followX = followY = 0;
                                // Llega con el reloj de serie a la vista (encendido con la hora cambiada):
                                // se funde en cristal como en la entrada, en vez de cambiarse de golpe.
                                if (hidden.isEmpty() && isShown() && active() && introAt == 0 && fadeAt == 0) {
                                    fadeAt = android.os.SystemClock.uptimeMillis();
                                    postInvalidateOnAnimation();
                                }
                                syncStock();
                                invalidate();
                                fluid.run();               // que vuele el cristal nuevo
                            }
                        });
                    } catch (Throwable t) {
                        com.icehome.up.telon.Log.e("reloj de cristal: imagen", t);
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------------ molde → cristal (CPU)

    /**
     * Del molde (el reloj de serie pintado en una imagen del tamaño de la pantalla) al cristal. Lo
     * usan SystemUI y la vista previa de la app. Recorta lo que tiene letras y hace el cristal.
     *
     * @param sx    px de pantalla de la esquina del molde
     * @param sy    ídem
     * @param outAt devuelve dónde va la imagen, en px del molde
     * @return la imagen del cristal, o null si el molde está vacío
     */
    public static Bitmap render(Bitmap mask, Bitmap bd, float bs, float sx, float sy, float density, float g,
                                int[] outAt) {
        int w = mask.getWidth(), h = mask.getHeight();
        int[] px = new int[w * h];
        mask.getPixels(px, 0, w, 0, 0, w, h);
        int left = w, right = -1, top = h, bot = -1;
        for (int y = 0; y < h; y++) {
            int o = y * w;
            for (int x = 0; x < w; x++) {
                if ((px[o + x] >>> 24) > 8) {
                    if (x < left) left = x;
                    if (x > right) right = x;
                    if (y < top) top = y;
                    bot = y;
                }
            }
        }
        if (right < 0) return null;
        int margin = Math.round(4f * density);
        int cx0 = Math.max(0, left - margin), cx1 = Math.min(w, right + 1 + margin);
        int cy0 = Math.max(0, top - margin), cy1 = Math.min(h, bot + 1 + margin);
        Bitmap crop = Bitmap.createBitmap(mask, cx0, cy0, cx1 - cx0, cy1 - cy0);
        outAt[0] = cx0;
        outAt[1] = cy0;
        return glassify(crop, bd, bs, sx + cx0, sy + cy0, density, g);
    }

    /**
     * Convierte las cifras en cristal como el reloj de iOS 26. Sacado midiendo capturas de iOS
     * ampliadas:
     * <ul>
     * <li><b>Qué es cifra y qué no:</b> cada trozo suelto del molde (cada cifra, cada punto, cada
     * letra de la fecha) se mide por lo grueso de su trazo. Los gruesos (las cifras, en cualquier
     * estilo: en una fila, en dos, en columna) pasan a cristal; los finos (fecha, día, iconos) se
     * quedan como en el reloj de serie, sólidos y legibles.</li>
     * <li><b>Mucha refracción:</b> en una franja de {@link #edge} dp desde el canto (como mucho
     * medio trazo) el fondo se toma desde lejos hacia fuera ({@link #refr} dp, lente circleMap de
     * Kyant0/AndroidLiquidGlass, Apache-2.0). Por eso los colores de alrededor "gotean" dentro de
     * las cifras, como el azul en la cola del 9 de iOS.</li>
     * <li><b>Color del reloj:</b> el color que tenga el reloj de serie (el que eligió el usuario
     * en el editor de HyperOS) se mezcla encima con {@link #opacity}. Con el blanco de siempre es
     * un velo suave.</li>
     * <li><b>Línea de luz de 1 px con el color del fondo:</b> fuerte en los cantos que miran
     * arriba y a la derecha; en los que miran a la izquierda, una línea oscura finita. Su fuerza es
     * {@code g} («Luz del canto»).</li>
     * </ul>
     * {@code ox, oy}: esquina de la imagen en px de pantalla; {@code bd}: fondo con {@code bs} px
     * por px de pantalla.
     */
    static Bitmap glassify(Bitmap img, Bitmap bd, float bs, float ox, float oy, float density, float g) {
        int w = img.getWidth(), h = img.getHeight(), n = w * h;
        int[] px = new int[n];
        img.getPixels(px, 0, w, 0, 0, w, h);
        // Cobertura (0..1). El molde puede venir semitransparente: se lleva a opaco.
        float[] a = new float[n];
        for (int i = 0; i < n; i++) a[i] = Math.min(1f, (px[i] >>> 24) / 255f / 0.7f);
        // Distancia al borde dentro de la letra (chaflán en dos pasadas, en px).
        float[] d = new float[n];
        for (int i = 0; i < n; i++) d[i] = a[i] > 0.5f ? 1e6f : 0f;
        // Fuera de la imagen cuenta como fondo (reloj cortado en el borde): el borde vale 1.
        for (int x = 0; x < w; x++) {
            if (d[x] > 0f) d[x] = 1f;
            if (d[(h - 1) * w + x] > 0f) d[(h - 1) * w + x] = 1f;
        }
        for (int y = 0; y < h; y++) {
            if (d[y * w] > 0f) d[y * w] = 1f;
            if (d[y * w + w - 1] > 0f) d[y * w + w - 1] = 1f;
        }
        for (int y = 1; y < h; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                if (d[i] == 0f) continue;
                float m = Math.min(d[i], Math.min(d[i - 1], d[i - w]) + 1f);
                d[i] = Math.min(m, Math.min(d[i - w - 1], d[i - w + 1]) + 1.414f);
            }
        }
        for (int y = h - 2; y >= 0; y--) {
            for (int x = w - 2; x >= 1; x--) {
                int i = y * w + x;
                if (d[i] == 0f) continue;
                float m = Math.min(d[i], Math.min(d[i + 1], d[i + w]) + 1f);
                d[i] = Math.min(m, Math.min(d[i + w + 1], d[i + w - 1]) + 1.414f);
            }
        }
        // Trozos sueltos (8 vecinos) y lo grueso de cada uno: su distancia máxima al borde.
        int[] lab = new int[n];
        float[] thick = new float[16];
        boolean[] solid = new boolean[16];
        int comps = 0;
        float maxD = 1f;
        int[] stack = new int[n];
        for (int s = 0; s < n; s++) {
            if (a[s] <= 0.5f || lab[s] != 0) continue;
            if (++comps >= thick.length) {
                thick = java.util.Arrays.copyOf(thick, thick.length * 2);
                solid = java.util.Arrays.copyOf(solid, solid.length * 2);
            }
            float t = 0f;
            int maxA = 0;
            // Cola (no pila): al acabar, stack[0..end) son justo los píxeles de este trozo.
            int head = 0, end = 0;
            stack[end++] = s;
            lab[s] = comps;
            while (head < end) {
                int i = stack[head++];
                if (d[i] > t) t = d[i];
                maxA = Math.max(maxA, px[i] >>> 24);
                int x = i % w, y = i / w;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) continue;
                        int j = yy * w + xx;
                        if (lab[j] == 0 && a[j] > 0.5f) {
                            lab[j] = comps;
                            stack[end++] = j;
                        }
                    }
                }
            }
            thick[comps] = t;
            // Un fondo de serie (caja o cápsula semitransparente detrás de la fecha, con el texto
            // encima) es casi todo más translúcido que su parte más opaca: no es cifra, se queda
            // como está y no cuenta para el más grueso. Una caja vacía muy translúcida (máximo bajo)
            // tampoco. Una cifra algo transparente pero pareja sí cuenta.
            int opaque = 0, cut = maxA * 9 / 10;
            for (int k = 0; k < end; k++) if ((px[stack[k]] >>> 24) >= cut) opaque++;
            solid[comps] = maxA >= 190 && opaque * 2 >= end;
            if (solid[comps] && t > maxD) maxD = t;
        }
        // Cifra = trozo opaco con al menos el 45 % del trazo más grueso (la fecha es mucho más fina).
        boolean[] glassComp = new boolean[comps + 1];
        for (int c = 1; c <= comps; c++) glassComp[c] = solid[c] && thick[c] >= maxD * 0.45f;
        // El borde suavizado (cobertura ≤ 0,5) toma el trozo de al lado (4 pasadas = 4 px). Con 2,
        // en cifras grandes quedaban píxeles sueltos sin trozo: salían como puntitos del color de serie.
        for (int pass = 0; pass < 4; pass++) {
            int[] nl = lab.clone();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = y * w + x;
                    if (lab[i] != 0 || a[i] <= 0f) continue;
                    if (x > 0 && lab[i - 1] != 0) nl[i] = lab[i - 1];
                    else if (x < w - 1 && lab[i + 1] != 0) nl[i] = lab[i + 1];
                    else if (y > 0 && lab[i - w] != 0) nl[i] = lab[i - w];
                    else if (y < h - 1 && lab[i + w] != 0) nl[i] = lab[i + w];
                }
            }
            lab = nl;
        }
        // Distancia suavizada: normal y canto sin escalones.
        float[] ds = d.clone(), tmp = new float[n];
        for (int pass = 0; pass < 2; pass++) {
            boxF(ds, tmp, w, h, 1, true);
            boxF(tmp, ds, w, h, 1, false);
        }
        // Para la dirección del canto, otra más suave (≈ gaussiana de ~1 dp): la distancia de
        // chaflán va a saltos de píxel y la refracción salía en escalones en las curvas.
        float[] dn = ds.clone();
        int nr = Math.max(1, Math.round(density));
        for (int pass = 0; pass < 2; pass++) {
            boxF(dn, tmp, w, h, nr, true);
            boxF(tmp, dn, w, h, nr, false);
        }

        int bw = bd.getWidth(), bh = bd.getHeight();
        int[] bp = new int[bw * bh];
        bd.getPixels(bp, 0, bw, 0, 0, bw, bh);

        // Franja que refracta: como mucho medio trazo (el centro del trazo queda sin desviar).
        float bevel = Math.max(0.5f, Math.min(edge * density, maxD));
        float refrAmt = refr * density;                    // hasta dónde va a buscar el fondo
        float op = Math.max(0f, Math.min(1f, opacity));
        float lineW = Math.max(1f, 0.8f * density);        // grosor de la línea de luz
        final float lx = 0.45f, ly = -0.89f;               // luz: arriba y algo a la derecha
        float[] col = new float[3], far = new float[3];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                float al = a[i];
                if (al <= 0.003f || !glassComp[lab[i]]) continue;   // fecha y demás: tal cual
                // Normal hacia fuera = contra el gradiente de la distancia.
                float gx = dn[x < w - 1 ? i + 1 : i] - dn[x > 0 ? i - 1 : i];
                float gy = dn[y < h - 1 ? i + w : i] - dn[y > 0 ? i - w : i];
                float gl = (float) Math.sqrt(gx * gx + gy * gy);
                float nx = gl > 1e-4f ? -gx / gl : 0f, ny = gl > 1e-4f ? -gy / gl : 0f;
                float dist = Math.max(0f, d[i] > 0f ? Math.max(ds[i], 0.5f) - 0.5f : al - 0.5f);
                sample(bp, bw, bh, (ox + x) * bs, (oy + y) * bs, col);
                // Refracción: el fondo se toma desde lejos hacia fuera, más cuanto más cerca del canto.
                if (dist < bevel) {
                    float xx = 1f - dist / bevel;
                    float lens = (1f - (float) Math.sqrt(Math.max(0f, 1f - xx * xx))) * refrAmt + xx * refrAmt * 0.25f;
                    sample(bp, bw, bh, (ox + x + nx * lens) * bs, (oy + y + ny * lens) * bs, far);
                    float t = Math.min(1f, xx * 1.4f);
                    for (int k = 0; k < 3; k++) col[k] += (far[k] - col[k]) * t;
                }
                // El color del reloj de serie encima, con la opacidad elegida.
                int sc = px[i];
                col[0] += (((sc >> 16) & 255) / 255f - col[0]) * op;
                col[1] += (((sc >> 8) & 255) / 255f - col[1]) * op;
                col[2] += ((sc & 255) / 255f - col[2]) * op;
                // Línea de luz con el color del fondo: fuerte arriba/derecha; oscura a la izquierda.
                float cov = Math.max(0f, Math.min(1f, lineW - dist + 0.5f));
                float facing = nx * lx + ny * ly;
                float spec = cov * (0.80f * (float) Math.pow(Math.max(facing, 0f), 0.8f) + 0.18f) * g;
                float dark = cov * Math.max(-nx, 0f) * Math.max(0f, 1f - Math.max(facing, 0f) * 2f) * 0.30f * g;
                for (int k = 0; k < 3; k++) {
                    float v = col[k] * (1f - dark);
                    float lit = Math.min(1f, col[k] * 1.25f + 0.35f);   // claro, pero del mismo color
                    col[k] = v + (lit - v) * Math.min(1f, spec);
                }
                // setPixels quiere color SIN premultiplicar.
                px[i] = (clamp255(al * 255f) << 24) | (clamp255(col[0] * 255f) << 16)
                        | (clamp255(col[1] * 255f) << 8) | clamp255(col[2] * 255f);
            }
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    private static int clamp255(float v) {
        return v <= 0f ? 0 : v >= 255f ? 255 : Math.round(v);
    }

    /** Lectura bilineal del fondo (px del fondo), recortada al borde. */
    private static void sample(int[] bp, int bw, int bh, float fx, float fy, float[] out) {
        fx = Math.max(0f, Math.min(bw - 1.001f, fx - 0.5f));
        fy = Math.max(0f, Math.min(bh - 1.001f, fy - 0.5f));
        int x = (int) fx, y = (int) fy;
        float tx = fx - x, ty = fy - y;
        int c00 = bp[y * bw + x], c10 = bp[y * bw + x + 1], c01 = bp[(y + 1) * bw + x], c11 = bp[(y + 1) * bw + x + 1];
        for (int k = 0; k < 3; k++) {
            int sft = 16 - 8 * k;
            float v0 = ((c00 >> sft) & 255) * (1 - tx) + ((c10 >> sft) & 255) * tx;
            float v1 = ((c01 >> sft) & 255) * (1 - tx) + ((c11 >> sft) & 255) * tx;
            out[k] = (v0 * (1 - ty) + v1 * ty) / 255f;
        }
    }

    /** Caja de radio r en una dirección. Fuera de la imagen vale 0: la letra no "crece" en el borde. */
    private static void boxF(float[] in, float[] out, int w, int h, int r, boolean horizontal) {
        int len = horizontal ? w : h, lines = horizontal ? h : w;
        float div = 2 * r + 1;
        for (int l = 0; l < lines; l++) {
            int base = horizontal ? l * w : l, step = horizontal ? 1 : w;
            float acc = 0;
            for (int i = 0; i <= r && i < len; i++) acc += in[base + i * step];
            for (int i = 0; i < len; i++) {
                out[base + i * step] = acc / div;
                int add = i + r + 1, sub = i - r;
                if (add < len) acc += in[base + add * step];
                if (sub >= 0) acc -= in[base + sub * step];
            }
        }
    }

    private LockClock() {
    }
}
