# Qué hace que una interfaz se sienta moderna (y cómo lo aplicamos)

Guía de diseño de HyperSpring. Sirve para dos cosas:

1. Decidir **cómo** hacer un efecto para que dé gusto verlo.
2. Evaluar **si merece la pena** hacerlo antes de programarlo (sección 4).

Está escrita desde lo que hemos aprendido en el módulo: cada principio lleva un ejemplo de HyperSpring, y la sección 3 recoge los errores que ya hemos cometido para no repetirlos.

---

## 1. Los principios

### 1.1 El movimiento es físico, no cronometrado
Lo que se siente «caro» se mueve como un objeto real: con muelles, no con duraciones fijas.
- **Hereda la velocidad del dedo.** Si sueltas rápido, sale rápido. Si sueltas despacio, se asienta suave.
- **Se puede interrumpir.** Si lo vuelves a coger a mitad de camino, sigue desde donde está, sin saltos.
- **Rebota poco.** Amortiguación entre 0,7 y 0,9 para lo grande (fichas, ventanas). Con más rebote (≈0,5) solo lo pequeño y juguetón (teclas).
- *En HyperSpring:* la ficha de la pantalla de bloqueo (`LockSheet`, muelle con la velocidad del dedo), las teclas del PIN (`PinIntro`), el genio.

### 1.2 Nada aparece de golpe: todo viene de algún sitio
El ojo entiende la interfaz si ve de dónde sale cada cosa y a dónde va.
- *En HyperSpring:* la app sale de su icono y vuelve a él (genio), las teclas del PIN salen del centro del teclado, y el contenido de la pantalla de bloqueo sube pegado a la ficha.

### 1.3 Un solo material, con reglas fijas
Lo moderno (iOS 26, HyperOS 3) usa **un** material, el cristal, y siempre igual:
- desenfoque de lo que hay detrás;
- el canto dobla la imagen (refracción), con un poco de separación de colores;
- un filo de luz fino.

No se mezclan materiales: cristal **o** sombra **o** oscurecido, no los tres a la vez. Las recetas exactas están en `docs/LIQUID_GLASS.md`.
- **El mismo material lee los mismos ajustes.** Si dos piezas son «el mismo cristal», usan un único juego de ajustes; si no, acaban siendo dos materiales parecidos.
- **El cristal necesita algo detrás que doblar.** Sobre un fondo liso solo se ve el canto de luz; la refracción se luce cuando pasa contenido por debajo. No se arregla subiendo números.
- *En HyperSpring:* centro de control, carpetas, teclas del PIN, ficha de bloqueo y buscador del cajón comparten la misma familia de sombreadores. El buscador del cajón lee los ajustes de «Cristal líquido» del centro de control (3.10.10).

### 1.4 El contenido primero (inmersión)
Los controles se apartan cuando no hacen falta y el contenido llega a los bordes de la pantalla.
- Barras que se esconden al desplazarse y vuelven al subir.
- Listas que pasan por debajo de las barras flotantes.
- *En HyperSpring:* el cajón inmersivo (3.10.0).

### 1.5 Contención: menos efectos, mejor hechos
Cada efecto tiene que **servir para algo**:
- orientar (de dónde viene esto);
- confirmar (he recibido tu toque);
- ordenar (esto es más importante que aquello).

Un adorno que no hace ninguna de las tres cosas cansa a la tercera vez que lo ves. Si dudas, déjalo fuera o hazlo más sutil.

### 1.6 Respuesta inmediata y fluidez constante
- **Respuesta:** algo tiene que reaccionar en menos de 100 ms desde el toque.
- **Fluidez:** un solo tirón estropea más de lo que aporta el efecto más bonito. El Redmi 14C (Mali-G52) es el listón: si va fluido ahí, va en todos.
- **Mide antes de cambiar:** el registro da fotogramas, tirones y tiempos de cada animación.
- **Trabajo pesado fuera del hilo principal**, en hilos creados con `Threads.start`.

### 1.7 Legible sobre cualquier fondo
El texto y los iconos sobre cristal necesitan un velo que garantice contraste con cualquier fondo de pantalla (claro, oscuro o de muchos colores). Pruébalo siempre con un fondo blanco y con uno muy colorido.

### 1.8 Coherente con el sistema
- No pelear con las animaciones de HyperOS. Usa canales que él no toca: la matriz de animación y el alfa de transición.
- Respetar lo que el usuario ha elegido: texturas avanzadas, colores del reloj, «reducir animaciones».
- Aprovechar lo del sistema cuando encaja, por ejemplo el desenfoque de Xiaomi.

