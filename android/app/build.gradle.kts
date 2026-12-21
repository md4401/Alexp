import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Valores opcionais de conveniência (arquivo local.properties NÃO é versionado):
//   jarvis.serverUrl=https://seu-servico.exemplo.com
//   jarvis.appToken=...
val local = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "app.jarvis"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.jarvis"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"${local.getProperty("jarvis.serverUrl", "")}\"")
        buildConfigField("String", "DEFAULT_APP_TOKEN", "\"${local.getProperty("jarvis.appToken", "")}\"")
    }
    buildTypes {
        debug { manifestPlaceholders["usesCleartext"] = "true" }   // só para testes na rede local (o app valida a URL)
        release { manifestPlaceholders["usesCleartext"] = "false" }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true }
    lint { abortOnError = true; warningsAsErrors = false }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.json:json:20240303")
}
