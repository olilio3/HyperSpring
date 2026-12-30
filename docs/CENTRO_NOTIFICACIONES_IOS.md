# Centro de notificaciones como el del iPhone: medidas y plan

Plan del 23/12/2026, aprobado ese día. **Fases 0, 1 y 2 hechas, y el reloj de la 3** (secciones 5.1 y 5.2). Está en `cc/NotifSheet.java`, apagado de serie (`telon_nc_sheet`; el reloj, `telon_nc_clock`) y publicado en la 3.7.3.

- Maqueta: `local-build/maqueta/nc_ios.html`.

- Vídeos: `VID_20261215_201038.mp4` (bajada lenta, rápida y cierre) y `VID_20261215_125109.mp4` (bajada rápida), iPhone 18 Pro Max, 30 fotogramas por segundo.
- Lámina con las fases: `local-build/comparacion/nc_iphone_fases.jpg` (solo local).
- Criterio: que quede igual que el iPhone.

## 1. Veredicto

**Hacer con cambios, por fases y apagado de serie.** Se ve muchas veces al día y orienta: las notificaciones bajan con el dedo desde arriba y vuelven allí.

Cambia lo que decía `DISENO.md` («primero el aspecto, después la bajada»). Al mirar los vídeos, **lo que lo hace de iPhone es la lámina que baja**; las tarjetas del Redmi ya tienen casi el mismo ancho. Además, la ficha de la pantalla de bloqueo (`LockSheet`) ya hace el mismo efecto al revés, así que parte del trabajo está hecho.

Fuera del plan: apilar las notificaciones como iOS. HyperOS ya las agrupa, y cambiar cómo coloca la lista es lo que más puede romper SystemUI.

## 2. Qué hace el iPhone

No es un panel que aparece: es **una lámina de cristal del tamaño de la pantalla que baja pegada al dedo**.

1. **Bajada.** El borde de abajo va a la altura del dedo, con las esquinas redondeadas de la pantalla. A través de la lámina se ve el escritorio **nítido, algo más oscuro**. Solo el borde dobla lo de detrás.
2. **Contenido pegado a la lámina.** Linterna y cámara entran primero, luego las tarjetas y al final la hora grande y la fecha. No hay entrada escalonada.
3. **Tarjetas de cristal.** Desenfocan lo que tienen detrás en cada momento, con un filo de luz fino.
4. **Llegada.** Con la lámina abajo, los iconos se borran en unos 100 ms creciendo un poco, y queda el fondo de pantalla limpio. La hora pequeña de la barra se va; wifi y batería se quedan.
5. **Cierre.** Se tira desde abajo y la lámina sube con el dedo. Debajo se ve el fondo **sin iconos**. Al irse, los iconos entran desde más grandes y se colocan en unos 0,3 s.

### Medidas

Fotogramas enderezados a 440 × 956 puntos (error: unos ±5 pt en posiciones y ±33 ms en tiempos). Se pasan al Redmi por el ancho (× 1,636; 2 px por dp).

| | iPhone | Redmi ahora | Redmi, objetivo |
|---|---|---|---|
| Recorrido del dedo hasta abrir | toda la pantalla | 200 px; el resto lo anima solo | toda la pantalla |
| Fondo mientras baja | nítido | desenfocado | nítido |
| Margen lateral de las tarjetas | 20 pt (4,5 %) | 28 px (3,9 %) | 32 px |
| Esquina de la tarjeta | ~24 pt | sin medir | ~40 px |
| Fecha (centro) | 63 pt | entre 185 y 230 px, a la izquierda | 104 px, centrada |
| Hora | de 87 a 469 pt (casi la mitad de la pantalla) | 58 px de alto | ver sección 4 |
| Título «Centro de notificaciones» con X | X de 34 pt a la derecha | X abajo, en el centro | arriba, X de 56 px |
| Linterna y cámara | círculos de 56 pt, a 120 pt del borde de abajo | no hay | 92 px, a 196 px |

### Sin medir

- Hasta dónde hay que bajar para que se quede abierto al soltar: en los vídeos no se suelta a mitad.
- Qué pasa al desplazar una lista larga, y con un fondo de bloqueo distinto al de inicio (en la tienda son el mismo).

