/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 * Modified by Chimioo (2026-12-24) under LGPL-2.1-or-later
 */
import java.io.File
import java.security.MessageDigest

plugins {
    id("org.fcitx.fcitx5.android.app-convention")
    id("org.fcitx.fcitx5.android.native-app-convention")
    id("org.fcitx.fcitx5.android.build-metadata")
    id("org.fcitx.fcitx5.android.data-descriptor")
    id("org.fcitx.fcitx5.android.fcitx-component")
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "org.fcitx.fcitx5.android"

    defaultConfig {
        applicationId = "org.fcitx.fcitx5.android"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "ENABLE_SMART_LEARNING", "true")

        @Suppress("UnstableApiUsage")
        externalNativeBuild {
            cmake {
                arguments("-DMIO_ENABLE_SMART_LEARNING=ON")
                targets(
                    "native-lib",
                    "copy-fcitx5-modules",
                    "androidfrontend",
                    "androidkeyboard",
                    "androidnotification"
                )
            }
        }
    }

    buildFeatures {
        viewBinding = true
        resValues = true
    }

    buildTypes {
        release {
            resValue("mipmap", "app_icon", "@mipmap/ic_launcher")
            resValue("mipmap", "app_icon_round", "@mipmap/ic_launcher_round")
            resValue("string", "app_name", "@string/app_name_release")
            proguardFile("proguard-rules.pro")
        }
        debug {
            resValue("string", "app_name", "Fcitx5 (Debug)")
        }
    }

    sourceSets {
        getByName("main") {
            java.directories.add("src/learning/java")
            kotlin.directories.add("src/learning/java")
            res.directories.add("src/learning/res")
            assets.directories.add("src/learning/assets")
        }
        getByName("test") {
            java.directories.add("src/testLearning/java")
            kotlin.directories.add("src/testLearning/java")
        }
        getByName("androidTest") {
            java.directories.add("src/androidTestLearning/java")
            kotlin.directories.add("src/androidTestLearning/java")
        }
    }

    androidResources {
        @Suppress("UnstableApiUsage")
        generateLocaleConfig = true
    }
}

abstract class MergeFlavorDataDescriptorTask : org.gradle.api.DefaultTask() {
    @get:org.gradle.api.tasks.InputFile
    abstract val baseDescriptor: org.gradle.api.file.RegularFileProperty

    @get:org.gradle.api.tasks.Optional
    @get:org.gradle.api.tasks.InputDirectory
    abstract val extraAssetsDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputDir: org.gradle.api.file.DirectoryProperty

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    @org.gradle.api.tasks.TaskAction
    fun run() {
        val baseFile = baseDescriptor.get().asFile
        val parsed = groovy.json.JsonSlurper().parseText(baseFile.readText()) as Map<*, *>
        val files = sortedMapOf<String, String>()
        @Suppress("UNCHECKED_CAST")
        (parsed["files"] as? Map<String, String>)?.forEach { (k, v) -> files[k] = v }
        val symlinks = sortedMapOf<String, String>()
        @Suppress("UNCHECKED_CAST")
        (parsed["symlinks"] as? Map<String, String>)?.forEach { (k, v) -> symlinks[k] = v }
        val extraRoot = extraAssetsDir.get().asFile
        if (extraRoot.isDirectory) {
            extraRoot.walkTopDown().forEach { f ->
                if (f == extraRoot || f.name == "descriptor.json") return@forEach
                val rel = f.relativeTo(extraRoot).path.replace(File.separatorChar, '/')
                files[rel] = if (f.isDirectory) "" else sha256Hex(f.readBytes())
            }
        }
        val combined = LinkedHashMap<String, String>(files.size + symlinks.size).apply {
            putAll(files)
            putAll(symlinks)
        }
        val overallHash = sha256Hex(
            combined.entries.joinToString { it.key + it.value }.toByteArray()
        )
        val out = mapOf(
            "sha256" to overallHash,
            "files" to files,
            "symlinks" to symlinks
        )
        val outFile = outputDir.get().asFile.resolve("descriptor.json")
        outFile.parentFile.mkdirs()
        outFile.writeText(groovy.json.JsonOutput.toJson(out))
    }
}

