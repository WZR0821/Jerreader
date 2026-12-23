plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    android {
        namespace = "com.jerreader.shared"
        compileSdk = 37
        minSdk = 24

        withHostTestBuilder {}.configure {}
    }

    val iosTargets = listOf(
        iosArm64(),
        iosSimulatorArm64()
    )
    iosTargets.forEach { target ->
        target.binaries.framework {
            baseName = "JerreaderShared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.coroutines.core)
            // 2.9.0 liquid glass for Android (ui/JerreaderGlass.kt). Kept in commonMain
            // because the bars and cards that wear it live in shared/ui; the iOS
            // actuals never turn it on.
            implementation(libs.kyant.backdrop)
        }
        androidMain.dependencies {
            implementation("androidx.text:text-vertical:1.0.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        // The parity tests read shared/parity/*.json. The android.jar stub
        // returns defaults for org.json, so host tests need the real library.
        getByName("androidHostTest").dependencies {
            implementation(libs.json)
        }
    }
}

// The fixtures are test inputs: editing one must rerun the host tests even
// when no Kotlin source changed.
tasks.withType<Test>().configureEach {
    // 2.10.0 R5: the scan core tests (com.jerreader.shared.scan) hold several Float planes of the 1200x900
    // fixtures and of 3000 px pages at once; the prework run needed 3 GB.
    maxHeapSize = "3g"
    inputs.dir(layout.projectDirectory.dir("parity"))
        .withPropertyName("parityFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // The tap-word tables (ja_lexicon.tsv, zh_words.txt) (the Android app bundles them from here).
    inputs.dir(layout.projectDirectory.dir("data"))
        .withPropertyName("tapWordData")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // MangaTextRealPageParityTest (2.6.0) runs only when this variable names a
    // directory of exported pages; the worker inherits it from the build
    // process. The pages are not tracked inputs, so a run with it set is
    // never up to date or cached, and it gets more heap for the page analyses.
    if (System.getenv("JERREADER_MANGA_REAL_PAGES").orEmpty().isNotBlank()) {
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
        maxHeapSize = "1536m"
    }
}
