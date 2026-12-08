plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tealsunltd.wakellm"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.tealsunltd.wakellm"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "1.0.4"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.hierynomus:sshj:0.38.0")
    // SSHJ declares EdDSA at runtime scope; the app directly uses its API
    // to generate the Ed25519 keypair, so it must also be on the compile classpath.
    implementation("net.i2p.crypto:eddsa:0.3.0")
    // SSHJ also declares Bouncy Castle at runtime scope; the Android provider
    // fallback in SshPowerOff needs the bundled provider on the compile classpath.
    implementation("org.bouncycastle:bcprov-jdk18on:1.75")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
