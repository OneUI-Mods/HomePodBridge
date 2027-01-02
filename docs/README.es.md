# HomePod Bridge

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/HomePodBridge?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/HomePodBridge/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/HomePodBridge/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/HomePodBridge/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/HomePodBridge?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/HomePodBridge/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (BR)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | **Español**

Aplicación para Android y módulo Vector (Xposed) que transmite el audio de dispositivos Android a un HomePod / HomePod mini mediante **AirPlay 2**. Requiere **Android 15 (API 35) o posterior**.

HomePod Bridge funciona en dispositivos Galaxy (One UI) y también en dispositivos Android basados en AOSP de otros fabricantes (como arrows). Nunca modifica ni aplica hooks a aplicaciones de reproducción como Apple Music: registra los HomePod como rutas multimedia de Android, captura el audio a través de System UI y lo transmite mediante AirPlay 2. El uso compartido normal no utiliza el micrófono (solo una prueba explícita de medición de latencia para desarrollo accede brevemente a él, y el audio del micrófono nunca se envía al HomePod).

---

## Características principales

- **Integración con la Salida multimedia del sistema y listas de transmisión**
  - Publica los HomePod como rutas multimedia de Android para que puedas conectarte y devolver el audio al teléfono desde el selector de Salida multimedia del sistema o la lista de transmisión de Apple Music.
- **Dos alcances de captura**
  - **App seleccionada**: reenvía únicamente el audio multimedia de la aplicación elegida.
  - **Todo el dispositivo**: reenvía la reproducción de todas las aplicaciones (música, vídeo, juegos, navegadores, notificaciones), excluyendo el micrófono y el audio de llamadas.
- **Transmisión de baja a ultrabaja latencia**
  - Compatible con PCM nativo de baja latencia (`ct=1`) y ALAC (`ct=2`).
  - Compatible con sesiones Ambient de baja latencia para HomePod (Ambient LLVAD), que reducen sustancialmente la latencia.
  - El **modo de latencia ultrabaja** ofrece un campo numérico de latencia objetivo (`10–2000 ms`) y un control deslizante (`40–200 ms`, pasos de 1 ms, valor predeterminado `80 ms`) para ajustarlo rápidamente a tu red Wi-Fi.
- **Optimización de latencia Wi-Fi y ahorro automático de energía en reposo**
  - Activa automáticamente QoS con prioridad de voz WMM (DSCP EF / AC_VO) y modo Wi-Fi de baja latencia en los perfiles de Baja latencia y Latencia ultrabaja.
  - En dispositivos con root, fuerza el modo Wi-Fi de baja latencia del sistema solo mientras se transmite, reduciendo los cortes en segundo plano y con la pantalla apagada.
  - **Pausa automáticamente el modo Wi-Fi forzado de baja latencia tras 15 segundos de silencio continuo con la pantalla apagada** y **lo reanuda al instante sin reconectar ni restablecer el volumen** en cuanto se enciende la pantalla o se reproduce cualquier audio (música, juegos, vídeo, navegador, notificaciones).
- **Botones físicos de volumen y panel de volumen del sistema**
  - En el modo Todo el dispositivo, los controles de volumen del teléfono regulan el volumen del HomePod mediante las API de System UI sin necesidad de un servicio de accesibilidad.
- **Metadatos de reproducción (Now Playing) y sondeo eficiente**
  - Envía título, artista, álbum, carátula y posición de reproducción al HomePod (visible también al consultar el HomePod desde un iPhone).
  - El sondeo de metadatos está optimizado para ahorrar batería: cada 15 segundos mientras hay sesión establecida y con retroceso escalonado cuando no hay sesión activa para evitar activaciones innecesarias.
- **Adaptación automática a distintos dispositivos**
  - Utiliza la ruta dedicada de captura HAL de baja latencia y periodo de mezclador corto (~1,09 ms) en dispositivos compatibles con root y AIDL Audio HAL.
  - En dispositivos con HIDL Audio HAL o configuraciones `r_submix` fijas a 48 kHz, cambia automáticamente a la captura mediante System UI con remuestreo en tiempo real de 48 kHz → 44,1 kHz.
- **Localización completa en 10 idiomas**
  - Disponible en japonés, inglés, coreano, chino simplificado, chino tradicional, ruso, portugués (Brasil), indonesio, turco y español, con soporte para la configuración de idioma por aplicación de Android (`locales_config.xml`).

---

## Requisitos

- **SO / ABI**: Android 15–17 (API 35–37), solo `arm64-v8a`
- **Integración con el sistema (recomendado)**: Vector (o framework Xposed compatible) con alcance limitado únicamente a **System UI (`com.android.systemui`)**
- **Acceso root (opcional, recomendado)**:
  - Modo Wi-Fi forzado de baja latencia del sistema y ahorro automático de energía en reposo
  - Enrutamiento directo a la red local cuando hay una VPN activa
  - Ruta dedicada de captura HAL y periodo de mezclador corto en dispositivos compatibles con AIDL Audio HAL
