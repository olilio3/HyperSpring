package com.icehome.up.telon;

import android.content.Context;
import android.provider.Settings;

import java.util.HashMap;
import java.util.Map;

/**
 * Ajustes de Telón: desde la app (PrefsProvider) o con "settings put global telon_… valor".
 * En SystemUI se leen una vez al arrancar y cada vez que la app avisa (difusión TUNE), y se
 * guardan en memoria: las animaciones nunca consultan el proveedor en mitad de un fotograma.
 * Los interruptores de función se aplican al reiniciar SystemUI; los valores, al momento.
 */
public final class Tune {

    /** Clave, nombre, mínimo, máximo, por defecto, decimales (-1 = interruptor), explicación. "#" = sección. */
    public static final Object[][] ITEMS = {
            {"#", "Función"},
            {"telon_on", "Telón al cambiar de pantalla", 0f, 1f, 1f, -1, "Dentro de una app, la ventana que entra o sale se inclina según su velocidad y la de debajo se desenfoca. Se aplica al reiniciar la interfaz del sistema."},
            {"telon_squeeze_on", "Encoger la pantalla al capturar", 0f, 1f, 1f, -1, "Al hacer una captura, la pantalla se hunde hacia dentro y un poco a la izquierda, como si la empujaras, y vuelve con un muelle. Como al llamar a Gemini en los Pixel."},
            {"#", "Telón"},
            {"telon_strength", "Inclinación", 0f, 3f, 1f, 1, "Cuánto se inclina la ventana según lo rápido que se mueve. 0 la deja recta."},
            {"telon_curve", "Forma", 0f, 1f, 0f, 2, "0 = se inclina recta, como un paralelogramo. 1 = se curva como un telón, con la parte de abajo más doblada."},
            {"telon_blur", "Estela de movimiento", 0f, 1.5f, 0.6f, 2, "Desenfoque en la dirección del movimiento cuando la ventana va rápida. 0 la quita."},
            {"telon_bg_blur", "Desenfoque de la pantalla de debajo", 0f, 1.5f, 1f, 2, "La pantalla que queda detrás se desenfoca mientras entra la nueva y se enfoca al volver. 0 lo quita."},
            {"telon_quality", "Resolución", 30f, 100f, 50f, 0, "Nitidez de la ventana durante el telón. Más alta se ve más nítida pero gasta más."},
            {"#", "Captura que encoge"},
            {"telon_squeeze_size", "Tamaño", 50f, 98f, 75f, 0, "Tamaño de la pantalla, en %, en el punto más hundido. Los Pixel se quedan en un 97 %, un empujón suave."},
            {"telon_squeeze_left", "Hacia la izquierda", 0f, 1f, 0.5f, 2, "Cuánto se va la pantalla a la izquierda mientras se encoge. 0 = se encoge recta hacia el centro, como en los Pixel."},
            {"telon_squeeze_speed", "Velocidad", 0.5f, 2f, 1f, 1, "1 = como en los Pixel. Más alto, el empujón es más rápido."},
            {"telon_squeeze_frame", "Marco", 0f, 1f, 1f, -1, "Un marco de esquinas redondeadas rodea la pantalla mientras se encoge. Sin él se ve lo que haya detrás, como el fondo de pantalla."},
            {"telon_squeeze_color", "Color del marco", 0f, 2f, 2f, 0, "0 = negro, como en los Pixel. 1 = Monet: el tono oscuro que sale de tu fondo de pantalla. 2 = marrón al estilo Monet."},
            {"#", "Gemini"},
            {"telon_squeeze_assist", "Encoger al llamar a Gemini", 0f, 1f, 1f, -1, "La pantalla se encoge cuando abres el asistente (Gemini), con el botón de encendido o el gesto de la esquina, y una luz de colores rellena el marco. Como en los Pixel."},
            {"telon_gemini_size", "Tamaño", 50f, 98f, 75f, 0, "Tamaño de la pantalla, en %, en el punto más hundido. Los Pixel se quedan en un 97 %."},
            {"telon_gemini_speed", "Velocidad", 0.3f, 1.5f, 0.55f, 2, "Más bajo, más pausado. 1 = tan rápido como la captura."},
            {"telon_gemini_glow", "Intensidad de la luz", 0f, 1.5f, 1f, 2, "Brillo de la luz del marco. 0 la quita y deja solo el marco."},
            {"telon_gemini_spin", "Giro de los colores", 0f, 8f, 3.5f, 1, "Segundos que tardan los colores en dar una vuelta al marco. Más alto, más lento. 0 = quietos."},
            {"telon_gemini_colors", "Colores", 0f, 2f, 1f, 0, "0 = los de Gemini: azul, violeta y rosa. 1 = Monet: los acentos de tu fondo de pantalla. 2 = arcoíris."},
            {"#", "Notificaciones"},
            {"telon_notif_on", "Notificaciones estilo iOS 27", 0f, 1f, 0f, -1, "Las notificaciones emergentes nacen pequeñas junto a la hora, bajan creciendo, se pasan un poco y vuelven a su sitio con un muelle. Al irse vuelven en arco a la hora."},
            {"telon_notif_bounce", "Rebote", 0f, 1.5f, 1f, 2, "Cuánto se pasa la notificación de su sitio al caer. 0 la deja llegar sin rebote."},
            {"telon_notif_speed", "Velocidad", 0.5f, 2f, 1f, 1, "1 = como en iOS 27. Más alto, más rápida."},
            {"telon_notif_blur", "Desenfoque", 0f, 1.5f, 1f, 2, "La notificación sale borrosa y se enfoca al crecer. 0 lo quita (gasta menos)."},
            {"telon_notif_glass", "Cristal en las notificaciones flotantes", 0f, 1f, 1f, -1, "La notificación flotante es de cristal, como en iOS 27: se ve lo de detrás desenfocado, con un borde de luz. Solo la flotante; en el panel se queda como siempre."},
            {"telon_notif_tint", "Velo del cristal de las notificaciones", 0f, 1f, 0.35f, 2, "Capa clara (u oscura en modo oscuro) sobre el cristal para que el texto se lea. 0 deja el cristal más transparente."},
            {"telon_nc_sheet", "Centro de notificaciones como iPhone", 0f, 1f, 0f, -1, "Al bajar las notificaciones con el móvil desbloqueado, una lámina de cristal baja pegada al dedo con la lista encima; abierta del todo aparece detrás el fondo de bloqueo. En pruebas."},
            {"telon_nc_clock", "Reloj de bloqueo en las notificaciones", 0f, 1f, 1f, -1, "La hora de tu pantalla de bloqueo aparece arriba del centro de notificaciones y las tarjetas empiezan debajo. Necesita el centro de notificaciones como iPhone."},
            {"telon_nc_glass", "Tarjetas de cristal", 0f, 1f, 1f, -1, "Las notificaciones son de cristal líquido y doblan el fondo de bloqueo por el borde. Usa los ajustes de «Cristal líquido». Necesita el centro de notificaciones como iPhone."},
            {"telon_lock_pile", "Apiladas también en el bloqueo", 0f, 1f, 1f, -1, "En la pantalla de bloqueo, las notificaciones que no caben se guardan en una pila. Desliza hacia arriba encima de la pila para verlas; en el resto de la pantalla desbloquea como siempre. Necesita el centro de notificaciones como iPhone."},
            {"telon_nc_pile", "Notificaciones apiladas", 0f, 1f, 1f, -1, "Las notificaciones que no caben se guardan abajo en una pila, como en el iPhone, y salen al deslizar. Necesita el centro de notificaciones como iPhone."},
            {"#", "Reloj de bloqueo"},
            {"telon_lockclock_fluid", "Reloj fluido", 0f, 1f, 0f, -1, "Al desbloquear, las cifras del reloj de bloqueo vuelan y se convierten en las del widget de reloj del escritorio, como en ColorOS 17. Hace falta un widget de reloj digital, sin fondo, en la página que se vea al desbloquear; si no lo hay, el desbloqueo es el de siempre."},
            {"telon_lockclock_on", "Reloj de cristal en el bloqueo", 0f, 1f, 0f, -1, "El reloj que tengas en la pantalla de bloqueo (cualquier estilo del editor de HyperOS) pasa a ser de cristal líquido, como en iOS 26 y HyperOS 4: las cifras doblan el fondo en el borde y brillan en el borde. En el AOD se queda el de siempre."},
            {"telon_lockclock_glass", "Luz del borde", 0f, 1.5f, 1f, 2, "La línea de luz fina del borde (con el color del fondo) y la sombra finita de los bordes de la izquierda. 0 la quita."},
            {"telon_lockclock_edge", "Ancho de la refracción", 0.3f, 12f, 8f, 1, "Cuántos dp desde el borde hacia dentro dobla el fondo. Como mucho, medio trazo: el centro queda sin desviar."},
            {"telon_lockclock_refr", "Refracción", 0f, 80f, 30f, 0, "Cuánto desvía el fondo, en dp. Más = los colores de alrededor se cuelan más dentro de las cifras."},
            {"telon_lockclock_opacity", "Opacidad del color", 0f, 1f, 0.15f, 2, "Cuánto se ve el color del reloj (el que elijas en el editor de la pantalla de bloqueo) sobre el cristal. 0 = cristal totalmente transparente; 1 = reloj sólido."},
            {"#", "Teclado PIN"},
            {"telon_pin_glass", "Teclado PIN de cristal", 0f, 1f, 0f, -1, "Las teclas del PIN de la pantalla de bloqueo llevan detrás un círculo de cristal esmerilado, como en iOS. Respeta tu tema: las cifras y los colores siguen siendo los suyos. En pruebas."},
            {"telon_pin_ios", "Distribución como iOS", 0f, 1f, 1f, -1, "Recoloca las teclas en una rejilla de círculos grandes con la separación de iOS (3 columnas, el 0 centrado). Apagado, se queda la distribución de HyperOS."},
            {"telon_pin_appear", "Teclas que aparecen con rebote", 0f, 1f, 1f, -1, "Al aparecer el teclado PIN, las teclas salen desde el centro del teclado hacia su sitio, como una onda, y rebotan un poco al llegar, como en iOS. Si tocas durante la entrada, se detiene al instante."},
            {"telon_pin_dots", "Puntos y error como iOS", 0f, 1f, 1f, -1, "Al escribir una cifra, la fila de puntos da un pequeño salto. Si el código es incorrecto, los puntos se sacuden de lado a lado y el móvil vibra con el aviso de error, como en iOS."},
            {"telon_pin_scale", "Tamaño de las teclas", 0.8f, 1.3f, 1f, 2, "Con la distribución como iOS: tamaño de los círculos (1 = el 20 % del ancho de la pantalla, como en iOS). Sin ella: agranda o encoge todo el bloque de teclas."},
            {"telon_pin_offset", "Altura del teclado", -300f, 300f, 0f, 0, "Sube (valores negativos) o baja el teclado, en dp. 0 = centrado en la pantalla. Se aplica cuando aparece el teclado."},
            {"telon_pin_light", "Luz al pulsar", 0f, 1.5f, 1f, 2, "Cuánto brilla la tecla al pulsarla (el círculo se aclara y aparece una luz bajo el dedo); al soltarla se apaga despacio, como en iOS. 0 la quita."},
            {"telon_pin_bloom", "Luz en las teclas vecinas", 0f, 1.5f, 1f, 2, "Al pulsar o arrastrar, la luz del dedo alcanza también a las teclas cercanas: se iluminan más por el lado que mira al dedo y su borde brilla, como en iOS. 0 lo quita."},
            {"telon_pin_follow", "Estirar al arrastrar", 0f, 1.5f, 1f, 2, "Mientras mantienes pulsada una tecla y mueves el dedo, la tecla se estira hacia él como una goma. 0 la deja quieta."},
            {"telon_pin_refr", "Refracción", 0f, 1.5f, 1f, 2, "Cuánto aumenta y deforma el fondo la gota de cristal de cada tecla, como mirar la foto a través de una canica. 0 la deja plana."},
            {"telon_pin_clear", "Fondo nítido", 0f, 1f, 1f, -1, "Quita el desenfoque que HyperOS pone detrás del teclado para que el cristal tenga qué doblar, como en iOS. Se aplica la próxima vez que aparece el teclado."},
            {"telon_pin_dim", "Oscurecer el fondo", 0f, 0.9f, 0.35f, 2, "Cuánto se oscurece el fondo detrás del teclado cuando está el fondo nítido. 0 = nada; más = más oscuro (HyperOS pone mucho más)."},
            {"telon_pin_fps", "Fluidez del fondo (FPS)", 0f, 60f, 30f, 0, "Veces por segundo que se vuelve a capturar el fondo mientras el teclado está a la vista. Súbelo si tu fondo de pantalla es animado; 0 = una sola captura (gasta menos)."},
            {"telon_pin_sheet", "Ficha de cristal al deslizar", 0f, 1f, 1f, -1, "Al deslizar hacia arriba en la pantalla de bloqueo para sacar el teclado PIN, la pantalla sube como una ficha siguiendo el dedo, con un borde de cristal líquido en sus bordes, como en iOS 26. Necesita el teclado PIN de cristal."},
            {"telon_pin_sheet_move", "Subir el reloj con la ficha", 0f, 1f, 1f, -1, "Mientras la ficha de cristal sigue al dedo, el reloj, la fecha y el resto de la pantalla de bloqueo suben con ella exactamente lo mismo que el dedo, como una tarjeta de iOS. Necesita la ficha de cristal."},
            {"#", "Volumen"},
            {"telon_volume_ios", "Barra de volumen como iPhone", 0f, 1f, 0f, -1, "La barra de volumen nace pequeña y borrosa en la tecla y crece con un muelle, como las notificaciones iOS 27. Mientras cambias el volumen se queda en una línea fina; tócala y se hace grande para arrastrarla con el dedo. En el tope se estira como una goma. Sin tocar nada, vuelve a la tecla y se va. Sin los tres puntos: mantén pulsada la barra para abrir el panel completo. Lleva su propio cristal líquido, muy saturado, con un borde de luz que brilla más al moverse y el relleno blanco translúcido, como en iOS. En pruebas."},
            {"telon_volume_haptic", "Vibrar en el tope", 0f, 1f, 1f, -1, "Una vibración corta y seca al llegar al volumen máximo o mínimo y en cada pulsación de más, para que notes que no puedes subir más. Respeta el ajuste de vibrar al tocar del sistema."},
            {"telon_volume_stretch", "Cuánto se estira", 0f, 2f, 1f, 2, "Cuánto se alarga la barra al seguir pulsando en el tope. 1 = como en iOS; 0 no se estira."},
            {"telon_volume_size", "Tamaño de la barra", 0.6f, 1f, 0.82f, 2, "Tamaño de la barra respecto a la de HyperOS. Más pequeña se parece más a la de iOS. Los bordes van siempre redondos del todo."},
            {"telon_volume_hide_buttons", "Ocultar silencio y no molestar", 0f, 1f, 1f, -1, "Esconde los dos botones redondos (silencio y no molestar) que salen encima de la barra, como en iOS. Siguen en el centro de control."},
    };

