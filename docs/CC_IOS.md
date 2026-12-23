# Centro de control como el del iPhone: medidas y plan

Propuesta del 22/12/2026, **pendiente de aprobar**. No hay nada programado todavía.

- Maqueta: `local-build/maqueta/cc_ios.html` (configuración «maqueta» de `.claude/launch.json`, puerto 8765).
- Lámina iPhone / Redmi: `local-build/comparacion/cc_apertura_iphone_redmi.jpg`.
- Lo que se busca, en palabras del usuario: «como el de Kashi pero mucho más parecido y realista. Con esquinas redondeadas, animaciones de arrastre y rendimiento».

## 1. Cómo se midió

- **iPhone:** vídeos de tienda a 30 fotogramas por segundo (iPhone 18 Pro Max, `VID_20261215_124914.mp4`; iPhone 18 Pro, `PXL_20261215_123917673.mp4`), enderezados a 440 × 956 puntos con las esquinas de la pantalla. Error aproximado: ±2 puntos en tamaños y ±33 ms en tiempos.
- **Redmi 14C:** captura de pantalla, `screenrecord` y `dumpsys gfxinfo … framestats`, con toques simulados y la pantalla a 60 Hz. Con el iOS Control Center de Kashi y los ajustes del usuario.

## 2. Diferencias

### Quieto

| | iPhone | Redmi ahora | ¿Se nota? |
|---|---|---|---|
| Hueco entre piezas (% del ancho) | 3,2 % | 4,0 % | Poco |
| Ancho de un botón o píldora | 17,3 % | 17,8 % | No |
| Botón redondo frente a la píldora de su fila | igual de alto (76 y 77 pt) | más pequeño (122 y 127 px) | Sí: los bordes no se alinean |
| Margen lateral | 10,7 % | 8,5 % | Algo: el corazón y la nota quedan muy pegados al borde |
| Primer módulo desde arriba, en reposo | 12 % del alto (unos 115 pt) | 16,1 % | Sí |
| Esquinas de los módulos 2 × 2 | redondeo casi igual | casi igual | No (comparado a ojo, a la misma escala) |

> Corregido el 22/12: antes ponía 14,5 %, medido con el dedo aún tirando del panel (lo vio el usuario). El valor bueno sale del vídeo del 18 Pro Max en el segundo 8, ya quieto (±4 pt).

La disposición de Kashi ya es muy buena. **Lo que lo delata es el movimiento**, no la posición.

### En movimiento

| | iPhone | Redmi ahora |
|---|---|---|
| Fondo al abrir | desenfocado del todo en un fotograma de vídeo (unos 33 ms) | nítido durante 250-300 ms; piezas transparentes encima de los iconos |
| Piezas al abrir | a su ancho final desde el principio; aparecen en 100-130 ms | crecen del 84 al 100 %; tardan unos 650 ms en asentarse |
| Tirar y soltar | con el dedo a unos 575 px, la primera fila baja 146 px y la última 1,27 veces más; van pegadas al dedo. Al soltar vuelven en ~0,2 s (la de abajo, ~0,27) sin pasarse | Antes: 1,42 veces, ~0,6 s y se pasaba 8 px. Desde el 22/12: 1,28 veces, ~0,25 s (abajo ~0,3) y sin pasarse. Al tirar van sin muelle. La rejilla empieza a bajar a los 45 dp de dedo (90 px); antes, unos 208 px (iPhone ~60) |
| Forma de las piezas mientras el dedo tira | 5 % más altas y 3,5 % más estrechas con las piezas ~82 dp más abajo | Desde el 22/12, igual (tope 8 %) |
| Cerrar | se borran en unos 130 ms subiendo un poco | encogen y se borran en unos 300 ms |
| Ampliar conexiones | unos 200 ms; crece desde su sitio y lo demás desaparece | más de 500 ms; los iconos vuelan primero y el cristal llega al final |
| Iconos de estado (batería, red) | bajan junto a las piezas | cruzan por encima de los módulos durante unos 500 ms |

El estiramiento se vio porque los botones redondos salen un 5-6 % más altos que anchos mientras el dedo tira, y redondos sin dedo. Pasa en los dos iPhone.

### Sin medir

- Si el desenfoque del fondo sigue al dedo al arrastrar muy despacio.
- Cómo se hunde un botón al pulsarlo.

## 3. Rendimiento de partida

Fotogramas por segundo reales de la ventana del panel (dos pasadas con cristal, una sin él):

| | Con el cristal de HyperSpring | Sin él |
|---|---|---|
| Abrir | 26 y 28 | 47 |
| Arrastrar despacio | 26 y 29 | 53 |
| Cambiar de página | 22 y 25 | 59 |
| Cerrar | 40 y 47 | 59 |
| Abierto y quieto | 44 y 46 | 57 |