- **Uso compartido estándar (sin módulo)**: funciona mediante el diálogo de consentimiento estándar de Android dentro de la app (sin metadatos Now Playing ni integración con botones de volumen)
- **Receptor**: un HomePod / HomePod mini en la misma red local configurado para permitir conexiones AirPlay en dicha red
- **No compatible**: pares estéreo de HomePod, receptores con contraseña, redes solo IPv6

---

## Instalación y configuración

Para cualquiera de los dos modos, instala primero el APK de lanzamiento firmado de la última versión estable (`v0.2.39`) desde [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) o [GitHub Releases](https://github.com/OneUI-Mods/HomePodBridge/releases/latest).

### Modo de integración con el sistema (Recomendado, Android 15–17)

1. Activa **HomePod Bridge** en Vector y selecciona únicamente **System UI (`com.android.systemui`)** como alcance.
2. Recarga System UI (con GalaxyReload en dispositivos Galaxy, o reiniciando System UI / el dispositivo en otros teléfonos).
3. Si deseas usar las funciones root (Wi-Fi forzado de baja latencia, omisión de VPN, captura HAL dedicada), concede permisos de superusuario a HomePod Bridge en KernelSU / Magisk.
4. Abre HomePod Bridge (en Android 17, concede acceso a la red local cuando se solicite).
5. Pulsa **Iniciar uso compartido de audio** y luego pulsa **Conectar** junto a un HomePod (o elígelo directamente desde el selector de Salida multimedia del sistema o la lista de transmisión de Apple Music).
6. Las conexiones siempre comienzan **silenciadas (0 %)**. Ajusta el volumen desde la app o los controles de volumen del sistema.

### Modo de uso compartido estándar (Sin módulo)

Pulsa **Iniciar uso compartido de audio**. Si la integración con el sistema no está disponible, elige **Usar uso compartido estándar** en el diálogo que aparece. Aprueba el aviso de uso compartido de Android y selecciona un HomePod dentro de la app. Según las reglas de enrutamiento de Android, el sonido también puede reproducirse simultáneamente por el altavoz del teléfono.

---

## Interfaz y ajustes de la app

La aplicación utiliza Material 3 en toda su interfaz y se organiza en cuatro pestañas: **Conectar**, **Audio**, **Ajuste** y **Diagnósticos**.

- **Material You** está activado de forma predeterminada en la pestaña **Ajuste**. En dispositivos compatibles, Dynamic Color adapta los colores de la app a tu fondo de pantalla; si lo desactivas o tu dispositivo no lo admite, se usa el tema azul estándar.
- **Ajuste → Licencias de código abierto** abre una lista a pantalla completa donde puedes explorar y buscar conjuntamente las licencias de la app y de sus bibliotecas de código abierto. Selecciona una entrada para leer el texto completo y pulsa **Copiar** para copiarlo al portapapeles.

---

## Perfiles de audio y latencia

| Perfil | Descripción |
| --- | --- |
| **Estándar** | Búfer previo al envío de `150 ms`, captura estándar de `10 ms` y objetivo de receptor de `1500 ms` para máxima estabilidad. |
| **Modo de baja latencia** | Búfer previo al envío de `0 ms`, objetivo cómodo de `100 ms` en el receptor, paquetes de `88 tramas`, prioridad WMM y Wi-Fi de baja latencia automáticos. Utiliza captura HAL dedicada y periodo de mezclador de ~`1,09 ms` en dispositivos compatibles con root. |
| **Latencia ultrabaja** | Búfer previo al envío de `0 ms`, paquetes de `88 tramas (2,00 ms)`, PCM nativo de baja latencia, sesión Ambient LLVAD y Wi-Fi de baja latencia automático. Ajusta el retraso objetivo directamente en **Audio** mediante el campo numérico (`10–2000 ms`) o el control deslizante (`40–200 ms`, predeterminado `80 ms`). |
| **Alta calidad · Sin pérdidas** | Conserva audio estéreo de `44,1 kHz / 16 bits` sin pérdidas con amplios márgenes de estabilidad de `150 / 10 / 1500 ms`. |
| **Totalmente manual** | Desactiva las anulaciones de perfiles predefinidos. Configura cada parámetro en **Ajuste → Ajustes manuales** y pulsa **Aplicar** para reconectar una sola vez. Los valores manuales guardados se conservan al cambiar de perfil. |

### Parámetros manuales

| Ajuste | Rango admitido |
| --- | --- |
| Búfer previo al envío | `0–300 ms` |
| Bloque de captura estándar | `2–40 ms` |
| Periodo del mezclador de ruta dedicada | `1,09–21,04 ms` (redondeado al paso más cercano entre 21 admitidos) |
| Objetivo de espera de captura dedicada | `1,45–18,14 ms` (`64–800` tramas) |
| Objetivo de búfer del teléfono (ruta estándar) | `0` (desactivado), `928` o `1856` tramas |
| Tramas por paquete | `44`, `88` o `352` (las rutas estándar y de respaldo usan `88` en baja latencia y `352` en los demás casos) |
| Formato de audio | Sin comprimir (PCM nativo de baja latencia `ct=1` o ALAC `ct=2`) / compresión ALAC sin pérdidas |
| Tipo de sesión AirPlay | Multimedia estándar / Ambient de baja latencia (Ambient LLVAD; respaldo automático si no es compatible) |
| Espera mín./máx. de recepción y desfase de reproducción | `0–2000 ms` cada uno (máx. ≥ mín.) |

> [!NOTE]
> El límite inferior utilizable de latencia depende de tu red Wi-Fi y del receptor (valores inferiores a ~`55 ms` suelen producir silencio, y los valores menores son más sensibles a la fluctuación de red). Los objetivos configurados no son mediciones de la latencia total de extremo a extremo hasta el altavoz.

---

## Diagnósticos

La pestaña **Diagnósticos** muestra las etapas de preparación de la conexión, errores de envío UDP, retransmisiones, entregas tardías, tiempo estimado de tránsito en la tubería de audio y el estado del Wi-Fi de baja latencia (incluyendo activo frente a ahorro automático de energía en silencio durante el reposo). Los segmentos no medibles, como la propagación Wi-Fi unidireccional y el procesamiento interno del HomePod, se marcan claramente como no medidos en lugar de sumarse a partir de los objetivos de búfer.

---

## Comportamiento al iniciar y compatibilidad con actualizaciones

- **Primer desbloqueo tras el arranque**: la inicialización de los hooks espera por eventos al primer desbloqueo del usuario tras arrancar el dispositivo y no se repite en bloqueos de pantalla habituales, preservando el ahorro de energía y la seguridad.
- **Protección contra fallos de System UI** (`SystemUiCrashGuard`) pausa automáticamente los hooks de System UI de HomePod Bridge si detecta 3 cierres inesperados de System UI en 10 minutos.
  - Cuando la protección se activa, puedes revisar el estado en el aviso de la pestaña **Conectar** o en **Ajuste → Protección contra fallos de System UI**.
  - Para reanudar, pulsa **Restablecer protección** en cualquiera de los dos sitios y recarga System UI. Si actualizas el módulo, el SO o System UI, recargar System UI levanta la pausa automáticamente. En dispositivos Galaxy usa GalaxyReload.
- **Tras una actualización del SO o de System UI**, abre HomePod Bridge una vez. En dispositivos con la biblioteca de volumen de One UI, DexKit resuelve dinámicamente los símbolos necesarios para controlar el volumen. Las versiones del módulo, del SO y de System UI determinan la generación de caché utilizada, y la app comprueba la integridad de los resultados en caché antes de reutilizarlos.
  - Si no puede identificar un destino de forma unívoca, desactiva automáticamente solo la función afectada. En dispositivos sin la biblioteca de volumen de One UI, recurre automáticamente a las interfaces estándar de AOSP detectadas.

---

## Desarrollo y compilación

Utiliza JDK 27, Android SDK / Build Tools 37, NDK `30.0.16248370` y CMake `4.1.2`.

Para mantener reducido el tamaño del APK de lanzamiento, la compilación aplica reducción de código y recursos con R8 junto con optimización de tamaño de binarios nativos (`-Os`), empaqueta bibliotecas nativas solo para `arm64-v8a` e incluye únicamente los 10 idiomas compatibles (`en`, `ja`, `ko`, `zh-CN`, `zh-TW`, `ru`, `pt-BR`, `id`, `tr`, `es`).

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
```

Consulta:
- [Entorno de compilación](build-environment.md)
- [Registro de desarrollo (en japonés)](development.md)
- [Guía de lanzamiento](releasing.md)

---

## Licencia

Distribuido bajo licencia **Apache-2.0**. El transporte AirPlay 2 utiliza [airplay2-sender-cpp](https://github.com/akustikrausch/airplay2-sender-cpp) en el commit registrado en [UPSTREAM.txt](../third_party/airplay2-sender-cpp/UPSTREAM.txt). Las licencias y avisos de derechos de autor de Mbed TLS, el códec Apple ALAC y otros componentes están disponibles en la app en **Ajuste → Licencias de código abierto**.

No se ha reutilizado código fuente ni APK de AirMusic. No está afiliado a Apple, Samsung, FCNT, AirMusic ni Vector.

## Apoya el desarrollo

Si este proyecto te resulta útil, puedes apoyar mi trabajo a través de [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoya el desarrollo](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