### 1.9 Los detalles que se notan sin saber por qué
- **Esquinas:** del mismo radio que las de la pantalla (concéntricas).
- **Degradados:** con curva suave (smoothstep). Sin escalones, rayas ni halos.
- **Separación de colores:** muy sutil (≈ 0,1). Si se nota como «arcoíris», sobra.
- **Vibración:** acompaña al movimiento (rechazo al fallar el PIN, un toque suave al llegar).

### 1.10 Accesible
- Respetar «reducir animaciones» (la escala de duración de animaciones del sistema).
- Zonas táctiles de al menos 44–48 dp.
- Que todo se pueda apagar desde los ajustes.

---

## 2. Lo que ya tenemos y está a ese nivel

| Pieza | Por qué funciona |
|---|---|
| Genio y estilo iOS 27 | La app sale de su icono y vuelve a él (1.2), con muelle (1.1). |
| Centro de control de cristal | Un material con reglas fijas (1.3), probado y medido. |
| Teclas del PIN que salen del centro | Origen claro y rebote corto (1.1, 1.2). Usa la matriz de animación, sin pelear con HyperOS (1.8). |
| Sacudida y vibración al fallar el PIN | Confirma el error de forma clara (1.5, 1.9). |
| Ficha de bloqueo | Sigue al dedo 1:1 y hereda su velocidad (1.1); el contenido sube con ella (1.2). |
| Desenfoque progresivo del cajón (AGSL) | Degradado continuo, sin escalones (1.9). |
| Cajón inmersivo con buscador flotante | Contenido primero (1.4), material coherente (1.3). |
| Buscador de cristal del cajón | La misma luz (`GlassShader`) y los mismos ajustes que el centro de control (1.3); centro normal y refracción en el canto con la «lente plana». |

---

## 3. Errores que ya hemos cometido (lecciones)