val learningPrebuiltAssetsDir = layout.projectDirectory.dir("src/learning/prebuilt")
val syncLearningPrebuiltAssets = tasks.register<Copy>("syncLearningPrebuiltAssets") {
    dependsOn("installFcitxComponent", "deleteFcitxComponentExcludeFiles")
    from(learningPrebuiltAssetsDir)
    into(layout.projectDirectory.dir("src/main/assets"))
}

tasks.named("generateDataDescriptor") {
    dependsOn(syncLearningPrebuiltAssets)
}

val learningExtraAssetsDir = layout.projectDirectory.dir("src/learning/assets")
val generateLearningDataDescriptor = tasks.register<MergeFlavorDataDescriptorTask>(
    "generateLearningDataDescriptor"
) {
    dependsOn("generateDataDescriptor")
    baseDescriptor.set(layout.projectDirectory.file("src/main/assets/descriptor.json"))
    extraAssetsDir.set(learningExtraAssetsDir)
    outputDir.set(layout.buildDirectory.dir("generated/learningDataDescriptor"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(
            generateLearningDataDescriptor,
            MergeFlavorDataDescriptorTask::outputDir
        )
    }
}

fcitxComponent {
    includeLibs = listOf(
        "fcitx5",
        "fcitx5-lua",
        "libime",
        "fcitx5-chinese-addons"
    )
    // exclude (delete immediately after install) tables that nobody would use
    excludeFiles = listOf("cangjie", "erbi", "qxm", "wanfeng").map {
        "usr/share/fcitx5/inputmethod/$it.conf"
    }
    installPrebuiltAssets = true
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    ksp(project(":codegen"))
    implementation(project(":lib:fcitx5"))
    implementation(project(":lib:fcitx5-lua"))
    implementation(project(":lib:libime"))
    implementation(project(":lib:fcitx5-chinese-addons"))
    implementation(project(":lib:common"))
    implementation(libs.kotlinx.coroutines)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.androidx.activity)
    implementation(project(":learning-core"))
    implementation("org.fcitx.fcitx5.android:learning-ui")
    implementation("org.fcitx.fcitx5.android:settings-ui")
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.autofill)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.coordinatorlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.livedata)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.common)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.fragment)
    implementation(libs.androidx.navigation.ui)
    implementation(libs.androidx.paging)
    implementation(libs.androidx.preference)
    implementation(libs.androidx.recyclerview)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    implementation(libs.androidx.startup)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.material)
    implementation(libs.hiddenapibypass)
    implementation(libs.arrow.core)
    implementation(libs.arrow.functions)
    implementation(libs.imagecropper)
    implementation(libs.flexbox)
    implementation(libs.dependency)
    implementation(libs.timber)
    implementation(libs.splitties.bitflags)
    implementation(libs.splitties.dimensions)
    implementation(libs.splitties.resources)
    implementation(libs.splitties.views.dsl)
    implementation(libs.splitties.views.dsl.appcompat)
    implementation(libs.splitties.views.dsl.constraintlayout)
    implementation(libs.splitties.views.dsl.coordinatorlayout)
    implementation(libs.splitties.views.dsl.recyclerview)
    implementation(libs.splitties.views.recyclerview)
    implementation(libs.aboutlibraries.core)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.lifecycle.testing)
    androidTestImplementation(libs.junit)
}

configurations {
    all {
        // remove Baseline Profile Installer or whatever it is...
        exclude(group = "androidx.profileinstaller", module = "profileinstaller")
        // remove unwanted splitties libraries...
        exclude(group = "com.louiscad.splitties", module = "splitties-appctx")
        exclude(group = "com.louiscad.splitties", module = "splitties-systemservices")
    }
}
