# Changelog

## 1.4.0

Tanda centrada en las ventanas flotantes y en el menú lateral: lo que más se
notaba en el uso diario.

### Ventanas
- Arreglado el contenido en negro al abrir desde recientes o con el gesto: la
  app se abre ahora en el display virtual como actividad nueva, que es el único
  camino que dibuja de verdad en esta ROM.
- Barra de la ventana con los iconos clásicos de escritorio: colapsar, pantalla
  completa y cerrar, más los tres puntos como único asa para arrastrar.
- Fuera el botón de minimizar: su hueco lo ocupa el de colapsar.
- Las asas de redimensionar se ocultan al recoger la ventana; antes seguían
  cogiendo toques sobre algo que no se veía.
- La burbuja minimizada ya se puede arrastrar por toda la pantalla y deja de
  bloquear los toques de las apps que hay detrás.

### Sidebar
- El modo espejo ya no invierte el orden de las apps: se voltea el diseño, no
  la lista.
- Cambiar el menú de lado con él abierto se aplica al instante, espejo y
  tarjeta de herramientas incluidos.

### Gesto
- La esquina solo se activa cuando el gesto se ha armado de verdad: subida y
  desvío por encima de los umbrales configurados. Antes bastaba soltar dentro
  del recuadro.

## 1.3.0

Primera versión estable sobre la línea de previews. Casi todo el trabajo se
fue en las ventanas flotantes y en el sidebar, que es donde más se notaba el
uso diario.

### Ventanas
- Redimensionado también desde la esquina inferior izquierda. La ventana
  mantiene fijo el borde derecho y la previsualización sigue al dedo, así que
  ya no crece hacia el lado equivocado ni se sale de la pantalla.
- El redimensionado dejó de temblar: el arrastre solo mueve la
  previsualización y el tamaño real se aplica al detener el dedo o al soltar.
- El gesto de freeform puede soltarse en cualquiera de las cuatro esquinas.

### Gesto
- El deslizamiento hacia arriba normal vuelve a ser del sistema, así que las
  recientes se abren como siempre. La esquina solo se arma cuando has subido
  un poco y luego giras hacia un lado.
- Los dos umbrales son ajustables en Ajustes: cuánto hay que subir y cuán
  firme tiene que ser el giro.
- El carrusel de tareas ya no se queda abierto detrás de la ventana nueva.

### Sidebar
- Ancho y transparencia se aplican al momento, sin reiniciar la barra.
- La barra se puede arrastrar por la pantalla con un asa al pie del menú:
  vertical libre, pegada siempre a un borde.
- Los favoritos pasan a una cuadrícula de dos columnas con límite de diez
  apps.
- Los tres puntitos abren un selector de apps integrado: buscar, tocar para
  abrir en ventana y mantener pulsado para fijar.
- Tocar una app fijada vuelve a abrirla (antes cerraba el menú y no hacía
  nada).
- Fuera la tarjeta de herramientas vacía que había junto al sidebar.

### Arreglos
- El interruptor de encendido ahora sí apaga el sidebar.
- Los ajustes ya no se revierten al guardar desde otra pantalla.
- Window Implementation Method se guarda correctamente.
- Corregido un fallo del listener de tareas que podía tumbar el sistema al
  minimizar una ventana.
- Las ventanas flotantes se anclan a la esquina superior izquierda en vez de
  quedar centradas.
