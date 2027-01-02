# Package Installer Compatibility

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/package-installer-compat?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/package-installer-compat/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/package-installer-compat/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/package-installer-compat/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/package-installer-compat?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/package-installer-compat/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · Español

Un módulo Vector con interruptores dentro de la app para controlar restricciones de compatibilidad de instalación. Se aplica a instalaciones desde gestores de archivos, tiendas y ADB.

## Instalación y actualizaciones

Compatible únicamente con dispositivos `arm64-v8a` con Android 15 (API 35) o superior. Requiere root y una versión de Vector compatible con libxposed API 102.

1. Instala o actualiza el módulo usando el APK firmado de [GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases) o mediante [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager).
2. Activa el módulo en Vector para **Sistema Android**, **Instalador de paquetes**, **Galaxy Store** y **Google Play Store**. Recarga el framework una vez en la configuración inicial.
3. Activa los interruptores que necesites en la aplicación. Los cambios se aplicarán a las instalaciones posteriores.

## Interruptores

| Interruptor | Efecto | Predeterminado |
| --- | --- | --- |
| Permitir instalaciones con target SDK bajo | Omite el rechazo causado únicamente por un target SDK antiguo | Desactivado |
| Permitir cambios de firma para todas las apps | Permite actualizar con un APK firmado con otro certificado y redeclarar los permisos propios de la app. También se aplica a las comprobaciones locales de certificado en Galaxy Store y Google Play Store | Desactivado |
| Permitir degradación de versión para todas las apps | Omite el rechazo habitual al bajar de versión o revisión | Desactivado |
| Omitir verificación de Play Protect para todas las apps | Omite la verificación de aplicaciones durante la instalación | Desactivado |
| Mostrar el motivo de los errores de instalación | Muestra el motivo específico y el código de fallo en el instalador del sistema | Activado |

Los interruptores de cambio de firma y degradación pueden activarse a la vez. Las selecciones individuales de APK y paquetes de versiones anteriores no se migran automáticamente a los ajustes globales. Como están desactivados por defecto, activa los que necesites tras actualizar.

Las apps del sistema, UIDs compartidos, paquetes APEX y otras estructuras no compatibles siguen excluidos cuando el hook correspondiente no puede manejarlos de forma segura. Se mantienen la validación de firma del APK, el modelo de permisos, el sandbox y las políticas del dispositivo. Es posible que una versión antigua no pueda leer datos escritos por una versión más reciente. El módulo no puede hacer que una tienda ofrezca una actualización que su servidor no proporciona.

## Caché de DexKit y protección contra fallos

- **Resultados en caché** — El módulo resuelve los objetivos de hook del Instalador de paquetes, Google Play Store y Galaxy Store por función y guarda el caché según el APK objetivo, la compilación del sistema y la versión del módulo. Los errores temporales de análisis nunca se guardan como objetivos ausentes.
- **Análisis del sistema** — La app del módulo analiza `services.jar` y comparte los resultados con Sistema Android (`system_server`) mediante preferencias para evitar volver a analizar en cada arranque. Tras actualizar el sistema operativo o una app objetivo, abre la app del módulo una vez para refrescar el caché.
- **Estado de protección** — Los fallos repetidos al iniciar pausan automáticamente los hooks solo del host afectado. Comprueba `ApplicationExitInfo` para no contar cierres normales como fallos. En **Protección contra fallos** se muestran los hosts pausados (`system_server`, Instalador de paquetes, Google Play Store o Galaxy Store). El estado de cada host se guarda en almacenamiento cifrado por dispositivo (DE) compatible con Direct Boot.
- **Restablecer protección** — Al actualizar el módulo, la compilación del sistema o el APK objetivo, el bloqueo correspondiente se borra automáticamente. También puedes elegir **Restablecer protección contra fallos** para limpiar manualmente todos los bloqueos. Reinicia las apps afectadas tras restablecer; para `system_server`, reinicia el dispositivo.

## Idiomas compatibles

La aplicación es compatible con los 10 idiomas y se integra con los ajustes de idioma por aplicación de Android 13+ (`android:localeConfig`):

- 日本語 (`ja`)
- English (`en`)
- 한국어 (`ko`)
- 简体中文 (`zh-CN`)
- 繁體中文 (`zh-TW`)
- Русский (`ru`)
- Português (Brasil) (`pt-BR`)
- Bahasa Indonesia (`id`)
- Türkçe (`tr`)
- Español (`es`)

## Apariencia y licencias

La app usa Material 3 (DayNight). El interruptor **Material You** (Dynamic Color) está activado por defecto para adaptar los colores al fondo de pantalla; si está desactivado o el dispositivo no es compatible, se usa el tema azul estándar.

La app se distribuye bajo la [MIT License](../LICENSE). Los avisos de terceros están disponibles en [NOTICE.md](../NOTICE.md) y en **Licencias de código abierto** dentro de la app.

La vista de licencias a pantalla completa separa la app y las bibliotecas, permite buscar por nombre, licencia o ID, alternar entre **Texto de la licencia** y **Avisos** y copiar el texto mostrado.

## Desarrollo

Se usan JDK 27, Android SDK 37.2 y Build Tools 37.0.0. Los ajustes de SDK son `minSdk 35`, `targetSdk 37` y `compileSdk 37.2`.

El APK de lanzamiento apunta solo a `arm64-v8a` y conserva únicamente los 10 idiomas compatibles (`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`) para excluir traducciones no usadas de las dependencias. La compilación habilita la reducción de código y recursos con R8, excluye metadatos innecesarios y almacena las bibliotecas JNI sin comprimir para cargarlas directamente desde el APK (`useLegacyPackaging = false`).

Verifica con `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` y genera el APK firmado con `bash tools/build-release.sh`. Consulta las [notas de desarrollo](development.md).

## Apoya el desarrollo

Si este proyecto te resulta útil, puedes apoyar mi trabajo a través de [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoya el desarrollo](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
