import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.3"
}

val buildNumber = (findProperty("buildNumber") as String?) ?: "0"

// RomM's API client is the Android app's own file, so both apps follow the same rules
val shared = "../retrograde-app-shared/src/main/java"

sourceSets {
    main {
        kotlin.srcDir(layout.buildDirectory.dir("shared"))
    }
}

val copyShared by tasks.registering(Sync::class) {
    from(shared) { include("com/swordfish/lemuroid/lib/romm/RommClient.kt", "com/swordfish/lemuroid/lib/romm/RommDisc.kt", "com/swordfish/lemuroid/lib/romm/RommExtras.kt", "com/swordfish/lemuroid/lib/romm/RommStates.kt", "com/swordfish/lemuroid/lib/romm/RaWeb.kt", "com/swordfish/lemuroid/lib/romm/Contracts.kt", "com/swordfish/lemuroid/lib/romm/ContractNews.kt", "com/swordfish/lemuroid/lib/romm/GuideFinder.kt") }
    from("../lemuroid-app/src/main/java") { include("com/swordfish/lemuroid/app/tv/romm/HolidayArt.kt") }
    into(layout.buildDirectory.dir("shared"))
}

val writeVersion by tasks.registering {
    val out = layout.buildDirectory.file("version/version.txt")
    inputs.property("build", buildNumber)
    outputs.file(out)
    doLast { out.get().asFile.apply { parentFile.mkdirs() }.writeText(buildNumber) }
}

tasks.named("compileKotlin") { dependsOn(copyShared) }
tasks.named<ProcessResources>("processResources") { from(writeVersion) }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")
    implementation("com.google.zxing:core:3.5.3")
    implementation("net.java.dev.jna:jna-platform:5.15.0")
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
}

kotlin { jvmToolchain(17) }

tasks.test {
    useJUnitPlatform()
    testLogging {
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

compose.desktop {
    application {
        mainClass = "rommtv.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "RomM TV"
            packageVersion = "1.0.$buildNumber"
            vendor = "RomM TV"
            description = "Play your RomM library on this PC"
            includeAllModules = true
            windows {
                iconFile.set(project.file("icons/icon.ico"))
                menu = true
                shortcut = true
                perUserInstall = true
                // Never change this: it's how an update replaces the installed version
                upgradeUuid = "6f0c5f0e-6a0b-4a35-9d6e-0f8f1f4b7c21"
            }
        }
        buildTypes.release.proguard.isEnabled.set(false)
    }
}