## 3. Cómo hacerlo

| Camino | A favor | En contra |
|---|---|---|
| **A. Lámina nuestra y la lista de HyperOS dentro** (recomendado) | Responder, borrar, agrupar y deslizar siguen siendo de HyperOS. Se apaga con un ajuste. Reutiliza `LockSheet` | Hay que frenar las animaciones de HyperOS mientras manda la lámina |
| B. Lista propia | Control total del aspecto | Rehacer respuestas, grupos, música, privacidad… Un fallo deja sin notificaciones |
| C. Modificar `MiuiSystemUI.apk`, como el plugin | Acceso a todo | No es una app aparte: un fallo deja el móvil sin interfaz, y cada actualización obliga a rehacerlo |

### Piezas del camino A

Los nombres se han comprobado en el SystemUI del móvil (OS3.0.302.0); que se comporten como parece, todavía no.

- **`cc/NotifSheet.java` (nuevo).** Estados como los de `LockSheet`: reposo, arrastre, muelle, abierta. La mueve la altura que recibe `NotificationPanelExpandController.setExpandHeight`: HyperOS da el panel por abierto a los 200 px (`expandThresh`), pero esa altura sigue al dedo toda la pantalla.
- **Lámina.** Dibujo en el fondo de la ventana del panel, con el sombreador `LockSheet.CARD`. Solo se pinta la franja del borde y las esquinas; hoy `LockSheet` lo pasa por toda la tarjeta.
- **Contenido.** Se desplazan enteras la lista (`NotificationStackScrollLayout`) y la cabecera. No se toca la posición de cada tarjeta.
- **Frenar a HyperOS** solo mientras manda la lámina: entrada de las tarjetas (`MiuiNotificationPanelAnimControllerImpl.startPanelVisibleAnimation` y `startPanelExpandAnimation`) y desenfoque (`NotificationPanelBlurAnimator.updateBlurRatio…`).
- **Abrir y cerrar sin dedo** (atrás, tocar una notificación, orden del sistema): `show` y `hide` del mismo controlador, con el muelle.
- **Fondo de llegada:** el de bloqueo, con `LockClock.lockWallpaper`, preparado de antemano en su hilo (unos 4,7 MB).
- **Hora:** `LockClock.render`, que ya hace cifras de cristal a partir de un texto (así funciona la vista previa de la app).

### Cuándo no actúa

Pantalla bloqueada, horizontal, notificación flotante estirada y ahorro de batería: se queda lo de HyperOS. Bajar por la derecha sigue abriendo el centro de control, y pasar de uno a otro de lado tiene que seguir funcionando.

## 4. Decisiones tomadas (se pueden cambiar)

- **Hora más pequeña que en el vídeo:** hasta el 27 % de la pantalla. La del vídeo es un tamaño elegido por el usuario del iPhone y deja sitio para 2 o 3 notificaciones. La hora se va hacia arriba al desplazar la lista.
- **Fondo abierto:** el de la pantalla de bloqueo, nítido.
- **Tarjetas sin refracción:** una sola copia desenfocada compartida, un velo y un filo de luz. El cristal completo en cada tarjeta ya dio tirones (2.12.x).
- **Con esto encendido, la «Apertura ColorOS» de las notificaciones se apaga:** las dos moverían lo mismo.

## 5. Fases

Cada fase se puede usar sola y lleva su ajuste. No se pasa a la siguiente sin medir y sin el visto bueno del usuario.

