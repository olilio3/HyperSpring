package com.icehome.up;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.util.DisplayMetrics;

import com.icehome.up.cc.GlassShader;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fondo de pantalla ya desenfocado para el estilo iOS 26 del genio.
 *
 * Por qué existe: el desenfoque del compositor de Android (setBackgroundBlurRadius) no funciona en
 * muchos móviles (p. ej. sin {@code supports_background_blur}). En vez de pedirlo, la capa
 * OpenGL del genio, que ya cubre la pantalla por encima del escritorio, pinta este fondo
 * desenfocado con una transparencia que sube con la animación ({@link GlRenderer#beginFrame}).
 *
 * Desenfocar un fondo entero tarda decenas de ms, así que se hace antes de que haga falta (al
 * poner el dedo en un icono) y en un hilo propio de fondo; en el dibujo solo se lee el resultado.
 * Con un fondo animado no hay bitmap que leer: no hay desenfoque (el genio se ve como siempre).
 */
final class GenieBlur {
    /** El fondo desenfocado, o null si no hay (fondo animado, ajuste a 0, aún sin preparar). */
    private static volatile Bitmap blurred;
    /** Con qué se hizo: id del fondo y valor del ajuste. Si no cambian, no se rehace. */
    private static volatile int doneId = Integer.MIN_VALUE;
    private static volatile float doneBlur = -1f;
    /** Última vez que se preguntó qué fondo hay (uptime) y cada cuánto se vuelve a preguntar. */
    private static volatile long checkedMs;
    private static final long CHECK_MS = 3000;
    /** Evita encolar más de un trabajo a la vez (prepare se llama a menudo). */
    private static final AtomicBoolean pending = new AtomicBoolean();
    private static Handler handler;

    /** Hilo de dibujo: el fondo desenfocado listo, o null. */
    static Bitmap bitmap() {
        return blurred;
    }

    /**
     * Pide que el fondo desenfocado esté listo. Barato y seguro desde cualquier hilo (también el
     * principal): solo mira unos campos y, si hace falta, encola el trabajo en el hilo de fondo.
     */
    static void prepare() {
        try {
            if (!Genie.enabled || Genie.style != Genie.STYLE_IOS26 || Genie.ios26Blur <= 0f) {
                // Sin uso: se suelta el bitmap (el dibujo lo ve null y libera su textura).
                if (blurred != null) {
                    blurred = null;
                    doneId = Integer.MIN_VALUE;
                    doneBlur = -1f;
                }
                return;
            }
            long now = SystemClock.uptimeMillis();
            // Preguntar qué fondo hay es una llamada al sistema: basta cada pocos segundos, salvo que
            // el usuario haya movido el deslizador (entonces hay que rehacerlo ya).
            if (blurred != null && doneBlur == Genie.ios26Blur && now - checkedMs < CHECK_MS) return;
            if (!pending.compareAndSet(false, true)) return;
            checkedMs = now;
            final Context ctx = TapCatcher.context;
            if (ctx == null) {
                pending.set(false);
                return;
            }
            final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            handler().post(new Runnable() {
                @Override
                public void run() {
                    try {
                        work(app);
                    } catch (Throwable t) {
                        Log.e("genio: fondo desenfocado", t);
                    } finally {
                        pending.set(false);
                    }
                }
            });
        } catch (Throwable t) {
            pending.set(false);
            Log.e("genio: fondo desenfocado", t);
        }
    }

    private static synchronized Handler handler() {
        if (handler == null) handler = Threads.start("HyperSpring-geniewall", Process.THREAD_PRIORITY_BACKGROUND);
        return handler;
    }

    /** Hilo de fondo: lee el fondo y lo desenfoca, si ha cambiado el fondo o el ajuste. */
    private static void work(Context app) {
        float setting = Genie.ios26Blur;
        WallpaperManager wm = WallpaperManager.getInstance(app);
        int id = wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM);
        if (blurred != null && id == doneId && setting == doneBlur) return;
        Bitmap next = null;
        if (wm.getWallpaperInfo() == null) {                // fondo animado: sin desenfoque
            Drawable d = wm.getDrawable();                  // una sola vez (es una llamada al sistema)
            Bitmap b = d instanceof BitmapDrawable ? ((BitmapDrawable) d).getBitmap() : null;
            if (b != null) {
                DisplayMetrics dm = app.getResources().getDisplayMetrics();
                int sw = Math.max(dm.widthPixels, 1), sh = Math.max(dm.heightPixels, 1);
                float screenPerSrc = Math.max((float) sw / b.getWidth(), (float) sh / b.getHeight());
                // 24 dp a ajuste 1: un desenfoque fuerte, como el del iPhone; 6 dp por muestra basta
                // porque ya va tan borroso que no se ven los escalones.
                next = GlassShader.shrinkBlur(b, screenPerSrc, 6f * dm.density, 24f * dm.density * setting);
            }
        }
        // El Bitmap viejo no se recicla aquí: el hilo de dibujo puede estar subiéndolo a la GPU. Lo
        // recicla GlRenderer al cambiar de textura.
        blurred = next;
        doneId = id;
        doneBlur = setting;
    }

    private GenieBlur() {
    }
}
