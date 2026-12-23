package com.icehome.up.cc;

import android.content.Context;
import android.provider.Settings;

/**
 * Ajustes del cristal que se pueden cambiar sin recompilar (app de ajustes o
 * "settings put global kashiplus_... valor"). Los lee SystemUI cada vez que se abre el centro
 * de control.
 */
public final class Tune {

    /** Clave, nombre, mínimo, máximo, por defecto, decimales (-1 = interruptor), explicación. */
    public static final Object[][] ITEMS = {
            {"#", "General"},
            {"kashiplus_cc_on", "Cristal del centro de control", 0f, 1f, 1f, -1, "Las tarjetas y botones del centro de control pasan a ser cristal líquido. Probado con el centro de control iOS de ModsCenter y con el de HyperOS."},
            {"#", "Interior del cristal"},
            {"kashiplus_cc_blur", "Desenfoque", 0f, 40f, 8f, 0, "Cuánto se desenfoca lo que se ve a través de las piezas, en dp."},
            {"kashiplus_cc_sat", "Saturación de las tarjetas", 0.5f, 2.5f, 1.3f, 2, "Intensidad de los colores que se ven a través de las tarjetas grandes. 1 = sin cambio."},
            {"kashiplus_cc_sat_button", "Saturación de los botones", 0.5f, 2.5f, 1.2f, 2, "Lo mismo para los botones redondos y pequeños."},
            {"kashiplus_cc_tone", "Brillo del cristal", 0.6f, 1.5f, 1.1f, 2, "Más de 1 aclara el cristal; menos de 1 lo oscurece."},
            {"kashiplus_cc_white", "Velo blanco", 0f, 0.7f, 0.03f, 2, "Capa blanca muy sutil sobre el cristal, para que se lea mejor el texto sobre fondos oscuros."},
            {"kashiplus_cc_env_tint", "Tinte del entorno", 0f, 1f, 0f, 2, "El velo toma el color medio de lo que hay detrás en vez de blanco, como en iOS 26. 0 = velo blanco."},
            {"kashiplus_cc_gloss", "Reflejo superior", 0f, 160f, 34f, 0, "Reflejo suave de luz en la parte de arriba de cada pieza, como el brillo de una gota. 0 lo quita."},
            {"kashiplus_cc_magnify", "Efecto lupa", 0f, 0.12f, 0.04f, 3, "Aumento de lo que se ve por el centro de la pieza, como una lente gruesa."},
            {"#", "Refracción del borde"},
            {"kashiplus_cc_refr", "Refracción", 0f, 80f, 20f, 0, "Cuánto se dobla lo de detrás en el borde de cada pieza, en dp. Es la lente de AndroidLiquidGlass."},
            {"kashiplus_cc_refr_h", "Ancho de la refracción", 0f, 60f, 14f, 0, "Hasta dónde llega la refracción desde el borde hacia dentro, en dp. En los botones pequeños se limita sola."},
            {"kashiplus_cc_chroma", "Dispersión de color", 0f, 3f, 1f, 2, "Separación de colores tipo arcoíris en las esquinas, como en un prisma. 0 la quita."},
            {"kashiplus_cc_bevel", "Lente plana (estilo iOS 26)", 0f, 1f, 0f, 2, "Forma de la lente del borde. 0 = curva redonda de siempre; 1 = el centro de la pieza queda plano (sin deformar) y toda la curva se concentra pegada al borde, como en iOS 26. Con 1 conviene subir la refracción."},
            {"#", "Borde y línea de luz"},
            {"kashiplus_cc_edge", "Grosor del borde brillante", 0f, 16f, 4f, 1, "Ancho del borde iluminado de cada pieza, en dp. 0 lo quita."},
            {"kashiplus_cc_edge_over", "Borde teñido con el fondo", 0f, 10f, 3.5f, 1, "El borde brillante toma el color de lo que hay justo fuera de la pieza, hasta esta distancia en dp. Más distancia, más color de fuera en el borde."},
            {"kashiplus_cc_edge_sat", "Intensidad del tinte del borde", 0f, 1.5f, 0.4f, 2, "Cuánta saturación tiene ese color en el borde."},
            {"kashiplus_cc_rim", "Grosor de la línea de luz", 0f, 2.5f, 0.69f, 2, "La línea brillante que recorre el borde, en dp."},
            {"kashiplus_cc_rim_gain", "Intensidad de la línea de luz", 0f, 2.5f, 1f, 2, "Brillo de esa línea. 0 la quita."},
            {"kashiplus_cc_rim_sym", "Luz del canto arriba y abajo", 0f, 1f, 0f, 2, "0 = la luz del canto viene de arriba a la izquierda, como HyperOS. 1 = brilla igual arriba y abajo, como iOS 26."},
            {"kashiplus_cc_fresnel", "Contorno blanco fino", 0f, 2f, 0f, 2, "Un hilo blanco muy fino que rodea toda la pieza, más fuerte en el lado que mira a la luz y algo más suave en el contrario. 0 lo quita."},
            {"kashiplus_cc_hairline", "Hilo oscuro del canto", 0f, 1f, 0f, 2, "Una línea oscura muy fina en el borde de fuera de cada pieza, justo por fuera de la línea de luz, como en iOS 26. Hace que el cristal se recorte nítido sobre cualquier fondo. 0 la quita."},
            {"kashiplus_cc_shade", "Sombra interior", 0f, 0.4f, 0f, 2, "Sombra suave por dentro del borde de abajo, para que el cristal parezca grueso. 0 la quita."},
            {"kashiplus_cc_depth", "Borde en cúpula", 0f, 2f, 0f, 2, "La lente del borde se curva como una cúpula: lo de detrás se abre hacia fuera desde el centro. 0 la quita."},
            {"kashiplus_cc_touch", "Respuesta al dedo", 0f, 1.5f, 1f, 2, "Al tocar una pieza, la luz del borde se aviva junto al dedo y el cristal se hunde un poco. 0 lo quita."},
            {"#", "Calidad y fluidez"},
            {"kashiplus_cc_quality", "Calidad del fondo del cristal", 0f, 2f, 1f, 0, "Resolución del fondo que se ve a través del cristal: 0 baja (más rápido), 1 media, 2 alta (más nítido, gasta más). Se nota en la próxima captura."},
            {"kashiplus_cc_fps", "Fluidez del cristal (FPS)", 15f, 120f, 60f, 0, "Cuántas veces por segundo se redibuja el cristal de la notificación mientras se mueve. Menos gasta menos, pero el cristal va algo por detrás."},
            {"#", "Fondo"},
            {"kashiplus_cc_dim", "Oscurecer el fondo", 0f, 0.7f, 0.5f, 2, "Cuánto se oscurece la pantalla detrás del centro de control."},
            {"kashiplus_cc_bg_blur", "Desenfoque del fondo", 0f, 1.5f, 1f, 2, "Cuánto se desenfoca la pantalla detrás del centro de control. 1 = como HyperOS, 0 = sin desenfoque."},
            {"#", "Fichas sin cristal"},
            {"kashiplus_cc_outline", "Borde de luz con el cristal apagado", 0f, 2f, 1f, 2, "Con el cristal del centro de control apagado, un borde fino de luz alrededor de las fichas, como en ColorOS. 1 = normal; más, más brillante; 0 lo quita, y con él el material."},
            {"kashiplus_cc_material", "Tinte de las fichas con el cristal apagado", 0f, 5f, 1f, 0, "Qué tinte pone HyperOS al fondo de las fichas cuando el cristal está apagado (con el borde de luz encendido). De serie deja el tuyo; Extrafino es el de las notificaciones."},
            {"#", "Apertura ColorOS"},
            {"kashiplus_cc_coloros", "Apertura en ola, como ColorOS", 0f, 1f, 0f, -1, "Al abrir el centro de control y las notificaciones, las filas aparecen en ola de arriba abajo con los muelles de ColorOS 16, y el fondo del centro de control se desenfoca enseguida."},
            {"kashiplus_cc_coloros_stag", "Ritmo de la ola", 200f, 900f, 450f, 0, "Cuánto tarda cada fila respecto a la de encima. Menos = la ola se nota más y tarda más; más = filas casi a la vez. 450 = ColorOS."},
            {"kashiplus_cc_coloros_speed", "Velocidad de las filas", 0.5f, 2f, 1f, 2, "Lo rápido que aparecen las filas. 1 = ColorOS; menos, más lento; más, más rápido."},
            {"kashiplus_cc_coloros_bounce", "Rebote de las filas", 0f, 2.5f, 1f, 2, "Cuánto se pasan las filas antes de quedarse en su sitio. 1 = ColorOS; 0 lo quita."},
            {"kashiplus_cc_coloros_trap", "Efecto trapecio", 0f, 2f, 1f, 2, "Lo pequeñas que empiezan las filas, sobre todo las de abajo: es lo que forma el trapecio. 1 = ColorOS; 0 lo quita."},
            {"kashiplus_cc_coloros_finger", "Seguir el dedo al abrir", 0f, 2f, 1f, 2, "Cuánto baja el centro de control con el dedo mientras lo abres. 1 = ColorOS; 0 lo deja fijo."},
            {"kashiplus_cc_coloros_drop", "Caída de las filas", 0f, 40f, 20f, 0, "Cuánto más arriba empieza cada fila respecto a la de encima, en dp (en el centro de control; en las notificaciones, la caída de cada tarjeta). ColorOS usa 20."},
            {"kashiplus_cc_coloros_blur", "Desenfoque de las filas", 0f, 12f, 0f, 0, "Las filas entran desenfocadas y se aclaran, en dp. ColorOS no lo lleva (0). Gasta mucho en móviles modestos: puede dar tirones."},
            {"kashiplus_cc_coloros_zoom", "Profundidad del fondo", 0f, 40f, 20f, 0, "Cuánto se encoge el fondo desenfocado (el reflejo de las texturas avanzadas de HyperOS) al abrir el centro de control o las notificaciones. ColorOS usa 10 y HyperOS 7,5; 0 lo quita."},
            {"kashiplus_cc_coloros_bg", "Tiempo del encogido del fondo", 0.2f, 1.2f, 0.55f, 2, "Segundos que tarda el fondo en encogerse al abrir. Más = más lento y suave. ColorOS usa 0,35."},
            {"kashiplus_cc_coloros_back", "Desenfoque del fondo al abrir", 0.1f, 1f, 0.75f, 2, "Cuánto se desenfoca el fondo al abrir el centro de control o las notificaciones. 1 = lo de HyperOS; menos, más nítido."},
            {"kashiplus_cc_coloros_dim", "Oscurecer el fondo al abrir", 0f, 0.9f, 0.4f, 2, "Cuánto se oscurece el fondo desenfocado al abrir el centro de control o las notificaciones. 0 lo quita."},
    };

