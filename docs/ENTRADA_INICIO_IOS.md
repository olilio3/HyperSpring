# Entrada a la pantalla de inicio como la del iPhone: medidas y plan

Plan del 24/12/2026, aprobado y programado ese día (sección 8). Está en `HomeEnter.java` (launcher) y `cc/HomeSignal.java` (SystemUI), apagado de serie (`icehome_home_enter`) y sin publicar.

- Vídeos (iPhone 18 Pro Max, 30 fotogramas por segundo): cierre del centro de notificaciones en `VID_20261215_201038.mp4` (8,7 s) y `VID_20261215_124914.mp4` (54,2 s); desbloqueo en `VID_20261215_125131.mp4` (13,4 s).
- Láminas, solo locales: `local-build/comparacion/entrada_inicio_iphone_nc.jpg` y `entrada_inicio_iphone_desbloqueo.jpg`.
- Criterio: que quede igual que el iPhone.

## 1. Veredicto

**Hacer con cambios: una sola animación para los dos casos, en el launcher y apagada de serie.** Se ve muchas veces al día, dura menos de medio segundo y completa la lámina del centro de notificaciones.

El ROADMAP descartaba la «entrada en cascada al desbloquear» por vistosa y por la carga. Esto es distinto en dos cosas:

- HyperOS ya anima los iconos uno a uno al desbloquear (`UserPresentAnimationCompat…`). La nuestra la **sustituye**, no se suma.
- No es un adorno suelto: la lámina se va y los iconos ocupan su sitio.

La duda de la carga sigue en pie, y por eso la fase 1 la mide antes de seguir.

## 2. Qué hace el iPhone

Es **la misma animación** al desbloquear y al cerrar el centro de notificaciones.

1. **Mientras la lámina sube, debajo solo está el fondo.** No hay iconos, ni dock, ni barra de estado, aunque se arrastre despacio.
2. **Los iconos arrancan cuando el borde de la lámina está casi arriba** (en torno al 10 % de la pantalla), sin esperar a que desaparezca. La barra de estado aparece a la vez.
3. **Vienen de muy cerca.** Empiezan unas 4 veces más grandes y separados del centro de la pantalla en la misma proporción, así que casi todos empiezan fuera. Es como si cayeran hacia el fondo.
4. **Primero el centro y después los bordes.** Los cuatro iconos centrales están casi en su sitio a los 130 ms; el dock, a los 170-200 ms; los widgets de arriba, a unos 400-450 ms.
5. **Frenan sin rebote.** No se aprecia que se pasen de su sitio.
6. **Casi no hay fundido.** Son opacos prácticamente desde que se ven. El fondo no se mueve de forma apreciable.

Separación entre dos iconos centrales (Notas y Recordatorios), comparada con la final:

| Fotograma (33 ms) | 0 | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|---|
| Al cerrar el centro de notificaciones | 4,2 | 2,6 | 1,56 | 1,22 | 1,09 | 1,01 |
| Al desbloquear | 3,0 | 1,81 | 1,30 | 1,11 | 1,01 | |

Las dos encajan con un muelle sin rebote de respuesta 0,16 s que empieza en escala 4-5. Los widgets de arriba: 1,2 → 1,09 → 1,0 entre los 230 y los 450 ms, más lentos que los iconos.

**Precisión:** medido a mano sobre vídeo de 30 fps; cada fotograma mezcla varias posiciones. Los tiempos tienen un margen de unos 30 ms y las escalas, de un 5-10 %. El retraso de los bordes es lo menos seguro.

## 3. Qué hay ya en el móvil

- **HyperOS** tiene su animación de desbloqueo: esconde los iconos al apagar la pantalla y los suelta con la cámara y un retraso según la distancia. Solo actúa al desbloquear, no al cerrar las notificaciones.
- **`UnlockZoom`** (nuestro, `icehome_unlock_zoom`, 0 de serie): agranda todo el escritorio un 6 % y lo devuelve. Es de una pieza, sin orden.
- **`FluidClock` / `FluidHome`:** ya hay un canal directo entre SystemUI y el launcher (`Messenger`), pero se abre al apagar la pantalla y solo sirve para el reloj.
- **`NotifSheet` y `LockSheet`** saben en cada fotograma dónde está el borde de la lámina: de ahí sale el aviso de arranque.

