package com.icehome.up;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * Textos de la app en español e inglés. Por defecto sigue el idioma del sistema (español para
 * es/ca/gl/eu, inglés para el resto); en «Acerca de» se puede fijar uno. Los ajustes (Tune.ITEMS)
 * tienen el texto en español en el propio código; aquí está su traducción por clave.
 *
 * <p>El chino va aparte, en {@code assets/i18n/zh.json}: un diccionario de «texto en inglés» a
 * «texto en chino», para que se pueda traducir sin tocar el código. Lo que falte sale en inglés.
 * Ese archivo lo genera y lo comprueba {@code local-build/i18n_texts.py}.
 */
final class I18n {

    static final String PREF = "lang";               // "auto", "es", "en" o "zh" (en las preferencias de la app)
    /** Falso = español. Con el chino también es verdadero: el inglés es la llave para buscarlo. */
    static boolean en;
    private static final String ZH_FILE = "i18n/zh.json";
    /** Del inglés al chino; vacío mientras no haya traducción. Se lee una sola vez. */
    private static Map<String, String> chinese;
    /** Verdadero si la app se está viendo en chino. */
    private static boolean zh;

    static void init(Context c) {
        String mode = c.getSharedPreferences("app", 0).getString(PREF, "auto");
        zh = false;
        if ("es".equals(mode)) en = false;
        else if ("en".equals(mode)) en = true;
        else if ("zh".equals(mode)) {
            en = true;
            zh = hasChinese(c);
        } else {
            Locale now = Locale.getDefault();
            String l = now.getLanguage();
            en = !(l.equals("es") || l.equals("ca") || l.equals("gl") || l.equals("eu"));
            zh = l.equals("zh") && !traditional(now) && hasChinese(c);
        }
    }

    /** La traducción es en chino simplificado: a quien usa el tradicional no se le pone sola. */
    private static boolean traditional(Locale l) {
        String script = l.getScript();
        if (!script.isEmpty()) return script.equals("Hant");
        String where = l.getCountry();
        return where.equals("TW") || where.equals("HK") || where.equals("MO");
    }

    /** Si hay algún texto traducido al chino. Mientras no lo haya, el idioma no se ofrece. */
    static boolean hasChinese(Context c) {
        if (chinese == null) chinese = read(c);
        return !chinese.isEmpty();
    }

