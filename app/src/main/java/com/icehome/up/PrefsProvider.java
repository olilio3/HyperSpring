package com.icehome.up;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

import java.util.Map;

/**
 * Expone los ajustes de la app (SharedPreferences), solo lectura, al launcher y a la interfaz del
 * sistema, y recibe de ellos las líneas del registro ({@code /log}) para verlas y copiarlas.
 */
public class PrefsProvider extends ContentProvider {

    public static final String AUTHORITY = "com.icehome.up.prefs";
    public static final Uri URI = Uri.parse("content://" + AUTHORITY + "/tune");
    public static final Uri LOG = Uri.parse("content://" + AUTHORITY + "/log");
    /** Estado que publican los procesos enganchados (p. ej. modo seguro del escritorio). */
    public static final Uri STATE = Uri.parse("content://" + AUTHORITY + "/state");
    private static final String STATE_PREFS = "state";
    public static final String PREFS = "tune";
    private static final String LOG_FILE = "registro.txt";
    private static final int LOG_KEEP = 300;
    private final java.util.ArrayDeque<String> log = new java.util.ArrayDeque<>();
    private boolean logLoaded;

    @Override
    public boolean onCreate() {
        return true;
    }

    /**
     * Paquetes que pueden leer los ajustes: los procesos enganchados (launcher, interfaz del
     * sistema y su plugin, app de capturas). La propia app también, claro.
     */
    private static final java.util.Set<String> READERS = new java.util.HashSet<>(java.util.Arrays.asList(
            Launchers.HYPEROS, Launchers.POCO, "com.android.systemui", "miui.systemui.plugin", "com.miui.screenshot"));

    /**
     * ¿Puede leer quien llama? El proveedor tiene que estar exportado (lo leen otros procesos),
     * pero eso dejaba que CUALQUIER app leyera los ajustes, el registro y, sobre todo, la lista de
     * apps sin genio, que dice qué apps tienes instaladas (por eso no va en los códigos HS1:).
     *
     * <p>Se mira el UID (el usuario de Linux de la app que llama), no el nombre de paquete que dice
     * traer: el UID lo pone el sistema y no se puede falsificar. Pasan la propia app, los procesos
     * del sistema (UID por debajo de 10000: system_server, shell…, que ya pueden leerlo todo) y
     * las apps de {@link #READERS}. Si algo falla al comprobarlo, no se deja leer: el proceso
     * enganchado usaría los valores por defecto, nunca se rompe nada.
     */
    private boolean trusted() {
        return trustedPackage(android.os.Binder.getCallingUid()) != null;
    }

    /** Resultado de comprobar un UID, guardado un rato para no repetir la consulta (se llama mucho). */
    private static final class Verdict {
        final String pkg; // paquete de READERS verificado, o null si no se fía
        final long until; // hasta cuándo vale (el launcher por defecto puede cambiar)

        Verdict(String pkg, long until) {
            this.pkg = pkg;
            this.until = until;
        }
    }