    /**
     * Pausa de HyperSpring (tile de los ajustes rápidos). "1" = pausado. No está en ITEMS: no es un
     * ajuste que se exporte ni que vuelva a su valor por defecto, es un estado de un momento.
     */
    public static final String PAUSE_KEY = "icehome_paused";

    private static volatile Map<String, String> cache;

    /** Relee todo y lo aplica a las animaciones (en SystemUI). */
    public static void reload(Context c) {
        cache = read(c);
        Map<String, String> m = cache;
        // La pausa del tile, o la automática (calor, juegos, ahorro de batería; ver AutoPause).
        com.icehome.up.AutoPause.configure(m);
        boolean paused = (m != null && "1".equals(m.get(PAUSE_KEY))) || com.icehome.up.AutoPause.active();
        // En pausa el telón no se dibuja (fuerza 0 = no empieza), sin reiniciar la interfaz.
        // Si el telón se instaló de serie porque al arrancar no se pudieron leer los ajustes (#66),
        // aquí se apaga en cuanto se leen: fuerza 0, igual que en pausa.
        Telon.strength = paused || f(c, "telon_on") < 0.5f ? 0f : f(c, "telon_strength");
        // Las apps de «Apps sin genio» tampoco llevan telón.
        Telon.exclude = com.icehome.up.Exclude.parse(m == null ? null : m.get(com.icehome.up.Exclude.KEY));
        Telon.maxFps = com.icehome.up.Tune.fpsCap(c, m);   // el mismo tope que el genio
        Telon.captureScale = f(c, "telon_quality") / 100f;
        Telon.motionBlur = f(c, "telon_blur");
        Telon.belowBlur = f(c, "telon_bg_blur");
        TelonRenderer.power = 1f + 1.4f * Math.max(0f, Math.min(1f, f(c, "telon_curve")));
        // Se lee en cada notificación: se enciende y se apaga sin reiniciar la interfaz.
        NotifPop.enabled = !paused && f(c, "telon_notif_on") >= 0.5f;
        NotifPop.bounce = f(c, "telon_notif_bounce");
        NotifPop.speed = f(c, "telon_notif_speed");
        NotifPop.blur = f(c, "telon_notif_blur");
        com.icehome.up.cc.NotifGlass.enabled = !paused && f(c, "telon_notif_glass") >= 0.5f;
        com.icehome.up.cc.NotifGlass.tint = f(c, "telon_notif_tint");
        com.icehome.up.cc.NotifSheet.enabled = !paused && f(c, "telon_nc_sheet") >= 0.5f;
        com.icehome.up.cc.NotifSheet.clockOn = f(c, "telon_nc_clock") >= 0.5f;
        com.icehome.up.cc.NotifSheet.glassOn = f(c, "telon_nc_glass") >= 0.5f;
        com.icehome.up.cc.NotifSheet.lockPile(!paused && f(c, "telon_lock_pile") >= 0.5f);
        com.icehome.up.cc.NotifSheet.pileOn = f(c, "telon_nc_pile") >= 0.5f;
        com.icehome.up.cc.NotifSheet.retune();
        com.icehome.up.cc.LockClock.enabled = !paused && f(c, "telon_lockclock_on") >= 0.5f;
        com.icehome.up.cc.PinGlass.enabled = !paused && f(c, "telon_pin_glass") >= 0.5f;
        com.icehome.up.cc.PinGlass.light = f(c, "telon_pin_light");
        // «Tamaño» del círculo y «Centrar» ya no son ajustes: con la distribución iOS el tamaño lo da
        // «Tamaño de las teclas» y el teclado va siempre centrado (la altura se ajusta aparte).
        com.icehome.up.cc.PinGlass.size = 0.9f;
        com.icehome.up.cc.PinGlass.center = true;
        com.icehome.up.cc.PinGlass.follow = f(c, "telon_pin_follow");
        com.icehome.up.cc.PinGlass.ios = f(c, "telon_pin_ios") >= 0.5f;
        com.icehome.up.cc.PinGlass.scale = f(c, "telon_pin_scale");
        com.icehome.up.cc.PinGlass.bloom = f(c, "telon_pin_bloom");
        com.icehome.up.cc.PinGlass.refr = f(c, "telon_pin_refr");
        com.icehome.up.cc.PinGlass.clear = f(c, "telon_pin_clear") >= 0.5f;
        com.icehome.up.cc.PinGlass.dim = f(c, "telon_pin_dim");
        com.icehome.up.cc.PinGlass.offset = f(c, "telon_pin_offset");
        com.icehome.up.cc.PinGlass.fps = f(c, "telon_pin_fps");
        com.icehome.up.cc.LockSheet.enabled = f(c, "telon_pin_sheet") >= 0.5f;   // solo actúa además con PinGlass.enabled
        com.icehome.up.cc.LockSheet.moveClock = f(c, "telon_pin_sheet_move") >= 0.5f;
        com.icehome.up.cc.PinGlass.appear = f(c, "telon_pin_appear") >= 0.5f;
        com.icehome.up.cc.PinDots.enabled = f(c, "telon_pin_dots") >= 0.5f;
        com.icehome.up.cc.VolumeFx.enabled = f(c, "telon_volume_ios") >= 0.5f;
        com.icehome.up.cc.VolumeFx.haptics = f(c, "telon_volume_haptic") >= 0.5f;
        com.icehome.up.cc.VolumeFx.stretch = f(c, "telon_volume_stretch");
        com.icehome.up.cc.VolumeFx.size = f(c, "telon_volume_size");
        com.icehome.up.cc.VolumeFx.hideButtons = f(c, "telon_volume_hide_buttons") >= 0.5f;
        com.icehome.up.cc.PinGlass.retune();   // el cristal de las teclas se recrea con los ajustes nuevos
        com.icehome.up.cc.FluidClock.enabled = !paused && f(c, "telon_lockclock_fluid") >= 0.5f;
        com.icehome.up.cc.LockClock.glass = f(c, "telon_lockclock_glass");
        com.icehome.up.cc.LockClock.edge = f(c, "telon_lockclock_edge");
        com.icehome.up.cc.LockClock.refr = f(c, "telon_lockclock_refr");
        com.icehome.up.cc.LockClock.opacity = f(c, "telon_lockclock_opacity");
        com.icehome.up.cc.LockClock.retune();
        squeeze(c);
        Squeeze.retune();
    }

