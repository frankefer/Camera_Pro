# Camera_Pro

Cámara simple (video + foto) pensada para grabar fuegos artificiales / castillos con celulares de gama media.

## Cómo funciona el control de exposición
La cámara automática mide el **promedio**: el cielo negro la engaña, sube la exposición y los fuegos se queman.
Camera_Pro hace lo contrario:

1. **Exposición base fija** (ISO + S en DEV, como el modo pro) + **barra EV** en pantalla. Entre juegos se queda ahí: estable.
2. **Limitador de luces altas**: mide el 0.3% más brillante del cuadro en max(R,G,B) (detecta también un color saturado).
   Si pasa el *tope* → baja rápido. Cuando las luces bajan claramente → devuelve la exposición despacio. Entre 78–100% del tope no toca nada (sin "respiración").

HUD: `ISO · S · LIM -x.x (EV que está restando) · luz % · ⚠ si hay saturación`.

## Controles
- Botón rojo / **botones de volumen**: grabar/parar (o foto).
- Barra EV: brillo general (doble toque = 0).
- DEV: limitador on/off, ISO base, S base, tope, velocidad, enfoque (∞ por defecto), balance de blancos Día, histograma, CSV.

Archivos: videos/fotos en `DCIM/Camera_Pro`, datos en `Download/Camera_Pro/<video>.csv`.
