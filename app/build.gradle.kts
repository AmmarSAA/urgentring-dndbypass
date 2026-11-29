import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

// Release signing reads from keystore.properties (gitignored, not committed) so the
// real keystore path/passwords never land in source control. See
// keystore.properties.example and the Play Store publishing guide for how to create it.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

val requiredKeystoreKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
val missingKeystoreKeys = requiredKeystoreKeys.filter { keystoreProperties.getProperty(it).isNullOrBlank() }
// Only wire up release signing when every key is present; otherwise release tasks fail
// with a clear message below instead of an NPE or a silently unsigned build.
val hasReleaseSigning = keystorePropertiesFile.exists() && missingKeystoreKeys.isEmpty()

android {
    namespace = "com.dndbypass.urgentring"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.dndbypass.urgentring"
        minSdk = 29
        targetSdk = 36
        versionCode = 5
        versionName = "0.3.0"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Automatic text messages need SEND_SMS, a Play-restricted permission (SMS and Call Log
        // policy): a release may only include it once the Permissions Declaration is approved.
        // Until then it is debug-only: SEND_SMS is declared in src/debug/AndroidManifest.xml and
        // release builds show the automatic-text channel nowhere (tap-to-send is used instead).
        // After approval: move that <uses-permission> into src/main and set the release value true.
        // Urgent Ring backend (WhatsApp / Telegram sending, plan verification; see backend/API.md).
        // Debug: the emulator's host machine by default, changeable in the hidden developer
        // settings (tap the version 7 times on the Dashboard, then "Developer settings").
        // Release: the production server (Oracle VM behind Caddy, https only; see backend/README).
        // A URL ending in ".invalid" would make the app treat the server as not configured
        // (server channels "coming soon", no purchases), which is how pre-server builds shipped.
        debug {
            // Installs next to the Play build on test phones instead of replacing it.
            applicationIdSuffix = ".debug"
            buildConfigField("boolean", "AUTO_SMS_AVAILABLE", "true")
            buildConfigField("String", "BACKEND_BASE_URL", "\"http://10.0.2.2:8080\"")
        }
        release {
            buildConfigField("boolean", "AUTO_SMS_AVAILABLE", "false")
            buildConfigField("String", "BACKEND_BASE_URL", "\"https://ur-api.z88.tech\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        // Exactly the release build (R8, resources shrunk, production backend, no debug-only
        // features) under its own package and the debug key, so it installs next to the Play
        // build on a test phone: `./gradlew :app:assembleStaging`.
        create("staging") {
            initWith(getByName("release"))
            applicationIdSuffix = ".staging"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
}

// Release builds must be signed with the upload key. Fail early and clearly when
// keystore.properties is missing or incomplete, but leave debug builds untouched.
gradle.taskGraph.whenReady {
    val releaseTaskPattern = Regex("^(assemble|bundle|package|sign|install|publish)Release.*")
    val wantsRelease = allTasks.any { releaseTaskPattern.matches(it.name) }
    if (wantsRelease && !hasReleaseSigning) {
        val reason = if (!keystorePropertiesFile.exists()) {
            "keystore.properties not found at ${keystorePropertiesFile.absolutePath}"
        } else {
            "keystore.properties is missing: ${missingKeystoreKeys.joinToString()}"
        }
        throw GradleException(
            "Cannot build a signed release: $reason. " +
                "Copy keystore.properties.example to keystore.properties and fill in every value."
        )
    }
}

// Lets Room write its schema JSON (when exportSchema = true) so migrations can be
// reviewed and tested. Commit the generated app/schemas directory.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Family push: fallback polling of the ntfy relay when the listener service can't run.
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Family pairing QR codes: ZXing core draws them; zxing-android-embedded scans them with the
    // camera on-device (no Google Play services, no network, no analytics).
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // Family v2 (verified numbers): only com.google.crypto.tink.subtle.X25519 is used, for the
    // end-to-end-encrypted app-to-app envelope. Pure Java (works on minSdk 29, where the
    // platform has no XDH KeyAgreement) and usable in JVM unit tests. HKDF and AES-GCM are javax.crypto.
    implementation("com.google.crypto.tink:tink-android:1.9.0")

    // Basic / Pro membership subscriptions (Google Play Billing only; no other payment method).
    implementation("com.android.billingclient:billing:9.1.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (Android's copy is only a stub there).
    testImplementation("org.json:json:20180813")
}
