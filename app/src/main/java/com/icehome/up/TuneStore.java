package com.icehome.up;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;

import java.util.HashMap;
import java.util.Map;

/**
 * Lectura de los ajustes desde los procesos enganchados (launcher, SystemUI), con una copia de
 * seguridad para cuando la app no puede contestar.
 *
 * <p><b>Por qué (#66):</b> al reiniciar el móvil, SystemUI (y a veces el launcher) arranca antes
 * de que se desbloquee el móvil por primera vez. En ese momento el almacenamiento cifrado de la
 * app de HyperSpring todavía está cerrado y su {@link PrefsProvider} no puede arrancar: la
 * consulta no devuelve nada. Antes eso se tomaba como «no hay ajustes guardados» y se usaban los
 * valores por defecto: funciones que el usuario había apagado (el genio, el telón…) volvían a
 * encenderse tras cada reinicio.
 *
 * <p>Ahora:
 * <ul>
 * <li>El proveedor añade una fila {@link #OK} a cada respuesta buena. Sin ella, la lectura ha
 *     fallado (no es lo mismo que «nada guardado»).</li>
 * <li>Cada lectura buena se copia en el almacenamiento <i>del propio proceso enganchado</i> que
 *     está disponible antes de desbloquear (device protected storage).</li>
 * <li>Si la lectura falla, se usa esa copia. Y en cuanto se desbloquea el móvil, se vuelve a leer
 *     ({@link #retryLater}).</li>
 * </ul>
 */
public final class TuneStore {

    /** Clave que marca una respuesta completa del proveedor. No es un ajuste. */
    public static final String OK = "__hyperspring_ok";
    private static final String COPY = "hyperspring_tune_copy";

    /** Lo último que se escribió en la copia (para no escribir si no ha cambiado nada). */
    /**
     * Lo último guardado, POR PAQUETE: SystemUI y su plugin (miui.systemui.plugin) leen en el mismo
     * proceso pero con contextos de paquetes distintos, y cada uno tiene su propia copia. Con un
     * solo valor por proceso, la copia del segundo nunca se escribía.
     */
    private static final Map<String, Map<String, String>> lastSaved = new HashMap<>();
    private static volatile boolean failed;
    private static boolean retrying;

    /**
     * Ajustes guardados por la app. Si el proveedor no contesta, la última copia buena de este
     * proceso; si tampoco hay copia, un mapa vacío (valores por defecto, como antes).
     */
    public static Map<String, String> read(Context c) {
        Map<String, String> m = query(c);
        if (m != null) {
            failed = false;
            save(c, m);
            return m;
        }
        failed = true;
        Map<String, String> copy = load(c);
        return copy != null ? copy : new HashMap<String, String>();
    }

    /** ¿Falló la última lectura del proveedor (y se usó la copia o los valores por defecto)? */
    public static boolean failed() {
        return failed;
    }

    /** Consulta al proveedor. null si no ha contestado de verdad. */
    private static Map<String, String> query(Context c) {
        Map<String, String> m = new HashMap<>();
        boolean ok = false;
        try (android.database.Cursor cur = c.getContentResolver().query(PrefsProvider.URI, null, null, null, null)) {
            if (cur == null) return null;
            while (cur.moveToNext()) {
                String k = cur.getString(0);
                if (OK.equals(k)) ok = true;
                else m.put(k, cur.getString(1));
            }
        } catch (Throwable t) {
            return null;
        }
        return ok ? m : null;
    }

    /** Almacenamiento del proceso que se puede leer antes del primer desbloqueo. */
    private static SharedPreferences prefs(Context c) {
        // En la propia app no hace falta copia: lee de sí misma.
        // Con el contexto del sistema (paquete "android", antes de que exista la Application) no
        // hay dónde guardarla.
        String pkg = c.getPackageName();
        if ("com.icehome.up".equals(pkg) || "android".equals(pkg)) return null;
        Context de = c.createDeviceProtectedStorageContext();
        return (de != null ? de : c).getSharedPreferences(COPY, Context.MODE_PRIVATE);
    }

    private static synchronized void save(Context c, Map<String, String> m) {
        if (m.equals(lastSaved.get(c.getPackageName()))) return;
        try {
            SharedPreferences p = prefs(c);
            if (p == null) return;
            SharedPreferences.Editor e = p.edit().clear();
            for (Map.Entry<String, String> en : m.entrySet()) e.putString(en.getKey(), en.getValue());
            e.apply();
            lastSaved.put(c.getPackageName(), new HashMap<>(m));
        } catch (Throwable ignored) {
            // Sin copia seguimos como antes: nunca se rompe nada por esto.
        }
    }

    private static Map<String, String> load(Context c) {
        try {
            SharedPreferences p = prefs(c);
            if (p == null) return null;
            Map<String, ?> all = p.getAll();
            if (all.isEmpty()) return null;
            Map<String, String> m = new HashMap<>();
            for (Map.Entry<String, ?> e : all.entrySet()) m.put(e.getKey(), String.valueOf(e.getValue()));
            return m;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Si la última lectura falló, vuelve a leer cuando se pueda: al desbloquear el móvil (si aún
     * no se ha hecho) o, si ya estaba desbloqueado, unos segundos después. Una sola vez por proceso.
     */
    public static synchronized void retryLater(Context ctx, final Runnable reload) {
        if (!failed || retrying) return;
        retrying = true;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final Handler h = new Handler(Looper.getMainLooper());
        boolean unlocked = true;
        try {
            UserManager um = (UserManager) app.getSystemService(Context.USER_SERVICE);
            unlocked = um == null || um.isUserUnlocked();
        } catch (Throwable ignored) {
        }
        if (!unlocked) {
            try {
                app.registerReceiver(new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent i) {
                        try {
                            app.unregisterReceiver(this);
                        } catch (Throwable ignored) {
                        }
                        // El proveedor tarda un poco en estar listo tras desbloquear.
                        h.postDelayed(new Retry(reload, 3), 1500);
                    }
                }, new IntentFilter(Intent.ACTION_USER_UNLOCKED));
                return;
            } catch (Throwable ignored) {
                // sigue con los reintentos por tiempo
            }
        }
        h.postDelayed(new Retry(reload, 3), 3000);
    }

    /** Relee; si sigue fallando, lo intenta otra vez más tarde (como mucho {@code left} veces). */
    private static final class Retry implements Runnable {
        private final Runnable reload;
        private final int left;

        Retry(Runnable reload, int left) {
            this.reload = reload;
            this.left = left;
        }

        @Override
        public void run() {
            try {
                reload.run();
            } catch (Throwable ignored) {
            }
            if (failed && left > 1) new Handler(Looper.getMainLooper()).postDelayed(new Retry(reload, left - 1), 10000);
        }
    }

    private TuneStore() {
    }
}
