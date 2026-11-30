import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Locale

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun config(key: String): String = providers.gradleProperty(key)
    .orElse(providers.environmentVariable(key)).orElse("").get()
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
fun normalizeFingerprint(value: String) = value.trim().replace(":", "").lowercase(Locale.ROOT)
val configuredProject = config("WALLFLOW_SUPABASE_URL")
val configuredKey = config("WALLFLOW_SUPABASE_PUBLISHABLE_KEY")
val configuredHost = config("WALLFLOW_WEB_HOST").lowercase()
val configuredPackage = config("WALLFLOW_ANDROID_APPLICATION_ID").ifBlank { "com.wallflow.capture" }
require(configuredProject.isBlank() || configuredProject.matches(Regex("https://[A-Za-z0-9.-]+/?")))
require(configuredKey.isBlank() || configuredKey.matches(Regex("sb_publishable_[A-Za-z0-9_-]+")))
require(configuredHost.isBlank() || configuredHost.matches(Regex("[A-Za-z0-9.-]+")))
require(configuredPackage.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")))

val appVersion = config("WALLFLOW_ANDROID_VERSION_NAME").ifBlank { "1.7.0" }
val appVersionCode = config("WALLFLOW_ANDROID_VERSION_CODE").ifBlank { "10" }.toInt()
require(appVersion.matches(Regex("[0-9]+(\\.[0-9]+){1,3}([+-][A-Za-z0-9.-]+)?")) && appVersion.length <= 48)
require(appVersionCode in 10..2_100_000_000)

val manifestUrl = config("WALLFLOW_UPDATE_MANIFEST_URL")
val releaseManifestUrl = manifestUrl.ifBlank { "https://github.com/Rasi-P/wallflow/releases/latest/download/wallflow-android-update.json" }
val updateCertificate = normalizeFingerprint(config("WALLFLOW_UPDATE_CERT_SHA256"))
val releaseCertificate = providers.fileContents(rootProject.layout.projectDirectory.file("release-signing.sha256"))
    .asText.map(::normalizeFingerprint).orElse("").get()
if (manifestUrl.isNotBlank()) {
    val url = URI(manifestUrl)
    require(url.scheme == "https" && !url.host.isNullOrBlank() && url.rawUserInfo == null &&
        url.rawFragment == null && (url.port == -1 || url.port in 1..65_535) && manifestUrl.length <= 4096) {
        "WALLFLOW_UPDATE_MANIFEST_URL must be a public HTTPS URL."
    }
}
require(updateCertificate.isBlank() || updateCertificate.matches(Regex("[0-9a-f]{64}")))

val releaseStore = config("WALLFLOW_RELEASE_KEYSTORE")
val releaseStorePassword = config("WALLFLOW_RELEASE_STORE_PASSWORD")
val releaseAlias = config("WALLFLOW_RELEASE_KEY_ALIAS")
val releaseKeyPassword = config("WALLFLOW_RELEASE_KEY_PASSWORD")
val hasReleaseKey = listOf(releaseStore, releaseStorePassword, releaseAlias, releaseKeyPassword).all(String::isNotBlank)
val validateWallflowRelease = tasks.register("validateWallflowRelease") {
    doLast {
        require(configuredPackage == "com.wallflow.capture") { "Release requires application ID com.wallflow.capture." }
        require(configuredProject.isNotBlank() && configuredKey.isNotBlank() && configuredHost.isNotBlank()) {
            "Release requires the WALLFLOW Supabase URL, publishable key and website host."
        }
        require(releaseCertificate.matches(Regex("[0-9a-f]{64}"))) {
            "Record the permanent public certificate fingerprint in native/android/release-signing.sha256."
        }
        require(updateCertificate.isBlank() || updateCertificate == releaseCertificate) {
            "WALLFLOW_UPDATE_CERT_SHA256 does not match the permanent release fingerprint."
        }
        require(hasReleaseKey) {
            "Release requires the permanent WALLFLOW keystore and its credentials."
        }
        val certificate = runCatching {
            val store = KeyStore.getInstance(file(releaseStore), releaseStorePassword.toCharArray())
            check(store.getKey(releaseAlias, releaseKeyPassword.toCharArray()) is PrivateKey)
            store.getCertificate(releaseAlias) as X509Certificate
        }.getOrElse { error("Could not unlock the configured WALLFLOW release key. Check the keystore path, alias and passwords.") }
        val actual = MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }
        require(!certificate.subjectX500Principal.name.contains("CN=Android Debug", ignoreCase = true) &&
            actual != "1cf2a1054f4e1dc65b135de13ef9354d87b61cff237bca4d61eed58051434045") {
            "A WALLFLOW public release cannot use an Android debug signing certificate."
        }
        require(releaseCertificate == actual) { "The keystore certificate does not match native/android/release-signing.sha256." }
    }
}

