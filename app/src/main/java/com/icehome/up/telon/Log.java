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
        sender.post(FLUSH_STATES);                          // los que llegaron antes de tener hilo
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
                flushStates();                                          // la app ya contesta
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
        // Se guarda hasta que la app lo acepte. Antes se tiraba si aún no había hilo de envío o si
        // la app no contestaba (al arrancar, antes de desbloquear): el centro de control salía
        // «No detectado» aunque estuviera enganchado (#83).
        synchronized (states) {
            states.put(key, value);
        }
        Handler h;
        synchronized (Log.class) {
            h = sender;
        }
        if (h != null) h.post(FLUSH_STATES);
    }

    /** Estados que aún no ha aceptado la app (el último de cada clave). */
    private static final java.util.Map<String, String> states = new java.util.LinkedHashMap<>();

    private static final Runnable FLUSH_STATES = new Runnable() {
        @Override
        public void run() {
            flushStates();
        }
    };

    /** Solo en el hilo de envío. */
    private static void flushStates() {
        java.util.Map<String, String> copy;
        synchronized (states) {
            if (states.isEmpty()) return;
            copy = new java.util.LinkedHashMap<>(states);
        }
        for (java.util.Map.Entry<String, String> e : copy.entrySet()) {
            boolean ok = false;
            try {
                ContentValues v = new ContentValues();
                v.put("key", e.getKey());
                v.put("value", e.getValue());
                ok = app.getContentResolver().insert(com.icehome.up.PrefsProvider.STATE, v) != null;
            } catch (Throwable ignored) {
            }
            if (!ok) return;                                    // la app aún no contesta: luego
            synchronized (states) {
                if (e.getValue().equals(states.get(e.getKey()))) states.remove(e.getKey());
            }
        }
    }

    /** La app ya contesta (tras desbloquear): manda lo que esperaba, líneas y estados. */
    public static void retry() {
        Handler h;
        synchronized (Log.class) {
            h = sender;
        }
        if (h == null) return;
        h.post(new Runnable() {
            @Override
            public void run() {
                while (!pending.isEmpty()) {
                    if (!deliver(pending.peekFirst())) return;
                    pending.removeFirst();
                }
                flushStates();
            }
        });
    }

    private Log() {
    }
}