    private final java.util.concurrent.ConcurrentHashMap<Integer, Verdict> verdicts = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Devuelve el paquete de {@link #READERS} al que pertenece el UID, o null si no es de fiar.
     * Es la propia app y el sistema (UID bajo) cuentan como de fiar (se devuelve el nombre de la app).
     *
     * <p>Solo tener el nombre de paquete no basta: una app ajena podría instalarse como
     * {@code com.mi.android.globallauncher} o {@code miui.systemui.plugin} en una ROM que no los
     * traiga y leer los ajustes o escribir el registro. Por eso además se pide que sea una app del
     * sistema (también vale una actualizada desde Play). Solo para los launchers se admite, además,
     * que sea el launcher por defecto de ahora mismo: POCO Launcher suele instalarse desde Play y
     * no es "del sistema", pero si el usuario lo ha elegido como inicio es el de verdad.
     */
    private String trustedPackage(int uid) {
        if (uid == android.os.Process.myUid() || uid < android.os.Process.FIRST_APPLICATION_UID) return getContext().getPackageName();
        long now = android.os.SystemClock.elapsedRealtime();
        Verdict v = verdicts.get(uid);
        if (v != null && v.until > now) return v.pkg;
        String found = null;
        try {
            android.content.pm.PackageManager pm = getContext().getPackageManager();
            String[] pkgs = pm.getPackagesForUid(uid);
            if (pkgs != null) {
                for (String p : pkgs) {
                    if (!READERS.contains(p)) continue;
                    int fl = pm.getApplicationInfo(p, 0).flags;
                    boolean system = (fl & (android.content.pm.ApplicationInfo.FLAG_SYSTEM
                            | android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                    if (system || (Launchers.is(p) && isDefaultHome(pm, p))) {
                        found = p;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Si algo falla, no se fía: el proceso enganchado usa sus valores por defecto.
        }
        // Un "sí" vale 10 min; un "no" solo 30 s, por si el usuario cambia el launcher por defecto.
        verdicts.put(uid, new Verdict(found, now + (found != null ? 600_000L : 30_000L)));
        return found;
    }

    private static boolean isDefaultHome(android.content.pm.PackageManager pm, String pkg) {
        android.content.Intent home = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_HOME);
        android.content.pm.ResolveInfo r = pm.resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && pkg.equals(r.activityInfo.packageName);
    }

    /** Máximo de claves de estado distintas y tamaño de cada valor: un proceso enganchado roto no puede llenar el disco. */
    private static final int STATE_MAX_KEYS = 64;
    private static final int STATE_MAX_VALUE = 4096;

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        if (!trusted()) return new MatrixCursor(new String[]{"key", "value"});
        if ("state".equals(uri.getLastPathSegment())) {
            MatrixCursor c = new MatrixCursor(new String[]{"key", "value"});
            for (Map.Entry<String, ?> e : getContext().getSharedPreferences(STATE_PREFS, 0).getAll().entrySet()) {
                c.addRow(new Object[]{e.getKey(), String.valueOf(e.getValue())});
            }
            return c;
        }
        if ("log".equals(uri.getLastPathSegment())) {
            MatrixCursor c = new MatrixCursor(new String[]{"line"});
            synchronized (log) {
                loadLog();
                for (String l : log) c.addRow(new Object[]{l});
            }
            return c;
        }
        MatrixCursor c = new MatrixCursor(new String[]{"key", "value"});
        SharedPreferences p = getContext().getSharedPreferences(PREFS, 0);
        for (Map.Entry<String, ?> e : p.getAll().entrySet()) c.addRow(new Object[]{e.getKey(), String.valueOf(e.getValue())});
        // Marca de respuesta completa: sin ella, quien lee sabe que la lectura falló y usa su
        // copia en vez de los valores por defecto (ver TuneStore, #66).
        c.addRow(new Object[]{TuneStore.OK, "1"});
        return c;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues v) {
        // Solo el launcher y la interfaz del sistema escriben en el registro.
        // El nombre de paquete que llama se verifica contra su UID y su condición de app del sistema.
        int uid = android.os.Binder.getCallingUid();
        String from = uid == android.os.Process.myUid() ? null : trustedPackage(uid);
        boolean launcher = Launchers.is(from);
        // SystemUI, su complemento (centro de control) o un proceso con UID del sistema (en algunas
        // ROM SystemUI corre así: trustedPackage lo da por bueno con el nombre de esta app). Antes
        // solo valía «com.android.systemui» y las líneas de esos procesos se tiraban sin avisar: por
        // eso en «Copiar registro» no salía ninguna línea [sistema].
        boolean systemUid = uid != android.os.Process.myUid() && uid < android.os.Process.FIRST_APPLICATION_UID;
        boolean sysui = "com.android.systemui".equals(from) || "miui.systemui.plugin".equals(from) || systemUid;
        // La app de capturas solo puede decir que HyperSpring se ha cargado en ella (shot_seen).
        boolean shot = "com.miui.screenshot".equals(from);
        if (v == null || !(launcher || sysui || shot)) return null;
        if ("state".equals(uri.getLastPathSegment())) {
            String k = v.getAsString("key"), val = v.getAsString("value");
            if (k == null || k.length() > 64) return null;
            if (val != null && val.length() > STATE_MAX_VALUE) return null;
            if (shot && !"shot_seen".equals(k)) return null;
            SharedPreferences sp = getContext().getSharedPreferences(STATE_PREFS, 0);
            synchronized (log) {
                if (!sp.contains(k) && sp.getAll().size() >= STATE_MAX_KEYS) return null;
            }
            sp.edit().putString(k, val).apply();
            return uri;
        }
        if (shot || !"log".equals(uri.getLastPathSegment())) return null;
        String line = v.getAsString("line");
        if (line == null) return null;
        line = (launcher ? "[inicio] " : "[sistema] ") + line;
        synchronized (log) {
            loadLog();
            // Una línea de registro razonable cabe en 400 caracteres; lo demás se recorta.
            log.addLast(line.length() > 400 ? line.substring(0, 400) : line);
            // Cada origen (launcher, sistema) tiene garantizada la mitad: si no, las muchas líneas
            // del genio echaban del registro las de la pantalla de bloqueo y nunca se veían.
            while (log.size() > LOG_KEEP) {
                String tag = line.substring(0, line.indexOf(' ') + 1);
                int mine = 0;
                for (String l : log) if (l.startsWith(tag)) mine++;
                java.util.Iterator<String> it = log.iterator();
                boolean removed = false;
                if (mine > LOG_KEEP / 2) {
                    while (it.hasNext()) {
                        if (it.next().startsWith(tag)) {
                            it.remove();                        // la más vieja del mismo origen
                            removed = true;
                            break;
                        }
                    }
                }
                if (!removed) log.removeFirst();
            }
            saveLog();
        }
        return uri;
    }

    @Override
    public int delete(Uri uri, String s, String[] a) {
        // Borrar el registro solo desde la propia app («Acerca de → Registro → Borrar»).
        if (android.os.Binder.getCallingUid() != android.os.Process.myUid()) return 0;
        if (!"log".equals(uri.getLastPathSegment())) return 0;
        synchronized (log) {
            int n = log.size();
            log.clear();
            logLoaded = true;
            saveLog();
            return n;
        }
    }

    private void loadLog() {
        if (logLoaded) return;
        logLoaded = true;
        java.io.File f = new java.io.File(getContext().getFilesDir(), LOG_FILE);
        if (!f.exists()) return;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            for (String l; (l = r.readLine()) != null; ) log.addLast(l);
        } catch (java.io.IOException ignored) {
        }
        while (log.size() > LOG_KEEP) log.removeFirst();
    }

    private void saveLog() {
        java.io.File f = new java.io.File(getContext().getFilesDir(), LOG_FILE);
        try (java.io.FileWriter w = new java.io.FileWriter(f)) {
            for (String l : log) w.write(l + "\n");
        } catch (java.io.IOException ignored) {
        }
    }

    @Override
    public int update(Uri uri, ContentValues v, String s, String[] a) {
        return 0;
    }
}
