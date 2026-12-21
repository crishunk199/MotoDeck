plugins {
    id("com.android.application") version "8.9.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.0" apply false
    // Capturas de pantalla en la computadora/CI, sin teléfono
    id("app.cash.paparazzi") version "1.3.5" apply false
}