    /**
     * Solo los ajustes de la captura que encoge la pantalla. Lo usa también la app de capturas
     * de MIUI (SqueezeShot), que no debe tocar nada del telón.
     */
    static void reloadSqueeze(Context c) {
        cache = read(c);
        squeeze(c);
    }

    private static void squeeze(Context c) {
        Map<String, String> m = cache;
        boolean paused = (m != null && "1".equals(m.get(PAUSE_KEY))) || com.icehome.up.AutoPause.active();
        // En pausa la captura tampoco encoge la pantalla. Se lee al empezar cada captura.
        Squeeze.enabled = !paused && f(c, "telon_squeeze_on") >= 0.5f;
        Squeeze.assist = !paused && f(c, "telon_squeeze_assist") >= 0.5f;
        Squeeze.size = f(c, "telon_squeeze_size") / 100f;
        Squeeze.left = f(c, "telon_squeeze_left");
        Squeeze.speed = f(c, "telon_squeeze_speed");
        Squeeze.frame = f(c, "telon_squeeze_frame") >= 0.5f;
        Squeeze.color = Math.round(f(c, "telon_squeeze_color"));
        Squeeze.geminiSize = f(c, "telon_gemini_size") / 100f;
        Squeeze.geminiSpeed = f(c, "telon_gemini_speed");
        Squeeze.geminiGlow = f(c, "telon_gemini_glow");
        Squeeze.geminiSpin = f(c, "telon_gemini_spin");
        Squeeze.geminiColors = Math.round(f(c, "telon_gemini_colors"));
    }