| Fase | Qué se hace | Se da por buena si |
|---|---|---|
| **0. Comprobar** | Maqueta en el navegador con las medidas. Compilación que solo anota: por dónde llega el dedo, en qué orden anima HyperOS y si el mod de Kashi toca las notificaciones (el móvil guarda `kashi_ng_status_systemui … notif=ok`). Medir la fluidez actual | El dedo se puede seguir de arriba abajo y las animaciones de HyperOS se pueden frenar. **Si no, se para aquí** |
| **1. Lámina** | Bajar, soltar a mitad, volver a coger y cerrar. Fondo nítido y borde de cristal. Una placa sencilla en las tarjetas, porque la de HyperOS se pierde (ver 5.1) | El borde va con el dedo; 45 fotogramas por segundo o más, y como mucho un 10 % por debajo del panel de ahora |
| **2. Llegada y cierre** | Pasar al fondo de bloqueo en ~100 ms; al cerrar, fondo sin iconos debajo y luego el escritorio | Sin parpadeos ni fotogramas vacíos, también encima de una app |
| **3. Aspecto** | Fecha y hora de cristal, título con la X, márgenes y esquinas | Comparado con el iPhone al mismo ancho; el texto se lee con fondo claro y oscuro |
| **4. Tarjetas de cristal** | Copia desenfocada, velo y filo | Con 10 notificaciones no baja de lo medido en la fase 3. **Si baja, se quita** |
| **5. Remates** | Linterna y cámara; iconos que entran desde más grandes al cerrar | Opcional; los iconos tienen plan propio en `ENTRADA_INICIO_IOS.md` |

Las fases 1 y 2 son el efecto. Si hubiera que parar, con esas ya parece un iPhone al bajar.

### 5.1. Resultados de la fase 0 (23/12/2026, Redmi 14C, OS3.0.302.0)

La prueba fue más allá de anotar: `NotifSheet` ya hace el recorrido entero, incluida la llegada al fondo de bloqueo. Probado con gestos por adb, no con el dedo.

| Fotogramas por segundo | Panel de HyperOS | Lámina |
|---|---|---|
| Abrir despacio | 38 y 57 | 59 y 60 |
| Abrir rápido | 54 y 53 | 60 y 57 |
| Cerrar | 48 y 53 | entre 52 y 56 |

**Funciona:** el borde va a la altura del dedo hasta abajo; las animaciones de HyperOS se frenan; volver arriba sin soltar, atrás y abrir por orden del sistema; al terminar todo queda en su sitio. Ningún fallo ni cierre. La foto del borde tarda entre 85 y 184 ms. El mod de Kashi no ha estorbado al movimiento.

**Por arreglar en la fase 1:**

1. **Las tarjetas se quedan sin placa.** HyperOS la dibuja con el mismo desenfoque que la lámina apaga, y el texto queda suelto sobre el fondo. Hace falta una placa propia desde la fase 1; el cristal bueno sigue en la fase 4.
2. **Arrepentirse al cerrar.** HyperOS manda un toque cancelado al pasar el gesto de una vista a otra; la lámina lo toma por soltar, y al volver a cogerla cree que se está abriendo. Hay que recordar el tipo de gesto hasta el siguiente toque. Además, HyperOS cierra (`hide(true)`) aunque el dedo haya vuelto abajo.
3. **De lado al centro de control.** El enganche de `ShadeSwitchControllerImpl.setSwitching` se instala pero no salta: la lámina sigue «abierta» hasta que el cambio termina. Hay que engancharse a otro sitio (`onControlCenterAppearChanged` del `NotificationPanelViewControllerInjector`).

**Sin probar:** con el dedo de verdad, encima de una app o de un vídeo, horizontal, pantalla bloqueada, notificación flotante, responder y borrar.

### 5.2. Reloj de bloqueo, placas y arreglos (23/12/2026)

Los tres puntos de la 5.1:

1. **Placas:** una copia muy desenfocada compartida, velo blanco al 12 % y filo. Sin sombreador por tarjeta.
2. **Arrepentirse al cerrar:** al soltar decide el dedo (velocidad y altura del borde), no HyperOS.
3. **De lado:** era un error de lectura; `setSwitching` sí saltaba, pero no lo anotábamos. Al pasar al centro de control se van el fondo, el reloj y el oscurecido.

**Reloj:** es el de la pantalla de bloqueo del usuario, puesto en hora con su `updateTime()` y dibujado de nuevo a escala (`LockClock.stockFor`), hasta el 27 % del alto, el 85 % del ancho o el doble de su tamaño. Con el estilo «oversize» HyperOS encoge las cifras si hay notificaciones: 195 × 240 px pasan a 340 × 422. El cristal tarda entre 146 y 328 ms; mientras, se ve sin cristal. Las tarjetas empiezan debajo porque se agranda el margen de la lista (`updateTopPadding`), y al desplazarla el reloj sube con ella.

