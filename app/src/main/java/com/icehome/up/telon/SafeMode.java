package com.icehome.up.telon;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

/**
 * Modo seguro: si la interfaz del sistema (SystemUI) arranca {@link #LIMIT} veces seguidas con
 * menos de {@link #QUICK_MS} entre una y otra (se está cayendo y el sistema la relanza), Telón deja
 * de cargarse. Un arranque que aguanta {@link #STABLE_MS} pone el contador a cero.
 *
 * El estado va en ajustes globales del sistema (SystemUI puede escribirlos; cualquier app puede
 * leerlos, así la app de Telón lo enseña):
 * <ul>
 * <li>{@code telon_safe_mode}: 1 = en modo seguro (Telón no se carga).</li>
 * <li>{@code telon_starts}, {@code telon_last_start}: arranques seguidos y hora del último.</li>
 * </ul>
 * Rescate a mano (Termux, root): {@code su -c "settings put global telon_safe_mode 1"} y reiniciar.
 */
public final class SafeMode {

    static final String KEY = "telon_safe_mode";
    private static final String STARTS = "telon_starts", LAST = "telon_last_start";
    private static final int LIMIT = 3;
    private static final long QUICK_MS = 60_000, STABLE_MS = 30_000;

    /** Al cargar SystemUI: cuenta el arranque; true si hay que cargar Telón. */
    public static boolean checkAtLoad(Context c) {
        if (c == null) return true;                          // sin contexto no se puede contar
        try {
            android.content.ContentResolver r = c.getContentResolver();
            if (Settings.Global.getInt(r, KEY, 0) == 1) {
                Log.w("modo seguro: Telón no se carga (reactívalo desde la app)");
                return false;
            }
            long now = System.currentTimeMillis();
            long last = Settings.Global.getLong(r, LAST, 0);
            int starts = now - last < QUICK_MS ? Settings.Global.getInt(r, STARTS, 0) + 1 : 1;
            Settings.Global.putLong(r, LAST, now);
            Settings.Global.putInt(r, STARTS, starts);
            if (starts >= LIMIT) {
                Settings.Global.putInt(r, KEY, 1);
                Settings.Global.putInt(r, STARTS, 0);
                Log.w("modo seguro: la interfaz se ha reiniciado " + starts + " veces seguidas; Telón desactivado");
                return false;
            }
        } catch (Throwable t) {
            Log.e("modo seguro: no se pudo contar el arranque", t);
        }
        return true;
    }

    /**
     * Arranques seguidos de la interfaz contados hasta ahora (1 = arranque normal). Las funciones
     * más nuevas no se cargan si ya va por el segundo seguido: así un fallo suyo no puede llegar a
     * un bucle de reinicios antes de que salte el modo seguro (3.10.39).
     */
    public static int starts(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), STARTS, 1);
        } catch (Throwable t) {
            return 1;
        }
    }

    /** Con SystemUI ya en marcha: si aguanta un rato, el arranque fue bueno. */
    public static void markStableLater(final Context c) {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Settings.Global.putInt(c.getContentResolver(), STARTS, 0);
                } catch (Throwable ignored) {
                }
            }
        }, STABLE_MS);
    }

    /** Desde la app (por difusión): salir del modo seguro. */
    public static void reset(Context c) {
        try {
            Settings.Global.putInt(c.getContentResolver(), KEY, 0);
            Settings.Global.putInt(c.getContentResolver(), STARTS, 0);
            Log.i("modo seguro: desactivado; Telón se cargará en el próximo arranque de la interfaz");
        } catch (Throwable t) {
            Log.e("modo seguro: no se pudo desactivar", t);
        }
    }

    // ------------------------------------------------------------------ cierres de SystemUI

    private static final String CRASH = "hyperspring_ui_crash", VOLUME_OFF = "hyperspring_volume_off";

    /**
     * Apunta el último cierre de SystemUI (3.10.41). Cuando una excepción no la recoge nadie,
     * el proceso muere y su registro se pierde; aquí se guarda la pila en los ajustes globales
     * (se escriben al instante, sin hilos) y en el siguiente arranque sale en el registro de la
     * app. Luego se deja seguir al manejador de siempre, que cierra el proceso como antes.
     * Si el cierre llega justo después de una tecla de volumen con la barra como iPhone, la
     * barra no se vuelve a cargar en esta versión.
     */
    public static void watchCrashes(final Context c) {
        if (c == null) return;
        try {
            final android.content.ContentResolver r = c.getContentResolver();
            final String last = Settings.Global.getString(r, CRASH);
            if (last != null && !last.isEmpty()) {
                // Se cuenta unos segundos después, con el envío a la app ya en marcha, y en trozos
                // de menos de 400 caracteres (la app recorta cada línea a 400). Cada trozo empieza
                // por [sistema], así que «Copiar registro» con solo el sistema no lo pierde.
                // Se borra después de contarlo, no antes (en la 3.10.42 se perdía).
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            String flat = last.replace("\r", "").replace("\n\tat ", " ← ").replace("\n", " ‖ ").replace("\t", " ");
                            int n = (flat.length() + 339) / 340;
                            for (int i = 0; i < n && i < 12; i++) {
                                Log.w("cierre de la interfaz (" + (i + 1) + "/" + n + "): "
                                        + flat.substring(i * 340, Math.min(flat.length(), (i + 1) * 340)));
                            }
                            Settings.Global.putString(r, CRASH, "");
                        } catch (Throwable ignored) {
                        }
                    }
                }, 8000);
            }
            final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override
                public void uncaughtException(Thread th, Throwable e) {
                    try {
                        boolean volume = com.icehome.up.cc.VolumeFx.busyRecently();
                        String trace = android.util.Log.getStackTraceString(e);
                        if (trace.length() > 3500) trace = trace.substring(0, 3500) + "\n…";
                        String when = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date());
                        Settings.Global.putString(r, CRASH, when + " en el hilo " + th.getName()
                                + (volume ? " (justo tras una tecla de volumen: barra como iPhone apagada en esta versión)" : "")
                                + "\n" + trace);
                        if (volume || trace.contains("VolumeFx")) {
                            Settings.Global.putInt(r, VOLUME_OFF, com.icehome.up.Version.CODE);
                        }
                    } catch (Throwable ignored) {
                    }
                    if (prev != null) prev.uncaughtException(th, e);
                }
            });
        } catch (Throwable t) {
            Log.e("no se pudo vigilar los cierres de la interfaz", t);
        }
    }

    /** True si un cierre de esta misma versión se achacó a la barra de volumen. */
    public static boolean volumeBlamed(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), VOLUME_OFF, 0) == com.icehome.up.Version.CODE;
        } catch (Throwable t) {
            return false;
        }
    }

    /** En la app: ¿está en modo seguro? */
    public static boolean active(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), KEY, 0) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    private SafeMode() {
    }
}
