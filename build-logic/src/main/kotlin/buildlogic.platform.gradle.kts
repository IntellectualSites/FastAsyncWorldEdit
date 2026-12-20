import buildlogic.getLibrary
import buildlogic.stringyLibs
import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

plugins {
    id("com.gradleup.shadow")
    id("buildlogic.core-and-platform")
}

val platform = extensions.create<buildlogic.PlatformExtension>("platform")
platform.includeClasspath.convention(false)
platform.extraAttributes.convention(mapOf())

shadow {
    addShadowVariantIntoJavaComponent = false
}

tasks.named<ShadowJar>("shadowJar") {
    archiveClassifier.set("dist")
    relocate("com.sk89q.jchronic", "com.sk89q.worldedit.jchronic")
    val jchronic = stringyLibs.getLibrary("jchronic").get()
    val platformName = project.name.replace("worldedit-", "")
    dependencies {
        include(project(":worldedit-libs:core"))
        include(project(":worldedit-libs:$platformName"))
        include(project(":worldedit-core"))
        include(dependency(jchronic))
        exclude(dependency("com.google.code.findbugs:jsr305"))
    }
    exclude("GradleStart**")
    exclude(".cache")
    exclude("LICENSE*")
    exclude("META-INF/maven/**")
    minimize {
        // jchronic + lz4-java uses reflection to load things, so we need to exclude it from minimizing
        exclude(dependency(jchronic))
        exclude(dependency(stringyLibs.getLibrary("lz4Java").get()))
    }
}

tasks.named<Jar>("jar") {
    val kind = platform.kind.get()
    val includeClasspath = platform.includeClasspath.get()
    val extraAttributes = platform.extraAttributes.get()

    val version = project(":worldedit-core").version
    inputs.property("version", version)
    val attributes = mutableMapOf(
            "Implementation-Version" to version,
            "WorldEdit-Version" to version,
            "WorldEdit-Kind" to kind.name,
            "Main-Class" to kind.mainClass
    )
    if (includeClasspath) {
        attributes["Class-Path"] = listOf("truezip", "truevfs", "js")
                .map { "$it.jar" }
                .flatMap {
                    listOf(
                            it,
                            "WorldEdit/$it",
                            "FastAsyncWorldEdit/$it",
                            "../$it",
                            "../WorldEdit/$it",
                            "../FastAsyncWorldEdit/$it"
                    )
                }
                .joinToString(separator = " ")
    }
    attributes.putAll(extraAttributes)
    manifest.attributes(attributes)
}