**Medido:** abrir, 56 fps; cerrar, entre 53 y 55; desplazar una lista de 7 avisos desplegados, 58.

**Aprendido:**
- HyperOS recorta el fondo de cada tarjeta (`mClipTopAmount`) donde empieza la lista. La placa no debe usar ese recorte, o el texto sube sin fondo.
- Los deslizamientos de lado muy rápidos por adb rebotan también con la función apagada: no es la lámina.
- Al probar gestos de lado, empezar siempre en una zona sin tarjetas: si no, se descartan notificaciones del usuario.

**Canto nítido (pedido por el usuario):** se veían los iconos dobles porque el canto mezclaba la copia doblada con lo real en una franja ancha. Ahora tapa del todo (`Sheet.GLASS`), separa los colores en seis pasos y no oscurece sobre el escritorio ni las apps.

**Más refracción y también hacia los lados (pedido por el usuario):** canto de 56 dp, dobla 18 dp en el filo, colores al 15 % y `SIDE` 0,6 (el borde de abajo inclina los iconos hacia los lados, más cerca de las esquinas). Con 64 dp, 19 dp y 25 % los colores salían a escalones y el cierre bajaba a 49-54 fps. Medido: abrir, 55-59 fps; cerrar, 56-58.

**Antes de publicar (23/12):** en horizontal la lámina salía en la primera bajada, porque la ventana cerrada conserva el tamaño de antes de girar: ahora se mira la pantalla (`lying`). Al volver a vertical, la primera bajada puede ser la de HyperOS por el mismo motivo; la siguiente ya es la lámina. Si no hay foto del fondo (app casi negra o protegida), las tarjetas llevan una placa opaca: el texto de la app se mezclaba con el suyo.

**Por vigilar:** una bajada, justo tras volver al inicio, no arrancó; en tres repeticiones no volvió a pasar.

**Sin probar:** encima de un vídeo, notificación flotante, responder, y otros estilos de reloj.

## 6. Riesgos

- **HyperOS y la lámina peleando por la lista.** Es el mayor. Por eso la fase 0 lo comprueba antes de programar el efecto.
- **Foto del fondo tarde.** El borde necesita una foto de lo que hay detrás, que se pide al tocar. Hasta que llegue, borde con filo de luz y sin doblar. En pantallas protegidas (bancos) se queda así.
- **Fondos animados o de carrusel:** la imagen puede no ser la que se ve en el bloqueo. Reserva: oscurecer lo de detrás.
- **Fallos:** cada enganche en su `try/catch`; cinco fallos seguidos apagan la función y vuelve el panel de HyperOS. Si SystemUI se reinicia dos veces seguidas, no se carga (como `VolumeFx`).
- **Bloqueos del móvil:** cada compilación pide un reinicio de SystemUI y un desbloqueo. Se junta todo para que sea uno por fase.

## 7. Pruebas de cada fase

Bajar lento, rápido y a mitad; coger la lámina al vuelo; cerrar desde abajo, con atrás y tocando una notificación; responder desde la notificación; borrar una y borrar todas; pasar al centro de control de lado; abrir encima de una app, de un vídeo y en horizontal; con el móvil bloqueado; y con 0, 3 y 15 notificaciones. Para las capturas, notificaciones de prueba, no las del usuario.

## Del centro de control a las notificaciones, de lado (24/12, sin publicar)

