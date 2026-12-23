import com.android.build.api.artifact.SingleArtifact
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ksp)
}

// Signing credentials live outside the build script so the keystore password
// never lands in version control. Without this file the release build stays
// unsigned, which Android refuses to install.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.jerreader.android"
    // Readium 3.4, Compose 1.12 and androidx.core 1.19 require compileSdk 37
    // (AAR metadata). This only changes the APIs we compile against; runtime
    // behaviour follows targetSdk, which stays 36 until 37 has been reviewed
    // on a device.
    compileSdk = 37

    defaultConfig {
        applicationId = "com.jerreader.android"
        minSdk = 24
        targetSdk = 36
        versionCode = 95
        versionName = "3.0.0"
        // Prints JERREADER_TEST_STAMP (see JerreaderTestRunner) so the safe entry can tell a stale test package.
        testInstrumentationRunner = "com.jerreader.android.test.JerreaderTestRunner"
        // 2.10.0 R2 build stamp: scripts/safe_ios_validation.py passes -Pjerreader.buildStamp; a build run by hand says "dev".
        // A non-constant initialiser, so a new stamp does not change what the Kotlin compiler sees of BuildConfig.
        val buildStamp = providers.gradleProperty("jerreader.buildStamp").orElse("dev").get()
        buildConfigField("String", "BUILD_STAMP", "String.valueOf(\"$buildStamp\")")
    }

    signingConfigs {
        if (keystoreProperties.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            // R8 only shrinks here: proguard-rules.pro turns obfuscation off so
            // stack traces stay readable, and keeps the libraries that ship no
            // consumer rules of their own (Readium, the PDF renderer).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Phones need arm64-v8a only; that split is the deliverable. x86_64 is
    // built from the same DEX and resources so this Mac's emulator can install
    // and launch the Release candidate before delivery. 32-bit ABIs are not
    // shipped any more (they were about 53 MB of the old universal APK).
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    // Both native apps ship the same original Japanese–Chinese vocabulary.
    sourceSets.getByName("main").assets.srcDir(rootProject.file("shared/dictionaries"))
    // 2.10.0: the tap-word and JLPT tables (ja_lexicon.tsv, zh_words.txt, jlpt_levels.tsv) are read from shared/data;
    // there is no second copy under androidApp/src/main/assets.
    sourceSets.getByName("main").assets.srcDir(rootProject.file("shared/data"))
    // The exported Room schemas: the migration test builds the version it migrates from out of them.
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")
    // The shared parity fixtures: the tap-word cases (tap_word_units.json) run against the reader's present segmentation on the device.
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("shared/parity"))

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // 2.10.0 R5: store native libraries compressed. ONNX Runtime alone is 36 MB uncompressed per ABI;
        // the APK is side-loaded, so a smaller file matters more than skipping extraction at install.
        jniLibs.useLegacyPackaging = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// 2.10.0 R2 (R1-导入-4): the debug source set holds test-only components (the import fixture provider, the UI
// fixture activities). They must not be in what is delivered: the merged Release manifest is checked on every
// build, and the merged Debug manifest must still hold them, which proves the probe strings match a real manifest.
abstract class CheckMergedManifest : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @get:Input
    abstract val expectFixtures: Property<Boolean>

    @TaskAction
    fun verifyManifest() {
        val text = manifest.get().asFile.readText()
        val probes = listOf("ImportFixtureProvider", "com.jerreader.android.importfixtures", "LearningUiFixtureActivity", "GlassFixtureActivity")
        val found = probes.filter { it in text }
        if (expectFixtures.get()) {
            check(found.size == probes.size) { "The merged debug manifest should hold every test fixture, but lacks ${probes - found.toSet()}; the Release check cannot be trusted." }
        } else {
            check(found.isEmpty()) { "The merged Release manifest holds test-only components: $found" }
        }
        logger.lifecycle("${path}: ${if (expectFixtures.get()) "debug manifest holds all ${probes.size} fixture entries" else "release manifest holds none of ${probes.size} fixture entries"}")
    }
}

androidComponents {
    onVariants { variant ->
        val name = variant.name
        if (name != "debug" && name != "release") return@onVariants
        val capital = name.replaceFirstChar { it.uppercase() }
        val guard = tasks.register<CheckMergedManifest>("check${capital}MergedManifest") {
            manifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            expectFixtures.set(name == "debug")
        }
        // Both checks run in the standard build (the Debug unit tests and the Debug assemble, which the entry's
        // default build runs) and in a delivery (assembleRelease): the Release manifest merge is cheap.
        tasks.matching { it.name == "testDebugUnitTest" || it.name == "assembleDebug" || it.name == "assemble$capital" }
            .configureEach { dependsOn(guard) }
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    debugImplementation("androidx.text:text-vertical-compose:1.0.0")
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core)
    // Backup writes into a folder the user grants through the Storage
    // Access Framework, which is addressed by tree document rather than path.
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.coroutines.android)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)

    implementation(libs.readium.shared)
    implementation(libs.readium.streamer)
    implementation(libs.readium.navigator)
    implementation(libs.readium.pdfium)
    // Readium's PDF navigator embeds this viewer as a runtime dependency;
    // keep it explicit so tap translation can follow its zoom/scroll matrix.
    implementation(libs.android.pdf.viewer)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.mlkit.text.recognition.chinese)
    implementation(libs.mlkit.text.recognition.japanese)
    implementation(libs.mlkit.translate)
    // 2.10.0 R5 photo scan: the UVDoc flattening model (library/photoscan/OnnxFlattenModel.kt).
    implementation(libs.onnxruntime.android)

    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
    // The android.jar stub returns defaults for org.json, which makes a JSON
    // round trip untestable. A real implementation on the unit-test classpath
    // is what lets the manifest parsing be covered without an emulator.
    testImplementation(libs.json)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.junit)
}