- Por fotograma, nuestro cristal añade unos 14 ms de GPU (26 frente a 11,5) y unos 15 ms del hilo principal al arrastrar (28 frente a 13).
- De que el dedo se mueve a que el fotograma está listo pasan 80-100 ms, frente a unos 30 sin cristal.
- Con el panel quieto se sigue dibujando sin parar; el texto que se desliza en «Modo ultimate» es un posible motivo, sin comprobar.
- Sin nuestro cristal tampoco llega a 60 al abrir: ese resto es de HyperOS y de Kashi.

**Conclusión:** el primer freno es nuestro. Añadir animaciones antes de arreglarlo las haría ir a unos 27 fotogramas.

## 4. Cómo hacerlo

| Camino | A favor | En contra |
|---|---|---|
| **A. Encima del de Kashi, con hooks** (recomendado) | Los botones, el brillo, la música y el modo edición siguen siendo los suyos. Cada fase se apaga con un ajuste. Un fallo deja el panel de siempre | Hay que ganarle a sus animaciones; si Kashi cambia sus nombres, esa fase deja de actuar |
| **B. Panel propio** | Control total | Rehacer cada botón, la música, los dispositivos y la edición, y mantenerlo en cada HyperOS. Un fallo deja sin centro de control |

> **Decisión del usuario (22/12): camino C, modificar directamente el APK del plugin** que ya lleva el mod de Kashi. Ver la sección 7.

El movimiento del iPhone es casi todo **mover, estirar y fundir la rejilla entera**, y eso se puede hacer desde fuera. Por eso B no compensa.

## 5. Fases

Cada una con su ajuste, apagada de serie hasta que el usuario la valide.

1. **Fluidez.** Mientras el panel se mueve, el cristal se dibuja una vez y se mueve ya dibujado; al parar, vuelve el normal. Es lo que se hizo con el dock y las carpetas durante el genio (de 23 a 11 ms). Meta: 45 fotogramas por segundo o más al abrir y arrastrar. Riesgo: que se note el cambio al parar.
2. **Abrir y cerrar.** Fondo desenfocado enseguida, piezas a tamaño final, fundido de 130 ms y los iconos de estado bajando con las piezas. Riesgo: HyperOS puede no dejar adelantar su desenfoque.
3. **Tirar y estirar.** La rejilla sigue al dedo con goma, se alarga hasta un 5 % y vuelve con muelle. Necesita el vídeo de la sección 6 para afinar.
4. **Tamaños.** Botones redondos a la altura de la píldora y rejilla a 0,95 para ganar margen.
5. **Ampliar módulos.** Conexiones y música creciendo desde su sitio en unos 200 ms. Es la de más riesgo: Kashi ya anima eso, y en `DISENO.md` consta como «no hacer» por ese motivo. Decidir después de ver las otras cuatro.

Fuera: copiar código de Kashi, sacar nada del firmware de Apple y tocar el desenfoque que ha elegido el usuario.

## 6. Vídeo del iPhone que falta

Cámara lenta a 240 fps, móvil fijo y de frente, pantalla entera visible y el dedo entrando desde el borde derecho para no tapar:

1. Bajar **muy despacio** desde la esquina, parar a mitad 1 segundo y volver a subir sin soltar.
2. Bajar hasta abajo del todo, aguantar 1 segundo y soltar.
3. Abrir con un gesto rápido y cerrar deslizando hacia arriba.
4. Mantener pulsado el bloque de conexiones hasta que se amplíe y cerrarlo. Lo mismo con la música.
5. Mantener pulsado un botón redondo y soltar.

Las fases 1 y 2 no lo necesitan.

## 7. Camino elegido: modificar el APK

- **Qué APK:** `miui.systemui.plugin` 17.1.5.51.0 con el mod de Kashi (el centro de control vive en el plugin, no en `MiuiSystemUI.apk`). Copia en `~/plugin-cc/originales/instalado.apk` (sha256 `5428190a…f6f1c9`) y el de Xiaomi 17.1.5.23 al lado. Fuera del repo: ni el código de Xiaomi ni el de Kashi se publican.
- **Qué cambia Kashi:** 461 clases añadidas sobre las de Xiaomi (336 en `com.kashi.ios`). El reparto de la rejilla (`MainPanelContentDistributor`) está ofuscado: no se toca.
- **Dónde entrar, en código de Xiaomi con nombres legibles** (localizado por nombre, falta leerlo y probarlo): `ControlCenterExpandController` (`onExpandChange`, `showPanel`, `hidePanel`), `BlurController.showBlur`, `MainPanelItemViewHolder` (`calExpandedStretch`, `updateEases`, `changeVisible`), `MainPanelAnimController`.
- **Vuelta atrás:** el módulo `systemui_rescue` del móvil guarda una copia idéntica del APK actual y la repone tras 3 cierres en 2 minutos. No detecta un panel que va mal sin cerrarse: para eso, `systemui-rescue.sh restore-plugin` a mano.
- **Límite:** cada versión nueva de Kashi obliga a rehacer los cambios. El freno del cristal es de HyperSpring y se arregla allí, no en el APK.