- **Qué fallaba:** la página de notificaciones entraba vacía y sin desenfoque, los iconos parpadeaban, y el fondo y el reloj aparecían de golpe más de un segundo después de soltar.
- **Por qué:** HyperOS da las notificaciones por abiertas al empezar el gesto (`setSwitching(true)` llama a `show(false)`) y no avisa del final hasta que su muelle se para del todo.
- **Cómo va ahora:** la lámina entra completa y se recorta donde empieza el centro de control (`ccPage`, lo que HyperOS mueve de lado). El reloj sigue a la lista. Los iconos se esconden al llegar, y vuelven si el dedo se arrepiente.
- **Tarjetas:** HyperOS retrasa cada una 200 px más que la anterior (`slideTransX`); entrando de lado se deja a 0 para que vayan con su placa.
- **Desenfoque de las filas:** usa el valor más alto de los dos paneles, así que el centro de control lo deja encendido. Mientras está la lámina se oculta `mBackgroundNormal`; se restaura al cerrar o al irse de lado.
- **Probado:** gesto lento y rápido, arrepentirse a mitad, cerrar nada más llegar, tecla de atrás, tecla de inicio y apertura normal después.
- **Límite de HyperOS:** un gesto muy rápido (300 ms o menos) suele volver al centro de control. Pasa igual con nuestra lámina apagada (1 de 5 pasan; con ella, 2 de 5). A 400 ms pasan todos.
- **Fluidez:** el gesto va a unas 15-20 imágenes por segundo, antes y después del cambio.
- **Sin tocar:** el paso contrario, de notificaciones a centro de control.

## Notificaciones apiladas (24/12: las dos partes hechas y sin publicar)

Idea del usuario, con el vídeo «iOS 26 vs iOS 18 Notifications» (30 fotogramas por segundo). **Veredicto: hacer con cambios, por partes y como opción.** Corrige lo que decía la sección 1: no hace falta cambiar cómo coloca HyperOS la lista, basta con transformar lo que se ve.

**Qué hace el iPhone**

- Las tarjetas chocan con un límite invisible por encima de la linterna y la cámara (hacia el 75 % de la pantalla). La que no cabe se mete **debajo de la anterior**, más estrecha, y solo asoma su borde.
- Se ven dos o tres bordes; el resto, nada.
- Al desplazar, cada tarjeta sale de la pila y se ensancha pegada al dedo. No hay animación aparte.
- En el bloqueo descansan recogidas abajo; al subir, el reloj se encoge para dejarles sitio (iOS 26).

**Parte 1: centro de notificaciones.** Las placas ya son nuestras. Tras colocar HyperOS cada fila, se calcula cuánto pasa del límite y con eso se mueve, se estrecha y se recorta (placa y contenido a la vez). Las filas tapadas no deben recibir toques.

**Parte 2: pantalla de bloqueo.** Más difícil:

- Las placas son de HyperOS, y oculta las que pasan de `AmbientState.maxAllowedKeyguardNotifications` (`updateOutOfMaxDisplayedState`).
- Deslizar hacia arriba desbloquea. Solo abriría la pila el gesto que empiece encima de ella; el resto de la pantalla sigue desbloqueando.
- El reloj de bloqueo que se encoge queda fuera por ahora.

**Riesgos:** pulsar una tarjeta tapada, borrar o desplegar un grupo dentro de la pila, y que el recorte cueste fluidez.

### Cómo quedó la parte 1

- **Ajuste:** `telon_nc_pile`, encendido de serie (solo actúa con `telon_nc_sheet`). Código: `NotifSheet.pile`.
- **Medidas (iOS 26):** tope al 75,5 % de la pantalla, 10 dp a la vista y un 4 % más estrecha por nivel, dos bordes visibles.
- **Cómo:** al dibujar la lámina se calcula la «hondura» de cada fila y se le pone matriz de animación y recorte. La posición que usa HyperOS no cambia. Las placas se pintan de la última a la primera.
- **Tarjetas altas** (más de 200 dp, como un grupo desplegado): primero se acortan por abajo y luego se meten debajo.
- **Toques:** una fila con hondura de 0,5 o más no se puede pulsar (`pointInView`, `getChildAtPosition`).
- **Alcance de la lista:** `getScrollRange` se alarga para que la última tarjeta pueda salir de la pila.
- **Fluidez:** igual con pila que sin ella (25-26 fotogramas de media al abrir, frente a 24).

## La salida (24/12, sin publicar)