## 4. Cómo se hará

**Launcher, `HomeEnter.java` (nuevo):**

- Reúne lo visible: iconos, carpetas y widgets de la página actual, y las piezas del dock. Guarda su distancia al centro de la pantalla.
- `hide()`: los deja invisibles. `play()`: cada pieza va de escala 4,5 a 1 con el muelle de 0,16 s, desplazada en la misma proporción, con un retraso según la distancia. Un solo reloj (`Choreographer`) para todas.
- Al acabar o al cancelar, devuelve escala, desplazamiento y opacidad a sus valores exactos.
- Si está activa, anula la animación de HyperOS y `UnlockZoom`: nunca dos a la vez.

**SystemUI:** tres avisos al launcher, por un canal propio que se deja abierto:

| Aviso | Cuándo |
|---|---|
| Esconder | La lámina tapa toda la pantalla, y solo si detrás está el escritorio |
| Entrar | Al cerrar, con el borde al 10 % y el dedo ya levantado |
| Mostrar ya | La lámina vuelve a abrirse, se abre una app o algo falla |

**Lo más importante: que los iconos nunca se queden escondidos.** El launcher los enseña por su cuenta si recupera el foco, si se toca la pantalla, si pasa a segundo plano o si no llega el aviso de entrada poco después de cerrarse la lámina. Si el canal no contesta, no se esconde nada.

**Ajuste:** un interruptor, «Entrada de los iconos como iPhone» (`icehome_home_enter`), apagado de serie. Sin deslizadores.

## 5. Fases

| Fase | Qué | Cómo se sabe que está bien |
|---|---|---|
| **0. Comprobar** | Ver en el móvil qué hace HyperOS al desbloquear, si algo recorta los iconos al agrandarlos y cuánto tarda el aviso entre procesos | Aviso en menos de 16 ms de media; si tarda más, se envía antes |
| **1. Desbloqueo** | `HomeEnter` en lugar de la animación de HyperOS | Mismos fotogramas que ahora o mejores; grabación comparada con la del iPhone |
| **2. Centro de notificaciones** | Esconder y entrar con `NotifSheet` | Diez cierres seguidos, lentos y rápidos, sin iconos perdidos ni dobles |
| **3. Remates** | Barra de estado, reloj fluido, cristal de iconos y del dock | Sin saltos al aterrizar |

Cada fase se puede dejar ahí si no convence la siguiente. La fase 2 necesita reiniciar SystemUI, es decir, un desbloqueo.

## 6. Riesgos

- **Fluidez al desbloquear** (Mali-G52). Es cuando más trabajo tiene el móvil. Si hay tirones: escala inicial menor y widgets sin retraso propio.
- **Cristal de los iconos y del dock.** Dibujan el fondo según su posición; en movimiento puede no cuadrar. Salida: congelarlo durante la entrada.
- **Reloj fluido.** Sus cifras vuelan hasta el widget, que ahora también se movería. Si está activo, ese widget se queda quieto en su sitio.
- **El launcher puede ir tarde.** Si el aviso no llega a tiempo, los iconos aparecen sin animación: mejor eso que un hueco.
- **Cambios del launcher.** Las clases de HyperOS cambian de nombre entre versiones. Si no se encuentran, la función se apaga y lo anota en el registro.

## 7. Fuera del plan

- Volver al escritorio desde una app: eso lo hace el genio.
- Entrar con una app delante: el iPhone tampoco anima los iconos ahí.
- Cerrar el centro de control.

## 8. Lo hecho y lo comprobado (24/12)