    /** Valor de un ajuste (de la memoria si ya se leyó; si no, del proveedor). */
    static float get(Context c, String key) {
        Map<String, String> m = cache;
        return value(c, key, m != null ? m : read(c));
    }

    /** En la app de ajustes: siempre del proveedor, sin memoria. */
    static float fresh(Context c, String key) {
        return value(c, key, read(c));
    }

    /**
     * Interruptor de función al cargar SystemUI, antes de que exista su Application: se usa el
     * contexto del sistema. Si no se puede leer, vale lo de por defecto.
     */
    /** Contexto del proceso al cargar (antes de que exista su Application), o null. */
    public static Context systemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (thread != null) return (Context) thread.getClass().getMethod("getSystemContext").invoke(thread);
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static boolean on(String key) {
        Context c = null;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) c = (Context) app;
            if (c == null) {
                Object thread = at.getMethod("currentActivityThread").invoke(null);
                if (thread != null) c = (Context) thread.getClass().getMethod("getSystemContext").invoke(thread);
            }
        } catch (Throwable ignored) {
        }
        if (c == null) return (Float) item(key)[4] >= 0.5f;
        if (cache == null) cache = read(c);
        return get(c, key) >= 0.5f;
    }

    /** Interruptor leído con el contexto propio del proceso enganchado (el que el proveedor acepta). */
    public static boolean on(Context c, String key) {
        cache = read(c);
        return get(c, key) >= 0.5f;
    }

    private static float f(Context c, String key) {
        return value(c, key, cache);
    }

    private static Map<String, String> read(Context c) {
        return com.icehome.up.TuneStore.read(c);           // con copia por si la app no contesta (#66)
    }

    private static Object[] item(String key) {
        for (Object[] it : ITEMS) if (it[0].equals(key)) return it;
        throw new IllegalArgumentException(key);
    }

    private static float value(Context c, String key, Map<String, String> saved) {
        Object[] it = item(key);
        float def = (Float) it[4];
        try {
            String v = saved == null ? null : saved.get(key);
            if (v == null && c != null) v = Settings.Global.getString(c.getContentResolver(), key);
            if (v != null) return Math.max((Float) it[2], Math.min((Float) it[3], Float.parseFloat(v.trim())));
        } catch (Throwable ignored) {
        }
        return def;
    }

    private Tune() {
    }
}