val workspaceRoot = rootProject.projectDir.resolve("../..").canonicalFile
val workspaceAssets = layout.buildDirectory.dir("generated/workspaceAssets")
val bundleWorkspace = tasks.register<Exec>("bundleWorkspace") {
    workingDir(workspaceRoot)
    val destination = workspaceAssets.map { it.dir("wallflow") }
    inputs.files(workspaceRoot.resolve("src"), workspaceRoot.resolve("public"))
    inputs.files(listOf("index.html", "android-widget.html", "vite.config.ts", "package.json", "package-lock.json", "tsconfig.json", "tsconfig.app.json", "tsconfig.node.json").map(workspaceRoot::resolve))
    inputs.property("project", configuredProject)
    inputs.property("publishableKey", configuredKey)
    outputs.dir(destination)
    environment("VITE_SUPABASE_URL", configuredProject.ifBlank { "https://unconfigured.invalid" })
    environment("VITE_SUPABASE_PUBLISHABLE_KEY", configuredKey.ifBlank { "sb_publishable_unconfigured" })
    commandLine("npm", "run", "build", "--", "--mode", "android", "--outDir", destination.get().asFile.absolutePath, "--emptyOutDir")
}

android {
    namespace = "com.wallflow.capture"
    compileSdk = 36
    defaultConfig {
        applicationId = configuredPackage
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["wallflowHost"] = configuredHost.ifBlank { "unconfigured.example" }
        buildConfigField("String", "SUPABASE_URL", quoted(configuredProject.trimEnd('/')))
        buildConfigField("String", "SUPABASE_KEY", quoted(configuredKey))
        buildConfigField("String", "WEB_HOST", quoted(configuredHost))
    }
    signingConfigs {
        if (hasReleaseKey) create("wallflowRelease") {
            storeFile = file(releaseStore)
            storePassword = releaseStorePassword
            keyAlias = releaseAlias
            keyPassword = releaseKeyPassword
        }
    }
    buildTypes {
        debug {
            buildConfigField("String", "WALLFLOW_UPDATE_MANIFEST_URL", quoted(manifestUrl))
            buildConfigField("String", "WALLFLOW_UPDATE_CERT_SHA256", quoted(updateCertificate))
        }
        release {
            signingConfig = signingConfigs.findByName("wallflowRelease")
            buildConfigField("String", "WALLFLOW_UPDATE_MANIFEST_URL", quoted(releaseManifestUrl))
            buildConfigField("String", "WALLFLOW_UPDATE_CERT_SHA256", quoted(releaseCertificate))
        }
    }
    buildFeatures { buildConfig = true }
    sourceSets["main"].assets.srcDir(workspaceAssets)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }

// Android lint and packaging both read the generated WebView asset directory.
tasks.matching {
    (it.name.startsWith("merge") && it.name.endsWith("Assets")) ||
        it.name.startsWith("lint") || (it.name.startsWith("generate") && it.name.contains("Lint"))
}.configureEach {
    dependsOn(bundleWorkspace)
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(validateWallflowRelease)
}

dependencies {
    implementation("androidx.webkit:webkit:1.14.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
