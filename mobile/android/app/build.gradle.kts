import java.io.File

plugins {
    id("com.android.application")
    id("kotlin-android")
    id("dev.flutter.flutter-gradle-plugin")
}

val debugNetResDir = layout.buildDirectory.dir("generated/debugNetRes")
val saarthiLanIp = (project.findProperty("saarthi.lanIp") as String?)?.trim().orEmpty()

fun writeDebugNetworkSecurityConfig(dir: File, lanIp: String) {
    val xmlDir = File(dir, "xml")
    xmlDir.mkdirs()
    val extraDomain = if (lanIp.isNotEmpty() && lanIp !in listOf("localhost", "127.0.0.1", "10.0.2.2")) {
        "\n        <domain includeSubdomains=\"false\">$lanIp</domain>"
    } else {
        ""
    }
    File(xmlDir, "network_security_config.xml").writeText(
        """
        <?xml version="1.0" encoding="utf-8"?>
        <network-security-config>
            <domain-config cleartextTrafficPermitted="true">
                <domain includeSubdomains="false">localhost</domain>
                <domain includeSubdomains="false">127.0.0.1</domain>
                <domain includeSubdomains="false">10.0.2.2</domain>$extraDomain
            </domain-config>
        </network-security-config>
        """.trimIndent() + "\n"
    )
}

writeDebugNetworkSecurityConfig(debugNetResDir.get().asFile, saarthiLanIp)

android {
    namespace = "ai.saarthi"
    sourceSets {
        getByName("debug") {
            res.srcDir(debugNetResDir)
        }
    }
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion
    defaultConfig {
        applicationId = "ai.saarthi"
        minSdk = 26
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    lint {
        disable += "PropertyEscape"
    }
}

flutter {
    source = "../.."
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

tasks.register("verifyNoTeachModeInRelease") {
    group = "verification"
    description = "Fails the build if debug-only Teach Mode code or manifest entries appear in src/main or src/release."
    doLast {
        val forbiddenTokens = listOf(
            "ai.saarthi.teach",
            "TeachRecorder",
            "TeachBroadcastReceiver",
            // Debug-only KB crawler drives other apps' UI; it must never reach release.
            "ai.saarthi.crawl",
            "ScreenCrawler",
            "CrawlBroadcastReceiver",
            // Debug-only replay recorder and guidance debug panel.
            "ai.saarthi.debug",
            "SnapshotRecorder",
            "GuidanceDebugPanel",
        )
        val roots = listOf(
            file("src/main"),
            file("src/release"),
        ).filter { it.exists() }
        val violations = mutableListOf<String>()
        roots.forEach { root ->
            fileTree(root).matching {
                include("**/*.kt", "**/*.java", "**/*.xml")
            }.forEach { srcFile ->
                val content = srcFile.readText()
                forbiddenTokens.forEach { token ->
                    if (content.contains(token)) {
                        violations.add("${srcFile.path} contains forbidden Teach token '$token'")
                    }
                }
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Teach Mode must live strictly in src/debug! Violations:\n" + violations.joinToString("\n")
            )
        }
    }
}
