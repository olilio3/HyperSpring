package com.icehome.up.cc;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.LinearInterpolator;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Los puntos del código del teclado PIN, como en iOS (ajuste {@code telon_pin_dots}):
 * <ul>
 *   <li>al escribir una cifra, la fila de puntos da un pequeño «pop» (crece un 4 % y vuelve con
 *       un muelle). HyperOS dibuja los puntos él mismo, así que no se puede animar cada punto
 *       por separado: se anima la fila entera, muy poco;</li>
 *   <li>al fallar el código, la fila se sacude de lado a lado con una oscilación que se apaga
 *       (unas 3 idas y vueltas en medio segundo) y suena la vibración de «rechazo» del sistema.</li>
 * </ul>
 *
 * <p>El fallo se detecta en {@code LockPatternUtils.reportFailedPasswordAttempt}: es la clase de
 * Android que avisa al sistema de cada intento fallido, la usa el bouncer de SystemUI (también el
 * de HyperOS) y existe igual en todas las versiones. La escritura, en {@code append} de la vista de
 * los puntos ({@code PasswordTextView} o la de HyperOS con un nombre parecido).
 *
 * <p>Solo mueve la translación X y la escala de la vista de los puntos, y al terminar las devuelve
 * a lo que tenían. Nunca lanza.
 */
public final class PinDots {

    /** Interruptor del ajuste {@code telon_pin_dots}. Lo asigna telon.Tune.reload. */
    public static volatile boolean enabled = true;

    private static WeakReference<View> dotsRef;                         // la vista de los puntos (débil)
    private static final Set<Class<?>> HOOKED = Collections.synchronizedSet(new HashSet<Class<?>>());
    private static Handler main;
    private static long lastFail;

    private static Handler main() {
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }

    private static boolean on() {
        return enabled && PinGlass.enabled;
    }

