import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.zsheep.box"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.zsheep.box"
        minSdk = 29
        targetSdk = 35
        val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.takeIf { it > 0 } ?: 1
        versionCode = ciRunNumber
        versionName = if (ciRunNumber > 1) "1.15.0-beta.7+$ciRunNumber" else "1.15.0-beta.7"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        create("repoDebug") {
            val customPath = System.getenv("ANDROID_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
            if (customPath != null) {
                storeFile = file(customPath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: "android"
            } else {
                val repoKeystore = file("debug.keystore")
                val resolvedKeystore = if (repoKeystore.exists()) {
                    repoKeystore
                } else {
                    val generatedKeystore = layout.buildDirectory.file("generated-repo-debug.keystore").get().asFile
                    generatedKeystore.parentFile?.mkdirs()
                    val bundledDebugKeystoreB64 = """
                        MIIKfgIBAzCCCjQGCSqGSIb3DQEHAaCCCiUEggohMIIKHTCCBGIGCSqGSIb3DQEHBqCCBFMw
                        ggRPAgEAMIIESAYJKoZIhvcNAQcBMFcGCSqGSIb3DQEFDTBKMCkGCSqGSIb3DQEFDDAcBAjy
                        0mq41DOUEgICCAAwDAYIKoZIhvcNAgkFADAdBglghkgBZQMEASoEEOh5a8JgTEOpETBtrPjn
                        iqKAggPgg7Wa0W7RWA42tl0bLUdsEA26Ao8Z9fma2COioC4YVq3iV5fnj8ulnASxyLfl9vi1
                        Y32iLwvIKRa8H19EaEghrnuEPWQQTUkpFoO7d8X86pzwWiGFxP04PiZBie/0jVzc9gW2rO0J
                        bFz+5cIJptgz22XwjudYTPtPlytZQXSGgWuyQnFvXMYTOMZoIHL/wvTU7Uq7mDKbX/VSms67
                        7qIYOJ/UOKH2ROo3xCxPAKXGyE3rTGK4M7NaolDO7amD9AMMxZGFC3JDEs5K52+1YjUJsojR
                        ClZ3AQLDFlxxI923Y674BlZgaz5UW1vo8Zd+UWBUsdkE7DEVR05eKvkRQI7Y2NZ+Fo1WQGr6
                        hav9+AeStj+7aCGk2UxJTxvry5hkejiFnBy/Yp2E33N8E+fEVBBut7rNNieOfTdEhEuIsegw
                        yQm5CSrmSbVqiqwJK4JNjDwl94glzjfw2gcUKvwkO6JjYeK11FtuhyqYnH8nqttiQQ7MwclL
                        2UKdLvoeZ8icEuaigKo2w/BgWBSxD0PpVsITVRnu99XTt9Fcf816q9kzEguZk73AO0go6BQzw
                        fkGLAM/PdHG2sY4xbMcmt02WVI/BjYpG/KTOQD+ePVcHLJzx+cNmp80Su9Jt3WVUtgETL1olB
                        veEw+HvesOy/FJUgXPG4SydJes90tt7dQ8NOPbrSw13+PZF1DWZzLmetizeFfEm+uCjqWwCeU
                        F5kcvEvh2G3qe8DGOIZu5fBkcT1jgDMtloe7LEyGr6ksRCAQXBnTN92VH9J6ivkdNN1/X2U/+
                        PpOYj6fKrkV+FqmbbKc7wW6lbgZldLaEnvlO4+e0sUMZGQbcYXIWdI9aqTWsCRRGTv3DA6fB7
                        dlXCyPQ1kMzLdGYizMLfly1/befjyqIQ8xWV7/6gwptQPSnYW5rL8UxH3/+pXAjqn/NCqlqeF
                        yIcLWKjvfq6ewkCWTwYljrH1Ln8St/+mUfp+IFv3s5C7yzGP5qxMZyttczHg+1WicXNS9/M9x
                        Boyi5RPgSfMMTMUUFELKPAcNlmUI+8tUIKYgz3biwck+xbUnf36oFwa0UMj7iqCvWxB4Dhz+A
                        ncIj5/BonFCWaS48KsBeg4YqdQEGoCgnw4LQ/ccRGlqKdGEuRQxyxPyXV6Aqg1qJNI4Q7oWuF
                        YD+3hmf8zlhLAnzzR6pPUnQNpSta7DXN8Jl4QPwD7hpr2hQD4x8GcK+KUKGT+CrFUNJCOVmhQ
                        MWbjtxVKPDEFtV9zPBlX+2Z08sV7OSJm3WUSSJVY2DgQUylptbrIUjySbwbkyHZl6/LlKQTKQ
                        WtDm7zK16jKXo8erRRGvqI9owggWzBgkqhkiG9w0BBwGgggWkBIIFoDCCBZwwggWYBgsqhkiG
                        9w0BDAoBAqCCBTEwggUtMFcGCSqGSIb3DQEFDTBKMCkGCSqGSIb3DQEFDDAcBAiPAn2M9sAOL
                        QICCAAwDAYIKoZIhvcNAgkFADAdBglghkgBZQMEASoEEPe7AG7jIahjeZuZS/z9qxMEggTQQzz
                        4JE/ghTpEalP6OMqnqubrz5D2JEBs8lmA9pryb67OlIEDBEaQKor9H9FqNCOKmZaqKFqCLDuY
                        o+stcsBrM7tHs6pfuXRAm4g46rU187G5XX3NnDBAdezkvPNS+XNa53XS5X5RBDL1NlX1TcedE
                        iWOQfWBseWNIqFfBD0AnvajGuE5AuquQ1kFo/rPKzeA2N0inRtSeaUtC0EFGYNgTs1UEcEM6H
                        gIOFGoIazHWDORAmGWB7rP05wjXjNm4NaAUtDog1FptRdc3sl4X/wVFYXpHsyKFCG0vo7hxTG
                        YEzCpJn4xmyoY+bZpbZepKz4EAtuO9oHRUSjqz18S65HQvoYSfpsoJC5vO8hFXD41i2O6j0+Z
                        l6o91/iY6NSMqdAB7KuHb72bs6fCDWUCRJL7rQ/R/C5SkEo86OQ5mT52u/+JwYooCV+a13u0P
                        qEc/EeUPQLTqGAEIZaEKWgZq+2AhVKfBRqmiK/Q8HxX3pCdwZirYrg2v8+pbdJFTA2Po8nvea
                        W2htoPEdGeyTvuu1A65O0WFicDugN6r4//U4Q+HwLzG0TsbI8sv+o2kbR9vxAREv34p6FCWx4
                        9SMcNLmIbfBSPnG1wbmF2oGIpbqxw+Pp/PDAU1jxG/HWVkb16xI5+mieii1veUy4q9xxugGS3
                        vM2AhRhspaEtYoIg0yk/sMI/3jVmzQJ2TmaRel1FNJtDvcIP8Afhs82XU2LJANGNmX9SLvm01
                        yg/FehT7ck2TbuzURqaX8qwMbG748I0i2wgpob9j7Z8RODDI5Y1T4KxuTz+mw/t51gHQToCfB
                        lBPrpTXH1qQKF991opK9dCZY1yXjT2f6eWHFFa8RXwGMD4hjKK1waucqoCbYVFnRJa/9F/2s8
                        NmDK2g6exN9i11Ynj/HpGu57Cu8DKh/dPGlJy8UjWjCtpHLnet3H4CyhKLjXyW1s2Wd9PKHis
                        1DKFfjDBbgIJospEfb6+UeFpghw3pLiHh39k+CwBtNggM7uClxdE4mB7RxAeOUZkwFRdvaQHe
                        wYiwksmeAqfj3EFOLLWeYApA2oILc+Cmz3pJRJZAZZQsNAPyFE4vuE0mqtO4LJAmu2FF285WB
                        79wRG9ag7yVfzO29j2FCTxLIvFXCGDkvtUnVrIi0gdNaMx0sgONvJ2lLiJfjCztu5YdOSVolS
                        pzNgTso+bnuO20lAKrk91Ty7ceaO5nHTmrV7DFE8TbmVtekZIWofaKB48GubJn3VCR7sqps5+
                        R0xBZKGOJVeNKtUzHR8TU48ibHAUgm1hL+wmb5a3Qad8RVH0T20sfuTc765PgdjhzzdE1PPBi
                        kHtLELzPaiDfGYod0Ttg7FMXFOaXCC2FElwI6HOGTc0ki5Rj2kZjKC577YRT5joO07ckW/ugJ
                        3m9wK6T6xjT1ZusERJmfNE95B01h+rlXr/JTC6tnQRIE/rkcMl7lH7wsORTJm6SyFwV5+g014
                        ZuRyvh6AWEP7V6sAa7TQ1ySAfzyq028xy2PCrJf9CPPut8mHVpyJS3ICbl0m+q/BNX6+1aFiZ
                        OEGYeB3T9B+ClYQFsyQkc2qfyq9Y0CAajGQnWw1cNSDlvdUqtjC/mcBYpra6lLFbrjr+7KEJB
                        To7d+rSM3fW2iGc1hydvVBJ/v/hOsW3k4YxVDAjBgkqhkiG9w0BCRUxFgQUqnBgIFKCgu+/OU
                        /VuvYlVd6OgB8wLQYJKoZIhvcNAQkUMSAeHgBhAG4AZAByAG8AaQBkAGQAZQBiAHUAZwBrAGUA
                        eTBBMDEwDQYJYIZIAWUDBAIBBQAEIHvoS50voiZyrGrYzlFALQiNbiDl6YW42qhHMGCguTh1B
                        AivWnYtpXOmKgICCAA=
                    """.trimIndent()
                    generatedKeystore.writeBytes(Base64.getMimeDecoder().decode(bundledDebugKeystoreB64))
                    generatedKeystore
                }
                storeFile = resolvedKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("repoDebug")
        }
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("repoDebug")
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

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
        }
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/libsingbox_root.so"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.4")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    // Room SQLite for Profiles (aligned with GRDB Profile table)
    val roomVersion = "2.7.2"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // Background remote profile auto-update
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // Image loading for Policy Group icons (URL or emoji)
    implementation("io.coil-kt:coil-compose:2.7.0")

    // X.509 local CA generation for MitM certificate parity
    implementation("org.bouncycastle:bcpkix-jdk18on:1.79")

    // Unit testing (JVM logic: ProxySpeedTracker, SubnetMatcher, NodeURIParser)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