    static volatile boolean ccOn = true;
    static volatile float ccBlur = 8f, sat = 1.3f, satButton = 1.2f, tone = 1.1f, white = 0.03f, envTint = 0f,
            gloss = 34f, edge = 4f, edgeOver = 3.5f, edgeSat = 0.4f, magnify = 0.04f,
            rim = 0.69f, rimGain = 1f, dim = 0.5f, refr = 20f, refrH = 14f, chroma = 1f, fps = 60f,
            bevel = 0f, rimSym = 0f, fresnel = 0f, hairline = 0f, touch = 1f, shade = 0f, depth = 0f, bgBlur = 1f, outline = 1f;
    static volatile int material = 1;
    static volatile int quality = 1;
    static volatile boolean coloros = false;
    static volatile float colorosStag = 450f, colorosDrop = 20f, colorosBlur = 0f, colorosZoom = 20f,
            colorosSpeed = 1f, colorosBounce = 1f, colorosTrap = 1f, colorosFinger = 1f, colorosBg = 0.55f, colorosDim = 0.4f, colorosBack = 0.75f;

    /** Valores guardados por la app (vía PrefsProvider); si no, "settings put global". */
    private static java.util.Map<String, String> read(Context c) {
        return com.icehome.up.TuneStore.read(c);           // con copia por si la app no contesta (#66)
    }

