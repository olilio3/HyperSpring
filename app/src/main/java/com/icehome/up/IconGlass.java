package com.icehome.up;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

/**
 * Cristal líquido detrás de los iconos transparentes del escritorio.
 *
 * Los packs de iconos "de cristal" traen iconos con fondo transparente (esmerilado, con su propio
 * canto y brillo): sobre el fondo de pantalla se ven vacíos. Aquí se les pone detrás el mismo
 * cristal que llevan las carpetas ({@link GlassFolder.Glass}), pero en modo {@code bodyOnly}: solo
 * el cuerpo (el fondo de pantalla doblado por la lente), sin velo, brillo ni canto de luz, porque
 * el icono ya trae los suyos y saldrían dos bordes.
 *
 * Cómo funciona:
 *  - Solo iconos de app ({@code ShortcutIcon}) que estén en el escritorio: se descartan el dock,
 *    las carpetas, el cajón de apps y cualquier ventana que no sea la principal.
 *  - Se decide una vez por Drawable si el icono es "transparente de verdad" (ver {@link #analyze}).
 *    Un icono opaco no cuesta nada: ni cristal ni seguimiento.
 *  - El cristal no va en el overlay de la vista (taparía el icono) sino como FONDO de la vista de
 *    imagen del icono: se dibuja antes que el icono.
 */
final class IconGlass {

    /** El getIconImageView de la clase de cada icono (caché por clase). */
    private static final Map<Class<?>, Method> IMAGE_GETTER = new java.util.HashMap<>();

    /**
     * La vista de la imagen del icono. En el launcher de Kashi, ShortcutIcon NO hereda de
     * com.miui.home.ItemIcon (las carpetas sí): llamar al método de ItemIcon con un ShortcutIcon
     * fallaba («Expected receiver of type ItemIcon») y el cristal nunca se ponía (3.10.19-21).
     * Se busca el método en la clase del propio icono.
     */
    private static View iconImage(View icon) throws Exception {
        Class<?> k = icon.getClass();
        Method m;
        if (IMAGE_GETTER.containsKey(k)) {
            m = IMAGE_GETTER.get(k);
        } else {
            // Puede no ser público o estar en una clase madre: se busca entre los declarados.
            m = null;
            for (Class<?> c = k; c != null && m == null && !c.getName().startsWith("android."); c = c.getSuperclass()) {
                for (Method x : XposedHelpers.declaredMethods(c)) {
                    if (x.getName().equals("getIconImageView") && x.getParameterCount() == 0) {
                        x.setAccessible(true);
                        m = x;
                        break;
                    }
                }
            }
            IMAGE_GETTER.put(k, m);                     // null también se guarda: no se busca otra vez
            Log.i("cristal en iconos: imagen de " + simple(k) + (m != null ? " con getIconImageView"
                    : " buscando la ImageView más grande (no hay getIconImageView)"));
        }
        if (m != null) {
            Object v = m.invoke(icon);
            if (v instanceof View) return (View) v;
        }
        return biggestImage(icon, 0);
    }

