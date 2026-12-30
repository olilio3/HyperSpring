package com.icehome.up.cc;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.SystemClock;

import com.icehome.up.HomeEnter;
import com.icehome.up.Launchers;
import com.icehome.up.telon.Log;

/**
 * Lado de SystemUI de la entrada de los iconos ({@link HomeEnter}): le dice al launcher cuándo
 * esconderlos (la lámina de notificaciones lo tapa todo) y cuándo entrar. Es el launcher quien
 * decide si hace algo: si el ajuste está apagado o hay una app delante, no hace caso.
 *
 * <p>Hilo principal. Regla: tras un HIDE siempre sale un PLAY o un SHOW.
 */
final class HomeSignal {

    private static Messenger home;                          // buzón del launcher; null = no hay
    private static boolean sent;                            // se ha pedido esconder
    private static Runnable onHidden;
    private static float v;

    private static final Messenger ME = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message m) {
            try {
                if (m.what == HomeEnter.HOME) home = m.replyTo;
                else if (m.what == HomeEnter.HIDDEN && sent && onHidden != null) onHidden.run();
            } catch (Throwable t) {
                Log.e("entrada de iconos: respuesta del launcher", t);
            }
        }
    });

    /** Al empezar a bajar la lámina: si no hay buzón (o el launcher se reinició), se pide otro. */
    static void connect(Context c) {
        try {
            if (home != null && home.getBinder().isBinderAlive()) return;
            home = null;
            c.sendBroadcast(new Intent(HomeEnter.HELLO).setPackage(Launchers.current(c))
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND).putExtra("m", ME));
        } catch (Throwable t) {
            Log.e("entrada de iconos: saludo", t);
        }
    }

    /** {@code done} se llama cuando los iconos ya no están en pantalla (si llega a esconderlos). */
    static void hide(Runnable done) {
        if (sent || home == null) return;
        onHidden = done;
        sent = send(HomeEnter.HIDE, null);
    }

    /** {@code speed}: con qué fuerza se cerró, en pantallas por segundo; negativa = sin gesto (una tecla). */
    static void play(float speed) {
        if (!sent) return;
        sent = false;
        v = speed;
        send(HomeEnter.PLAY, null);
    }

    static void show(String why) {
        if (!sent) return;
        sent = false;
        send(HomeEnter.SHOW, why);
    }

    private static boolean send(int what, String why) {
        try {
            Message m = Message.obtain(null, what);
            m.getData().putLong("t", SystemClock.uptimeMillis());
            m.getData().putFloat("v", v);
            if (why != null) m.getData().putString("why", why);
            home.send(m);
            return true;
        } catch (Throwable t) {                             // el launcher ha muerto: al volver, sus iconos están
            home = null;
            return false;
        }
    }

    private HomeSignal() {
    }
}
