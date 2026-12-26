import com.github.triplet.gradle.androidpublisher.ResolutionStrategy
import java.time.LocalDate
import java.time.temporal.IsoFields
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.play.publisher)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

/** Reads aiglances.signing.storeFile from local.properties, Gradle properties or AIGLANCES_SIGNING_STORE_FILE. */
fun secret(name: String): String =
    localProps.getProperty(name)
        ?: providers.gradleProperty(name).orNull
        ?: System.getenv(name.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").uppercase().replace('.', '_'))
        ?: ""

fun git(vararg args: String): String =
    providers.exec { commandLine("git", *args) }.standardOutput.asText.get().trim()

// versionCode = number of commits on the first-parent history of HEAD, so every merged PR adds one.
// Override with -Paiglances.versionCode=N when the git history is not available.
val gitVersionCode: Int = secret("aiglances.versionCode").toIntOrNull() ?: run {
    check(git("rev-parse", "--is-shallow-repository") != "true") {
        "Shallow git clone: versionCode would be wrong. Fetch the full history or set aiglances.versionCode."
    }
    git("rev-list", "--count", "--first-parent", "HEAD").toInt()
}

// versionName = <major>.<year>.<ISO week><weekday> of the HEAD commit (e.g. 1.26.523), so rebuilding a commit
// gives the same version. Only the major version is edited by hand.
val gitVersionName: String = LocalDate.parse(git("log", "-1", "--format=%cs")).let {
    val year = it.get(IsoFields.WEEK_BASED_YEAR) % 100
    val week = it.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
    "1.$year.$week${it.dayOfWeek.value}"
}

android {
    namespace = "net.ramadas.aiglances"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "net.ramadas.aiglances"
        minSdk = 31
        targetSdk = 36
        versionCode = gitVersionCode
        versionName = gitVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Screenshots go through the test storage service, which connectedDebugAndroidTest copies to
        // build/outputs/connected_android_test_additional_output.
        testInstrumentationRunnerArguments["useTestStorageService"] = "true"
    }

    // Without signing credentials the release build stays unsigned, so it still assembles anywhere.
    val releaseSigning = secret("aiglances.signing.storeFile").takeIf { it.isNotBlank() }?.let { store ->
        signingConfigs.create("release") {
            storeFile = file(store)
            storePassword = secret("aiglances.signing.storePassword")
            keyAlias = secret("aiglances.signing.keyAlias").ifBlank { "upload" }
            keyPassword = secret("aiglances.signing.keyPassword")
            storeType = "pkcs12"
        }
    }

    buildTypes {
        release {
            signingConfig = releaseSigning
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
}

// Google Play: `publishReleaseBundle` uploads to open testing, or to another track with --track.
// .github/workflows/publish.yml runs it for every push to master that changes the app.
val playAccount = secret("aiglances.play.serviceAccountFile")
play {
    track.set("beta")
    defaultToAppBundles.set(true)
    if (playAccount.isNotBlank()) {
        serviceAccountCredentials.set(rootProject.file(playAccount))
        // Raises versionCode when Play already has it or a higher one. It asks Play during the build, so it needs
        // the account: without one, a release build keeps the versionCode above.
        resolutionStrategy.set(ResolutionStrategy.AUTO)
    }
}

// Uploads need a signed bundle and the Play account. Checked before the build starts, not after it.
val missingForPlay = listOf(
    "aiglances.signing.storeFile",
    "aiglances.signing.storePassword",
    "aiglances.signing.keyPassword",
    "aiglances.play.serviceAccountFile",
).filter { secret(it).isBlank() }
gradle.taskGraph.whenReady {
    val uploads = allTasks.any { it.project == project && it.name.matches(Regex("(publish|upload)Release(Private)?(Bundle|Apk)")) }
    if (uploads && missingForPlay.isNotEmpty()) {
        throw GradleException(
            "Can't publish to Google Play without ${missingForPlay.joinToString()}. " +
                "Set them in local.properties, as Gradle properties or as environment variables like AIGLANCES_SIGNING_STORE_FILE.",
        )
    }
}

// The publish workflow puts this name in the release tag.
tasks.register("printVersionName") {
    val name = gitVersionName
    doLast { println(name) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.storage)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestUtil(libs.androidx.test.services)
}
