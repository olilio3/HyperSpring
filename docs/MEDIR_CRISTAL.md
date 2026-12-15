# Medir el cristal de iOS 26 (sin tocar el software de Apple)

Para que nuestro cristal se parezca al de iOS 26 no sacamos nada del firmware: la licencia de iOS
prohíbe descompilarlo y meter su código en HyperSpring (Apache-2.0, público) sería un problema.
En lugar de eso **medimos lo que se ve**. Ponemos de fondo de pantalla unos dibujos que generamos
nosotros y hacemos capturas con el cristal encima. Después el script compara lo que se ve a través
del cristal con el dibujo original.

Salen números que se pasan directamente a los ajustes de «Cristal líquido» (`kashiplus_cc_*`):

| Medida | Fondo | Qué da | Ajuste nuestro |
|---|---|---|---|
| `desenfoque` | `bordes` | cuánto se ensancha un borde nítido → sigma | `kashiplus_cc_blur` ≈ 1,7 × sigma (dp) |
| `color` | `colores` | brillo, velo y saturación | `_tone`, `_white`, `_sat` |
| `refraccion` | `rampa_a` + `rampa_b` | cuánto se dobla lo de detrás según la distancia al canto | `_refr`, `_refr_h`, `_bevel` |
| `luz` | `gris` y `negro` | grosor e intensidad de la línea de luz y hacia dónde apunta | `_rim`, `_rim_gain` |

Herramienta: `local-build/glass_measure.py`. Necesita numpy y Pillow, que están en el entorno
del proyecto (`.venv`):

```bash
python3 -m venv .venv && .venv/bin/pip install numpy pillow   # solo la primera vez
.venv/bin/python local-build/glass_measure.py prueba            # comprueba el script con un cristal falso
```

`prueba` fabrica un cristal con valores conocidos y comprueba que el script los encuentra.
La última vez dio: sigma 11,9 de 12, sat 1,50, tone 1,10, white 0,05 y refracción 24,5 de 24.

---

## 1. Generar los fondos

Tienen que medir **exactamente** lo mismo que la pantalla, para que no se escalen:

| Móvil | Tamaño | Escala (`--escala`) |
|---|---|---|
| iPhone 16 Pro / 15 Pro / 15 / 16 | 1179 × 2556 (16 Pro: 1206 × 2622) | 3 |
| iPhone 16 Pro Max | 1320 × 2868 | 3 |
| iPhone 15 Pro Max / 15 Plus / 16 Plus | 1290 × 2796 | 3 |
| iPhone 13 / 14 | 1170 × 2532 | 3 |
| Redmi 14C | 720 × 1640 | densidad / 160 (`adb shell wm density`) |

Si dudas del tamaño, haz una captura cualquiera en el iPhone y mira cuánto mide.

```bash
.venv/bin/python local-build/glass_measure.py fondos --ancho 1179 --alto 2556 --salida local-build/cristal/iphone
```

Salen `bordes`, `rampa_a`, `rampa_b`, `colores`, `gris`, `negro` y `blanco`. La carpeta
`local-build/cristal/` no se sube al repositorio.

## 2. Preparar el iPhone (iOS 26)

- **Ajustes → Accesibilidad → Pantalla y tamaño del texto:** «Reducir transparencia» y «Aumentar
  contraste» **desactivados**.
- **Ajustes → Pantalla y brillo → Liquid Glass:** apunta cuál está elegido, «Transparente» o
  «Tintado». Lo ideal es medir las dos opciones.
- **Modo claro u oscuro:** mide primero en uno y apunta cuál era. El oscuro oscurece el fondo de
  pantalla, pero el script lo compensa solo.
- **Fondo de pantalla:** pasa los PNG al iPhone **como archivo**, no como foto. WhatsApp y otras apps
  los comprimen y estropean la medida. Sirven iCloud Drive, un correo o un cable con `ifuse`
  (`sudo pacman -S ifuse`). Al ponerlo de fondo:
  - **Zoom de perspectiva desactivado** (menú «…» del editor): si no, el fondo se agranda y se mueve.
  - **Efecto de profundidad desactivado**, y sin filtros ni estilos.
  - En la pantalla de inicio, el mismo fondo y **sin desenfocar** («Original»).
