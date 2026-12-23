package com.icehome.up;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Apps excluidas del genio: se abren y se cierran con la animación normal de HyperOS.
 * <p>
 * Sirve para juegos, la cámara o apps de vídeo, donde lo que quieres es que la app salga ya, sin
 * adornos. Se guarda en un solo ajuste de texto con los paquetes separados por comas
 * ({@code com.android.camera,com.whatsapp}), y llega al launcher igual que los demás ajustes.
 */
public final class Exclude {

    /** Clave del ajuste. No está en Tune.ITEMS porque no es un número. */
    public static final String KEY = "icehome_exclude";

    /** Lo que usa el launcher. Se sustituye entero al recargar, así no hace falta sincronizar hilos. */
    static volatile Set<String> genie = Collections.emptySet();

    /** Lee el texto guardado (null = ninguna). */
    public static Set<String> parse(String saved) {
        Set<String> out = new HashSet<>();
        if (saved == null) return out;
        for (String p : saved.split(",")) {
            p = p.trim();
            if (valid(p)) out.add(p);
        }
        return out;
    }

    /** El texto que se guarda. */
    static String join(Set<String> pkgs) {
        StringBuilder b = new StringBuilder();
        for (String p : pkgs) {
            if (!valid(p)) continue;
            if (b.length() > 0) b.append(',');
            b.append(p);
        }
        return b.toString();
    }

    /**
     * Un nombre de paquete normal: letras, números, puntos y guiones bajos. Así un archivo de
     * ajustes importado o tocado a mano no puede meter nada raro.
     */
    static boolean valid(String p) {
        if (p == null || p.isEmpty() || p.length() > 200) return false;
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '.' || c == '_')) return false;
        }
        return true;
    }

    /**
     * Pausa (el tile de los ajustes rápidos): mientras está puesta, todas las apps van sin genio.
     * Es como excluirlas todas a la vez, así que se aplica al momento sin reiniciar el launcher.
     */
    static volatile boolean paused;

    /** ¿Esta app va sin genio? */
    static boolean genie(String pkg) {
        return paused || (pkg != null && genie.contains(pkg));
    }

    /**
     * Apps protegidas contra capturas (FLAG_SECURE: bancos, gestores de contraseñas…), aprendidas
     * al capturarlas (la captura avisa). Sus capturas salen negras: el genio enseñaba una pastilla
     * negra. Solo en memoria, con la hora en que se vio.
     * <p>
     * La protección es de una pantalla, no de toda la app: Instagram, la Galería o Seguridad solo
     * protegen algunas (mensajes efímeros, álbum privado, bloqueo de apps). Antes, con ver una vez
     * una de esas pantallas, la app se quedaba sin genio hasta reiniciar el launcher (#88). Ahora
     * la marca se borra en cuanto una captura de esa app sale bien (la del gesto de cerrar, que se
     * hace siempre) y caduca a los {@link #SECURE_MS}.
     */
    private static final java.util.Map<String, Long> secure = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long SECURE_MS = 5 * 60_000L;

    static boolean secure(String pkg) {
        if (pkg == null || secure.isEmpty()) return false;
        Long at = secure.get(pkg);
        if (at == null) return false;
        if (android.os.SystemClock.uptimeMillis() - at > SECURE_MS) {
            secure.remove(pkg);                             // caducada: se vuelve a probar con genio
            return false;
        }
        return true;
    }

    static void markSecure(String pkg) {
        if (pkg != null && secure.put(pkg, android.os.SystemClock.uptimeMillis()) == null) {
            Log.i("genio: " + pkg + " está protegida contra capturas, irá sin genio");
        }
    }

    /** Una captura de esta app ha salido bien: ya no enseña una pantalla protegida. */
    static void clearSecure(String pkg) {
        if (pkg != null && !secure.isEmpty() && secure.remove(pkg) != null) {
            Log.i("genio: " + pkg + " ya no está protegida, vuelve el genio");
        }
    }

    /** ¿Hay algo que mirar? (para no buscar el paquete de la ventana si no hace falta) */
    static boolean any() {
        return paused || !genie.isEmpty();
    }

    private Exclude() {
    }
}
