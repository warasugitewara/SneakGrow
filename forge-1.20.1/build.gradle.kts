import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("java-library")
    id("net.neoforged.moddev.legacyforge") version "2.0.149"
    kotlin("jvm") version "2.4.21"
}

fun prop(name: String) = property(name) as String

val minecraftVersion = prop("minecraft_version")
val minecraftVersionRange = prop("minecraft_version_range")
val forgeVersion = prop("forge_version")
val forgeVersionRange = prop("forge_version_range")
val loaderVersionRange = prop("loader_version_range")
val kffVersion = prop("kff_version")
val kffVersionRange = prop("kff_version_range")
val parchmentMinecraftVersion = prop("parchment_minecraft_version")
val parchmentMappingsVersion = prop("parchment_mappings_version")
val modId = prop("mod_id")
val modName = prop("mod_name")
val modLicense = prop("mod_license")
val modVersion = prop("mod_version")
val modGroupId = prop("mod_group_id")
val modAuthors = prop("mod_authors")
// legacyForge { } の中では minecraftVersion / forgeVersion が拡張側のプロパティに
// 解決されてしまうため、ブロックの外で組み立てておく。
val forgeArtifactVersion = "$minecraftVersion-$forgeVersion"

version = modVersion
group = modGroupId
// Paper 版・NeoForge 版の成果物とファイル名が衝突しないよう、ローダーと
// Minecraft のバージョンを含めた名前にする。MOD の識別は mods.toml で
// 行われるため、ファイル名を変えても読み込みには影響しない。
base.archivesName = "$modId-forge-$minecraftVersion"

java.toolchain.languageVersion = JavaLanguageVersion.of(17)

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        // KFF 4.11.0 (Kotlin stdlib 2.0.0) 以降で動くよう、言語/API レベルを 2.0 に固定する。
        // コンパイル時の KFF 4.13.0 は stdlib 2.4.21 を同梱するため、これより新しくはならない。
        apiVersion = KotlinVersion.KOTLIN_2_0
        languageVersion = KotlinVersion.KOTLIN_2_0
    }
}

repositories {
    mavenLocal()
    maven("https://thedarkcolour.github.io/KotlinForForge/") {
        name = "Kotlin for Forge"
        content { includeGroup("thedarkcolour") }
    }
}

dependencies {
    // Kotlin stdlib / 言語ローダーは実行時に KFF が提供する。
    // MDG は依存を JAR に同梱しないため、配布 JAR は本MODのクラスのみになる。
    implementation("thedarkcolour:kotlinforforge:$kffVersion")
}

legacyForge {
    // LegacyForgeExtension は setVersion のみで getter が無く、Kotlin DSL では
    // `version = ...` が Project.version に解決されてしまうため enable を使う。
    enable {
        forgeVersion = forgeArtifactVersion
    }

    parchment {
        mappingsVersion = parchmentMappingsVersion
        minecraftVersion = parchmentMinecraftVersion
    }

    runs {
        configureEach {
            logLevel = org.slf4j.event.Level.DEBUG
        }
        // クライアント側の追加を必要としない設計のため、動作確認はサーバーで行う。
        create("server") {
            server()
            programArgument("--nogui")
        }
        create("client") {
            client()
        }
    }

    mods {
        create(modId) {
            sourceSet(sourceSets.main.get())
        }
    }
}

val generateModMetadata by tasks.registering(ProcessResources::class) {
    val replaceProperties = mapOf(
        "minecraft_version" to minecraftVersion,
        "minecraft_version_range" to minecraftVersionRange,
        "forge_version" to forgeVersion,
        "forge_version_range" to forgeVersionRange,
        "loader_version_range" to loaderVersionRange,
        "kff_version_range" to kffVersionRange,
        "mod_id" to modId,
        "mod_name" to modName,
        "mod_license" to modLicense,
        "mod_version" to modVersion,
        "mod_authors" to modAuthors,
    )
    inputs.properties(replaceProperties)
    filteringCharset = "UTF-8"
    expand(replaceProperties)
    from("src/main/templates")
    into(layout.buildDirectory.dir("generated/sources/modMetadata"))
}

sourceSets.main.get().resources.srcDir(generateModMetadata)
legacyForge.ideSyncTask(generateModMetadata)

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.jar {
    manifest {
        attributes("Implementation-Version" to modVersion)
    }
}