- **Movimiento:** `View.setAnimationMatrix` (escala desde el centro de la pantalla) y `setTransitionAlpha`. Van aparte de la escala, la posición y la opacidad del launcher, así que no se pisan.
- **Valores:** los de la primera versión se cambiaron por los de la sección 9.
- **Piezas:** las da el propio HyperOS (`operateAllPresentAnimationRelatedViews`). El dock se mueve entero (`HotSeats`): con solo sus iconos, la barra de cristal se quedaba quieta y vacía.
- **Foto de la lámina:** se rehace cuando los iconos ya no están; si no, al cerrar se verían doblados en el cristal.
- **Medido en el Redmi:** el aviso entre procesos tarda 2-20 ms (se manda con el borde al 15 %); la entrada dura 0,5 s con 29-30 fotogramas y 0-1 lentos. Solo hay tirones la primera vez tras reiniciar el launcher.
- **Probado sin perder iconos:** cierre rápido y lento, tecla de inicio, tecla de atrás, arrepentirse, cierre del sistema, reabrir en plena entrada, con una app delante y con el cajón.
- **Lección:** con la tecla de inicio el launcher se pausa y vuelve en unos 20 ms. Rendirse en `onPause` quitaba la animación; ahora espera 500 ms.
- **Lección:** al desbloquear, HyperOS solo anima si el launcher ya estaba vivo al apagar la pantalla. Tras reiniciarlo con el móvil bloqueado, ese primer desbloqueo no lleva animación.

## 9. Segunda versión: medida a cámara lenta (24/12)

Se siguieron 12 piezas fotograma a fotograma en un vídeo de un iPhone a cámara lenta (se tomó como unos 120 fotogramas por segundo; es una estimación).

- **Salen todas a la vez**, desde unas 5,3 veces su tamaño. No hay retraso por pieza: las lejanas llegan después porque su muelle es más lento.
- **Respuesta del muelle según la distancia al centro** `u` (0 = centro, 1 = esquina): `0,307 + 1,488 · u^3,37` segundos. Los widgets siguen la misma curva que los iconos.
- **Rebote:** casi todas las piezas se pasan entre un 1,5 y un 4,4 % y vuelven.
- **Dock:** no se agranda. Sube desde abajo (respuesta 0,57 s) y rebota algo más.
- **Arranque:** con el borde de la lámina a media pantalla; los iconos se ven a través de ella.
- **Fuerza:** `NotifSheet` manda la velocidad del dedo (pantallas por segundo) y `HomeEnter` baja la amortiguación de 0,90 (suave) a 0,78 (fuerte). Sin gesto (PIN, teclas), 0,85. El vídeo solo tiene un deslizamiento: el reparto entre suave y fuerte es decisión nuestra.
- **Medido en el Redmi:** gesto fuerte (7,3), los iconos se pasan un 7-9 %; gesto suave (0,8), un 1 % (el dock, un 3 %). Dura en torno a 1 s, con 0-2 fotogramas lentos de unos 60. Un desbloqueo: 54 fotogramas, 6 lentos.
- **Lección:** en un gesto de 60 ms la lámina solo tiene una muestra y su velocidad salía 0. Se mide en el dedo, con `VelocityTracker`.
- **Lección:** si la pantalla se apaga menos de un segundo después de desbloquear, HyperOS no llega a preparar la animación y el siguiente desbloqueo no la lleva.

## 10. La fuerza cambia el rebote y, un poco, la rapidez (24/12)

Lo pidió el usuario: cuanto más rápido se desliza hacia arriba, más rebota y más rápido va. La primera versión acortaba la caída hasta 0,62 y le pareció demasiado: se dejó el rebote y se redujo el cambio de velocidad. `HomeEnter` ajusta dos cosas con la velocidad del dedo (en pantallas por segundo):

- **Rebote** (`zeta`, menos es más rebote): 0,90 con el dedo parado, 0,85 a velocidad normal (2) y 0,73 al máximo (7,5).
- **Duración** (`pace`): 1,05 veces lo medido en iOS, 1 y 0,88. A velocidad normal, o sin dedo (tecla de inicio, desbloqueo), queda como estaba.

Medido en el Redmi 14C con gestos simulados (px sobre 360 de ancho):

| Gesto | Fuerza | Duración total | Un icono se pasa | El dock se pasa |
|---|---|---|---|---|
| Suave | 0,6 | 970 ms | 1,5 px | 9 px |
| Medio | 2,4 | 977 ms | 4 px | 14 px |
| Fuerte | 5,2 | 994 ms | 11 px | 22,5 px |
| Máximo | 7,3 | 1011 ms | 13 px | 31 px |

De 0 a 1 fotogramas lentos en cada una. La duración total sale parecida porque lo que se gana cayendo antes se va en el rebote, que tarda más en pararse.
