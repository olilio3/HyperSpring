package com.icehome.up;

import android.view.View;

import java.lang.reflect.Method;

/**
 * El desenfoque de vista de Xiaomi (el de las «texturas avanzadas»: carpetas, centro de control,
 * buscador del cajón). Una vista con él enseña, en su contorno, lo que hay detrás desenfocado: lo
 * de su misma ventana y, con «PassWindow», también las ventanas de debajo (el fondo de pantalla).
 * Así se mantiene el lenguaje de diseño de HyperOS en vez de un desenfoque propio.
 *
 * <p>Los métodos no están en el SDK: se buscan en View una vez. Si no existen (otra ROM),
 * {@link #ok()} da false y quien lo use hace otra cosa. Hilo principal; nunca lanza.
 */
public final class MiBlur {

    private static Method mode, radius, pass, view;
    private static int state;                                           // 0 sin mirar, 1 hay, -1 no hay

    /** True en SystemUI: allí el registro que ve el usuario es el de telon.Log. */
    public static volatile boolean systemUi;

    private MiBlur() {
    }

    private static void log(String m) {
        if (systemUi) com.icehome.up.telon.Log.i(m);
        else Log.i(m);
    }

    /** ¿Tiene esta ROM el desenfoque de Xiaomi? */
    public static boolean ok() {
        if (state == 0) {
            try {
                mode = View.class.getMethod("setMiBackgroundBlurMode", int.class);
                pass = View.class.getMethod("setPassWindowBlurEnabled", boolean.class);
                view = View.class.getMethod("setMiViewBlurMode", int.class);
                radius = View.class.getMethod("setMiBackgroundBlurRadius", int.class);
                state = 1;
            } catch (Throwable t) {
                state = -1;
            }
            // Para el registro (una vez): qué más ofrece esta ROM, por si hay desenfoque en degradado.
            try {
                StringBuilder b = new StringBuilder();
                for (Method m : View.class.getMethods()) {
                    String n = m.getName();
                    if (n.startsWith("setMi") || n.contains("Blend") || (n.contains("Blur") && n.startsWith("set"))) {
                        if (b.length() > 0) b.append(", ");
                        b.append(n).append('/').append(m.getParameterCount());
                    }
                }
                log("desenfoque de Xiaomi " + (state == 1 ? "disponible" : "no disponible") + ": " + b);
            } catch (Throwable ignored) {
            }
        }
        return state == 1;
    }

    /**
     * Pone el desenfoque de la vista a {@code r} (0 = sin desenfoque). Solo llama a Xiaomi si
     * cambia: pasa el último radio puesto y devuelve el nuevo (o el viejo si no se pudo).
     */
    public static int set(View v, int r, int last) {
        if (r == last || !ok()) return last;
        try {
            if (r > 0 && last <= 0) {
                mode.invoke(v, 1);
                pass.invoke(v, true);                                   // también el fondo de pantalla
                view.invoke(v, 1);
            }
            radius.invoke(v, Math.max(0, r));
            if (r <= 0) {
                mode.invoke(v, 0);
                pass.invoke(v, false);
                view.invoke(v, 0);
            }
            return r;
        } catch (Throwable t) {
            state = -1;                                                 // no volver a intentarlo
            log("desenfoque de Xiaomi: falló (" + t + ")");
            return last;
        }
    }
}
