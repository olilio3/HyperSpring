# Mide cómo se ve un cristal (iOS 26, HyperSpring u otro) a partir de capturas de pantalla.
#
# No usa nada de Apple: ponemos de fondo de pantalla unos dibujos que generamos aquí, hacemos una
# captura con el cristal encima y comparamos lo que se ve a través del cristal con el dibujo original.
# Así salen el desenfoque, el color, la refracción del borde y la línea de luz en números que
# se pueden pasar a los ajustes de «Cristal líquido» (kashiplus_cc_*). Guía: docs/MEDIR_CRISTAL.md.
#
# Uso (con el entorno del proyecto: .venv/bin/python):
#   glass_measure.py fondos [--ancho 1179 --alto 2556] [--salida local-build/cristal/fondos] [--diente PX]
#   glass_measure.py cajas  CAPTURA FONDO.png               → lista las piezas de cristal (y un PNG con números)
#   glass_measure.py prueba                                  → comprueba el script con un cristal falso
#   glass_measure.py medir  QUE CAPTURA FONDO.png --caja N|x,y,w,h [--escala 3] [--sigma PX]
#       QUE: desenfoque (fondo bordes), color (colores, gris, negro, blanco),
#            refraccion (fondos rampa_a y rampa_b: --captura2 y --fondo2) o luz (fondo gris o negro)
import argparse, json, math, os, sys
import numpy as np
from PIL import Image, ImageDraw

LUM = np.array([0.2126, 0.7152, 0.0722])   # los mismos pesos que satKeep de GlassShader

# ---------------------------------------------------------------- fondos de prueba

