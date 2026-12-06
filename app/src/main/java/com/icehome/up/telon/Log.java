package com.icehome.up.telon;

import android.content.ContentValues;
import android.content.Context;
import android.os.Handler;

import java.util.ArrayList;
import java.util.List;

import com.icehome.up.xp.XposedBridge;

/**
 * Registro en LSPosed y, desde SystemUI, también en la app (para verlo y copiarlo
 * sin buscar en LSPosed). El envío a la app va en un hilo propio: nunca frena una animación.
 */
public final class Log {

    private static Context app;
    private static Handler sender;
    private static final List<String> early = new ArrayList<>();

    /** Desde que SystemUI tiene Application, las líneas se mandan también a la app. */
    public static synchronized void attach(Context c) {
        if (sender != null) return;                         // ya estaba: un solo hilo de envío
        app = c.getApplicationContext();
        // Con Threads.start, como todos los hilos del módulo: nunca queda atado a los núcleos
        // grandes aunque se cree justo durante una animación.
        sender = com.icehome.up.Threads.start("HyperSpring-uilog", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        for (String l : early) send(l);
        early.clear();
        i("registro de " + app.getPackageName() + " (uid " + android.os.Process.myUid() + ")");
    }

    public static void i(String msg) {
        out("HyperSpring UI: " + msg);
    }

    public static void w(String msg) {
        out("HyperSpring UI [aviso]: " + msg);
    }

    public static void e(String msg, Throwable t) {
        out("HyperSpring UI [error]: " + msg + " — " + t);
        XposedBridge.log(t);
    }

    private static void out(String line) {
        XposedBridge.log(line);
        String stamped = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT)
                .format(new java.util.Date()) + "  " + line.replace("HyperSpring UI: ", "");
        synchronized (Log.class) {
            if (sender == null) {
                if (early.size() < 50) early.add(stamped);
                return;
            }
        }
        send(stamped);
    }

    /**
     * Líneas que no se pudieron entregar (solo las toca el hilo de envío). Al arrancar el móvil,
     * SystemUI empieza antes de desbloquear y la app aún no puede guardar nada: sin esta cola se
     * perdían justo las líneas del primer encendido (las del reloj, por ejemplo).
     */
    private static final java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>();
    private static boolean refusedNoted;

    private static void send(final String line) {
        sender.post(new Runnable() {
            @Override
            public void run() {
                pending.addLast(line);
                while (pending.size() > 100) pending.removeFirst();     // no crecer sin fin
                // En orden: primero las que esperaban.
                while (!pending.isEmpty()) {
                    if (!deliver(pending.peekFirst())) return;          // se reintenta con la próxima línea
                    pending.removeFirst();
                }
            }
        });
    }

    /** Manda una línea a la app. False si no la aceptó (sin desbloquear, o rechazada). */
    private static boolean deliver(String line) {
        try {
            ContentValues v = new ContentValues();
            v.put("line", line);
            if (app.getContentResolver().insert(com.icehome.up.PrefsProvider.LOG, v) != null) return true;
            if (!refusedNoted) {
                refusedNoted = true;
                XposedBridge.log("HyperSpring UI: la app no acepta el registro de este proceso (uid "
                        + android.os.Process.myUid() + "); se reintentará");
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Estado para la app (p. ej. «el centro de control está enganchado»), por el mismo hilo. */
    public static void state(final String key, final String value) {
        synchronized (Log.class) {
            if (sender == null) return;
        }
        sender.post(new Runnable() {
            @Override
            public void run() {
                try {
                    ContentValues v = new ContentValues();
                    v.put("key", key);
                    v.put("value", value);
                    app.getContentResolver().insert(com.icehome.up.PrefsProvider.STATE, v);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private Log() {
    }
}