- **El fondo de bloqueo es de la lámina.** Antes ocupaba toda la pantalla y al final cambiaba de golpe al de inicio. Ahora sube con ella y por debajo se ve lo que haya de verdad. En los vídeos del iPhone los dos fondos son iguales, así que con fondos distintos es una suposición.
- **Gestos muy rápidos:** el dedo puede levantarse con la lámina aún en OPEN; su velocidad se guarda también entonces. Con 100 ms o más cierra; el de 60 ms (simulado) todavía se queda abierto.
- **Final:** se espera a `visible=false` antes de soltar las tarjetas. Con la tecla de inicio llegaba más tarde y los textos asomaban sobre el escritorio.
- **Atascos al soltar:** el muelle avanza como mucho 34 ms por fotograma, así que no da saltos.

**Lecciones para probar:** a la altura del botón de borrar (y de 1444 a 1534) el gesto de lado no funciona, con o sin nuestra lámina. Las capturas con notificaciones se borran enseguida: puede entrar un mensaje real en mitad de la prueba.

## Tarjetas de cristal (24/12, sin publicar)

- **Ajuste:** `telon_nc_glass`, encendido de serie. Usa los ajustes de «Cristal líquido» (`GlassLook`), sin deslizadores propios. Lo único que no usa es el aumento, porque solo se dobla el borde.
- **El centro** es una imagen: el fondo de bloqueo con el desenfoque y el color ya hechos (`Images.glass`), una vez por fondo y ajustes. **El borde** es un anillo con el sombreador (`Sheet.drawCard`).
- **Al abrir y al volver al escritorio** aparece y se va a la vez que el fondo de bloqueo (`wp`). Sobre la foto del escritorio las placas son las de antes.
- **Coste de la gráfica por fotograma** (gfxinfo de SystemUI, 4 tarjetas, percentiles 50 / 90 / 95):

| | 50 | 90 | 95 |
|---|---|---|---|
| Sin cristal | 5 ms | 10 ms | 11 ms |
| Cuerpo y luz en dos pasadas (descartado) | 9 ms | 17-18 ms | 20-22 ms |
| **Una pasada** (`GlassLook.once`) y sin calcular lo tapado en la pila | 8-9 ms | 13-16 ms | 16-17 ms |

- Los huecos de más de 34 ms por gesto son los mismos (3,9 de media con cristal y 4,6 sin él). En reposo, 0 fotogramas en 2 s.
- A 60 Hz va justo. Si hay que ahorrar más: quitar el filtro de 4 lecturas (`atS`) mientras se mueve.

## La pila en la pantalla de bloqueo (24/12, sin publicar)

- **Ajuste:** `telon_lock_pile`, encendido de serie. Código: `cc/LockPile.java`. Necesita `telon_nc_sheet`, porque usa sus imágenes, sus placas y su pila.
- **Colocar:** HyperOS decide cuántas caben (`maxAllowedKeyguardNotifications`) y hace invisibles las demás en `StackScrollAlgorithmInjector.updateOutOfMaxDisplayedState`. Ese método se sustituye: las que sobran se ponen a continuación y la pila las recoge. **Solo hay pila si no caben todas.**
- **Placas:** el fondo de la propia lista (`Sheet.lock`), así que suben con la ficha de cristal al desbloquear. Son del mismo cristal que en el centro de notificaciones. «No molestar» no es una fila normal y conserva el suyo.
- **Dedo:** solo se coge si empieza encima de la pila (o de la lista, si ya está desplazada). En el resto se desbloquea como siempre. No se coge con el PIN delante ni con la lista a medio ver (`free`).
- **Arriba:** la tarjeta se corta donde empieza la lista, para no tapar el reloj. El reloj no se encoge como en iOS 26.
- **Al apagar la pantalla** la lista vuelve a su sitio. Con las notificaciones bajadas encima del bloqueo manda HyperOS.
- **Coste de la gráfica** (percentiles 50 / 90 / 95): desbloquear, 11 / 13 / 14 ms con pila y 10 / 15 / 16 sin ella; recorrer la lista, 8 / 10 / 11.

**Lecciones:** al quitarle un gesto a HyperOS, el ACTION_CANCEL va con las coordenadas de donde empezó el dedo; con las actuales, un gesto rápido se tomaba como impulso y desbloqueaba. Todo esto se prueba con el móvil bloqueado, sin pedir el PIN; tras reiniciar SystemUI hay que esperar unos 20 s.
