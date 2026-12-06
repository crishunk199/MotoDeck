# MotoDeck

Deck de botones grandes para usar el celular en la moto: control de Spotify
(o cualquier reproductor) y notificaciones leídas en voz alta.

## Cómo abrirlo
1. Instala Android Studio (versión Koala o más nueva).
2. File › Open › elige la carpeta `MotoDeck`. Espera a que termine de sincronizar Gradle.
3. En tu Oppo A60: Ajustes › Acerca del teléfono › Versión › toca 7 veces "Número de compilación"
   para activar Opciones de desarrollador, y ahí activa "Depuración USB".
4. Conecta el cel por USB y dale ▶ Run en Android Studio.

## Primera vez en el cel
1. Abre MotoDeck › ⚙ Ajustes › "Abrir acceso a notificaciones" › activa MotoDeck.
2. "Quitar ahorro de batería" › Permitir.
3. En Ajustes del Oppo › Batería › MotoDeck › permite actividad en segundo plano.
4. En apps recientes, baja la tarjeta de MotoDeck para fijarla (candado).
5. Pega los links de tus playlists de Spotify.

## Archivos
- `RideNotificationService.kt` — lee notificaciones, controla la música, habla (TTS).
- `MediaActions.kt` — play/pausa, siguiente, volumen, playlists.
- `DeckScreen.kt` — la pantalla de botones.
- `SettingsScreen.kt` — ajustes.
- `Prefs.kt` / `RideState.kt` — ajustes guardados y estado compartido.

## Compilar sin Android Studio (GitHub Actions)
1. Crea un repositorio nuevo en github.com (puede ser privado).
2. Sube todo el contenido de la carpeta `MotoDeck` (incluida la carpeta `.github`).
3. Pestaña **Actions** › espera a que "Compilar APK" salga en verde (3–6 min).
4. Entra a esa ejecución › abajo en **Artifacts** descarga `MotoDeck-apk`.
5. Descomprime el zip en el cel e instala `app-debug.apk` (permite "instalar apps desconocidas").