- **No molestar** activado, para que no aparezca ninguna notificación en las capturas.

## 3. Qué capturar

Por cada pieza de cristal, una captura con cada fondo. Los nombres van así: `pieza_fondo.png`.

| Pieza | Cómo | Fondos |
|---|---|---|
| `cc`: centro de control | abrirlo del todo y capturar | bordes, colores, rampa_a, rampa_b, gris, negro |
| `dock` | escritorio | los mismos |
| `carpeta` | carpeta abierta | los mismos |
| `notif`: notificación | pantalla de bloqueo con una notificación tuya de prueba | gris, negro, colores |
| `volumen` | pulsar volumen y capturar enseguida (opcional) | gris, colores |

Mete las capturas en `local-build/cristal/capturas/` **sin recortar ni editar**. Antes de
compartirlas, comprueba que no salen datos personales: nombre, red Wi-Fi, notificaciones.

## 4. Medir

```bash
M=".venv/bin/python local-build/glass_measure.py"
F=local-build/cristal/iphone
C=local-build/cristal/capturas

# 1) Qué piezas ve el script. También guarda cc_bordes_cajas.png con un número en cada pieza.
$M cajas $C/cc_bordes.png $F/bordes.png

# 2) Desenfoque de la pieza 3 (por ejemplo): apunta el sigma_px
$M medir desenfoque $C/cc_bordes.png $F/bordes.png --caja 3 --escala 3 --guardar $C/resultados.jsonl

# 3) Color, refracción y luz de la misma pieza, con ese sigma
$M medir color $C/cc_colores.png $F/colores.png --caja 3 --escala 3 --sigma 30 --guardar $C/resultados.jsonl
$M medir refraccion $C/cc_rampa_a.png $F/rampa_a.png --captura2 $C/cc_rampa_b.png --fondo2 $F/rampa_b.png \
   --caja 3 --escala 3 --sigma 30 --guardar $C/resultados.jsonl
$M medir luz $C/cc_negro.png $F/negro.png --caja 3 --escala 3 --guardar $C/resultados.jsonl
```

- Los números de `cajas` pueden cambiar de un fondo a otro. Si no coinciden, pasa la caja a mano:
  `--caja x,y,w,h` (los cuatro números que imprime `cajas`).
- Si una caja incluye la sombra de la pieza, ajústala a mano al borde del cristal.
- El orden importa: primero `desenfoque`, porque `color` y `refraccion` necesitan su sigma.
- Todo sale en **puntos** (pt de iOS ≈ dp de Android) y con el nombre del ajuste nuestro que le
  corresponde.

## 5. Después

1. Los resultados (`resultados.jsonl`) se pasan a Claude, que los compara con nuestros valores por
   defecto de `cc/Tune.java` y propone los cambios.
2. Se repite lo mismo con HyperSpring en el Redmi (capturas con `adb exec-out screencap -p > x.png`)
   para comprobar que, con los valores nuevos, nuestras medidas coinciden con las del iPhone.
3. Lo que no encaje con nuestro modelo se apunta en `docs/DISENO.md`: por ejemplo, una refracción con
   otra forma de perfil o un tinte que no sea gris.

## Límites que conviene saber

- Se mide el cristal **quieto**. Lo que se mueve (el brillo que sigue al giroscopio, los muelles) se
  ve mejor en grabaciones, que este script no analiza.
- El script supone que el color del cristal es «brillo × A + B, y saturación × S». Si iOS hace algo
  distinto, como un tinte de color o una curva rara, el ajuste sale con más error. Se nota en que
  `colores` y `gris` no cuadran entre sí.
- En los 1–2 pt pegados al canto se mezclan la línea de luz y la refracción.
- Con mucho desenfoque (sigma por encima de 1/12 del ancho del diente de la rampa) quedan huecos
  en la refracción. En ese caso, vuelve a generar las rampas con un diente más ancho
  (`fondos ... --diente 600`). La refracción máxima que se puede medir es medio diente.
