# TCHNO Cam · Poco X7 Pro

Cámara nativa (Kotlin, Compose, Camera2). Android 12 o superior.

## Obtener el APK

```bash
cd TchnoCam
git init -b main
git add .
git update-index --chmod=+x gradlew
git commit -m "TCHNO Cam 1.0"
gh auth login
gh repo create TchnoCam --private --source=. --push
gh run watch
gh run download -n TchnoCam-debug-apk
```

Sin `gh`: creá un repositorio vacío en github.com y ejecutá
`git remote add origin https://github.com/TU_USUARIO/TchnoCam.git && git push -u origin main`.
Después: pestaña **Actions** → última ejecución de *Build APK* → **Artifacts** → `TchnoCam-debug-apk`.
Descomprimí e instalá `app-debug.apk` (permitiendo "instalar apps desconocidas").

## Controles
- Deslizar sobre la placa: Foto / Pro / Video.
- Lentes 0.6x / 1x / 2x: tocar; arrastrar o mantener abre el arco de zoom.
- Visor: tocar enfoca, mantener = AF-L, doble toque = visor limpio.
- Volumen: pulsar = disparo, mantener = ráfaga, doble toque = AE-L.
- Presets (C▸): tocar aplica, mantener guarda.

## Límites conocidos
- HyperOS puede no exponer 50 MP, gran angular, RAW, 4K60 o exposiciones largas a apps de terceros.
  Ver Configuración → Diagnóstico del sensor.
- Las prioridades S e I usan un lazo de auto exposición propio (Camera2 no las trae).
- La temperatura Kelvin es aproximada.
- Filtros de color solo en fotos; la nitidez se aplica al capturar.
- "FVL" se implementó como bloqueo de exposición para flash.
- `app/debug.keystore` es una clave de depuración: no usarla para publicar.