    private static Map<String, String> read(Context c) {
        Map<String, String> out = new HashMap<>();
        try {
            InputStream in = c.getAssets().open(ZH_FILE);
            try {
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                byte[] piece = new byte[8192];
                int n;
                while ((n = in.read(piece)) > 0) all.write(piece, 0, n);
                JSONObject o = new JSONObject(all.toString("UTF-8"));
                for (Iterator<String> k = o.keys(); k.hasNext(); ) {
                    String english = k.next();
                    String text = o.optString(english, "").trim();
                    if (!text.isEmpty()) out.put(english, text);
                }
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            // Un archivo mal escrito no puede dejar la app sin abrir: se queda en inglés.
            Log.e("textos en chino", t);
        }
        return out;
    }

    /** El texto en chino, o el mismo inglés si no toca o no está traducido. */
    private static String fromEnglish(String english) {
        String s = zh ? chinese.get(english) : null;
        return s != null ? s : english;
    }

    static String mode(Context c) {
        return c.getSharedPreferences("app", 0).getString(PREF, "auto");
    }

    static void setMode(Context c, String mode) {
        c.getSharedPreferences("app", 0).edit().putString(PREF, mode).commit();
    }

    static String t(String es, String english) {
        return en ? fromEnglish(english) : es;
    }

    /**
     * Como {@link #t}, para textos con datos dentro ({@code %s}, {@code %d}). El texto tiene que
     * ser fijo y el dato ir aparte: si se junta con «+», no hay forma de buscar su traducción, y
     * en chino el dato puede ir en otro sitio de la frase.
     */
    static String f(String es, String english, Object... args) {
        try {
            return String.format(Locale.ROOT, t(es, english), args);
        } catch (java.util.IllegalFormatException bad) {
            // Una traducción con los % mal puestos: mejor en inglés que cerrar la app.
            return String.format(Locale.ROOT, en ? english : es, args);
        }
    }

    /** Título de un ajuste. */
    static String title(Object[] it) {
        if (!en) return (String) it[1];
        String[] e = ITEMS.get((String) it[0]);
        return e != null ? fromEnglish(e[0]) : (String) it[1];
    }

    /** Explicación de un ajuste (o null). */
    static String desc(Object[] it) {
        String es = it.length > 6 && it[6] instanceof String ? (String) it[6] : null;
        if (!en || es == null) return es;
        String[] e = ITEMS.get((String) it[0]);
        return e != null && e.length > 1 && e[1] != null ? fromEnglish(e[1]) : es;
    }

    /** Nombre de una sección (las secciones se identifican por su nombre en español). */
    static String section(String es) {
        if (!en) return es;
        String e = SECTIONS.get(es);
        return e != null ? fromEnglish(e) : es;
    }

    private static final Map<String, String> SECTIONS = new HashMap<>();
    private static final Map<String, String[]> ITEMS = new HashMap<>();

    private static void s(String es, String english) {
        SECTIONS.put(es, english);
    }

    private static void i(String key, String title, String desc) {
        ITEMS.put(key, new String[]{title, desc});
    }

    static {
        s("Funciones", "Features");
        s("Abrir y cerrar apps", "Opening and closing apps");
        s("Recientes que se doblan", "Bending recents");
        s("Pausa automática", "Automatic pause");
        s("Carpetas", "Folders");
        s("Dock", "Dock");
        s("Apertura ColorOS", "ColorOS opening");
        s("Fichas sin cristal", "Tiles without glass");
        s("Menú de atajos", "Shortcut menu");
        s("Cajón de apps", "App drawer");
        s("Función", "Feature");
        s("Telón", "Curtain");
        s("Captura que encoge", "Squeezing screenshot");
        s("Gemini", "Gemini");
        s("Notificaciones", "Notifications");
        s("Reloj de bloqueo", "Lock screen clock");
        s("Teclado PIN", "PIN pad");
        s("Volumen", "Volume");
        s("General", "General");
        s("Interior del cristal", "Inside the glass");
        s("Refracción del borde", "Edge refraction");
        s("Calidad y fluidez", "Quality and smoothness");
        s("Borde y línea de luz", "Edge and light line");
        s("Fondo", "Background");
        s("Ajustes", "Settings");

        i("icehome_genie_on", "Genie when opening and closing apps",
                "The window comes out of its icon and goes back into it in a cup or genie shape. Applies after restarting the launcher.");
        i("icehome_stack_on", "Widget stack",
                "Stacked widgets shuffle with a gesture and can be dragged freely. Applies after restarting the launcher.");
        i("icehome_folder_morph_on", "HyperOS 4 folder resizing",
                "When you stretch a folder by its handle, it resizes with a spring that follows your finger and its icons fly to their new place, without flicker. Kashi's launcher only. Applies after restarting the launcher.");
        i("icehome_folder_glass_on", "Glass folders",
                "Open folders get a blurred glass background instead of a flat colour. Applies after restarting the launcher.");
        i("icehome_icon_glass_on", "Glass on transparent icons",
                "Puts liquid glass behind the transparent icons on the home screen (glass icon packs), with the folders' values except blur and quality, which have their own (in Folders). Home screen only, not the dock. Applies after restarting the launcher.");
        i("icehome_curtain_on", "Bending recents",
                "In recents, cards bend the other way depending on how hard you swipe them. Applies after restarting the launcher.");
        i("icehome_genie_style", "Animation style",
                "0 = classic genie with a tail. 3 = Depth: no genie; the window comes out of the icon as a tilted sheet (top away, narrower), straightens as it fills the screen and does the same in reverse when closing, with a motion blur trail. Set it with Top narrowing and Motion blur. 8 = HyperOS: the real system animation, drawn by HyperOS; only the speed and bounce set here change (no motion blur). 10 = iOS 27: the app comes out of the icon in miniature, with its screen shape, and grows to fill the screen; the icon side is a little narrower (more with more Strength): bottom for icons at the bottom, top for icons at the top, straight in the middle. The background blur comes from HyperOS advanced textures. Called iOS 27 (legacy) in settings. 11 = iOS 26: the icon stretches into a pill with very round corners right away until it fills the screen; the app is fitted to the width, the icon side is a little narrower and leans towards it (more with more Strength) and the home screen dims and blurs behind it (the blur has its own setting). It has its own springs (Speed and Bounce still apply on top). Removed styles (1, 2, 4, 5, 6, 7 and 9) are read as iOS 27.");
        i("icehome_push", "Push icons",
                "When an app opens, the other icons move gently away from it, in step with the window; the farthest ones barely move. When it closes they come back the same way, in reverse. Works with any style. 0 turns it off.");
        i("icehome_push_wave", "Icons in a wave",
                "With Push icons: the icons don't all move at once but one after another, depending on how far they are from the app, like a wave, and settle with a small bounce. 0 moves them all at once, in step with the window.");
        i("icehome_genie_strength", "Window distortion",
                "How much the window distorts when opening or closing (classic and iOS 27 genie styles only). 0 is a plain rectangle; 1.8–2.2 looks like Samsung.");
        i("icehome_depth_taper", "Top narrowing",
                "Depth only: how much narrower the window looks at the top than at the bottom while it leaves the icon or goes back to it, in %. 0 keeps it straight.");
        i("icehome_ios26_blur", "Home screen blur", "iOS 26 only: the home screen looks blurred behind the app when opening and closing, like on the iPhone. 1 is like the iPhone, higher blurs more, 0 turns it off. The genie draws it itself from your wallpaper (it doesn't depend on battery saver); with a live wallpaper there is no blur.");
        i("icehome_depth_blur", "Motion blur",
                "The trail the window leaves as it moves, like a photo with the shutter open. Higher, more trail. 0 turns it off. The iOS styles don't use it. Uses some GPU while the window moves fast.");
        i("icehome_genie_quality", "Animation resolution",
                "Sharpness of the animation. Higher looks sharper but uses more GPU; on modest phones, 50–60 %.");
        i("icehome_genie_fps", "Frames per second",
                "Frame cap for the genie and the curtain. Auto picks an even pace for your screen: 90 on 90 Hz screens, 60 on 120 Hz and 72 on 144 Hz (every other refresh, always steady; more stuttered on many phones). More frames look smoother but use more GPU; if it stutters, try 60.");
        i("icehome_genie_physics", "Swing when closing with your finger",
                "When you close an app by dragging it with your finger, the window swings like a hanging lamp. 0 keeps it rigid.");
        i("icehome_genie_live", "Keep the app updating while it opens",
                "While the window grows out of the icon, the app is captured again so you see it move (loading, videos, animations). Off uses a still capture: less GPU work, but the image stays frozen until the end.");
        i("icehome_press_on", "Icons sink when pressed",
                "Pressing an icon shrinks it a little and it bounces back when released.");
        i("icehome_unlock_zoom", "Unlock zoom",
                "When you unlock, the home screen comes in slightly larger and settles to its size, all in one piece. 0 turns it off.");
        i("icehome_home_enter", "iPhone-style icon entrance",
                "When you unlock, the icons come from very close and fall into place, the ones in the centre first. With the iPhone-style notification centre, also when you close it. Replaces the HyperOS animation and the unlock zoom. Experimental.");
        i("icehome_wallpaper_zoom", "Wallpaper zoom",
                "The wallpaper zooms in when an app opens and out when you go back. 0 keeps the HyperOS behaviour.");
        i("icehome_haptic", "Haptic when landing on the icon",
                "A very soft vibration when the window lands in its icon. 0 turns it off. Follows the system vibration setting.");
        i("icehome_anim_speed", "Open and close speed",
                "Speed of the open and close animations. Above 1 is faster.");
        i("icehome_anim_bounce", "Window bounce",
                "How far the window overshoots before settling. 0 lands without bouncing.");
        i("icehome_curtain_strength", "Bend strength",
                "How much recents cards bend depending on your finger's speed.");
        i("icehome_curtain_style", "Bend only the bottom",
                "On: the top of the card stays fixed and only the bottom bends, like a stage curtain. Off: it bends in the middle, like a drape.");
        i("icehome_drawer_on", "HyperOS 4 style drawer",
                "When the drawer opens, the home screen moves back and blurs little by little, and the categories become glass capsules. Applies after restarting the launcher.");
        i("icehome_drawer_blur", "Drawer blur",
                "How much the background blurs when the drawer opens; it grows with your finger. 0 uses Xiaomi's blur (if you turned it on in the drawer settings).");
        i("icehome_drawer_edge", "Blur at the list edges", "Icons leaving the drawer at the top or bottom blur little by little instead of darkening. 0 turns it off. Needs Android 12 or later.");
        i("icehome_drawer_immersive", "Immersive drawer", "Icons reach the edges of the screen: they pass under the search bar, which floats as liquid glass, and under the categories, with the progressive blur at both edges. Needs Android 13 or later.");
        i("icehome_drawer_bar_opacity", "Search bar opacity", "0 = clear glass. Toward 1, an increasingly white capsule with frosted glass underneath, like iOS; from halfway on, the text turns dark gray so it stays readable.");
        i("icehome_menu_on", "Springy shortcut menu",
                "When you long-press an icon, its menu pops out with a bounce and liquid glass. Applies after restarting the launcher.");
        i("icehome_menu_bounce", "Menu bounce",
                "How far the menu overshoots its size as it leaves the icon before settling. 0 keeps the HyperOS behaviour.");
        i("icehome_menu_glass", "Glass in the shortcut menu",
                "Glass that shows the blurred wallpaper and bends it at the edge, with a highlight on top. Uses the folders' quality, thickness and refraction. Needs a static wallpaper.");
        i("icehome_folder_blur", "Background blur",
                "How much the content behind an open folder is blurred, in dp.");
        i("icehome_folder_quality", "Glass quality",
                "How sharp the background seen through the glass is, in %. Higher looks finer but uses more memory; on modest phones, 50–67 %.");
        i("icehome_icon_glass_blur", "Icon blur",
                "How much the background behind transparent icons with glass is blurred, in dp. 0 keeps it sharp.");
        i("icehome_icon_glass_quality", "Icon glass quality",
                "How sharp the background seen through the icons' glass is, in %. 100 % is almost one background point per screen pixel; lower uses less memory.");
        i("icehome_folder_lens", "Edge thickness",
                "Width of the liquid-glass lens along the edge, in dp. 0 removes it and leaves only the thin rim.");
        i("icehome_folder_refr", "Refraction",
                "How much the lens bends the background inwards, in dp. Higher looks like thicker glass.");
        i("icehome_folder_chroma", "Color dispersion",
                "Rainbow-like color split in the corners, like a prism. 0 removes it.");
        i("icehome_folder_light", "Edge shine",
                "Light the lens edge catches from the top left.");
        i("icehome_folder_glow", "Touch glow",
                "When you touch a folder, a soft light follows your finger and the rim lights up near it. 0 turns it off.");
        i("icehome_folder_haptic", "Haptic on resize",
                "A tick each time the folder jumps to another size while you stretch it. 0 turns it off. Follows the system haptics setting.");
        i("icehome_dock_pad", "Glass dock margin",
                "How far the glass dock bar reaches around the icons, in dp. Lower, a tighter bar. Applies after restarting the launcher.");

        i("telon_on", "Curtain when switching screens",
                "Inside an app, the window coming in or going out tilts with its speed and the one below blurs. Applies after restarting System UI.");
        i("telon_squeeze_on", "Shrink the screen on screenshot",
                "When you take a screenshot, the screen sinks inwards and a little to the left, as if you pushed it, and springs back. Like calling Gemini on Pixel phones.");
        i("telon_squeeze_assist", "Squeeze when calling Gemini",
                "The screen squeezes when you open the assistant (Gemini), with the power button or the corner gesture, and a coloured light fills the frame. Like on Pixel phones.");
        i("telon_gemini_size", "Size",
                "Size of the screen, in %, at the deepest point. Pixel phones stay at about 97 %.");
        i("telon_gemini_speed", "Speed",
                "Lower is calmer. 1 = as fast as the screenshot.");
        i("telon_gemini_glow", "Light intensity",
                "Brightness of the light in the frame. 0 removes it and leaves only the frame.");
        i("telon_gemini_spin", "Colour spin",
                "Seconds for the colours to go once around the frame. Higher is slower. 0 = still.");
        i("telon_gemini_colors", "Colours",
                "0 = Gemini's: blue, violet and pink. 1 = Monet: the accents of your wallpaper. 2 = rainbow.");
        i("telon_notif_on", "iOS 27 style notifications",
                "Pop-up notifications are born small next to the clock, drop down growing, overshoot a little and spring back into place. When they leave they arc back to the clock.");
        i("telon_notif_bounce", "Bounce",
                "How far the notification overshoots its place as it drops. 0 lands without bouncing.");
        i("telon_notif_speed", "Speed", "1 = like iOS 27. Higher is faster.");
        i("telon_notif_blur", "Blur",
                "The notification starts blurred and sharpens as it grows. 0 turns it off (lighter).");
        i("telon_lockclock_fluid", "Fluid clock",
                "When you unlock, the lock screen clock digits fly and turn into those of the clock widget on your home screen, like ColorOS 17. It needs a digital clock widget, without a background, on the page you see when unlocking; without one, unlocking looks as usual.");
        i("telon_lockclock_on", "Glass clock on the lock screen",
                "Your lock screen clock (any style from the HyperOS editor) becomes liquid glass, like iOS 26 and HyperOS 4: the digits bend the wallpaper at the edge and shine on the rim. AOD keeps the usual one.");
        i("telon_lockclock_glass", "Rim light", "The thin light line on the edge (in the wallpaper's colour) and the faint shade on left edges. 0 removes it.");
        i("telon_lockclock_edge", "Refraction width", "How many dp from the edge inwards bend the wallpaper. At most half a stroke: the centre stays unbent.");
        i("telon_lockclock_refr", "Refraction", "How far the wallpaper is bent, in dp. More = surrounding colours bleed further into the digits.");
        i("telon_lockclock_opacity", "Colour opacity", "How much of the clock colour (the one you pick in the lock screen editor) shows over the glass. 0 = fully clear glass; 1 = solid clock.");
        i("telon_pin_glass", "Glass PIN pad",
                "The lock screen PIN keys get a frosted glass circle behind them, like iOS. Your theme is kept: digits and colours stay its own. Experimental.");
        i("telon_pin_light", "Light on press", "How much a key glows when you press it (the circle brightens and a light appears under your finger); it fades out slowly when you let go, like iOS. 0 removes it.");
        i("telon_pin_ios", "iOS layout", "Rearranges the keys into a grid of big circles with iOS spacing (3 columns, the 0 centred). Off keeps the HyperOS layout.");
        i("telon_pin_appear", "Keys pop in with a bounce", "When the PIN keypad appears, the keys fly out from the centre of the keypad to their places like a wave and bounce a little as they land, like iOS. If you touch during the entrance it stops instantly.");
        i("telon_volume_ios", "iPhone-style volume bar", "The volume bar is born small and blurry at the key and grows with a spring, like the iOS 27 notifications. While you change the volume it stays as a thin line; touch it and it grows so you can drag it. At the limit it stretches like rubber. Left alone, it goes back into the key and leaves. No three dots: press and hold the bar to open the full panel. It has its own liquid glass, very saturated, with a light rim that glows more while it moves and a see-through white fill, like iOS. In testing.");
        i("telon_volume_haptic", "Vibrate at the limit", "A short, crisp vibration when the volume reaches its maximum or minimum and on every extra press, so you feel you cannot go further. Follows the system touch vibration setting.");
        i("telon_volume_size", "Bar size", "Size of the bar compared with HyperOS's. Smaller looks more like iOS. The ends are always fully rounded.");
        i("telon_volume_hide_buttons", "Hide silent and do not disturb", "Hides the two round buttons (silent and do not disturb) above the bar, like iOS. They are still in the control center.");
        i("telon_volume_stretch", "Stretch amount", "How much the bar lengthens when you keep pressing at the limit. 1 = like iOS; 0 does not stretch.");
        i("telon_pin_dots", "iOS-style dots and error", "Typing a digit makes the row of dots hop slightly. If the code is wrong, the dots shake from side to side and the phone plays the error vibration, like iOS.");
        i("telon_pin_scale", "Key size",
                "With the iOS layout: size of the circles (1 = 20 % of the screen width, like iOS). Without it: enlarges or shrinks the whole block of keys.");
        i("telon_pin_bloom", "Light on nearby keys",
                "When you press or drag, the light under your finger also reaches the nearby keys: they glow more on the side facing your finger and their edge shines, like iOS. 0 removes it.");
        i("telon_pin_follow", "Stretch when dragging",
                "While you hold a key and move your finger, the key stretches towards it like a rubber band. 0 keeps it still.");
        i("telon_pin_refr", "Refraction", "How much each key's glass drop magnifies and bends the wallpaper, like looking at the photo through a marble. 0 makes it flat.");
        i("telon_pin_clear", "Sharp background", "Removes the blur HyperOS puts behind the keypad so the glass has something to bend, like iOS. Applies the next time the keypad appears.");
        i("telon_pin_dim", "Darken background", "How much the background behind the keypad is darkened when the sharp background is on. 0 = none; HyperOS uses much more.");
        i("telon_pin_offset", "Keypad height",
                "Raises (negative values) or lowers the keypad, in dp. 0 = centred on the screen. Applies when the keypad appears.");
        i("telon_pin_fps", "Background smoothness (FPS)",
                "Times per second the background is captured again while the keypad is on screen. Raise it with an animated wallpaper; 0 = a single capture (uses less).");
        i("telon_pin_sheet", "Glass sheet when swiping", "When you swipe up on the lock screen to bring up the PIN keypad, the screen rises like a sheet following your finger, with a liquid glass edge, like iOS 26. Needs the glass PIN pad.");
        i("telon_pin_sheet_move", "Move the clock with the sheet", "While the glass sheet follows your finger, the clock, the date and the rest of the lock screen rise with it by exactly the same amount, like an iOS card. Needs the glass sheet.");
        i("telon_notif_glass", "Glass on floating notifications",
                "The floating notification is glass, like iOS 27: you see what's behind it blurred, with a rim of light. Only the floating one; the shade stays as usual.");
        i("kashiplus_cc_quality", "Glass background quality",
                "Resolution of the background seen through the glass: 0 low (faster), 1 medium, 2 high (sharper, uses more). Applies on the next capture.");
        i("kashiplus_cc_fps", "Glass smoothness (FPS)",
                "How many times per second the notification glass is redrawn while it moves. Lower uses less, but the glass lags slightly.");
        i("glass_easy_clear", "Transparency", "Higher: you see more of what is behind. Lower: milkier, more readable glass.");
        i("glass_easy_refr", "Refraction", "How much the background bends at the edge, with its rainbow. 0 leaves it flat.");
        i("glass_easy_rim", "Edge shine", "The line of light running along the glass edge.");
        i("icehome_light_parallel", "Simplify when two animations overlap",
                "If you open another app while one is still closing, the closing one flies to its icon as a rectangle of its colour instead of with the genie (two genies at once stutter on modest phones). Off = always the genie; Auto = only if the phone stutters; Always = always this way.");
        i("telon_notif_tint", "Notification glass veil",
                "A light (or dark, in dark mode) layer over the glass so the text is readable. 0 leaves the glass clearer.");
        i("telon_lock_pile", "Stacked on the lock screen too",
                "On the lock screen, notifications that don't fit are kept in a stack. Swipe up on the stack to see them; anywhere else it unlocks as usual. Needs the iPhone-style notification center.");
        i("telon_nc_clock", "Lock screen clock in notifications",
                "Your lock screen clock appears at the top of the notification center and the cards start below it. Needs the iPhone-style notification center.");
        i("telon_nc_glass", "Glass cards",
                "Notifications are liquid glass and bend the lock wallpaper along their edges. Uses the “Liquid glass” settings. Needs the iPhone-style notification center.");
        i("telon_nc_pile", "Stacked notifications",
                "Notifications that don't fit are kept in a stack at the bottom, like on iPhone, and come out as you scroll. Needs the iPhone-style notification center.");
        i("telon_nc_sheet", "iPhone-style notification center",
                "When you pull down notifications with the phone unlocked, a sheet of glass comes down stuck to your finger with the list on it; fully open, the lock screen wallpaper appears behind. Experimental.");
        i("telon_squeeze_size", "Size",
                "Size of the screen, in %, at the deepest point. Pixel phones stay at about 97 %, a soft push.");
        i("telon_squeeze_left", "To the left",
                "How far the screen moves to the left while it shrinks. 0 = it shrinks straight to the centre, like on Pixel phones.");
        i("telon_squeeze_speed", "Speed",
                "1 = like on Pixel phones. Higher makes the push faster.");
        i("telon_squeeze_frame", "Frame",
                "A frame with rounded corners surrounds the screen while it shrinks. Without it you see whatever is behind, like the wallpaper.");
        i("telon_squeeze_color", "Frame colour",
                "0 = black, like on Pixel phones. 1 = Monet: the dark tone taken from your wallpaper. 2 = Monet-style brown.");
        i("telon_strength", "Tilt",
                "How much the window tilts depending on how fast it moves. 0 keeps it straight.");
        i("telon_curve", "Shape",
                "0 = straight tilt, like a parallelogram. 1 = curved like a curtain, with the bottom bending more.");
        i("telon_blur", "Motion trail",
                "Blur along the direction of movement when the window moves fast. 0 turns it off.");
        i("telon_bg_blur", "Blur the screen below",
                "The screen behind blurs while the new one comes in and sharpens again when you go back. 0 turns it off.");
        i("telon_quality", "Resolution",
                "Sharpness of the window during the curtain. Higher looks sharper but costs more.");

        i("icehome_dock_glass_on", "Glass dock",
                "The row of icons at the bottom of the home screen becomes a floating liquid-glass bar. Uses the folders' glass and needs a static wallpaper. Beta: applies after restarting the launcher.");
        i("icehome_genie_auto", "Automatic resolution",
                "If several animations in a row stutter, the resolution drops by 10 % on its own (down to 50 %). It goes back to yours when you touch any setting or restart the launcher.");
        i("icehome_auto_heat", "When the phone is hot",
                "When the system reports that the phone is very hot, HyperSpring pauses itself (genie, curtain and recents) and comes back once it cools down. Like the pause tile, but automatic.");
        i("icehome_auto_game", "In games",
                "While Game Turbo is boosting a game, HyperSpring pauses itself, to leave all the power to the game.");
        i("icehome_auto_saver", "With battery saver",
                "With battery saver on, HyperSpring pauses itself. Off by default, in case you keep battery saver on all the time.");
        i("kashiplus_cc_on", "Control center glass",
                "Control center tiles and buttons become liquid glass. Tested with the ModsCenter iOS control center and the stock HyperOS one.");
        i("kashiplus_cc_blur", "Blur",
                "How much what you see through the tiles is blurred, in dp.");
        i("kashiplus_cc_sat", "Tile saturation",
                "Colour intensity seen through the large tiles. 1 = unchanged.");
        i("kashiplus_cc_sat_button", "Button saturation",
                "The same for the small round buttons.");
        i("kashiplus_cc_tone", "Glass brightness",
                "Above 1 lightens the glass; below 1 darkens it.");
        i("kashiplus_cc_white", "White veil",
                "A very subtle white layer on the glass so text reads better over dark backgrounds.");
        i("kashiplus_cc_env_tint", "Surrounding tint", "The veil takes the average colour of what is behind instead of white, as in iOS 26. 0 = white veil.");
        i("kashiplus_cc_gloss", "Top reflection",
                "A soft reflection of light at the top of each tile, like the shine on a drop. 0 turns it off.");
        i("kashiplus_cc_magnify", "Magnifier",
                "Magnifies what you see through the centre of the tile, like a thick lens.");
        i("kashiplus_cc_refr", "Refraction",
                "How much the background bends at the edge of each tile, in dp. This is the AndroidLiquidGlass lens.");
        i("kashiplus_cc_refr_h", "Refraction width",
                "How far the refraction reaches inwards from the edge, in dp. Small buttons limit it automatically.");
        i("kashiplus_cc_chroma", "Colour dispersion",
                "Rainbow-like colour fringing at the corners, like a prism. 0 turns it off.");
        i("kashiplus_cc_bevel", "Flat lens (iOS 26 style)",
                "Shape of the edge lens. 0 = the usual round curve; 1 = the tile's centre stays flat (undistorted) and all the bending is squeezed right at the edge, like iOS 26. With 1, raise the refraction.");
        i("kashiplus_cc_fresnel", "Thin white outline",
                "A very thin white thread all around the tile, stronger on the side facing the light and a little softer on the opposite one. 0 turns it off.");
        i("kashiplus_cc_rim_sym", "Edge light top and bottom",
                "0 = the edge light comes from the top left, like HyperOS. 1 = it shines equally at the top and bottom, like iOS 26.");
        i("kashiplus_cc_hairline", "Dark edge line",
                "A very thin dark line on the outer edge of each tile, just outside the light line, like iOS 26. It makes the glass stand out sharply on any background. 0 turns it off.");
        i("kashiplus_cc_touch", "Response to touch",
                "When you touch a tile, its edge light brightens next to your finger and the glass sinks a little. 0 turns it off.");
        i("kashiplus_cc_shade", "Inner shadow",
                "A soft shadow inside the bottom edge, so the glass looks thick. 0 turns it off.");
        i("kashiplus_cc_depth", "Domed edge",
                "The edge lens curves like a dome: what is behind opens outwards from the centre. 0 turns it off.");
        i("kashiplus_cc_edge", "Bright edge thickness",
                "Width of each tile's lit edge, in dp. 0 removes it.");
        i("kashiplus_cc_edge_over", "Edge tinted by the background",
                "The bright edge picks up the colour of what is just outside the tile, up to this distance in dp. More distance, more outside colour on the edge.");
        i("kashiplus_cc_edge_sat", "Edge tint strength",
                "How saturated that colour is on the edge.");
        i("kashiplus_cc_rim", "Light rim width",
                "The bright line running along the edge, in dp.");
        i("kashiplus_cc_rim_gain", "Light rim strength",
                "Brightness of that line. 0 turns it off.");
        i("kashiplus_cc_dim", "Dim the background",
                "How much the screen behind the control center is darkened.");
        i("kashiplus_cc_bg_blur", "Background blur",
                "How much the screen behind the control center is blurred. 1 = like HyperOS, 0 = no blur.");
        i("kashiplus_cc_coloros", "ColorOS-style wave opening",
                "When the control center and the notifications open, rows appear in a top-to-bottom wave with ColorOS 16 springs, and the control center background blurs right away.");
        i("kashiplus_cc_coloros_stag", "Wave pace",
                "How much each row lags the one above. Lower = a more visible, slower wave; higher = rows almost together. 450 = ColorOS.");
        i("kashiplus_cc_coloros_speed", "Row speed",
                "How fast the rows appear. 1 = ColorOS; lower is slower, higher is faster.");
        i("kashiplus_cc_coloros_bounce", "Row bounce",
                "How far rows overshoot before settling. 1 = ColorOS; 0 turns it off.");
        i("kashiplus_cc_coloros_trap", "Trapezoid effect",
                "How small rows start, especially the lower ones: that is what makes the trapezoid. 1 = ColorOS; 0 turns it off.");
        i("kashiplus_cc_coloros_finger", "Follow the finger when opening",
                "How much the control center moves down with your finger while opening. 1 = ColorOS; 0 keeps it still.");
        i("kashiplus_cc_coloros_drop", "Row drop",
                "How much higher each row starts than the one above, in dp (control center; in the notifications, each card's drop). ColorOS uses 20.");
        i("kashiplus_cc_coloros_blur", "Row blur",
                "Rows come in blurred and sharpen, in dp. ColorOS does not have it (0). Costly on modest phones: it can stutter.");
        i("kashiplus_cc_coloros_zoom", "Background depth",
                "How much the blurred background (HyperOS's advanced-textures reflection) shrinks when the control center or notifications open. ColorOS uses 10 and HyperOS 7.5; 0 turns it off.");
        i("kashiplus_cc_coloros_bg", "Background shrink time",
                "Seconds the background takes to shrink when opening. Higher = slower and smoother. ColorOS uses 0.35.");
        i("kashiplus_cc_outline", "Light border when glass is off",
                "With the control center glass off, a thin edge of light around the tiles, like ColorOS. 1 = normal; higher is brighter; 0 turns it off, and the material with it.");
        i("kashiplus_cc_material", "Tile tint when glass is off",
                "What tint HyperOS puts on the tiles' background when the glass is off (with the light border on). Stock keeps your own; Extra thin is the one notifications use.");
        i("kashiplus_cc_coloros_back", "Background blur on opening",
                "How much the background blurs when the control center or notifications open. 1 = HyperOS's own; lower is sharper.");
        i("kashiplus_cc_coloros_dim", "Darken background on opening",
                "How much the blurred background darkens when the control center or notifications open. 0 turns it off.");
    }

    private I18n() {
    }
}