    static float get(Context c, String key) {
        return get(c, key, read(c));
    }

    /** Interruptor de función al arrancar la interfaz del sistema (con su contexto propio). */
    public static boolean on(Context c, String key) {
        return get(c, key) >= 0.5f;
    }

    private static float get(Context c, String key, java.util.Map<String, String> saved) {
        for (Object[] it : ITEMS) {
            if (!it[0].equals(key)) continue;
            float def = (Float) it[4];
            try {
                String v = saved.get(key);
                if (v == null) v = Settings.Global.getString(c.getContentResolver(), key);
                if (v != null) return Math.max((Float) it[2], Math.min((Float) it[3], Float.parseFloat(v.trim())));
            } catch (Throwable ignored) {
            }
            return def;
        }
        return 0f;
    }

    /** Relee todo (en SystemUI, al abrir el centro de control o al cambiar un ajuste). */
    static void load(Context c) {
        java.util.Map<String, String> m = read(c);
        load(c, m);
    }

    private static void load(Context c, java.util.Map<String, String> saved) {
        ccOn = get(c, "kashiplus_cc_on", saved) >= 0.5f;
        ccBlur = get(c, "kashiplus_cc_blur", saved);
        sat = get(c, "kashiplus_cc_sat", saved);
        satButton = get(c, "kashiplus_cc_sat_button", saved);
        tone = get(c, "kashiplus_cc_tone", saved);
        white = get(c, "kashiplus_cc_white", saved);
        envTint = get(c, "kashiplus_cc_env_tint", saved);
        gloss = get(c, "kashiplus_cc_gloss", saved);
        edge = get(c, "kashiplus_cc_edge", saved);
        edgeOver = get(c, "kashiplus_cc_edge_over", saved);
        edgeSat = get(c, "kashiplus_cc_edge_sat", saved);
        magnify = get(c, "kashiplus_cc_magnify", saved);
        rim = get(c, "kashiplus_cc_rim", saved);
        rimGain = get(c, "kashiplus_cc_rim_gain", saved);
        dim = get(c, "kashiplus_cc_dim", saved);
        bgBlur = get(c, "kashiplus_cc_bg_blur", saved);
        refr = get(c, "kashiplus_cc_refr", saved);
        refrH = get(c, "kashiplus_cc_refr_h", saved);
        chroma = get(c, "kashiplus_cc_chroma", saved);
        bevel = get(c, "kashiplus_cc_bevel", saved);
        fresnel = get(c, "kashiplus_cc_fresnel", saved);
        rimSym = get(c, "kashiplus_cc_rim_sym", saved);
        hairline = get(c, "kashiplus_cc_hairline", saved);
        shade = get(c, "kashiplus_cc_shade", saved);
        touch = get(c, "kashiplus_cc_touch", saved);
        depth = get(c, "kashiplus_cc_depth", saved);
        quality = Math.round(get(c, "kashiplus_cc_quality", saved));
        fps = get(c, "kashiplus_cc_fps", saved);
        outline = get(c, "kashiplus_cc_outline", saved);
        material = Math.round(get(c, "kashiplus_cc_material", saved));
        coloros = get(c, "kashiplus_cc_coloros", saved) >= 0.5f;
        colorosStag = get(c, "kashiplus_cc_coloros_stag", saved);
        colorosDrop = get(c, "kashiplus_cc_coloros_drop", saved);
        colorosBlur = get(c, "kashiplus_cc_coloros_blur", saved);
        colorosZoom = get(c, "kashiplus_cc_coloros_zoom", saved);
        colorosSpeed = get(c, "kashiplus_cc_coloros_speed", saved);
        colorosBounce = get(c, "kashiplus_cc_coloros_bounce", saved);
        colorosTrap = get(c, "kashiplus_cc_coloros_trap", saved);
        colorosFinger = get(c, "kashiplus_cc_coloros_finger", saved);
        colorosBg = get(c, "kashiplus_cc_coloros_bg", saved);
        colorosBack = get(c, "kashiplus_cc_coloros_back", saved);
        colorosDim = get(c, "kashiplus_cc_coloros_dim", saved);
    }

    private Tune() {
    }
}