| Qué pasó | Por qué | Regla |
|---|---|---|
| Ficha «fantasma» (3.8.4) | Mezclar una imagen nítida con otra borrosa encima | Un desenfoque crece cambiando su radio, nunca fundiendo dos imágenes. |
| Sombra rara bajo la ficha | Sombra + cristal + oscurecido a la vez | Un solo material (1.3). |
| Rayas en los bordes del cajón (3.8.9) | Capas de desenfoque de radio fijo apiladas | Radio continuo en el sombreador. |
| Escalones con las franjas de Xiaomi (3.9.0) | Cada franja tenía un radio distinto | Igual: radio continuo. |
| Iconos «oscurecidos» en los bordes del cajón | El borde difuminado de Android vuelve transparente, y sobre fondo oscuro parece sombra | Desenfocar en vez de desvanecer. |
| «Cometas» en el borde de arriba del cajón (3.10.0) | Al desenfocar junto al borde de la pantalla se repetía la última fila hacia fuera | Más allá del borde, transparente: lo cortado se deshace, no se estira. |
| Refracción que estira en rayas | Tomar la imagen de dentro del canto con demasiada fuerza: la imagen se plegaba | Tomar de dentro con un bisel squircle estrecho (3.10.8): el centro se ve normal y toda la refracción va al canto. Un bisel ancho y suave parece una lupa (3.10.7). |
| Teclas que «crecen y vuelven de golpe» | Animábamos las mismas propiedades que HyperOS | Usar canales que HyperOS no toca (1.8). |
| Tirones del genio | Hilos atados a los núcleos grandes | `Threads.start` siempre. |
| Buscador «pintado» que no parecía cristal (hasta 3.10.5) | Un degradado y un borde dibujados a mano en vez del sombreador de cristal | Todo cristal usa la luz de `GlassShader` (1.3). |
| Buscador que parecía una lupa (3.10.7) | Bisel ancho y suave para una pieza baja (39 dp): ampliaba toda la cápsula | El bisel tiene que ser estrecho respecto a la pieza, o con perfil squircle («lente plana»): centro normal, refracción en el canto. |
| Dos juegos de ajustes para el mismo cristal (3.10.9) | Deslizadores propios del buscador, además de los del centro de control | Un material, un juego de ajustes (1.3). Se quitaron en la 3.10.10. |
| Reloj de cristal que tarda segundos al arrancar (3.10.x) | El código del módulo empieza interpretado (sin compilar): el primer cálculo en la CPU es 10 veces más lento | Medir el primero y los siguientes por separado antes de rehacer algo; no tirar trabajo ya hecho si aún no hay nada que enseñar. |
| SystemUI se reiniciaba en el tope del volumen (3.10.38-3.10.43) | Un `Runnable` llamaba a `run()` pensando en el método de la clase y se llamaba a sí mismo sin fin. Se culpó a la vibración sin pruebas | Pedir la causa al registro (3.10.41 apunta los cierres de SystemUI) antes de arreglar a ciegas; no llamar `run` a métodos de clase que se usan dentro de un `Runnable`. |
| Reaccionar a cualquier aviso de volumen (3.10.38-3.10.46) | Android avisa también de los volúmenes ligados; uno ya al máximo parecía una pulsación en el tope: goma enorme, icono girado y vibración sin venir a cuento | Filtrar por el volumen que enseña el panel y quitar avisos repetidos. Grabar un vídeo y mirarlo fotograma a fotograma antes de dar algo por bueno. |
| Aplastar con escala una píldora para hacerla fina (3.10.45) | Las puntas redondas se vuelven óvalos aplastados y la sombra se queda ancha | Para estrechar mucho, recortar (contorno) desde un lado; la escala solo para cambios pequeños. Probarlo antes en una maqueta. |
| Recortar con `Outline.setPath` (3.10.47-3.10.48) | Ese recorte no suaviza el borde: dientes de sierra en los lados al moverse | Para recortar vistas, `setRoundRect` (suavizado); un Path solo si se dibuja uno mismo con `Paint` con suavizado. |
| Dar por tapada una pieza de cristal por cualquier hija de su tamaño (hasta la 3.10.51) | La barra deslizante del volumen ocupa toda la cápsula sin tener cristal propio: la cápsula se quedaba sin cristal (`why=hija`) | Una hija solo tapa a la de fuera si dibuja cristal de verdad. Antes de buscar fallos de aspecto, mirar el `why` de cada pieza en el registro. |
| Cristal del volumen con refracción de 6-8 dp (3.10.48-3.10.52) | En una cápsula de unos 50 dp la lente casi no dobla nada: «es un desenfoque ligero, no cristal líquido» | En piezas pequeñas, el cristal líquido se nota por la refracción del borde y la lupa, no por el desenfoque. |
| Formas «líquidas» dibujadas aparte junto a una pieza de cristal (bulto y cuello de la gota, 3.10.58) | No son del mismo material: se ven pegadas encima, no como parte del cristal | Si una forma tiene que fundirse con el cristal, tiene que ser el propio cristal (mismo sombreador y captura). Si no se puede, no hacerla. |

---

## 4. Cómo evaluar una idea antes de hacerla

Cada vez que el usuario proponga algo, Claude lo evalúa con estas preguntas **antes** de programarlo y da un veredicto claro: **hacer**, **hacer con cambios** o **no hacer (y por qué)**. Una idea puede ser bonita y aun así no compensar.

1. **¿Qué problema resuelve o qué mejora?** Orientar, confirmar, ordenar, inmersión… Si la respuesta es «queda chulo», pesa poco (1.5).
2. **¿Cuántas veces se ve?** Lo que se ve cien veces al día (abrir apps, el cajón, la pantalla de bloqueo) merece mucho cuidado. Lo que se ve una vez al mes, poco.
3. **¿Cuánto cuesta en fluidez?** En el Redmi 14C. Si puede dar tirones, ¿hay una versión más barata?
4. **¿Empeora el uso?** Por ejemplo: se encuentran peor las cosas, se lee peor el texto, hay que hacer más gestos, o se rompe una costumbre del sistema.
5. **¿Choca con HyperOS o con otros mods (Kashi)?** ¿Qué pasa si HyperOS anima lo mismo?
6. **¿Qué riesgo tiene?** En SystemUI, un fallo repetido activa el modo seguro. Cuanto más dentro del sistema, más cuidado.
7. **¿Se puede apagar?** Toda función nueva lleva su ajuste.
8. **¿Cuánto cuesta mantenerla?** Si depende de nombres internos del launcher que cambian entre versiones, se romperá.
9. **¿Hay algo mejor con el mismo esfuerzo?** Compararla con lo pendiente en `docs/ROADMAP.es.md`.

---

## 5. Evaluación de las ideas recientes

