import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}


// ===== حماية: تشفير إعدادات اللوحة + بصمة التوقيع (تُولّد وقت البناء) =====
// القيم تُقرأ من PanelConfig.kt (داخل تعليق، فما تدخل الكود كنص واضح) وتُكتب مشفّرة في ObfData.kt
val obfDir = layout.buildDirectory.dir("generated/obf").get().asFile
run {
    val pcText = file("src/main/java/com/mytv/player/PanelConfig.kt").readText()
    fun cfg(name: String) = Regex("""const val $name = "((?:[^"\\]|\\.)*)"""").find(pcText)?.groupValues?.get(1)
        ?.replace("\\\"", "\"")?.replace("\\$", "$")?.replace("\\\\", "\\") ?: ""
    val sig = runCatching {
        val ks = System.getenv("KEYSTORE_FILE")
        if (ks.isNullOrBlank() || !file(ks).exists()) "" else {
            val pass = (System.getenv("KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() } ?: "mytvsign").toCharArray()
            val alias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "mytv"
            val store = KeyStore.getInstance(file(ks), pass)
            val cert = store.getCertificate(alias) ?: store.getCertificate(store.aliases().nextElement())
            MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }
        }
    }.getOrDefault("")
    val rnd = SecureRandom()
    fun enc(v: String): String {
        val b = v.toByteArray(Charsets.UTF_8)
        val k = ByteArray(maxOf(8, b.size)).also { rnd.nextBytes(it) }
        val x = b.mapIndexed { i, c -> (c.toInt() xor k[i].toInt() xor (i * 31 + 7)) and 0xff }
        return "O.d(intArrayOf(${x.joinToString(",")}), intArrayOf(${k.take(b.size).joinToString(",") { (it.toInt() and 0xff).toString() }}))"
    }
    val out = File(obfDir, "com/mytv/player/ObfData.kt")
    out.parentFile.mkdirs()
    out.writeText("""package com.mytv.player

internal object O {
    @JvmStatic fun d(x: IntArray, k: IntArray): String {
        val b = ByteArray(x.size)
        for (i in x.indices) b[i] = (x[i] xor k[i] xor (i * 31 + 7)).toByte()
        return String(b, Charsets.UTF_8)
    }
}

internal object ObfData {
    val API_URL: String get() = ${enc(cfg("API_URL"))}
    val API_KEY: String get() = ${enc(cfg("API_KEY"))}
    val RESELLER: String get() = ${enc(cfg("RESELLER"))}
    val DEFAULT_SERVER: String get() = ${enc(cfg("DEFAULT_SERVER"))}
    val DEFAULT_SERVER_NAME: String get() = ${enc(cfg("DEFAULT_SERVER_NAME"))}
    val SIG: String get() = ${enc(sig)}
}
""")
}

android {
    namespace = "com.mytv.player"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mytv.player"   // غيّره لاسم حزمتك الخاصة
        minSdk = 21                          // Android 5.0+ (يشمل أغلب أجهزة البوكس القديمة)
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }

    // توقيع ثابت اختياري: يُفعّل فقط إذا وُجدت أسرار KEYSTORE_* في GitHub
    val ksFile = System.getenv("KEYSTORE_FILE")
    val hasKs = !ksFile.isNullOrBlank() && file(ksFile).exists()
    signingConfigs {
        create("rel") {
            if (hasKs) {
                storeFile = file(ksFile!!)
                storePassword = System.getenv("KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() } ?: "mytvsign"
                keyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "mytv"
                keyPassword = System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() } ?: System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (hasKs) "rel" else "debug")
        }
    }

    sourceSets["main"].java.srcDir(obfDir)

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    // FFmpeg لفك الصوت (AC3 / EAC3 / DTS / TrueHD) في ملفات mkv
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.github.bumptech.glide:glide:4.16.0")
}