def fondos(a):
    W, H, out = a.ancho, a.alto, a.salida
    os.makedirs(out, exist_ok=True)
    u = max(8, W // 12)                      # unidad: 1/12 del ancho de la pantalla
    x = np.arange(W)[None, :].repeat(H, 0)
    y = np.arange(H)[:, None].repeat(W, 1)

    def save(name, g):
        g = np.clip(g, 0, 255).astype(np.uint8)
        if g.ndim == 2: g = np.stack([g] * 3, -1)
        Image.fromarray(g).save(os.path.join(out, name))

    # Bordes: franjas verticales blancas y negras muy anchas. Un borde nítido visto a través del
    # cristal se ensancha justo lo que desenfoca el cristal.
    save("bordes.png", np.where((x // (2 * u)) % 2 == 0, 255, 0))
    # Rampas: gris que sube de izquierda a derecha y vuelve a empezar cada «P» píxeles (diente de
    # sierra). Desenfocar una rampa la deja igual, así que el brillo de cada píxel del cristal dice de
    # qué sitio del fondo viene, aunque el cristal desenfoque mucho. Junto al salto de cada diente eso
    # falla, por eso hay dos fondos desfasados medio diente: donde uno salta, el otro sirve.
    # Un poco de ruido evita los escalones de 8 bits.
    P = a.diente or max(96, W // 3)          # admite desenfoques de hasta P/12 de sigma
    for name, ph in (("rampa_a.png", 0), ("rampa_b.png", P // 2)):
        f = ((x + ph) % P) / P
        save(name, 255 * (0.12 + 0.6 * f) + np.random.default_rng(7).uniform(-0.5, 0.5, (H, W)))
    # Colores: casillas grandes de colores conocidos (saturados, pastel y grises).
    pal = [(230, 40, 40), (40, 180, 60), (40, 80, 230), (240, 200, 30), (200, 50, 200), (30, 190, 200),
           (250, 170, 160), (160, 220, 170), (160, 180, 250), (40, 40, 40), (128, 128, 128), (220, 220, 220)]
    t = 3 * u
    idx = ((y // t) * 5 + (x // t)) % len(pal)
    save("colores.png", np.array(pal)[idx])
    # Lisos: para el velo, el brillo y la línea de luz sin nada que despiste.
    save("gris.png", np.full((H, W), 128))
    save("negro.png", np.zeros((H, W)))
    save("blanco.png", np.full((H, W), 255))
    print(f"Fondos de {W}x{H} en {out}: bordes, rampa_a, rampa_b, colores, gris, negro, blanco")

# ---------------------------------------------------------------- utilidades

def load(p, W=None, H=None):
    im = Image.open(p).convert("RGB")
    if W and im.size != (W, H):
        sys.exit(f"ERROR: {p} mide {im.size}, la captura {W}x{H}. Genera los fondos con el tamaño de la pantalla.")
    return np.asarray(im, dtype=np.float64) / 255.0

def lum(a):
    return a @ LUM

def calibrate(cap, ref, mask_out):
    """El sistema puede oscurecer el fondo de pantalla (modo oscuro, escritorio). Ajusta
    captura = g·fondo + o por canal fuera del cristal, para comparar lo de dentro con justicia."""
    g, o = np.ones(3), np.zeros(3)
    for c in range(3):
        r, k = ref[..., c][mask_out], cap[..., c][mask_out]
        if r.size < 100 or r.std() < 0.02:     # fondo liso: solo se puede saber el desplazamiento
            o[c] = (k - r).mean(); continue
        A = np.stack([r, np.ones_like(r)], 1)
        g[c], o[c] = np.linalg.lstsq(A, k, rcond=None)[0]
    res = np.abs(cap[mask_out] - (ref[mask_out] * g + o)).mean() if mask_out.any() else 0
    return ref * g + o, g, o, res

def gauss1d(s):
    r = max(1, int(math.ceil(3 * s)))
    k = np.exp(-0.5 * (np.arange(-r, r + 1) / max(s, 1e-6)) ** 2)
    return k / k.sum()

def blur(img, s):
    if s <= 0.3: return img.copy()
    k = gauss1d(s); r = len(k) // 2
    def conv(a, axis):
        p = [(0, 0)] * a.ndim; p[axis] = (r, r)
        a = np.pad(a, p, mode="edge")
        out = np.zeros_like(a)
        for i, w in enumerate(k):
            out += w * np.roll(a, i - r, axis)
        sl = [slice(None)] * a.ndim; sl[axis] = slice(r, -r)
        return out[tuple(sl)]
    return conv(conv(img, 0), 1)

def components(mask):
    """Zonas conectadas de un mapa (pequeño) de True/False. Devuelve cajas (x0, y0, x1, y1, área)."""
    h, w = mask.shape; seen = np.zeros_like(mask); boxes = []
    for sy, sx in zip(*np.nonzero(mask)):
        if seen[sy, sx]: continue
        st = [(sy, sx)]; seen[sy, sx] = True; x0 = x1 = sx; y0 = y1 = sy; n = 0
        while st:
            cy, cx = st.pop(); n += 1
            x0, x1, y0, y1 = min(x0, cx), max(x1, cx), min(y0, cy), max(y1, cy)
            for ny, nx in ((cy + 1, cx), (cy - 1, cx), (cy, cx + 1), (cy, cx - 1)):
                if 0 <= ny < h and 0 <= nx < w and mask[ny, nx] and not seen[ny, nx]:
                    seen[ny, nx] = True; st.append((ny, nx))
        boxes.append((x0, y0, x1 + 1, y1 + 1, n))
    return boxes

def find_boxes(cap, ref, min_side):
    # Primero se iguala el brillo del fondo (el sistema puede oscurecerlo) en dos pasadas:
    # la segunda sin los píxeles que ya se ven distintos (el cristal).
    every = np.ones(cap.shape[:2], bool)
    ref1 = calibrate(cap, ref, every)[0]
    calm = np.abs(cap - ref1).max(-1) < 0.04
    ref = calibrate(cap, ref, calm if calm.mean() > 0.2 else every)[0]
    f = 4                                       # se trabaja a 1/4 para que vaya rápido
    d = np.abs(cap - ref).max(-1)
    H, W = d.shape; d = d[:H // f * f, :W // f * f].reshape(H // f, f, W // f, f).mean((1, 3))
    mask = d > 0.06
    out = []
    for x0, y0, x1, y1, n in components(mask):
        bw, bh = (x1 - x0) * f, (y1 - y0) * f
        if min(bw, bh) >= min_side and n > 0.3 * (x1 - x0) * (y1 - y0):
            out.append((int(x0 * f), int(y0 * f), int(bw), int(bh)))
    out.sort(key=lambda b: (b[1] // 40, b[0]))
    return out

def get_box(a, cap, ref):
    if "," in a.caja:
        return tuple(int(v) for v in a.caja.split(","))
    bs = find_boxes(cap, ref, a.minimo)
    i = int(a.caja)
    if not 0 <= i < len(bs): sys.exit(f"ERROR: no hay caja {i} (hay {len(bs)}; mira «cajas»)")
    return bs[i]

# ---------------------------------------------------------------- cajas

def cajas(a):
    cap = load(a.captura); H, W = cap.shape[:2]; ref = load(a.fondo, W, H)
    _, _, _, res = calibrate(cap, ref, np.ones((H, W), bool))
    bs = find_boxes(cap, ref, a.minimo)
    im = Image.fromarray((cap * 255).astype(np.uint8)); dr = ImageDraw.Draw(im)
    for i, (x, y, w, h) in enumerate(bs):
        print(f"{i:3d}: {x},{y},{w},{h}")
        dr.rectangle([x, y, x + w, y + h], outline=(255, 0, 80), width=3)
        dr.text((x + 6, y + 4), str(i), fill=(255, 0, 80))
    p = os.path.splitext(a.captura)[0] + "_cajas.png"; im.save(p)
    print(f"{len(bs)} cajas. Dibujo con los números: {p}")
    print("Las cajas detectadas pueden incluir la sombra. Si una no encaja, pásala a mano: --caja x,y,w,h")

# ---------------------------------------------------------------- medidas

def m_desenfoque(cap, ref, box, a):
    """Anchura 10–90 % de cada borde blanco/negro dentro de la pieza → sigma gaussiana."""
    x, y, w, h = box; m = int(min(w, h) * a.margen)
    L, R = lum(cap), lum(ref)
    widths = []
    for row in range(y + m, y + h - m, 2):
        r, c = R[row, x + m:x + w - m], L[row, x + m:x + w - m]
        es = np.nonzero(np.abs(np.diff(r)) > 0.5)[0]
        gap = np.diff(es).min() if len(es) > 1 else 10 ** 6
        for e in es:
            # mirar ±40 pt alrededor del borde, sin llegar al borde vecino
            half = min(40 * a.escala, 0.45 * gap)
            lo_i, hi_i = int(max(0, e - half)), int(min(len(c), e + half))
            if hi_i - lo_i < 20: continue
            seg = c[lo_i:hi_i]
            q = max(3, len(seg) // 8)
            a0, a1 = seg[:q].mean(), seg[-q:].mean()
            if abs(a1 - a0) < 0.05: continue
            n = (seg - a0) / (a1 - a0)
            def cross(t):
                k = np.nonzero(n >= t)[0]
                if not len(k) or k[0] == 0: return None
                j = k[0]; return j - 1 + (t - n[j - 1]) / max(n[j] - n[j - 1], 1e-6)
            c10, c90 = cross(0.1), cross(0.9)
            if c10 is not None and c90 is not None and c90 > c10: widths.append(c90 - c10)
    if not widths: return {"error": "no encuentro bordes dentro de la pieza (¿fondo «bordes»? ¿caja buena?)"}
    w1090 = float(np.median(widths)); sig = w1090 / 2.563
    out = {"bordes_medidos": len(widths), "ancho_10_90_px": round(w1090, 1),
           "sigma_px": round(sig, 2), "sigma_pt": round(sig / a.escala, 2),
           "kashiplus_cc_blur_dp": round(1.7 * sig / a.escala, 1)}
    if w1090 > 0.6 * half:
        out["aviso"] = "desenfoque muy grande para estas franjas: el valor real puede ser mayor"
    return out

def m_color(cap, ref, box, a):
    """Ajusta lum(cristal) = a·lum(fondo) + b y la saturación, lejos del canto y de los cambios
    de color del fondo. Traduce a sat, tone y white de GlassShader.vivid()."""
    x, y, w, h = box; m = int(min(w, h) * a.margen)
    sl = (slice(y + m, y + h - m), slice(x + m, x + w - m))
    sig = a.sigma if a.sigma else 10 * a.escala
    # Desenfocar con margen alrededor: si no, en el borde del recorte faltaría la casilla vecina
    # que el cristal sí mezcla, y se colarían píxeles «uniformes» que no lo son.
    P = int(3 * sig) + 2
    y0, x0 = max(0, y + m - P), max(0, x + m - P)
    big = blur(ref[y0:y + h - m + P, x0:x + w - m + P], sig)
    rb = big[y + m - y0:y + m - y0 + (h - 2 * m), x + m - x0:x + m - x0 + (w - 2 * m)]
    g = cap[sl]
    # solo píxeles donde el fondo es uniforme alrededor (sin mezcla de casillas por el desenfoque)
    keep = np.abs(rb - ref[sl]).max(-1) < 0.02
    # ni píxeles recortados (blanco o negro puro): ahí el cristal ya no puede subir o bajar más
    keep &= (g.max(-1) < 0.97) & (g.min(-1) > 0.03)
    if keep.sum() < 50: keep = np.ones(keep.shape, bool)
    Lr, Lg = lum(rb)[keep], lum(g)[keep]
    if Lr.std() < 0.02:
        return {"pixeles": int(keep.sum()), "lum_media_fondo": round(float(Lr.mean()), 3),
                "lum_media_cristal": round(float(Lg.mean()), 3), "cambio_lum": round(float(Lg.mean() - Lr.mean()), 3),
                "aviso": "fondo liso: solo da el cambio de brillo a este nivel; sat, tone y white salen con «colores»"}
    else:
        A, B = np.linalg.lstsq(np.stack([Lr, np.ones_like(Lr)], 1), Lg, rcond=None)[0]
    Cr, Cg = rb[keep] - lum(rb)[keep, None], g[keep] - lum(g)[keep, None]
    den = (Cr * Cr).sum()
    s_eff = float((Cg * Cr).sum() / den) if den > 1e-3 else None
    white = max(0.0, float(B))
    tone = float(A) / max(1e-3, 1 - white)
    out = {"pixeles": int(keep.sum()), "ganancia_lum": round(float(A), 3), "desplazamiento_lum": round(float(B), 3),
           "lum_media_fondo": round(float(Lr.mean()), 3), "lum_media_cristal": round(float(Lg.mean()), 3),
           "kashiplus_cc_white": round(white, 3), "kashiplus_cc_tone": round(tone, 3)}
    if s_eff is not None:
        out["saturacion_efectiva"] = round(s_eff, 3)
        out["kashiplus_cc_sat"] = round(s_eff / max(float(A), 1e-3), 3)
    if B < 0: out["nota"] = "el cristal oscurece (desplazamiento negativo): hay un tinte oscuro, no velo blanco"
    return out

def ramp_info(ref, box):
    """Periodo, fase y brillo de una rampa (diente de sierra) del fondo, mirando la fila entera."""
    x, y, w, h = box
    full = lum(ref[y + int(h * 0.3):y + int(h * 0.7)]).mean(0)
    jumps = np.nonzero(np.diff(full) < -0.2)[0] + 1
    if len(jumps) < 2: return None
    P = float(np.median(np.diff(jumps))); ph = float(np.median(jumps % P))
    fr = ((np.arange(len(full)) - ph) % P) / P            # dónde está cada x dentro de su diente (0..1)
    ok = (fr > 0.05) & (fr < 0.95)
    al, be = np.polyfit(fr[ok], full[ok], 1)              # brillo del fondo = al·fr + be
    return P, ph, fr, al, be

def wrap_dist(s, P, ph):
    """Distancia (px) de cada x del fondo al salto de diente más cercano."""
    f = ((s - ph) % P) / P
    return np.minimum(f, 1 - f) * P

def m_refraccion(cap, ref, box, a, extra=None):
    """Cuánto se desplaza lo de detrás según la distancia a los cantos izquierdo y derecho.
    Con las dos rampas: en el centro de la pieza (sin refracción) se ajusta brillo del cristal =
    A·brillo del fondo + B; con eso, el brillo de cada píxel dice de qué x del fondo viene."""
    if not a.sigma: return {"error": "pasa --sigma (el sigma_px que da «desenfoque»)"}
    if not extra: return {"error": "hacen falta las dos rampas: captura y fondo de rampa_a, y --captura2/--fondo2 de rampa_b"}
    x, y, w, h = box
    rows = slice(y + int(h * 0.3), y + int(h * 0.7))
    pairs = [(cap, ref), extra]
    infos = [ramp_info(r, box) for _, r in pairs]
    if None in infos: return {"error": "no veo los dientes de la rampa (¿fondos rampa_a y rampa_b?)"}
    xs = np.arange(x, x + w, dtype=float)
    c = 3 * a.sigma + 2                                   # hasta dónde mezcla el desenfoque
    Lgs = [lum(cp[rows, x:x + w]).mean(0) for cp, _ in pairs]
    # Color del cristal con las dos capturas a la vez: centro de la pieza y lejos de los saltos
    X, Y = [], []
    for Lg, (P, ph, fr, al, be) in zip(Lgs, infos):
        frb = fr[x:x + w]; cen = wrap_dist(xs, P, ph) > c
        cen[:int(w * 0.35)] = False; cen[int(w * 0.65):] = False
        X.append((al * frb + be)[cen]); Y.append(Lg[cen])
    X, Y = np.concatenate(X), np.concatenate(Y)
    if len(X) < 5: return {"error": "la pieza es demasiado estrecha o el desenfoque muy grande para estas rampas"}
    A, B = np.polyfit(X, Y, 1)
    srcs = []
    for Lg, (P, ph, fr, al, be) in zip(Lgs, infos):
        f = (((Lg - B) / A) - be) / al                    # posición dentro del diente que ve cada píxel
        k = np.round((xs - ph - f * P) / P)               # el diente más cercano (desplazamiento < P/2)
        src = ph + (k + f) * P
        src[(f < -0.02) | (f > 1.02)] = np.nan
        srcs.append(src)
    (sa, sb), (ia, ib) = srcs, infos
    # Junto a un salto, el desenfoque da un gris intermedio que parece válido. Los saltos de las dos
    # rampas están a medio diente: como mucho una de las dos está mezclada en cada sitio.
    agree = np.abs(sa - sb) < max(3.0, a.escala)
    hyp_a = (wrap_dist(sa, ib[0], ib[1]) < c) & (wrap_dist(sa, ia[0], ia[1]) > c)   # B mezclada, A buena
    hyp_b = (wrap_dist(sb, ia[0], ia[1]) < c) & (wrap_dist(sb, ib[0], ib[1]) > c)   # A mezclada, B buena
    src = np.where(agree, (sa + sb) / 2, np.where(hyp_a & ~hyp_b, sa, np.where(hyp_b & ~hyp_a, sb, np.nan)))
    shift = src - xs
    half = w // 2; d = np.arange(half)
    left, right = shift[:half], -shift[::-1][:half]       # + = lo de detrás viene de más adentro
    both = np.stack([left, right]); n = (~np.isnan(both)).sum(0)
    sh = np.where(n > 0, np.nansum(both, 0) / np.maximum(n, 1), np.nan)
    k = max(1, int(round(a.escala)))                      # suavizar a 1 pt (sin contar huecos)
    v = np.nan_to_num(sh); cnt = np.convolve((~np.isnan(sh)).astype(float), np.ones(k), "same")
    sm = np.where(cnt > 0, np.convolve(v, np.ones(k), "same") / np.maximum(cnt, 1e-9), np.nan)
    lim = int(half * 0.8); seg = np.abs(sm[:lim])
    if np.all(np.isnan(seg)): return {"error": "no quedan columnas válidas"}
    mx_i = int(np.nanargmax(seg)); mx = float(sm[mx_i])
    big = np.nonzero(seg > 0.1 * abs(mx))[0]
    reach = float(big.max()) if abs(mx) > 0.5 and len(big) else 0.0
    hh = np.nonzero((np.abs(sm) < 0.5 * abs(mx)) & (d > mx_i))[0]
    half_d = float(hh.min()) if abs(mx) > 0.5 and len(hh) else None
    st = max(1, len(d) // 30)
    tabla = [(round(float(i) / a.escala, 1), None if np.isnan(t) else round(float(t) / a.escala, 2)) for i, t in zip(d[::st], sm[::st])]
    diff = np.abs(left - right)[:lim]
    asym = float(np.nanmean(diff)) if np.any(~np.isnan(diff)) else float("nan")
    return {"desplazamiento_max_pt": round(mx / a.escala, 2), "a_distancia_pt": round(mx_i / a.escala, 1),
            "llega_hasta_pt": round(reach / a.escala, 1),
            "mitad_a_pt": round(half_d / a.escala, 1) if half_d is not None else None,
            "asimetria_izq_der_pt": round(asym / a.escala, 2),
            "columnas_validas": f"{int((~np.isnan(sh)).sum())}/{half}",
            "kashiplus_cc_refr_dp": round(abs(mx) / a.escala, 1), "kashiplus_cc_refr_h_dp": round(reach / a.escala, 1),
            "perfil_distancia_pt_desplazamiento_pt": tabla,
            "nota": "los 1–2 pt pegados al canto pueden ser la línea de luz, no refracción; "
                    "si «mitad_a» queda muy cerca del canto comparado con «llega_hasta», la lente es plana (bevel 1)"}

def m_luz(cap, ref, box, a):
    """Perfil de brillo al cruzar cada lado de la pieza: línea de luz (grosor, intensidad) y sombra."""
    x, y, w, h = box; L = lum(cap) - lum(ref)
    o = int(12 * a.escala); n = int(min(w, h) * 0.3)
    sides = {
        "arriba": L[y - o:y + n, x + w // 4:x + 3 * w // 4].mean(1),
        "abajo": L[y + h - n:y + h + o, x + w // 4:x + 3 * w // 4].mean(1)[::-1],
        "izquierda": L[y + h // 4:y + 3 * h // 4, x - o:x + n].mean(0),
        "derecha": L[y + h // 4:y + 3 * h // 4, x + w - n:x + w + o].mean(0)[::-1],
    }
    out = {}
    for k, p in sides.items():
        if len(p) < o + 4: continue
        inner = float(np.median(p[o + len(p[o:]) // 2:]))   # cuerpo del cristal, lejos del canto
        band = p[o - int(2 * a.escala):o + int(8 * a.escala)] - inner
        j = int(np.argmax(band)); pk = float(band[j])
        above = np.nonzero(band > pk / 2)[0]
        fwhm = (above.max() - above.min() + 1) if pk > 0.01 and len(above) else 0
        out[k] = {"pico_sobre_cuerpo": round(pk, 3), "ancho_mitad_pt": round(fwhm / a.escala, 2),
                  "sombra_fuera": round(float(p[:o // 2].mean() - p[0]), 3) if o > 2 else None,
                  "perfil": [round(float(v), 3) for v in p[:o + int(10 * a.escala)][::max(1, int(a.escala))]]}
    if out:
        best = max(out, key=lambda k: out[k]["pico_sobre_cuerpo"])
        out["resumen"] = {"lado_mas_brillante": best,
                          "kashiplus_cc_rim_dp": round(float(np.median([v["ancho_mitad_pt"] for v in out.values() if isinstance(v, dict) and "ancho_mitad_pt" in v])), 2),
                          "nota": "el perfil va de fuera (12 pt) hacia dentro, un valor por punto"}
    return out

# ---------------------------------------------------------------- autoprueba

def prueba(a):
    """Fabrica un cristal falso con valores conocidos sobre cada fondo y comprueba que las medidas
    los encuentran. Sirve para fiarse del script antes de usarlo con capturas de verdad."""
    import tempfile, types
    SIG, SAT, TONE, WHITE, REFR, REFRH, RIM = 12.0, 1.5, 1.1, 0.05, 24.0, 30.0, 0.25
    d = tempfile.mkdtemp(prefix="cristal_prueba_", dir=a.dir)
    fondos(types.SimpleNamespace(ancho=600, alto=1300, salida=d, diente=0))
    x, y, w, h = 100, 400, 400, 300
    xs = np.arange(x, x + w); dl, dr = xs - x, x + w - 1 - xs
    s = REFR * np.clip(1 - np.minimum(dl, dr) / REFRH, 0, 1) ** 2
    src = np.clip(np.round(np.where(dl < dr, xs + s, xs - s)), 0, 599).astype(int)
    for n in ("bordes", "rampa_a", "rampa_b", "colores", "gris"):
        ref = load(f"{d}/{n}.png")
        cap = ref * 0.8 + 0.02                 # el sistema oscurece el fondo, como en el escritorio
        b = blur(cap, SIG)[y:y + h][:, src]    # desenfoque y refracción (lo del canto viene de dentro)
        l = (b @ LUM)[..., None]
        v = (l + (b - l) * SAT) * TONE
        v = v + (1 - v) * WHITE
        v[:2] += RIM                           # línea de luz arriba
        cap[y:y + h, x:x + w] = v
        Image.fromarray((np.clip(cap, 0, 1) * 255).round().astype(np.uint8)).save(f"{d}/cap_{n}.png")
    def run(que, n, **kw):
        ns = types.SimpleNamespace(que=que, captura=f"{d}/cap_{n}.png", fondo=f"{d}/{n}.png", caja="0",
                                   minimo=90, escala=1.0, sigma=kw.get("sigma", 0), margen=0.18, guardar=None, quiet=True,
                                   captura2=kw.get("c2"), fondo2=kw.get("f2"))
        return medir(ns)
    bl = run("desenfoque", "bordes"); co = run("color", "colores", sigma=SIG)
    rf = run("refraccion", "rampa_a", sigma=SIG, c2=f"{d}/cap_rampa_b.png", f2=f"{d}/rampa_b.png"); lz = run("luz", "gris")
    filas = [("sigma (px)", SIG, bl.get("sigma_px")), ("sat", SAT, co.get("kashiplus_cc_sat")),
             ("tone", TONE, co.get("kashiplus_cc_tone")), ("white", WHITE, co.get("kashiplus_cc_white")),
             ("refracción máx (px)", REFR, rf.get("desplazamiento_max_pt")),
             # «llega_hasta» es donde el desplazamiento baja del 10 % del máximo: con este perfil,
             # REFRH·(1 − √0,1), no REFRH (donde se hace cero del todo)
             ("alcance refracción 10 % (px)", REFRH * (1 - 0.1 ** 0.5), rf.get("llega_hasta_pt")),
             ("línea de luz arriba", RIM, lz.get("arriba", {}).get("pico_sobre_cuerpo"))]
    print(f"\n{'medida':26s}{'real':>8s}{'medido':>10s}")
    for k, real, med in filas: print(f"{k:26s}{real:8.3f}{(med if med is not None else float('nan')):10.3f}")
    print(f"\nArchivos de la prueba en {d}")

QUE = {"desenfoque": m_desenfoque, "color": m_color, "refraccion": m_refraccion, "luz": m_luz}

def pretty(r):
    """JSON legible: las listas de números en una sola línea."""
    import re
    t = json.dumps(r, ensure_ascii=False, indent=1)
    return re.sub(r"\[[^\[\]{}]*\]", lambda m: re.sub(r"\s+", " ", m.group(0)), t)

def medir(a):
    cap = load(a.captura); H, W = cap.shape[:2]; ref = load(a.fondo, W, H)
    raw_box = find_boxes(cap, ref, a.minimo) if "," not in a.caja else None
    box = get_box(a, cap, ref)
    x, y, w, h = box
    pad = int(0.15 * min(w, h)) + int(16 * a.escala)
    out_mask = np.ones((H, W), bool)
    out_mask[max(0, y - pad):y + h + pad, max(0, x - pad):x + w + pad] = False
    # Quitar también las demás piezas, para calibrar solo con fondo limpio
    for bx, by, bw, bh in (raw_box or []):
        out_mask[max(0, by - pad):by + bh + pad, max(0, bx - pad):bx + bw + pad] = False
    ref2, g, o, res = calibrate(cap, ref, out_mask)
    if a.que == "refraccion" and getattr(a, "captura2", None):
        c2 = load(a.captura2); f2 = load(a.fondo2, W, H)
        extra = (c2, np.clip(calibrate(c2, f2, out_mask)[0], 0, 1))
        r = m_refraccion(cap, np.clip(ref2, 0, 1), box, a, extra)
    else:
        r = QUE[a.que](cap, np.clip(ref2, 0, 1), box, a)
    r = {"medida": a.que, "caja": box, "escala": a.escala,
         "calibracion_fondo": {"ganancia": [round(v, 3) for v in g], "desplazamiento": [round(v, 3) for v in o],
                               "error_medio_fuera": round(float(res), 4)}, **r}
    if res > 0.04: r["aviso_calibracion"] = "el fondo de la captura no coincide bien con el dibujo (¿zoom de perspectiva? ¿tamaño distinto?)"
    if not getattr(a, "quiet", False): print(pretty(r))
    if a.guardar:
        with open(a.guardar, "a") as f: f.write(json.dumps({"captura": os.path.basename(a.captura), **r}, ensure_ascii=False) + "\n")
    return r

def main():
    p = argparse.ArgumentParser(description="Mide un cristal a partir de capturas sobre fondos de prueba")
    sp = p.add_subparsers(dest="cmd", required=True)
    f = sp.add_parser("fondos"); f.add_argument("--ancho", type=int, default=1179); f.add_argument("--alto", type=int, default=2556)
    f.add_argument("--salida", default="local-build/cristal/fondos")
    f.add_argument("--diente", type=int, default=0, help="ancho del diente de las rampas en px (por defecto, 1/3 del ancho)")
    f.set_defaults(fn=fondos)
    t = sp.add_parser("prueba"); t.add_argument("--dir", default=None, help="carpeta para los archivos de la prueba")
    t.set_defaults(fn=prueba)
    for name, fn in (("cajas", cajas), ("medir", medir)):
        s = sp.add_parser(name)
        if name == "medir": s.add_argument("que", choices=list(QUE))
        s.add_argument("captura"); s.add_argument("fondo")
        s.add_argument("--minimo", type=int, default=90, help="lado mínimo de una pieza, en px")
        if name == "medir":
            s.add_argument("--caja", required=True, help="número de «cajas» o x,y,w,h")
            s.add_argument("--escala", type=float, default=3.0, help="px por punto/dp (iPhone 3, Redmi 14C 2)")
            s.add_argument("--sigma", type=float, default=0, help="desenfoque en px (de «desenfoque»)")
            s.add_argument("--margen", type=float, default=0.18, help="parte de cada lado que no se usa (canto)")
            s.add_argument("--guardar", help="añade el resultado a este archivo .jsonl")
            s.add_argument("--captura2", help="refraccion: la captura con la otra rampa")
            s.add_argument("--fondo2", help="refraccion: la otra rampa")
        s.set_defaults(fn=fn)
    a = p.parse_args(); a.fn(a)

if __name__ == "__main__":
    main()