    /** La ImageView más grande dentro del icono (la del dibujo; las pequeñas son avisos o marcas). */
    private static View biggestImage(View v, int depth) {
        if (v instanceof ImageView && depth > 0) return v;
        if (!(v instanceof android.view.ViewGroup) || depth > 3) return null;
        android.view.ViewGroup g = (android.view.ViewGroup) v;
        View best = null;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = biggestImage(g.getChildAt(i), depth + 1);
            if (c != null && (best == null || c.getWidth() * c.getHeight() > best.getWidth() * best.getHeight())) best = c;
        }
        return best;
    }
    private static Class<?> shortcutIcon;
    private static boolean installed;

    /**
     * Veredicto "está en el escritorio" de cada icono. Clave: la vista (débil); valor: un Boolean,
     * que no retiene nada.
     */
    private static final Map<View, Boolean> DESKTOP = new WeakHashMap<>();
    /** Resultado del análisis por Drawable (identidad). El valor no guarda el Drawable. */
    private static final Map<Drawable, Info> INFOS = new WeakHashMap<>();

    // Contadores para una sola línea de registro, la primera vez que hay muestra suficiente.
    private static int seen, glassy;
    /** Lente de los iconos respecto a la de las carpetas, y su separación de colores. */
    static final float ICON_LENS = 0.45f, ICON_CHROMA = 0f;

    // ---- Diagnóstico (3.10.21): en el launcher de Kashi con el tema Super26 no salía el cristal y
    // el registro no decía en qué paso se quedaba. Se cuentan los pasos y, a los 8 s del primer
    // icono, se anota un resumen una sola vez; además, los primeros iconos se describen.
    private static int nApply, nDesk, nNotDesk, nUnmeasured, nNoImage, nCreated, nDraw, nNoDrawable;
    private static boolean summaryPosted;
    private static int described;

    private static void summaryLater(View v) {
        if (summaryPosted) return;
        summaryPosted = true;
        v.postDelayed(new Runnable() {
            @Override
            public void run() {
                Log.i("cristal en iconos (resumen): iconos vistos " + nApply + ", escritorio sí/no/sin medir "
                        + nDesk + "/" + nNotDesk + "/" + nUnmeasured + ", sin ImageView " + nNoImage
                        + ", fondos puestos " + nCreated + ", dibujos del fondo " + nDraw + " (sin imagen "
                        + nNoDrawable + "), analizados " + seen + " (transparentes " + glassy + ")");
            }
        }, 8000);
    }

    /** Describe un icono (sus padres, su imagen y su fondo) para los primeros, en el registro. */
    private static void describe(View icon, int verdict) {
        if (described >= 3) return;
        described++;
        StringBuilder b = new StringBuilder("cristal en iconos: icono ").append(simple(icon.getClass()))
                .append(" escritorio=").append(verdict).append(", padres ");
        Object p = icon.getParent();
        for (int i = 0; i < 8 && p instanceof View; i++) {
            b.append(simple(p.getClass())).append(i < 7 ? " < " : "");
            p = ((View) p).getParent();
        }
        try {
            View bg = iconImage(icon);
            b.append("; imagen ").append(bg == null ? "null" : simple(bg.getClass()));
            if (bg instanceof ImageView) {
                Drawable d = ((ImageView) bg).getDrawable();
                b.append(", dibujo ").append(d == null ? "null" : simple(d.getClass()))
                        .append(", fondo ").append(bg.getBackground() == null ? "null" : simple(bg.getBackground().getClass()))
                        .append(", ").append(bg.getWidth()).append('x').append(bg.getHeight());
            }
        } catch (Throwable t) {
            b.append("; imagen: ").append(t);
        }
        Log.i(b.toString());
    }
    private static boolean logged;

    // Imagen pequeña reutilizada para analizar los iconos (solo se usa en el hilo principal).
    private static final int N = 64;
    private static Bitmap probe;
    private static Canvas probeCanvas;
    private static final int[] px = new int[N * N];

    /** Qué tiene un icono: si es transparente y dónde está su contenido (relativo al Drawable, 0..1). */
    private static final class Info {
        final boolean transparent;
        final float x0, y0, x1, y1;
        /** Radio de las esquinas como fracción del lado corto de la caja. */
        final float radiusRel;

        Info(boolean transparent, float x0, float y0, float x1, float y1, float radiusRel) {
            this.transparent = transparent;
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
            this.radiusRel = radiusRel;
        }
    }

    private static final Info OPAQUE = new Info(false, 0f, 0f, 1f, 1f, 0f);
    /** El dibujo salió vacío (el icono aún no estaba cargado): se vuelve a mirar más tarde. */
    private static final Info EMPTY = new Info(false, 0f, 0f, 1f, 1f, 0f);
    /** Iconos rechazados ya anotados en el registro (los primeros, para ajustar el umbral). */
    private static int rejectNoted;

    static void install(ClassLoader cl) throws NoSuchMethodException {
        if (installed) return;
        // Son clases del launcher: POCO Launcher las tiene con el mismo paquete que HyperOS.
        String pkg = Launchers.HYPEROS;
        shortcutIcon = XposedHelpers.findClassIfExists(pkg + ".launcher.ShortcutIcon", cl);
        if (shortcutIcon == null) throw new IllegalStateException("no se encuentra ShortcutIcon");
        // La imagen del icono se busca en cada clase de icono al verla (ver iconImage).
        // Como en GlassFolder: el fondo de pantalla se desplaza al cambiar de página y hay que saberlo.
        GlassFolder.trackOffsets();

        final Class<?> si = shortcutIcon;
        // Un solo hook por método. El hook va en el método de la clase más baja que lo declare
        // (puede estar en ItemIcon y no en ShortcutIcon), y se filtra por instanceof.
        XC_MethodHook attach = new XC_MethodHook() {
            @Override
            protected boolean skip(Object thisObject) {
                return !si.isInstance(thisObject);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    final View icon = (View) p.thisObject;
                    // Con el árbol ya montado, igual que las carpetas: se aplica en el siguiente turno.
                    icon.post(new Runnable() {
                        @Override
                        public void run() {
                            apply(icon, true);
                        }
                    });
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        };
        // El launcher de Kashi no redefine onAttachedToWindow en sus iconos (3.10.19 no se instalaba
        // por eso): entonces se engancha el de View, que es el que corre. skip() lo deja en una
        // comprobación de tipo para todas las demás vistas, y entrar en la ventana no es por fotograma.
        if (!hookDeclared(si, "onAttachedToWindow", 0, attach)) {
            XposedBridge.hookMethod(View.class.getDeclaredMethod("onAttachedToWindow"), attach);
            Log.i("cristal en iconos: onAttachedToWindow enganchado en View (el launcher no lo declara)");
        }
        boolean layout = hookDeclared(si, "onLayout", 5, new XC_MethodHook() {
            @Override
            protected boolean skip(Object thisObject) {
                return !si.isInstance(thisObject);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    apply((View) p.thisObject, false);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        });
        // Sin onLayout propio basta con entrar en la ventana (lo que cambia es que no se reintenta
        // si el icono aún no estaba medido): se anota para saberlo.
        if (!layout) Log.i("cristal en iconos: sin onLayout en el icono, solo al entrar en la ventana");
        installed = true;
        Log.i("cristal en iconos transparentes activo");
    }

    /**
     * Engancha el método (nombre y número de parámetros) en la primera clase, subiendo desde
     * {@code start}, que lo declare. Se listan con declaredMethods (ver CLAUDE.md) y se para al
     * llegar a las clases de Android. Devuelve false si ninguna del launcher lo declara.
     */
    private static boolean hookDeclared(Class<?> start, String name, int params, XC_MethodHook hook) {
        for (Class<?> c = start; c != null && !c.getName().startsWith("android."); c = c.getSuperclass()) {
            for (Method m : XposedHelpers.declaredMethods(c)) {
                if (m.getName().equals(name) && m.getParameterCount() == params) {
                    XposedBridge.hookMethod(m, hook);
                    return true;
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ aplicar

    /** Decide si el icono está en el escritorio y, si sí, le pone (una vez) el fondo de cristal. */
    private static void apply(final View icon, boolean attached) {
        try {
            nApply++;
            summaryLater(icon);
            Boolean d = DESKTOP.get(icon);
            // Se vuelve a decidir al entrar en la ventana (puede haber cambiado de sitio).
            if (d == null || attached) {
                int v = onDesktop(icon);
                if (v == 2) {                    // todavía sin medir: se reintenta en el próximo onLayout
                    nUnmeasured++;
                    return;
                }
                d = v == 1;
                if (d) nDesk++; else nNotDesk++;
                describe(icon, v);
                DESKTOP.put(icon, d);
            }
            View bg = iconImage(icon);
            if (!(bg instanceof ImageView)) {
                // En el launcher de Kashi el icono no lleva una ImageView: lo dibuja él mismo. El
                // cristal va entonces de fondo del propio icono, en su cuadrado (getIconBounds).
                nNoImage++;
                bg = icon;
            }
            Drawable cur = bg.getBackground();
            if (cur instanceof Bg) {
                ((Bg) cur).active = d;
                if (attached) ((Bg) cur).reanalyze();   // al volver a la ventana pudo cambiar el tema
                return;
            }
            if (!d) return;
            if (attached) {
                create(icon);
            } else if (!PENDING.containsKey(icon)) {
                // En onLayout poner un fondo pide otro layout: se hace después, no en mitad del layout.
                // PENDING evita encolar uno por cada onLayout mientras llega el turno.
                PENDING.put(icon, Boolean.TRUE);
                icon.post(new Runnable() {
                    @Override
                    public void run() {
                        PENDING.remove(icon);
                        create(icon);
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    /** Iconos con la creación del fondo ya encolada (clave débil, valor sin referencias). */
    private static final Map<View, Boolean> PENDING = new WeakHashMap<>();

    /** Pone el fondo de cristal en la vista de imagen del icono (si todavía no lo tiene). */
    private static void create(View icon) {
        try {
            View bg = iconImage(icon);
            if (!(bg instanceof ImageView)) bg = icon;          // ver apply: modo «icono entero»
            if (bg.getBackground() instanceof Bg) return;
            Bg w = new Bg(bg, bg.getBackground());
            bg.setBackground(w);
            nCreated++;
            // Después de setBackground: la vista le quita el callback al fondo anterior al cambiarlo.
            w.adopt();
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    /**
     * 1 = icono del escritorio, 0 = no, 2 = aún no se sabe (la ventana no está medida).
     * Se recorren los antecesores: cualquiera de dock, carpeta o cajón lo descarta; hace falta
     * además uno de Workspace o CellLayout. Se mira el nombre simple de la clase, sin paquete,
     * porque el paquete del launcher ("...home.folder...") confundiría con "Folder".
     */
    private static int onDesktop(View icon) {
        View root = icon.getRootView();
        int w = root.getWidth();
        if (w <= 0) return 2;
        // Solo la ventana principal (pantalla completa): el menú de atajos y los arrastres van en otras.
        if (w < icon.getResources().getDisplayMetrics().widthPixels * 0.9f) return 0;
        boolean ok = false;
        Object p = icon.getParent();
        for (int i = 0; i < 40 && p instanceof View; i++) {
            Class<?> k = p.getClass();
            String n = simple(k);
            if (n.endsWith("Hotseat") || n.contains("Folder") || n.contains("AllApps")
                    || n.contains("Drawer") || n.contains("AppsView")) return 0;
            for (Class<?> s = k; s != null && !s.getName().startsWith("android."); s = s.getSuperclass()) {
                if (simple(s).contains("RecyclerView")) return 0;
            }
            if (n.contains("Workspace") || n.contains("CellLayout")) ok = true;
            p = ((View) p).getParent();
        }
        return ok ? 1 : 0;
    }

    private static String simple(Class<?> k) {
        String n = k.getName();
        return n.substring(n.lastIndexOf('.') + 1);
    }

    // ------------------------------------------------------------------ análisis

    /**
     * Decide si el icono es transparente de verdad. Se dibuja el Drawable en una imagen de 64x64 y:
     *  1. Caja del contenido: la de los píxeles con alfa mayor que 16.
     *  2. Dentro de la caja, fracción de píxeles con alfa menor que 230. Si es 0,45 o más, es
     *     transparente (un icono opaco tiene casi todo con alfa 255; solo las esquinas redondeadas
     *     quedan fuera, y eso es poco).
     *  3. Radio de esquina, de la propia transparencia: en la diagonal desde la esquina superior
     *     izquierda de la caja, t es lo que se avanza por eje hasta el primer píxel con alfa mayor
     *     que 64. En una esquina redondeada de radio r, ese punto está a r(1 - 1/raíz2) por eje,
     *     así que r = t / (1 - 1/raíz2), unas 3,41 t. Limitado a la mitad del lado.
     * El Drawable se deja con los límites que tenía.
     */
    private static Info analyze(Drawable d) {
        try {
            if (probe == null) {
                probe = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888);
                probeCanvas = new Canvas(probe);
            }
            probe.eraseColor(0);
            Rect old = d.copyBounds();
            try {
                d.setBounds(0, 0, N, N);
                d.draw(probeCanvas);
            } finally {
                d.setBounds(old);
            }
            return stats(simple(d.getClass()));
        } catch (Throwable t) {
            XposedBridge.log(t);
            return OPAQUE;
        }
    }

    private static boolean wallpaperWatched;

    /**
     * Al cambiar el fondo de pantalla se vuelve a leer y se redibujan los cristales. Antes solo se
     * leía al analizar un icono o al abrir una carpeta: sin carpetas, los iconos seguían
     * refractando el fondo anterior hasta reiniciar el launcher (3.10.35).
     */
    @SuppressWarnings("deprecation")
    private static void watchWallpaper(android.content.Context c) {
        if (wallpaperWatched) return;
        wallpaperWatched = true;
        try {
            final android.content.Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            android.content.BroadcastReceiver r = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(android.content.Context ctx, android.content.Intent i) {
                    try {
                        GlassFolder.retune(app);
                    } catch (Throwable t) {
                        Log.e("cristal en iconos: fondo nuevo", t);
                    }
                }
            };
            android.content.IntentFilter f = new android.content.IntentFilter(android.content.Intent.ACTION_WALLPAPER_CHANGED);
            if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, android.content.Context.RECEIVER_EXPORTED);
            else app.registerReceiver(r, f);
        } catch (Throwable t) {
            Log.e("cristal en iconos: no se puede vigilar el fondo de pantalla", t);
        }
    }

    /** Cuadrado del dibujo dentro de un icono sin ImageView (getIconBounds, por clase). */
    private static final Map<Class<?>, Method> BOUNDS_GETTER = new java.util.HashMap<>();

    static boolean iconBounds(View icon, Rect out) {
        try {
            Class<?> k = icon.getClass();
            Method m;
            if (BOUNDS_GETTER.containsKey(k)) {
                m = BOUNDS_GETTER.get(k);
            } else {
                m = null;
                for (Class<?> c = k; c != null && m == null && !c.getName().startsWith("android."); c = c.getSuperclass()) {
                    for (Method x : XposedHelpers.declaredMethods(c)) {
                        if (x.getName().equals("getIconBounds") && x.getParameterCount() == 1
                                && x.getParameterTypes()[0] == Rect.class) {
                            x.setAccessible(true);
                            m = x;
                            break;
                        }
                    }
                }
                BOUNDS_GETTER.put(k, m);
                if (m == null) Log.w("cristal en iconos: " + simple(k) + " no tiene getIconBounds");
            }
            if (m == null) return false;
            out.setEmpty();
            m.invoke(icon, out);
            return !out.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Cuenta un análisis y anota el resumen la primera vez que hay 8. */
    private static void count(Info i) {
        seen++;
        if (i.transparent) glassy++;
        if (!logged && seen >= 8) {
            logged = true;
            Log.i("cristal en iconos: " + glassy + " transparentes de " + seen);
        }
    }

    /** Se está dibujando un icono para analizarlo: los fondos de cristal no se pintan. */
    private static boolean probing;
    private static boolean drawFailNoted;
    private static boolean probeFailNoted;

    /**
     * Como analyze, pero dibujando el icono entero (su cuadrado {@code r}) en la imagen de 64x64:
     * para los iconos que no tienen una ImageView con su dibujo.
     */
    private static Info analyzeView(View v, Rect r) {
        try {
            if (probe == null) {
                probe = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888);
                probeCanvas = new Canvas(probe);
            }
            probe.eraseColor(0);
            int save = probeCanvas.save();
            probing = true;
            try {
                probeCanvas.scale((float) N / r.width(), (float) N / r.height());
                probeCanvas.translate(-r.left, -r.top);
                v.draw(probeCanvas);
            } finally {
                probing = false;
                probeCanvas.restoreToCount(save);
            }
            return stats(simple(v.getClass()) + " (icono entero)");
        } catch (Throwable t) {
            // p. ej. imágenes HARDWARE, que no se pueden pintar en una imagen normal
            if (!probeFailNoted) {
                probeFailNoted = true;
                Log.e("cristal en iconos: no se pudo dibujar el icono para analizarlo", t);
            }
            return OPAQUE;
        }
    }

    /** Recuento de los píxeles de la imagen de prueba (ver analyze). */
    private static Info stats(String what) {
        {
            probe.getPixels(px, 0, N, 0, 0, N, N);
            int minX = N, minY = N, maxX = -1, maxY = -1;
            for (int y = 0; y < N; y++) {
                for (int x = 0; x < N; x++) {
                    if ((px[y * N + x] >>> 24) > 16) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
            if (maxX < 0) return EMPTY;                  // dibujo vacío: aún sin cargar
            int bw = maxX - minX + 1, bh = maxY - minY + 1;
            int thin = 0;
            for (int y = minY; y <= maxY; y++) {
                for (int x = minX; x <= maxX; x++) {
                    if ((px[y * N + x] >>> 24) < 230) thin++;
                }
            }
            float frac = (float) thin / (bw * bh);
            if (seen < 3) {
                Log.i("cristal en iconos: análisis de " + what + ": caja " + minX + "," + minY + "-"
                        + maxX + "," + maxY + " de " + N + ", semitransparente " + Math.round(frac * 100) + " %");
            }
            if (frac < 0.45f) {
                if (rejectNoted < 6) {
                    rejectNoted++;
                    Log.i("cristal en iconos: sin cristal " + what + ": caja " + minX + "," + minY + "-" + maxX + ","
                            + maxY + " de " + N + ", semitransparente " + Math.round(frac * 100) + " % (hace falta 45 %)");
                }
                return OPAQUE;
            }
            int side = Math.min(bw, bh);
            int t = side / 2;
            for (int k = 0; k < side; k++) {
                if ((px[(minY + k) * N + minX + k] >>> 24) > 64) {
                    t = k;
                    break;
                }
            }
            float r = Math.min(t * 3.41f, side / 2f);
            return new Info(true, (float) minX / N, (float) minY / N, (float) (maxX + 1) / N,
                    (float) (maxY + 1) / N, r / side);
        }
    }

    // ------------------------------------------------------------------ fondo

    /**
     * Fondo de la vista de imagen del icono: dibuja primero el fondo que ya tuviera (si tenía) y
     * después el cristal, y el icono se pinta encima. Si el Drawable del icono no es transparente
     * no dibuja nada ni se engancha a ningún seguimiento.
     *
     * Referencia débil a la vista: la vista lleva este Drawable como fondo, y que él la retuviera
     * a ella no hace falta.
     */
    private static final class Bg extends Drawable implements Drawable.Callback {
        /** La vista que lleva este fondo: la ImageView del icono, o el icono entero si no tiene. */
        private final WeakReference<View> viewRef;
        /** Sin ImageView: se analiza el icono dibujándolo y el cristal va en getIconBounds. */
        private final boolean whole;
        private final Drawable orig;
        boolean active = true;
        private GlassFolder.Glass glass;
        private WeakReference<Drawable> lastD = new WeakReference<>(null);
        private Info info;
        private boolean pending;
        /** Reintentos del análisis (modo entero); vuelve a 0 al volver a la ventana. */
        private int tries;
        /**
         * Hay que volver a mirar el icono (volvió a la ventana), pero mientras tanto se sigue
         * pintando con lo que se sabía: antes se borraba y el cristal parpadeaba (3.10.36).
         */
        private boolean stale;
        // Con qué medidas se calculó la posición del cristal: solo se recalcula si algo cambia.
        private int kw = -1, kh = -1, kl, kt, kr, kb;
        private boolean boxValid;
        private final Matrix m = new Matrix();
        private final RectF box = new RectF();
        private final Rect ib = new Rect();               // cuadrado del icono (modo entero), reutilizado
        private final Runnable analyzeLater = new Runnable() {
            @Override
            public void run() {
                try {
                    pending = false;
                    stale = false;
                    View v = viewRef.get();
                    if (v == null) return;
                    Info i;
                    if (whole) {
                        if (!iconBounds(v, ib)) return;
                        i = analyzeView(v, ib);
                        // Con temas, el launcher pinta algunos iconos un poco más tarde: si se miraba
                        // antes salía vacío (o con el dibujo provisional) y se quedaba sin cristal
                        // para siempre. Se vuelve a mirar hasta 3 veces, cada vez más tarde.
                        if (!i.transparent && tries < 3) {
                            tries++;
                            pending = true;
                            v.postDelayed(this, 700L * tries);
                            // Ya tenía cristal: se queda hasta que se confirme que ya no es
                            // transparente (el tema puede estar pintándolo aún).
                            if (info != null && info.transparent) return;
                        } else if (i != EMPTY) {
                            count(i);
                        }
                    } else {
                        Drawable d = ((ImageView) v).getDrawable();
                        if (d == null) return;
                        i = INFOS.get(d);
                        if (i == null) {
                            i = analyze(d);
                            INFOS.put(d, i);
                            count(i);
                        }
                        lastD = new WeakReference<>(d);
                    }
                    if (i.transparent) {
                        // Solo ahora hace falta el fondo de pantalla (con iconos opacos no se lee).
                        GlassFolder.requestSharp();
                        GlassFolder.loadWallpaper(v.getContext());
                        watchWallpaper(v.getContext());
                    }
                    info = i;
                    boxValid = false;
                    v.invalidate();
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        };

        Bg(View host, Drawable orig) {
            this.viewRef = new WeakReference<>(host);
            this.whole = !(host instanceof ImageView);
            this.orig = orig;
        }

        /** Vuelve a mirar si el icono es transparente (modo entero: al volver a la ventana). */
        void reanalyze() {
            if (whole) {
                stale = true;
                tries = 0;
                boxValid = false;
            }
        }

        /** Engancha el fondo original a este Drawable para que sus avisos de redibujo lleguen. */
        void adopt() {
            if (orig != null) orig.setCallback(this);
        }

        private void ask(View v) {
            if (!pending) {
                pending = true;
                v.post(analyzeLater);
            }
        }

        @Override
        public void draw(Canvas canvas) {
            try {
                if (orig != null) orig.draw(canvas);
                if (probing) return;                    // dibujando el icono para analizarlo
                nDraw++;
                if (!active) return;
                View v = viewRef.get();
                if (v == null) return;
                if (whole) {
                    if (info == null || stale) {
                        ask(v);
                        if (info == null) return;
                    }
                } else {
                    Drawable d = ((ImageView) v).getDrawable();
                    if (d == null) {
                        nNoDrawable++;
                        return;
                    }
                    if (lastD.get() != d) {
                        // Drawable nuevo: se mira la caché; si no está, se analiza fuera del dibujo.
                        Info c = INFOS.get(d);
                        if (c == null) {
                            info = null;
                            ask(v);
                            return;
                        }
                        info = c;
                        lastD = new WeakReference<>(d);
                        boxValid = false;
                    }
                }
                Info i = info;
                if (i == null || !i.transparent) return;
                if (glass == null) {
                    glass = new GlassFolder.Glass(v);
                    glass.bodyOnly = true;
                    // Más suave que en las carpetas (lo pidió el usuario: «muy fuerte»): lente más
                    // estrecha y menos desplazada, y la separación de colores casi nada.
                    glass.lensScale = ICON_LENS;
                    glass.chromaScale = ICON_CHROMA;
                    glass.useSharp();       // sin desenfoque: el fondo nítido detrás del icono
                    glass.setCallback(this);
                    glass.track();          // solo aquí: un icono opaco nunca se engancha al seguimiento
                }
                if (whole) placeWhole(v, i); else place((ImageView) v, ((ImageView) v).getDrawable(), i);
                if (box.isEmpty()) return;
                glass.configure(true, radiusPx);       // no hace nada si no cambió
                glass.setBounds(Math.round(box.left), Math.round(box.top),
                        Math.round(box.right), Math.round(box.bottom));
                if (!GlassFolder.opaque(glass)) return;    // sin fondo estático o sin AGSL: nada
                glass.draw(canvas);
            } catch (Throwable t) {
                // En el dibujo: si falla siempre, se anota solo la primera vez (no en cada fotograma).
                if (!drawFailNoted) {
                    drawFailNoted = true;
                    Log.e("cristal en iconos: fallo al dibujar", t);
                }
            }
        }

        private float radiusPx;

        /** Modo entero: la caja del contenido dentro del cuadrado del icono (getIconBounds). */
        private void placeWhole(View v, Info i) {
            if (!iconBounds(v, ib)) {
                box.setEmpty();
                return;
            }
            if (boxValid && kl == ib.left && kt == ib.top && kr == ib.right && kb == ib.bottom) return;
            kl = ib.left;
            kt = ib.top;
            kr = ib.right;
            kb = ib.bottom;
            boxValid = true;
            float bw = ib.width(), bh = ib.height();
            box.set(ib.left + i.x0 * bw, ib.top + i.y0 * bh, ib.left + i.x1 * bw, ib.top + i.y1 * bh);
            radiusPx = Math.min(i.radiusRel * Math.min(box.width(), box.height()),
                    Math.min(box.width(), box.height()) / 2f);
        }

        /**
         * Caja del contenido del icono en coordenadas de la vista: la caja relativa del Drawable
         * se lleva a sus límites, se pasa por la matriz de la imagen y se suma el relleno (el
         * ImageView dibuja con translate(relleno) y luego la matriz). Solo se rehace si cambia algo.
         */
        private void place(ImageView iv, Drawable d, Info i) {
            Rect b = d.getBounds();
            if (boxValid && kw == iv.getWidth() && kh == iv.getHeight() && kl == b.left && kt == b.top
                    && kr == b.right && kb == b.bottom) return;
            kw = iv.getWidth();
            kh = iv.getHeight();
            kl = b.left;
            kt = b.top;
            kr = b.right;
            kb = b.bottom;
            boxValid = true;
            float bw = b.width(), bh = b.height();
            box.set(b.left + i.x0 * bw, b.top + i.y0 * bh, b.left + i.x1 * bw, b.top + i.y1 * bh);
            m.set(iv.getImageMatrix());
            m.mapRect(box);
            box.offset(iv.getPaddingLeft(), iv.getPaddingTop());
            radiusPx = Math.min(i.radiusRel * Math.min(box.width(), box.height()),
                    Math.min(box.width(), box.height()) / 2f);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            boxValid = false;
            if (orig != null) orig.setBounds(b);
        }

        @Override
        protected boolean onStateChange(int[] s) {
            return orig != null && orig.setState(s);
        }

        @Override
        public boolean isStateful() {
            return orig != null && orig.isStateful();
        }

        @Override
        public void jumpToCurrentState() {
            if (orig != null) orig.jumpToCurrentState();
        }

        @Override
        public void setHotspot(float x, float y) {
            if (orig != null) orig.setHotspot(x, y);
        }

        @Override
        public void setHotspotBounds(int l, int t, int r, int b) {
            if (orig != null) orig.setHotspotBounds(l, t, r, b);
        }

        @Override
        public boolean setVisible(boolean visible, boolean restart) {
            boolean r = super.setVisible(visible, restart);
            if (orig != null) orig.setVisible(visible, restart);
            return r;
        }

        @Override
        public boolean getPadding(Rect padding) {
            return orig != null && orig.getPadding(padding);
        }

        @Override
        public int getIntrinsicWidth() {
            return orig != null ? orig.getIntrinsicWidth() : -1;
        }

        @Override
        public int getIntrinsicHeight() {
            return orig != null ? orig.getIntrinsicHeight() : -1;
        }

        @Override
        public void setAlpha(int a) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        // Los avisos del fondo original y del cristal suben a la vista a través de este Drawable.
        @Override
        public void invalidateDrawable(Drawable who) {
            invalidateSelf();
        }

        @Override
        public void scheduleDrawable(Drawable who, Runnable what, long when) {
            Drawable.Callback cb = getCallback();
            if (cb != null) cb.scheduleDrawable(this, what, when);
        }

        @Override
        public void unscheduleDrawable(Drawable who, Runnable what) {
            Drawable.Callback cb = getCallback();
            if (cb != null) cb.unscheduleDrawable(this, what);
        }
    }

    private IconGlass() {
    }
}
