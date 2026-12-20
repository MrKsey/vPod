import com.android.build.api.variant.FilterConfiguration
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // AGP 9.0+ applies Kotlin itself (built-in Kotlin support).
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

// Версия приложения — в одном месте (android/version.properties, З.4).
// Переопределение через -Pvpod.versionCodeOverride/-Pvpod.versionNameOverride нужно CI
// для проверки установки поверх (versionCode N и N+1).
val versionProps = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}
val versionNameValue: String =
    providers.gradleProperty("vpod.versionNameOverride").orNull ?: versionProps.getProperty("versionName")
val versionCodeValue: Int =
    (providers.gradleProperty("vpod.versionCodeOverride").orNull ?: versionProps.getProperty("versionCode")).toInt()

// Параметры подписи берутся из ~/.gradle/gradle.properties или переменных окружения
// (З.3), НЕ из репозитория. Имена: vpod.keystore, vpod.keystore.password,
// vpod.key.alias, vpod.key.password; env: VPOD_KEYSTORE_PATH, VPOD_KEYSTORE_PASSWORD,
// VPOD_KEY_PASSWORD, VPOD_KEY_ALIAS.
fun secretProp(name: String): String? = providers.gradleProperty(name).orNull?.takeIf { it.isNotBlank() }
fun envProp(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }

val keystorePath = secretProp("vpod.keystore") ?: envProp("VPOD_KEYSTORE_PATH")
val keystorePassword = secretProp("vpod.keystore.password") ?: envProp("VPOD_KEYSTORE_PASSWORD")
val keyAliasValue = secretProp("vpod.key.alias") ?: envProp("VPOD_KEY_ALIAS") ?: "vpod"
val keyPasswordValue = secretProp("vpod.key.password") ?: envProp("VPOD_KEY_PASSWORD") ?: keystorePassword
val keystoreFile = keystorePath?.let { rootProject.file(it) }
val hasKeystore = keystoreFile != null && keystoreFile.exists() && keystorePassword != null

android {
    namespace = "app.vpod.console"
    compileSdk = 37
    compileSdkMinor = 1
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "app.vpod.console"
        minSdk = 26
        targetSdk = 37
        versionCode = versionCodeValue
        versionName = versionNameValue
        // Релизы для двух ARM-архитектур: armeabi-v7a (arm) и arm64-v8a (arm64).
        // Фильтры ABI задаются в блоке splits ниже.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Feature-флаг управляющих операций этапов 9–14 (ManageRepository).
        buildConfigField("boolean", "MANAGE_ENABLED", "true")
    }

    // Раздельные APK по ABI: vpod-<version>-arm64-v8a.apk и vpod-<version>-armeabi-v7a.apk.
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = false
        }
    }

    signingConfigs {
        if (hasKeystore) {
            create("release") {
                storeFile = keystoreFile
                storePassword = keystorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
                // Схемы подписи v2 + v3, без v1 (minSdk 26), З.2.
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = false
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Без release-keystore (локальный checkout / CI) — debug-подпись,
            // чтобы APK можно было установить; релизный workflow подписывает
            // APK ключом из секретов и сверяет отпечаток сертификата.
            signingConfig = if (hasKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            // Один ключ для release/debug/CI (З.2). Если ключа нет — обычный debug-ключ.
            if (hasKeystore) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Приложение только на английском.
    androidResources {
        localeFilters += listOf("en")
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    sourceSets {
        // Схемы Room (schemas/N.json) читает MigrationTestHelper из assets androidTest.
        getByName("androidTest") {
            assets.directories.add("$projectDir/schemas")
        }
    }
}

ksp {
    // Экспорт схемы Room в android/app/schemas/<version>.json (Е.7).
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

// Имя APK: vpod-<versionName>-<abi>.apk; versionCode слотом ABI (как в Y-Node):
// versionCode * 10 + 1 для armeabi-v7a, versionCode * 10 + 2 для arm64-v8a.
// Это позволяет обновлять APK каждой архитектуры независимо.
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .firstOrNull { it.filterType == FilterConfiguration.FilterType.ABI }
                ?.identifier
            val abiSlot = when (abi) {
                "armeabi-v7a" -> 1
                "arm64-v8a" -> 2
                else -> 0
            }
            if (abiSlot > 0) {
                output.versionCode.set(versionCodeValue * 10 + abiSlot)
            }
            output.outputFileName.set(
                if (abi != null) "vpod-$versionNameValue-$abi.apk" else "vpod-$versionNameValue.apk",
            )
        }
    }
}

dependencies {
    implementation(files("libs/vspherecore.aar"))
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    // Навигация Compose (раздел 8 ТЗ): экраны «Хосты», мастер добавления, дашборд.
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    // Защищённое хранилище паролей: EncryptedSharedPreferences + Android Keystore (раздел 10, З.1).
    implementation("androidx.security:security-crypto:1.1.0")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    // Room (Е.1): единственный источник истины для UI, схема vpod.db.
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    // Фоновая обработка: периодический опрос/даунсэмплинг/ретеншен (Е.4, Е.5).
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core-ktx:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.room:room-testing:2.8.5")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    // Compose UI-тесты ключевых экранов (раздел 12 ТЗ).
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