### Medidas para la pantalla del Redmi (720 × 1640, 2 px por dp)

El iPhone pasa a esta pantalla por el **ancho** (720 / 440 = 1,636), para no deformar las piezas. El Redmi es más alargado, así que el espacio que sobra queda abajo.

| | iPhone | Redmi ahora | Redmi, objetivo |
|---|---|---|---|
| Pieza de 1 × 1 | 76 pt | 128 px | 124 px (62 dp) |
| Botón redondo | 76 pt | 122 px | 124 px |
| Hueco | 14 pt | 28,5 px | 23 px (11,5 dp) |
| Margen lateral | 47 pt | 62 px | 77 px (38,5 dp) |
| Primer módulo, en reposo | 115 pt | 264 px | 188 px (94 dp) |

### Primera versión: abrir y cerrar (montada el 22/12, sin instalar)

`~/plugin-cc/plugin_fase1.apk` (sha256 `94763b65…`). Se rehace con `parche.py` (cambia el código), `smali -a 29`, `montar.py` (mete solo `classes.dex`) y `bloque.py` (conserva el bloque de firma de Kashi; lo acepta la omisión de firmas del móvil).

| | Antes | Ahora | Dónde |
|---|---|---|---|
| Tamaño inicial de cada pieza | 65 % | 100 % | `MainPanelItemViewHolder.getExpandScale` |
| Retraso entre piezas | hasta unos 100 ms | ninguno | `changeVisible` |
| Salen juntas desde la esquina | sí | no, cada una en su sitio | `onFrameCallback` |
| Muelle al aparecer / desaparecer | 0,4-0,6 s / 0,2-0,25 s | 0,15 s / 0,13 s | `updateEases` |
| Fondo borroso del todo | al final del recorrido | a la mitad | `BlurController.setBlurRatio` |
| Muelle del fondo | 0,35 s | 0,18 s | `BlurController.onCreate` |

Comprobado: el resto de archivos del APK son idénticos, solo cambian 2 clases y la máquina virtual del móvil las acepta. **Sin comprobar:** que se instale, cómo se ve y los fotogramas. Los iconos de estado que cruzan las piezas no están tocados.

Ojo con `systemui_rescue`: a los 5 minutos sin fallos guarda la versión nueva como buena. Para volver a la de Kashi, instalar `~/plugin-cc/originales/instalado.apk`.

### Segunda versión: vaivén al cambiar de sección (instalada el 22/12)

`~/plugin-cc/plugin_vaiven.apk` (sha256 `95cb0af0…`); incluye también «abrir y cerrar». Se rehace entera con `~/plugin-cc/hacer.sh` y se prueba sin instalar con `verif.sh`.

Medido en grabaciones: iPhone 18 Pro Max y Redmi, de los controles a la música (un cambio cada uno; tiempos ±33-50 ms):

| Al llegar la sección | iPhone | Redmi antes | Redmi ahora |
|---|---|---|---|
| Ancho de la tarjeta | −5,5 % | sin medir | −6 % |
| Alto de la tarjeta | +4,7 % | sin medir | +4,5 % |
| Se pasa de su sitio y vuelve | sí | no | sí |
| Duración total | unos 0,6 s | unos 1,7 s | unos 0,65 s, más el asentado final |

«Antes» es la lista de Xiaomi con su muelle, el que se usaba siempre.

**Final más suelto (22/12, el usuario: «que se mueva un poco para abajo para que no parezca que está anclada»):** al volver ya no frena justo en su sitio; se pasa unos 8 px por el otro lado y se asienta en torno a 1 s (medido: +38, −8, 0 px). Es el mismo muelle con menos freno desde el punto más alto (`Vaiven.Z_FINAL` 0,456). No está medido en el iPhone: lo pidió el usuario.

Lo que hay que saber:
- **La lista de Xiaomi (`RemixRecyclerView`) ignora la curva y la duración** de `smoothScrollBy` y usa su muelle. Los 380 ms que pide Kashi no se aplicaban. Está parcheada para respetarlas solo con `Vaiven$Salto`.
- Su modo con curva (`miuix OverScroller`, modo 0) cuenta en nanosegundos: la duración se le pasa en nanosegundos.
- El suavizado de la forma de Kashi va por fotograma. A 20-25 fps no daba tiempo a deformar (salía −1,4 %); ahora depende del tiempo.
- La lista no puede pasarse de la primera ni de la última sección: se para al llegar y el rebote se dibuja moviendo las piezas (tope 20 dp).
- El movimiento está en `com.icehome.cc.Vaiven` (`~/plugin-cc/java`). Respeta «Wiggle animation»: en Off queda el salto de antes.
- Al instalarlo, SystemUI recarga el plugin sin reiniciarse: no se bloquea el móvil.
- Va a unos 20-25 fps durante el cambio de sección, con el cristal de HyperSpring activado.
- Sin comprobar: secciones de red y las dos últimas, el ajuste en Off e Intermediate, y «abrir y cerrar» medido.
