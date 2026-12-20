<p align="center"><img src=".github/icon.svg" width="96" height="96" alt=""></p>

<h1 align="center">Méliès TV</h1>

<p align="center">
  TV en directo para Android TV, con los canales que el sintonizador de la tele ya tiene.<br>
  Al teclear un número cambia de canal en 1,3 s; la app de TCL tarda 4,4 s.
</p>

<p align="center"><a href="README.md">English</a> · <b>Castellano</b></p>

App de TV en directo para Android TV. Usa los canales de TDT que el sintonizador de la tele ya tiene
guardados y cambia de canal más rápido que la app del fabricante. Hay una versión para la **TCL C06**
y otra para la **Sony BRAVIA**.

## Qué hace

- Lee la lista de canales del sintonizador de la tele (permiso `READ_TV_LISTINGS`): no hay que volver
  a buscar canales.
- Arranca en el último canal visto y cambia de canal con su propio `TvView.tune()`.
- Enseña el logo de cada canal en su rótulo si añades los logos antes de compilar (ver
  [Logos de los canales](#logos-de-los-canales)), se abre con el botón TV del mando y desde cualquier
  enlace de canal de Android TV.
- **TCL:** INFO enseña el programa actual con la guía de TDT de España de
  [TDTChannels](https://www.tdtchannels.com), que no incluye Atresmedia (Antena 3, laSexta, neox,
  nova...). Los botones de menú, zoom y sonido abren los paneles de TCL, y el de guía abre la guía de TCL.
- **Sony:** INFO, teletexto y el resto de teclas del sintonizador le llegan a él, que dibuja sus
  propias pantallas. Esta versión no pide permiso de internet.

## Mando

| Botón | Qué hace |
|---|---|
| CH+ / CH−, ↑ / ↓ | Canal siguiente / anterior |
| Números | Ir a un canal (si el número no puede seguir creciendo, cambia al momento) |
| OK | Lista de canales (o confirma el número que estás escribiendo) |
| ← | Canal anterior en Sony; en TCL baja el volumen (→ lo sube) |
| Último canal | Canal anterior |
| Atrás | Cierra lo que haya abierto; en TCL vuelve al canal anterior y nunca sale de la app (como la app de TCL) |
| INFO | Programa actual (TCL) o el banner del sintonizador (Sony) |
| Subtítulos / idioma | Cambia de pista de subtítulos o de audio (TCL) |

## Versiones: una por tele

El proyecto genera dos APK con *product flavors* (`app/build.gradle.kts`). `src/tcl/Brand.kt` y
`src/sony/Brand.kt` fijan `TCL` y `SONY` como constantes, así que R8 elimina el código de la otra
marca.

| Flavor | Tele | Código propio |
|---|---|---|
| `tcl` | TCL C06 (Android 11) | `src/tcl/`: guía de internet, paneles de TCL, permiso `INTERNET` |
| `sony` | Sony BRAVIA | `src/sony/`: teclas reenviadas al sintonizador |

## Compilar

Requisitos en el PC:

- **JDK 21 o superior** (probado con 21 y 25).
- Android SDK con la plataforma 35, en `local.properties` (`sdk.dir=...`) o en `ANDROID_HOME`.
- `adb` para instalar en la tele.

```bash
./gradlew test             # tests unitarios de las dos versiones
./gradlew assembleRelease  # app/build/outputs/apk/{tcl,sony}/release/app-{tcl,sony}-release.apk
```

## Logos de los canales

Los logos de los canales de la TDT española no están en este repositorio: cada uno pertenece a su
cadena. Sin ellos Méliès compila y funciona igual, con su propia insignia en todos los canales. Para
tenerlos en tu compilación:

1. Instala `curl` y, para que el APK pese poco, ImageMagick (`magick`). Sin ImageMagick se usan los
   PNG originales tal cual.
2. Desde la carpeta del proyecto, ejecuta:

   ```sh
   scripts/fetch-logos.sh
   ```

   Descarga los 57 logos que nombra `scripts/channel_logos.xml` desde
   [tv-logo/tv-logos](https://github.com/tv-logo/tv-logos) (`countries/spain`) a
   `app/src/main/res/drawable-nodpi/` y copia la tabla a `app/src/main/res/values/`. `.gitignore`
   deja las dos cosas fuera de git.
3. Compila e instala como siempre (abajo). El logo aparece en el rótulo al cambiar de canal.

Para añadir un canal, o uno de otro país: pon su imagen en `app/src/main/res/drawable-nodpi/` como
`ch_<nombre>.webp` o `.png` (solo minúsculas, cifras y `_`) y añade una línea a
`scripts/channel_logos.xml`: `<item name="logo_CLAVE" type="drawable">@drawable/ch_<nombre></item>`.
`CLAVE` es el nombre del canal tal como lo lista la tele, en minúsculas, sin acentos, espacios, signos
ni HD/UHD al final: «La 1 HD» es `la1`, «À Punt» es `apunt`. Después ejecuta el script otra vez, o
copia tú el fichero a `app/src/main/res/values/`.

Los logos son marcas de sus dueños.

## Instalar en la tele

Activa la depuración de red en la tele y:

```bash
adb connect <ip-de-la-tele>:5555
scripts/install.sh <ip-de-la-tele>:5555
```

`install.sh` elige el APK según la marca de la tele, lo compila por adelantado (`speed`) para que no
arranque lento, concede `READ_TV_LISTINGS` (si no, la app lo pide la primera vez) y activa su servicio
de accesibilidad, «Méliès: botón TV del mando»: el botón TV del mando abre Méliès y, en TCL, al cerrar
la guía de TCL se vuelve a Méliès. Sin adb, se activa en Ajustes > Accesibilidad.

### Requisitos en la tele

- Canales ya sintonizados con la app de TV del fabricante.
- Nada más: el botón TV va dentro de Méliès.

## Rendimiento

`scripts/` mide la app con los mensajes de log del propio sintonizador, así que Méliès y la app del
fabricante se miden con el mismo reloj:

| Script | Mide |
|---|---|
| `bench.sh` | Arranque y cambios de canal en TCL, contra la app de TCL |
| `bench-sony.sh` | Lo mismo en Sony |
| `bench-from-live.sh` | TCL: tiempo hasta ver imagen al abrir Méliès encima de la app de TCL |
| `bench-fluid.sh` | Fluidez de la lista de canales y del banner |

Resultados, método y versiones probadas en [BENCHMARKS.md](BENCHMARKS.md) (en inglés).

## Estructura

```
app/src/main/java/com/melies/tv/
  MainActivity.kt   reproducción, mando, lista de canales, banner e INFO
  MeliesApp.kt      precarga de la lista de canales guardada mientras arranca la app
  Channels.kt       modelo de canal, búsqueda por número y nombres de logos
  Programs.kt       programa actual y etiquetas de resolución
  Guide.kt          guía XMLTV de TDTChannels (solo la usa TCL)
app/src/{tcl,sony}/ código y manifest de cada marca
scripts/            instalación y benchmarks
```

## Límites

- Probada solo en dos teles: una TCL C06 (Android 11) y una Sony BRAVIA (Android 9). Cada versión
  lleva código escrito para esa tele; otros modelos, aunque sean de la misma marca, pueden no funcionar.
- Reproduce solo los canales que el sintonizador de la tele tiene guardados: no es un reproductor de IPTV.
- Instalar solo el APK, sin `scripts/install.sh` por adb, deja fuera dos cosas: la compilación
  anticipada (la app arranca más lenta hasta que Android la perfila) y el permiso
  `WRITE_SECURE_SETTINGS`. Sin ese permiso, tras forzar la detención de Méliès el servicio del botón
  TV queda apagado hasta que lo actives otra vez en Ajustes > Accesibilidad.
- Proyecto independiente: sin afiliación ni respaldo de Sony, TCL, Google ni ninguna cadena. Sus
  nombres y logos son marcas de sus dueños.
- Para avisar de una vulnerabilidad, consulta [SECURITY.md](SECURITY.md).

## Antes de distribuir

La versión de release se firma con tu propia clave si existe `keystore.properties` junto a este fichero,
y con la clave de depuración si no. Crea la clave una vez:

```sh
keytool -genkeypair -keystore melies-release.jks -storetype PKCS12 -alias melies \
    -keyalg RSA -keysize 4096 -validity 10950 -dname "CN=Melies TV"
```

y escribe `keystore.properties` con `storeFile=melies-release.jks`, `storePassword=`, `keyAlias=melies`
y `keyPassword=` (la misma contraseña). `.gitignore` impide subir los dos ficheros. Guarda una copia de
ambos en un lugar seguro: sin ellos no se puede instalar ninguna actualización sobre una copia firmada
con esa clave. Una tele con una copia firmada con la clave de depuración necesita
`adb uninstall com.melies.tv` una vez antes de la primera instalación.

## Licencia

[GPL-3.0](LICENSE) © 2026 Jorge Mateu. Los logos de los canales no forman parte de este proyecto y la licencia no los cubre.