    /** Engancha el aviso de intento fallido y, si existe con ese nombre, la vista de los puntos de AOSP. */
    public static void install(ClassLoader cl) {
        try {
            Class<?> lpu = XposedHelpers.findClassIfExists("com.android.internal.widget.LockPatternUtils", cl);
            int n = 0;
            if (lpu != null) {
                for (Method m : XposedHelpers.declaredMethods(lpu)) {
                    if (!m.getName().equals("reportFailedPasswordAttempt") || m.getParameterCount() != 1) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected boolean skip(Object self) {
                            return !on();
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            failed();
                        }
                    });
                    n++;
                }
            }
            com.icehome.up.telon.Log.i(n > 0 ? "puntos del PIN: aviso de código incorrecto enganchado"
                    : "puntos del PIN: sin reportFailedPasswordAttempt, no habrá sacudida");
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("puntos del PIN (código incorrecto)", t);
        }
        try {
            Class<?> ptv = XposedHelpers.findClassIfExists("com.android.keyguard.PasswordTextView", cl);
            if (ptv != null) hookDots(ptv);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("puntos del PIN (escritura)", t);
        }
    }

    /**
     * PinGlass ha encontrado la vista de los puntos: se guarda y, si su clase (o la de sus padres)
     * aún no está enganchada, se engancha su {@code append}. Hilo principal.
     */
    static void seen(View dots) {
        if (dots == null) return;
        try {
            View cur = dotsRef == null ? null : dotsRef.get();
            if (cur != dots) dotsRef = new WeakReference<>(dots);
            hookDots(dots.getClass());
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("puntos del PIN (enganche)", t);
        }
    }

    /** Busca {@code append(char)} de la clase hacia arriba (hasta View) y lo engancha una sola vez. */
    private static void hookDots(Class<?> cls) {
        if (!HOOKED.add(cls)) return;
        for (Class<?> c = cls; c != null && c != View.class && c != Object.class; c = c.getSuperclass()) {
            for (Method m : XposedHelpers.declaredMethods(c)) {
                if (!m.getName().equals("append") || m.getParameterCount() != 1) continue;
                if (m.getParameterTypes()[0] != char.class) continue;
                if (c != cls && !HOOKED.add(c)) return;                // ya lo enganchó otra subclase
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected boolean skip(Object self) {
                        return !on() || !(self instanceof View);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        typed((View) p.thisObject);
                    }
                });
                com.icehome.up.telon.Log.i("puntos del PIN: escritura enganchada en " + c.getName() + ".append");
                return;
            }
        }
        com.icehome.up.telon.Log.i("puntos del PIN: " + cls.getName() + " no tiene append(char), sin «pop»");
    }

    // ------------------------------------------------------------------ «pop» al escribir

    private static final ValueAnimator POP = ValueAnimator.ofFloat(0f, 1f);
    private static boolean popInit;
    private static WeakReference<View> popView;
    private static final long POP_MS = 300;
    private static final float POP_GROW = 0.04f;                        // crece un 4 %: se nota sin molestar

    private static void typed(View v) {
        try {
            if (Looper.myLooper() != Looper.getMainLooper()) return;
            dotsRef = new WeakReference<>(v);
            if (SHAKE.isRunning()) return;                              // no mezclar con la sacudida
            if (!popInit) {
                popInit = true;
                POP.setDuration(POP_MS);
                POP.setInterpolator(new LinearInterpolator());
                POP.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator va) {
                        View pv = popView == null ? null : popView.get();
                        if (pv == null) return;
                        float t = va.getAnimatedFraction();
                        // Sube rápido (20 % del tiempo) y baja con un muelle que se pasa un poco.
                        float k;
                        if (t < 0.2f) {
                            float u = t / 0.2f;
                            k = u * (2f - u);                           // frena al llegar arriba
                        } else {
                            float u = (t - 0.2f) / 0.8f;
                            k = (float) (Math.exp(-5.0 * u) * Math.cos(7.0 * u));
                        }
                        float s = 1f + POP_GROW * k;
                        pv.setScaleX(s);
                        pv.setScaleY(s);
                    }
                });
                POP.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator a) {
                        View pv = popView == null ? null : popView.get();
                        if (pv == null) return;
                        pv.setScaleX(1f);
                        pv.setScaleY(1f);
                    }
                });
            }
            if (POP.isRunning()) POP.cancel();
            popView = new WeakReference<>(v);
            v.setPivotX(v.getWidth() / 2f);
            v.setPivotY(v.getHeight() / 2f);
            POP.start();
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("puntos del PIN (pop)", t);
        }
    }

    // ------------------------------------------------------------------ sacudida al fallar

    private static final ValueAnimator SHAKE = ValueAnimator.ofFloat(0f, 1f);
    private static boolean shakeInit;
    private static WeakReference<View> shakeView;
    private static float shakeBase, shakeOurs, shakeAmp;
    private static final long SHAKE_MS = 560;

    /** Intento fallido (puede llegar desde cualquier hilo). */
    private static void failed() {
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                SHAKE_NOW.run();
            } else {
                main().post(SHAKE_NOW);
            }
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("puntos del PIN (código incorrecto)", t);
        }
    }

    private static final Runnable SHAKE_NOW = new Runnable() {
        @Override
        public void run() {
            try {
                long now = SystemClock.uptimeMillis();
                if (now - lastFail < 300) return;                       // dos avisos del mismo intento
                lastFail = now;
                View v = dotsRef == null ? null : dotsRef.get();
                if (v == null || !v.isAttachedToWindow()) {
                    // Aún no se había escrito nada enganchado: se busca desde una tecla.
                    View k = PinGlass.anyKey();
                    View root = k == null ? null : k.getRootView();
                    v = root == null ? null : PinGlass.findDots(root, null);
                    if (v != null) dotsRef = new WeakReference<>(v);
                }
                if (v == null || !v.isAttachedToWindow() || !v.isShown()) {
                    com.icehome.up.telon.Log.i("puntos del PIN: código incorrecto, pero no veo los puntos");
                    return;
                }
                shake(v);
            } catch (Throwable t) {
                com.icehome.up.telon.Log.e("puntos del PIN (sacudida)", t);
            }
        }
    };

    private static void shake(View v) {
        if (!shakeInit) {
            shakeInit = true;
            SHAKE.setDuration(SHAKE_MS);
            SHAKE.setInterpolator(new LinearInterpolator());
            SHAKE.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    View sv = shakeView == null ? null : shakeView.get();
                    if (sv == null) return;
                    float t = va.getCurrentPlayTime() / 1000f;
                    // Oscilación que se apaga: x = A·e^(-5t)·sin(2π·5,5·t). Unas 3 idas y vueltas,
                    // la primera la más ancha, como la de iOS.
                    float x = (float) (shakeAmp * Math.exp(-5.0 * t) * Math.sin(2.0 * Math.PI * 5.5 * t));
                    shakeOurs = shakeBase + x;
                    sv.setTranslationX(shakeOurs);
                }
            });
            SHAKE.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator a) {
                    View sv = shakeView == null ? null : shakeView.get();
                    shakeView = null;
                    // Solo se deshace lo nuestro: si HyperOS movió la vista entre medias, se respeta.
                    if (sv != null && Math.abs(sv.getTranslationX() - shakeOurs) < 0.5f) sv.setTranslationX(shakeBase);
                }
            });
        }
        if (SHAKE.isRunning()) SHAKE.end();                             // vuelve a su base antes de empezar otra
        if (POP.isRunning()) POP.end();
        shakeView = new WeakReference<>(v);
        shakeBase = v.getTranslationX();
        shakeOurs = shakeBase;
        shakeAmp = 16f * v.getResources().getDisplayMetrics().density;
        SHAKE.start();
        // Vibración de «rechazo» del sistema (respeta el ajuste de vibrar al tocar).
        if (Build.VERSION.SDK_INT >= 30) v.performHapticFeedback(HapticFeedbackConstants.REJECT);
        com.icehome.up.telon.Log.i("puntos del PIN: código incorrecto, sacudida");
    }

    private PinDots() {
    }
}
