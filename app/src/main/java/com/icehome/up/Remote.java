package com.icehome.up;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

import com.icehome.up.cc.CcGlass;
import com.icehome.up.telon.SafeMode;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

/**
 * Órdenes de la app de ajustes, sin root: el launcher y la interfaz del sistema escuchan estas
 * difusiones, protegidas por un permiso de firma de la propia app.
 */
public final class Remote {

    static final String PERMISSION = "com.icehome.up.permission.CONTROL";
    static final String TUNE = "com.icehome.up.TUNE";
    static final String RESTART_LAUNCHER = "com.icehome.up.RESTART_LAUNCHER";
    static final String RESTART_SYSTEMUI = "com.icehome.up.RESTART_SYSTEMUI";
    static final String RESET_SAFE = "com.icehome.up.RESET_SAFE";

    /**
     * Desde la app: manda una orden al launcher y a la interfaz del sistema.
     *
     * <p>Va dirigida a cada paquete por su nombre y sin exigir permiso al que la recibe. Antes se
     * mandaba con {@code sendBroadcast(i, PERMISSION)}, que obliga al receptor a TENER el permiso:
     * la interfaz (usuario "system") lo tiene todo, pero el launcher no, y Android descartaba el
     * aviso ("Permission Denial"): sus ajustes no se aplicaban hasta reiniciarlo. La protección
     * que importa sigue en pie: los receptores se registran exigiendo que quien ENVÍA tenga el
     * permiso de firma, y eso solo lo cumple esta app.
     */
    static void send(Context c, String action) {
        for (String pkg : new String[]{Launchers.HYPEROS, Launchers.POCO, "com.android.systemui"}) {
            try {
                Intent i = new Intent(action);
                i.setPackage(pkg);
                i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                c.sendBroadcast(i);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Ya se registró el receptor en este proceso. Application.onCreate puede llamarse más de una
     * vez en un mismo proceso (si algo crea otra Application); sin esto habría dos receptores y
     * cada ajuste se aplicaría dos veces.
     */
    private static boolean registered;

    /**
     * Prepara este proceso (ajustes, avisos con la app) en cuanto existe su Application. Hay tres
     * vías y vale la primera que llegue:
     * <ol>
     *   <li>{@code Application.onCreate}, la de siempre. Es un método vacío, y cuando Android compila
     *       SystemUI puede quitar la llamada: el hook no saltaba nunca. Se quedaba con los ajustes de
     *       serie y la app decía «Activo solo en el launcher», aunque los hooks estuvieran puestos;</li>
     *   <li>{@code Instrumentation.callApplicationOnCreate}, que es quien lo llama;</li>
     *   <li>el primer hueco libre del hilo principal, que llega después de crear la Application. No
     *       depende de ningún hook.</li>
     * </ol>
     *
     * @param systemUi true en la interfaz del sistema, false en el launcher.
     */
    static void install(final boolean systemUi) {
        try {
            XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    ready((Context) p.thisObject, systemUi, "onCreate");
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        try {
            XposedHelpers.findAndHookMethod(android.app.Instrumentation.class, "callApplicationOnCreate",
                    Application.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            ready((Context) p.args[0], systemUi, "Instrumentation");
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        h.post(new Runnable() {
            private int left = 40;                          // 10 s como mucho

            @Override
            public void run() {
                synchronized (Remote.class) {
                    if (registered) return;
                }
                Context app = null;
                try {
                    app = (Context) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
                if (app != null) ready(app, systemUi, "hilo principal");
                else if (--left > 0) h.postDelayed(this, 250);
            }
        });
    }

    private static void ready(Context ctx, boolean systemUi, String via) {
        if (ctx == null) return;
        synchronized (Remote.class) {
            if (registered) return;
            registered = true;
        }
        try {
            if (systemUi) registerSystemUi(ctx);
            else registerLauncher(ctx);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        // Va al registro que copian los usuarios: dice por qué vía arrancó.
        if (systemUi) com.icehome.up.telon.Log.i("ajustes conectados (" + via + ")");
        else Log.i("ajustes conectados (" + via + ")");
    }

    private static void registerLauncher(Context ctx) {
        Log.attach(ctx);
        Tune.reload(ctx);
        LauncherSafe.started(ctx);
        try {
            if (ctx instanceof Application) UnlockZoom.install((Application) ctx);
        } catch (Throwable t) {
            Log.e("zoom al desbloquear: no se pudo instalar", t);
        }
        try {
            if (ctx instanceof Application) HomeEnter.attach((Application) ctx);
        } catch (Throwable t) {
            Log.e("entrada de los iconos: no se pudo conectar", t);
        }
        try {
            final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            AutoPause.install(app, false, new Runnable() {
                @Override
                public void run() {
                    Tune.reload(app);                       // como si se tocara el tile de pausa
                }
            });
            Tune.reload(ctx);                               // por si ya había que estar en pausa
        } catch (Throwable t) {
            Log.e("pausa automática: no se pudo instalar", t);
        }
        // Si al arrancar la app no contestó (móvil aún sin desbloquear, #66), se relee después.
        final Context lapp = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        TuneStore.retryLater(lapp, new Runnable() {
            @Override
            public void run() {
                Tune.reload(lapp);
                GlassFolder.retune(lapp);
                Log.i(TuneStore.failed() ? "ajustes: la app sigue sin contestar" : "ajustes: leídos tras el arranque");
                // El aviso de «cargado» del arranque tampoco llegó (la app no contestaba): otra vez.
                if (!TuneStore.failed()) seen(lapp, "launcher_seen");
            }
        });
        seen(ctx, "launcher_seen");
        try {
            com.icehome.up.cc.FluidHome.attach(ctx);
        } catch (Throwable t) {
            Log.e("reloj fluido: no se pudo instalar", t);
        }
        IntentFilter f = new IntentFilter(TUNE);
        f.addAction(RESTART_LAUNCHER);
        f.addAction(RESET_SAFE);
        register(ctx, f, new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (TUNE.equals(i.getAction())) {
                    Tune.reload(c);
                    GlassFolder.retune(c);
                } else if (RESET_SAFE.equals(i.getAction())) {
                    LauncherSafe.reset(c);
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid());   // el sistema lo relanza
                }
            }
        });
    }

    private static void registerSystemUi(Context ctx) {
        com.icehome.up.telon.Log.attach(ctx);
        com.icehome.up.telon.Tune.reload(ctx);
        SafeMode.markStableLater(ctx);
        try {
            final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            AutoPause.install(app, true, new Runnable() {
                @Override
                public void run() {
                    com.icehome.up.telon.Tune.reload(app);
                }
            });
            com.icehome.up.telon.Tune.reload(ctx);
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("pausa automática: no se pudo instalar", t);
        }
        final Context sapp = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        TuneStore.retryLater(sapp, new Runnable() {
            @Override
            public void run() {
                com.icehome.up.telon.Tune.reload(sapp);
                if (MainHook.ccInstalled) CcGlass.retune(sapp);
                com.icehome.up.telon.Log.i(TuneStore.failed() ? "ajustes: la app sigue sin contestar" : "ajustes: leídos tras el arranque");
                // SystemUI arranca antes de desbloquear el móvil y su aviso de «cargado» se perdía:
                // la app decía «No detectado» aunque estuviera enganchada (#83). Otra vez, ahora
                // que la app contesta (y el del centro de control, que también se perdía).
                if (!TuneStore.failed()) {
                    seen(sapp, "systemui_seen");
                    com.icehome.up.telon.Log.retry();
                }
            }
        });
        seen(ctx, "systemui_seen");
        IntentFilter f = new IntentFilter(TUNE);
        f.addAction(RESTART_SYSTEMUI);
        f.addAction(RESTART_LAUNCHER);
        f.addAction(RESET_SAFE);
        register(ctx, f, new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (TUNE.equals(i.getAction())) {
                    com.icehome.up.telon.Tune.reload(c);
                    if (MainHook.ccInstalled) CcGlass.retune(c);
                } else if (RESET_SAFE.equals(i.getAction())) {
                    SafeMode.reset(c);
                } else if (RESTART_LAUNCHER.equals(i.getAction())) {
                    stopLauncher(c);
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid());   // el sistema lo relanza
                }
            }
        });
    }

    /**
     * Sin root, el launcher no recibe la orden mientras HyperOS lo tiene congelado (cuando no se
     * ve). La interfaz del sistema no se congela nunca y puede cerrar paquetes: lo cierra ella y
     * el sistema lo vuelve a abrir.
     */
    private static void stopLauncher(Context c) {
        try {
            Object am = c.getSystemService(Context.ACTIVITY_SERVICE);
            am.getClass().getMethod("forceStopPackage", String.class).invoke(am, Launchers.current(c));
            com.icehome.up.telon.Log.i("launcher reiniciado desde la interfaz del sistema");
        } catch (Throwable t) {
            com.icehome.up.telon.Log.e("no se pudo reiniciar el launcher desde la interfaz", t);
        }
    }

    /** Para la tarjeta de compatibilidad de la app: cuándo cargó el módulo aquí y con qué versión. */
    public static void seen(Context ctx, String key) {
        // hora | versión del módulo cargado aquí | API con la que se cargó (para la tarjeta de compatibilidad)
        state(ctx, key, System.currentTimeMillis() + "|" + Version.NAME + "|" + MainHook.engineName());
    }

    /** Guarda un dato de estado en la app (PrefsProvider solo lo acepta del launcher y la interfaz). */
    static void state(Context ctx, String key, String value) {
        try {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put("key", key);
            v.put("value", value);
            ctx.getContentResolver().insert(PrefsProvider.STATE, v);
        } catch (Throwable ignored) {
        }
    }

    private static void register(Context ctx, IntentFilter f, BroadcastReceiver r) {
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, f, PERMISSION, null, Context.RECEIVER_EXPORTED);
        else ctx.registerReceiver(r, f, PERMISSION, null);
    }

    private Remote() {
    }
}
