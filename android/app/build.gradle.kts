import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.ktlint)
}

// ---- version: both numbers come from git, so every build says exactly what it is.
fun git(vararg args: String): String? =
    runCatching {
        providers
            .exec {
                commandLine("git", *args)
                workingDir = rootProject.projectDir
                isIgnoreExitValue = true
            }.standardOutput.asText
            .get()
            .trim()
            .ifEmpty { null }
    }.getOrNull()

val gitVersionCode = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 1
// Only [A-Za-z0-9._+-], at most 64 characters: the server accepts nothing else in X-Client-Version.
val gitVersionName =
    (git("describe", "--tags", "--always", "--dirty") ?: "0.0.0-nogit")
        .replace(Regex("[^A-Za-z0-9._+-]"), "-")
        .take(64)

// ---- release signing: never from files in the repo. Either ~/.config/trackky/release.properties
// (keystore, alias, storePassword, keyPassword; mode 0600; written by `trk android keystore`) or the
// environment variables TRACKKY_KEYSTORE, TRACKKY_KEYSTORE_PASSWORD, TRACKKY_KEY_ALIAS and
// TRACKKY_KEY_PASSWORD (the key password falls back to the keystore password).
class ReleaseSigning(
    val storeFile: File,
    val storePassword: String,
    val keyAlias: String,
    val keyPassword: String,
)

val releasePropertiesFile: File =
    File(System.getenv("HOME") ?: System.getProperty("user.home"), ".config/trackky/release.properties")

/** The signing config, or null with the reason (never a secret) why there is none. */
fun loadReleaseSigning(): Pair<ReleaseSigning?, String?> {
    val env = System.getenv()
    val fromEnv = env["TRACKKY_KEYSTORE"]?.takeIf { it.isNotBlank() }
    val values: Map<String, String>
    if (fromEnv != null) {
        val storePassword = env["TRACKKY_KEYSTORE_PASSWORD"].orEmpty()
        values =
            mapOf(
                "keystore" to fromEnv,
                "storePassword" to storePassword,
                "alias" to env["TRACKKY_KEY_ALIAS"].orEmpty(),
                "keyPassword" to (env["TRACKKY_KEY_PASSWORD"]?.takeIf { it.isNotEmpty() } ?: storePassword),
            )
    } else if (releasePropertiesFile.isFile) {
        val perms = Files.getPosixFilePermissions(releasePropertiesFile.toPath())
        val loose =
            perms.any {
                it in
                    setOf(
                        PosixFilePermission.GROUP_READ,
                        PosixFilePermission.GROUP_WRITE,
                        PosixFilePermission.OTHERS_READ,
                        PosixFilePermission.OTHERS_WRITE,
                    )
            }
        if (loose) return null to "$releasePropertiesFile is readable by others; run: chmod 600 $releasePropertiesFile"
        val props = Properties()
        releasePropertiesFile.inputStream().use { props.load(it) }
        values = props.stringPropertyNames().associateWith { props.getProperty(it) }
    } else {
        return null to "no release signing config"
    }
    for (key in listOf("keystore", "storePassword", "alias", "keyPassword")) {
        if (values[key].isNullOrEmpty()) return null to "release signing config is missing '$key'"
    }
    val store = File(values.getValue("keystore"))
    if (!store.isFile) return null to "the keystore ${values.getValue("keystore")} does not exist"
    return ReleaseSigning(
        store,
        values.getValue("storePassword"),
        values.getValue("alias"),
        values.getValue("keyPassword"),
    ) to
        null
}

val (releaseSigning, releaseSigningProblem) = loadReleaseSigning()

android {
    namespace = "se.trackky"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "se.trackky"
        minSdk = 29
        targetSdk = 37
        versionCode = gitVersionCode
        versionName = gitVersionName
    }

    signingConfigs {
        if (releaseSigning != null) {
            create("release") {
                storeFile = releaseSigning.storeFile
                storePassword = releaseSigning.storePassword
                keyAlias = releaseSigning.keyAlias
                keyPassword = releaseSigning.keyPassword
            }
        }
    }

    buildTypes {
        debug {
            // Installs next to the release app (se.trackky); its label comes from src/debug/res.
            applicationIdSuffix = ".debug"
        }
        release {
            if (releaseSigning != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // The shared API fixtures are read in place; they are never copied or duplicated.
                it.systemProperty(
                    "trackky.contractDir",
                    rootProject.projectDir.parentFile
                        .resolve("contract")
                        .absolutePath,
                )
                it.inputs.dir(rootProject.projectDir.parentFile.resolve("contract"))
            }
        }
    }

    // Room's exported schemas must be visible to MigrationTestHelper under Robolectric, which reads the
    // merged *debug* assets. Debug builds therefore carry the (tiny) schema JSON; release builds do not.
    sourceSets {
        getByName("debug").assets.directories.add("$projectDir/schemas")
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = true
        // Version pinning is deliberate (see libs.versions.toml); updates are done by hand.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

// Building a release without a signing config fails at once with a clear message; debug and lint do not care.
val checkReleaseSigning by tasks.registering {
    val problem = releaseSigningProblem
    val where = releasePropertiesFile.path
    doFirst {
        if (problem != null) {
            throw GradleException(
                "Cannot build a signed release: $problem.\n" +
                    "Create the keystore once with `mise run android:keystore` (it writes $where, mode 600),\n" +
                    "or set TRACKKY_KEYSTORE, TRACKKY_KEYSTORE_PASSWORD, TRACKKY_KEY_ALIAS and TRACKKY_KEY_PASSWORD.",
            )
        }
    }
}
tasks
    .matching {
        it.name == "packageRelease" || it.name == "bundleRelease"
    }.configureEach { dependsOn(checkReleaseSigning) }

kotlin {
    // Compile with a full JDK 21 (auto-detected); bytecode target stays 17.
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

ktlint {
    version.set(libs.versions.ktlint.get())
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.timber)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.tink.android)
    // QR scanning for the setup link: CameraX frames decoded by zxing-core. No ML Kit, no Play services.
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.glance.appwidget.testing)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
