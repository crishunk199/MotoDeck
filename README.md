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

## Descargar el APK
Cada cambio en `main` se compila solo y queda aquí:
https://github.com/crishunk199/MotoDeck/releases/latest/download/MotoDeck.apk
