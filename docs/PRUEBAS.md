# Pruebas antes de publicar una versión

Lista corta para hacer en el móvil con el APK que se va a publicar. Unos 10 minutos. Lo visual
solo se puede comprobar a mano; el registro (**Acerca de → Registro**) dice el resto.

**Antes de empezar:** sin ahorro de batería (la pausa automática apaga los efectos y el registro
no sirve), y con **Borrar** en la página del registro para empezar limpio.

## 1. Arranque

- [ ] Reiniciar el móvil. Al primer encendido, el **reloj de cristal** aparece (puede tardar ~2 s
      la primera vez; nunca una hora equivocada).
- [ ] Desbloquear con el PIN: la **ficha de cristal** sube con el dedo, las **teclas de cristal**
      salen del centro, y al fallar el PIN hay sacudida y vibración.
- [ ] En la app, la píldora de Inicio dice **Activo** (no «Activo solo en el launcher»).
- [ ] Los ajustes siguen como estaban (no han vuelto los de serie).

## 2. Launcher

- [ ] Abrir y cerrar 5 apps desde el escritorio y desde el dock: **genio** fluido, sale y vuelve a su icono.
- [ ] Abrir una app y cerrarla enseguida, varias veces: sin parpadeos ni iconos borrosos.
- [ ] **Recientes**: las tarjetas se doblan al moverlas con el dedo.
- [ ] **Cajón**: se abre con el desenfoque; la lista llega a los bordes, se desenfoca al pasar
      bajo las categorías y bajo el buscador; el buscador es de cristal.
- [ ] **Carpetas**: abrir y cerrar; cristal y animación bien.
- [ ] Mantener pulsado un icono: el **menú de atajos** sale con rebote.

## 3. Interfaz del sistema

- [ ] **Centro de control**: abrir y cerrar varias veces (con la ola ColorOS si está activada).
- [ ] Mover el **brillo** y el **volumen** dentro del centro de control, y cerrarlo justo después
      de soltar: el panel no se encoge y la siguiente apertura empieza bien.
- [ ] **Notificaciones**: bajarlas y subirlas; con la pantalla bloqueada, bajarlas y cerrarlas.
- [ ] **Telón** al cambiar de ventana: entrar y salir de una app que abra otra pantalla
      (Ajustes → cualquier apartado), también muy rápido.
- [ ] **Panel de volumen** con los botones: esquinas redondas, sin cuadrados.
- [ ] **Captura de pantalla**: la animación sale bien.

## 3b. Barra de volumen como iPhone (si está activada)

- [ ] Pulsar una tecla de volumen: la barra sale pequeña desde el borde, crece y el cristal entra
      con fundido.
- [ ] Subir y bajar: se queda en una línea fina con puntas redondas. En el tope se estira como una
      goma y vibra (si está activado), sin estirones raros a mitad de volumen.
- [ ] Tocar la línea fina: se hace grande mientras tienes el dedo; arrastrar cambia el volumen;
      al soltar vuelve a ser fina y se va.
- [ ] Mantener pulsada la barra grande: se abre el panel completo de sonido.
- [ ] Cuando la barra se ha ido, tocar justo donde estaba: el toque llega a la app de debajo.
- [ ] Probar con música, en una llamada, con una alarma sonando y con la pantalla bloqueada.
- [ ] En horizontal (un vídeo a pantalla completa): la barra sale del lado de las teclas.
- [ ] Con el iOS Control Center de Kashi: el panel de volumen no se rompe.
- [ ] En el registro, «volumen como iPhone: cristal …» pone `why=ok` en la cápsula.

## 3c. Centro de notificaciones como iPhone (si está activado)

- [ ] Bajar las notificaciones desde el escritorio, desde una app y encima de un vídeo: la lámina va
      pegada al dedo, los iconos se doblan en el borde y no se ven dobles.
- [ ] Soltar a mitad, volver a cogerla y arrepentirse: va hacia donde la mandas, sin saltos.
- [ ] Abierta: el reloj es el de bloqueo y con la hora buena; las tarjetas se leen y suben con él.
- [ ] Responder a una notificación, abrir otra y descartar otra.
- [ ] Pasar de lado al centro de control y volver. Y al revés: abrir el centro de control y pasar a
      las notificaciones; la lámina va pegada al dedo y con las tarjetas en su sitio.
- [ ] Cerrar con un gesto muy rápido y con el botón de inicio: se cierra siempre, sin textos sueltos.
- [ ] Con más notificaciones de las que caben: abajo se ve la **pila**, salen al deslizar y se puede
      pulsar, responder y descartar las que están fuera de ella.
- [ ] **Tarjetas de cristal**: se leen con un fondo claro y con uno oscuro.
- [ ] En horizontal, bloqueado y con ahorro de batería: sale el panel de HyperOS.
- [ ] Apagar el ajuste: todo vuelve a ser como antes.

## 3d. Pila en la pantalla de bloqueo (si está activada)

- [ ] Con más notificaciones de las que caben: deslizar hacia arriba **encima de la pila** las enseña;
      en cualquier otro sitio desbloquea.
- [ ] Coger la lista mientras rebota y mover el dedo de lado: vuelve a su sitio.
- [ ] Encender y apagar la pantalla, y sacar el PIN: no se queda ninguna tarjeta cortada ni sin fondo.

## 3e. Entrada de los iconos como iPhone (si está activada)

- [ ] Desbloquear varias veces: los iconos caen a su sitio, sin quedarse ninguno escondido o grande.
- [ ] Cerrar el centro de notificaciones despacio y con fuerza: rebotan más cuanto más fuerte.
- [ ] Cerrarlo con una app, el cajón o una carpeta delante: no se mueve nada.
- [ ] Con widgets y con el dock de cristal: entran con lo demás.

## 4. Registro

Con todo lo anterior hecho, en **Acerca de → Registro**:

- [ ] **Copiar inicio** y **Copiar sistema**: buscar líneas con «falló», «error», «Excepción» o
      «modo seguro». No debería haber ninguna.
- [ ] Los «sin telón: …» y «sin genio en …» con su motivo son normales si fueron casos raros; si
      se repiten mucho («(N veces)»), mirar por qué.

## Si algo falla

Apunta qué hiciste justo antes, copia la parte del registro (inicio o sistema) y, si es visual,
haz una captura o un vídeo corto. **No se publica** con un fallo de los puntos 1 o 3: en SystemUI,
un fallo repetido activa el modo seguro en los móviles de todos.
