package com.icehome.up.cc;

import android.animation.ValueAnimator;
import android.graphics.Matrix;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * Entrada de las teclas del PIN: salen desde el centro del teclado hacia su sitio, como una onda
 * (primero las del centro, luego las de fuera), creciendo y con un rebote al llegar.
 *
 * <h3>Por qué con la matriz de animación</h3>
 * Cada tecla ya tiene dueños para su translación y su escala: HyperOS (sus propias animaciones),
 * la rejilla de iOS (translación) y la goma al pulsar. Las versiones anteriores movían esas mismas
 * propiedades y se pisaban con ellos: «las teclas crecen y vuelven de golpe». Aquí se usa
 * {@link View#setAnimationMatrix}, una transformación extra que Android aplica al dibujar encima de
 * todas las demás y que nadie más usa. No cambia el layout ni la translación: al terminar se quita
 * y la tecla queda exactamente donde la dejaron los demás.
 *
 * <h3>El movimiento</h3>
 * Cada tecla sigue un muelle amortiguado (fórmula cerrada) de 0 a 1: escala de {@link #FROM} a 1 y
 * desplazamiento desde el centro del teclado hasta su sitio. Con amortiguación 0,5 se pasa ~16 % y
 * vuelve: el rebote. Salen en onda desde el centro y, además, la columna de la derecha unos 60 ms
 * antes que la de la izquierda. Las posiciones se miden en cada fotograma (la rejilla puede
 * colocarse después de empezar). Solo hilo principal; nunca lanza.
 */
final class PinIntro {

    /** Segundos de respuesta del muelle y su amortiguación (< 1: rebota; 0,5 se pasa ~16 %). */
    private static final float RESPONSE = 0.5f, ZETA = 0.5f;
    /** Escala de partida. */
    private static final float FROM = 0.3f;
    /** Retraso máximo de las teclas de fuera respecto a la del centro (s). */
    private static final float SPREAD = 0.06f;
    /** Barrido de derecha a izquierda: la columna de la izquierda sale este tiempo después (s). */
    private static final float SWEEP = 0.06f;

    private static final ValueAnimator ANIM = ValueAnimator.ofFloat(0f, 1f);
    private static boolean init;
    private static WeakReference<View>[] keys;                          // débiles: la animación no retiene las teclas
    private static float[] delay;
    private static final Matrix M = new Matrix();                       // Android copia sus valores: se reutiliza
    private static final int[] LOC = new int[2];
    private static float[] cx = new float[0], cy = new float[0];
    private static boolean fightNoted;

    private PinIntro() {
    }

    static boolean running() {
        return ANIM.isRunning();
    }

    /** Deja la tecla invisible ya (antes del siguiente dibujo), a la espera de {@link #play}. */
    static void prehide(View k) {
        try {
            k.setAnimationMatrix(null);
            k.setAlpha(0f);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN (entrada, ocultar)", t);
        }
    }

    /** Lanza la entrada de estas teclas. False si no hay nada que animar. */
    @SuppressWarnings("unchecked")
    static boolean play(List<View> list) {
        try {
            finish();
            int n = list.size();
            if (n == 0) return false;
            keys = new WeakReference[n];
            delay = new float[n];
            if (cx.length < n) {
                cx = new float[n];
                cy = new float[n];
            }
            for (int i = 0; i < n; i++) {
                View k = list.get(i);
                keys[i] = new WeakReference<>(k);
                // Lo que HyperOS hubiera dejado a medias: la tecla entera y en su escala normal.
                k.animate().cancel();
                if (k.getScaleX() != 1f || k.getScaleY() != 1f) {
                    k.setScaleX(1f);
                    k.setScaleY(1f);
                }
            }
            // Retraso: por distancia al centro (la onda) y de derecha a izquierda (el barrido).
            float mx = 0f, my = 0f, maxD = 1f, minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
            measure();
            for (int i = 0; i < n; i++) {
                mx += cx[i];
                my += cy[i];
            }
            mx /= n;
            my /= n;
            for (int i = 0; i < n; i++) {
                maxD = Math.max(maxD, (float) Math.hypot(cx[i] - mx, cy[i] - my));
                minX = Math.min(minX, cx[i]);
                maxX = Math.max(maxX, cx[i]);
            }
            float spanX = Math.max(1f, maxX - minX);
            for (int i = 0; i < n; i++) {
                delay[i] = SPREAD * (float) Math.hypot(cx[i] - mx, cy[i] - my) / maxD
                        + SWEEP * (maxX - cx[i]) / spanX;
            }
            if (!init) {
                init = true;
                ANIM.setDuration(1600);                                 // de sobra: termina al asentarse
                ANIM.setInterpolator(new LinearInterpolator());
                ANIM.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator va) {
                        frame(va.getCurrentPlayTime() / 1000f);
                    }
                });
            }
            frame(0f);                                                  // primer estado ya, sin un fotograma con las teclas enteras
            ANIM.start();
            return true;
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN (entrada)", t);
            finish();
            return false;
        }
    }

    /** Termina al instante: cada tecla sin matriz, opaca y en su sitio. */
    static void finish() {
        try {
            if (ANIM.isRunning()) ANIM.cancel();
            WeakReference<View>[] ks = keys;
            keys = null;
            if (ks == null) return;
            for (WeakReference<View> r : ks) {
                View k = r.get();
                if (k == null) continue;
                k.setAnimationMatrix(null);
                k.setAlpha(1f);
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN (entrada, fin)", t);
        }
    }

    /** Centro visible de cada tecla en la pantalla (con translaciones y escalas de los padres). */
    private static void measure() {
        WeakReference<View>[] ks = keys;
        for (int i = 0; i < ks.length; i++) {
            View k = ks[i].get();
            if (k == null) continue;
            k.getLocationOnScreen(LOC);                                 // no incluye la matriz de animación
            float s = chainScale(k);
            cx[i] = LOC[0] + k.getWidth() * s / 2f;
            cy[i] = LOC[1] + k.getHeight() * s / 2f;
        }
    }

    /** Escala acumulada de la tecla y sus padres (px de pantalla por px de la tecla). */
    private static float chainScale(View v) {
        float s = 1f;
        for (View c = v; c != null; c = c.getParent() instanceof View ? (View) c.getParent() : null) {
            s *= c.getScaleX();
        }
        return Math.abs(s) < 0.01f ? 1f : s;
    }

    /** Muelle de 0 a 1: p(t) = 1 - e^(-ζωt)·(cos(ωd·t) + ζω/ωd·sin(ωd·t)), arranca parado. */
    private static float spring(float t) {
        if (t <= 0f) return 0f;
        double w = 2.0 * Math.PI / RESPONSE;
        double wd = w * Math.sqrt(1.0 - ZETA * ZETA);
        double e = Math.exp(-ZETA * w * t);
        return (float) (1.0 - e * (Math.cos(wd * t) + ZETA * w / wd * Math.sin(wd * t)));
    }

    private static void frame(float time) {
        try {
            WeakReference<View>[] ks = keys;
            float[] dl = delay;
            if (ks == null || dl == null) return;
            int n = ks.length;
            measure();
            float mx = 0f, my = 0f;
            int m = 0;
            for (int i = 0; i < n; i++) {
                if (ks[i].get() == null) continue;
                mx += cx[i];
                my += cy[i];
                m++;
            }
            if (m == 0) {
                finish();
                return;
            }
            mx /= m;
            my /= m;
            boolean settled = true;
            for (int i = 0; i < n; i++) {
                View k = ks[i].get();
                if (k == null) continue;
                float lt = time - dl[i];
                float p = spring(lt);
                if (lt < 1.2f && (lt < 0.3f || Math.abs(1f - p) > 0.002f)) settled = false;
                float sc = FROM + (1f - FROM) * p;
                float s = chainScale(k);
                // Del centro del teclado a su sitio, en px de la tecla (la matriz va en sus coordenadas).
                float ox = (mx - cx[i]) / s * (1f - p), oy = (my - cy[i]) / s * (1f - p);
                M.setScale(sc, sc, k.getWidth() / 2f, k.getHeight() / 2f);
                M.postTranslate(ox, oy);
                k.setAnimationMatrix(M);
                k.setAlpha(Math.max(0f, Math.min(1f, p * 2.5f)));
                // Si HyperOS sigue animando la escala de la tecla, la nuestra se suma a la suya: se
                // le gana en cada fotograma (y se anota una vez, para saberlo).
                if (k.getScaleX() != 1f || k.getScaleY() != 1f) {
                    k.setScaleX(1f);
                    k.setScaleY(1f);
                    if (!fightNoted) {
                        fightNoted = true;
                        com.icehome.up.telon.Log.i("teclado PIN: HyperOS también animaba la escala de las teclas (corregido)");
                    }
                }
            }
            if (settled) finish();
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("teclado PIN (entrada, fotograma)", t);
            finish();
        }
    }

    /** Para el registro: qué hay dentro de una tecla (una vez), por si HyperOS anima sus hijas. */
    static String describe(View k) {
        StringBuilder b = new StringBuilder(k.getClass().getSimpleName());
        if (k instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) k;
            b.append('[');
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (i > 0) b.append(", ");
                b.append(c.getClass().getSimpleName()).append(" s=").append(c.getScaleX()).append(" a=").append(c.getAlpha());
            }
            b.append(']');
        }
        return b.toString();
    }
}