| Idea | Veredicto | Por qué |
|---|---|---|
| Desenfoque progresivo en los bordes del cajón | **Hacer** (hecho) | Se ve a diario, cuesta poco y quita un defecto (el oscurecido). |
| Cajón inmersivo (lista hasta los bordes) | **Hacer con cuidado** (hecho, por probar) | Mucha ganancia visual en algo que se ve a diario. El riesgo es la disposición del launcher, que no conocemos: se puede apagar con su ajuste. |
| Categorías que se esconden al bajar | **Quitado** (3.10.1) | Ganaba pantalla pero las categorías se encontraban peor. El usuario lo descartó tras probarlo; el desenfoque bajo ellas se queda. |
| Buscador blanco casi opaco (opción) | **Hacer como opción, con reservas** | En iOS es el material de modo claro. Sobre un cajón oscuro será lo más brillante de la pantalla y se llevará la mirada. Siguiente paso si se nota: que el color siga el modo claro u oscuro. |
| Buscador flotante de cristal líquido | **Hacer, vigilar la legibilidad** (hecho) | Con iconos claros debajo, el texto «Buscar aplicaciones» puede leerse peor. Si pasa, el velo de la cápsula tiene que ser más opaco (1.7). |
| Refracción del buscador «hacia fuera», sin lupa | **Hacer** (3.10.8) | Se nota mucho más. Para que no amplíe todo, perfil squircle en una franja estrecha. |
| Ajustes propios del cristal del buscador | **Hacer con cambios** (3.10.9 → quitado en 3.10.10) | El usuario pidió luego los valores del centro de control: mejor leer sus ajustes que copiarlos. Un material, un juego de ajustes. |
| Fondo de pantalla dentro del buscador | **No hacer todavía** | Haría que la cápsula parezca una ventana a otra capa, más viva que el cajón que la rodea. Solo si con iconos debajo no basta. |
| Reloj de cristal en la GPU (AGSL) | **No hacer por ahora** | El retraso grande solo pasa al arrancar (1,5 s; luego 130–450 ms). Reescribirlo cuesta mucho y arriesga el aspecto del reloj en SystemUI. |
| Copiar solo el registro del inicio o del sistema | **Hacer** (3.10.5) | Poco trabajo, fuera de los procesos enganchados, y el registro entero se cortaba al pegarlo. |
| Genio y efectos del launcher en HyperOS 4 | **No hacer todavía; preguntar primero** | El launcher de HyperOS 4 es Flutter + Rust, sin código Java: solo se llega parcheando su código nativo (como HyperCeiler, AGPL, PR #1686), que se rompe con cada versión del launcher y ya lo ha cerrado en bucle. HyperLight no lo engancha. Sin móvil con HyperOS 4 no se puede probar. Antes: preguntar a los de HyperCeiler y comprobar si el launcher aún da la posición del icono (`Intent.getSourceBounds`), que permitiría hacer parte desde el sistema (#30). |
| Notificaciones apiladas como iOS | **Más adelante, y como opción** | Es bonito, pero HyperOS ya agrupa las notificaciones y cambiar cómo coloca la lista es mucho trabajo y riesgo en SystemUI. Rinde menos que terminar la ficha y el reloj. |
| Ficha de cristal de la pantalla de bloqueo | **Hacer** (en marcha) | Se ve cada vez que desbloqueas. Hay que cerrarla bien (reloj, desenfoque) antes de añadir más cosas. |
| Volumen estilo iPhone: la barra sale del botón, onda líquida detrás, se estira y vibra en el tope | **Hacer con cambios** (propuesto el 8/12) | Se ve muchas veces al día y el tope con muelle y vibración da información real (1.1, 1.9). La onda sobre toda la pantalla no: carga la GPU encima de cualquier app y cansa (ya se descartó la onda al tocar). En su lugar, el «líquido» se queda en la propia barra: sale del borde como una gota de cristal. Antes de programar, registrar la estructura del panel de volumen y buscar las piezas por su forma, no por nombres de clase. Choca posiblemente con el iOS Control Center de Kashi: comprobarlo. |
| Relleno blanco translúcido en la barra de volumen, con el cristal visible debajo (como iOS) | **Hacer** (3.10.53) | Es lo que hace que se lea como cristal y no como una barra pintada (1.2), y cuesta un `setAlpha` en la capa de progreso. Riesgo: si HyperOS pinta el relleno a mano no funciona; el registro lo dice. El relleno se queda bastante opaco (75 %) para que el nivel se siga leyendo bien. |
| Apartado «Experimental» en los ajustes (efectos que cansan la vista o que se apagan a los pocos días) | **Quitado** (8/12, lo pidió el usuario) | Se hizo en la 3.10.57 solo con la ola de luz. Un apartado para efectos que cansan acaba lleno de cosas que nadie usa: mejor no hacer esos efectos. |
| Ola de luz al abrir la barra de volumen | **Quitado** (8/12) | Hecha en la 3.10.57 (pequeña, junto a la barra). Se quitó con el apartado «Experimental»: las ondas cansan a los pocos días, como la onda al tocar que ya se descartó. |
| La barra de volumen sale como una gota que se despega de la pared (estirada en la 3.10.57, con bulto en la pared y cuello en la 3.10.58) | **Quitado** (8/12, lo pidió el usuario) | Difícil de dejar bien: el bulto y el cuello no podían ser del mismo cristal que la barra (se dibujaban encima, en blanco translúcido) y con la barra tan cerca del borde el cuello apenas se veía. Mucho código y riesgo para un efecto que dura un cuarto de segundo. |
| Genio en el escritorio de HyperOS 4 con hooks nativos (Dart `libapp.so` / Rust), como hace HyperCeiler con otras animaciones | **No hacer por ahora** (8/12) | En OS4 el escritorio es nativo: nuestros hooks Java no llegan. Enganchar código nativo exige buscar funciones por patrones de instrucciones en cada versión: mucho trabajo, frágil y sin un móvil con OS4 para probarlo. HyperCeiler es AGPL: aprender la idea, no copiar. |
| Genio para cualquier launcher desde Shell (`RemoteTransition`, en SystemUI) | **Investigar** (8/12) | Si OS4 abre las apps a través de Shell, que sigue siendo Java, se podría hacer el genio sin tocar el escritorio. Primero una versión de prueba que solo anote esas transiciones, y el registro de alguien con OS4. |
| Volumen más fiel a iOS (8/12): línea fina en reposo, temblor del icono en el tope, sin luz | **Hacer** | Son los rasgos que más se reconocen de la barra de iOS y cuestan poco (solo escala, transparencia y giro). La luz blanca no existe en iOS: se quita. El borde de la pantalla que se hunde al pulsar (iOS 18) no: necesitaría capturar y deformar toda la pantalla encima de cualquier app. |
| Cristal del centro de control sin captura vieja al abrir (15/12): hasta que llega la foto nueva, cuerpo con el desenfoque de MIUI (instantáneo, lo hace el compositor) y fundido al llegar, como ya hace la barra de volumen | **Hacer** | Hoy la ventana del centro de control usa la captura de la vez anterior mientras llega la nueva (`backdropFits` da siempre true para ella): un instante se ve otra pantalla detrás. Poco código y quita un fallo que se ve. |
| Mantener la captura en la GPU (sin copiarla a la CPU ni desenfocar a mano), como parece hacer HyperLight (`ScreenshotHardwareBuffer`, `wrapHardwareBuffer`, `RuntimeShader`) | **Hecho** (15/12) | Medido en el Redmi 14C (registro «captura nueva … ms»): tras quitar la lectura de ajustes de en medio, entregar el resultado delante en el hilo principal y subir el hilo a prioridad de dibujo, la espera bajó de ~300 ms (picos de 1,5 s) a 85-280 ms. Lo que queda es la foto (20-130 ms, del sistema) y la copia a la CPU con el desenfoque (110-170 ms): eso es lo que ganaría la GPU. Hecho después (`GlassShader.gpuShrinkBlur`, con vuelta a la CPU si falla): ese paso bajó a 20-95 ms; ahora lo que más tarda es la foto del sistema (17-475 ms). El cristal del PIN llega 170-235 ms después de verse el teclado. |
| Fondo de pantalla estático como primera imagen del cristal cuando detrás está el escritorio (HyperLight lo usa de respaldo: `liquid_glass_desktop_live_capture`) | **Hacer con cambios, después de lo anterior** (15/12) | Está siempre disponible al instante, pero sin iconos ni widgets: solo vale si el desenfoque es fuerte y se funde con la captura real al llegar. |
| Capturar en bucle aunque el centro de control esté cerrado, para tener siempre una foto lista | **No hacer** (15/12) | Gasta batería y calienta todo el rato, y sigue siendo una foto vieja. El desenfoque instantáneo de HyperOS no usa fotos: lo hace el compositor (SurfaceFlinger) en cada fotograma, y su resultado no se puede leer desde un sombreador para doblarlo. |
