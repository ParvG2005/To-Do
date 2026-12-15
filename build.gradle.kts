plugins {
    kotlin("multiplatform") version "2.3.21" apply false
    kotlin("plugin.serialization") version "2.3.21" apply false
    id("com.android.kotlin.multiplatform.library") version "9.5.3" apply false
    id("com.android.application") version "9.5.3" apply false
    kotlin("plugin.compose") version "2.3.21" apply false
    id("app.cash.sqldelight") version "2.2.1" apply false
    id("co.touchlab.skie") version "0.10.17" apply false
}
