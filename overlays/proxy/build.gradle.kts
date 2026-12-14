import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.github.jengelman.gradle.plugins.shadow.transformers.Log4j2PluginsCacheFileTransformer
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant

plugins {
    application
    id("velocity-ctd-publish")
    id("velocity-init-manifest")
    alias(libs.plugins.shadow)
}

application {
    mainClass.set("com.velocitypowered.proxy.Velocity")
    applicationDefaultJvmArgs += listOf("-Dvelocity.packet-decode-logging=true")
}

val relocations = mapOf(
    "org.bstats" to "com.velocitypowered.proxy.bstats",
)

val relocatedLibraries: Configuration by configurations.creating {
    isCanBeResolved = true
    isCanBeConsumed = false
}
// Keep the relocated libraries on the compile/runtime classpath so the proxy compiles against them
// and the fat shadowJar continues to bundle them.
configurations.named("implementation") { extendsFrom(relocatedLibraries) }

// Permission integration modules embedded as jar-in-jar resources. Each is shipped at
// `<permissionIntegrationsResourceDir>/<module-dir-name>.jar` and listed in `integrations.index`,
// which `PermissionResolverAdapterFactory` reads at runtime to discover and load them. Adding an
// integration only requires appending its project path here.
val permissionIntegrations = listOf(
    ":velocity-permission-integration-luckperms",
)
val permissionIntegrationsResourceDir = "META-INF/velocityctd/permission-integration"

// Generates the integrations index listing each embedded integration jar resource (one per line).
val generatePermissionIntegrationsIndex by tasks.registering {
    val resourceDir = permissionIntegrationsResourceDir
    val entries = permissionIntegrations.map { project(it).projectDir.name }
    inputs.property("entries", entries)

    val outputDir = layout.buildDirectory.dir("generated/permission-integrations")
    outputs.dir(outputDir)

    doLast {
        val indexFile = outputDir.get().asFile.resolve("$resourceDir/integrations.index")
        indexFile.parentFile.mkdirs()
        indexFile.writeText(entries.joinToString("\n", postfix = "\n") { "$resourceDir/$it.jar" })
    }
}

// Generates conduit-build.properties at build time from conduit.version so the internal version,
// update checker, and manifest always match the released jar. Previously this file was written only
// by the setup script, so bumping conduit.version did not propagate until setup re-ran (which is how
// a 1.6.0 jar could still report 1.5.2 to the update checker).
val conduitVersion = providers.gradleProperty("conduit.version").getOrElse(project.version.toString())
val conduitUpstreamBranch = providers.gradleProperty("conduit.upstream.branch").getOrElse("unknown")
val conduitGitHash = providers.exec {
    commandLine("git", "rev-parse", "--short", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.map { it.trim().ifEmpty { "unknown" } }.orElse("unknown")

val generateConduitBuildProperties by tasks.registering {
    inputs.property("version", conduitVersion)
    inputs.property("branch", conduitUpstreamBranch)
    inputs.property("gitHash", conduitGitHash)

    val outputDir = layout.buildDirectory.dir("generated/conduit-build")
    outputs.dir(outputDir)

    val version = conduitVersion
    val branch = conduitUpstreamBranch
    val gitHash = conduitGitHash

    doLast {
        val propsFile = outputDir.get().asFile
            .resolve("com/velocitypowered/proxy/conduit/conduit-build.properties")
        propsFile.parentFile.mkdirs()
        propsFile.writeText(
            "conduit.version=$version\n"
                + "conduit.build.time=${Instant.now()}\n"
                + "conduit.git.hash=${gitHash.get()}\n"
                + "conduit.upstream.branch=$branch\n"
        )
    }
}

// ── Conduit: bundled spark Velocity profiler ─────────────────────────────────
// Conduit ships the official lucko/spark Velocity plugin inside the proxy jar and installs it on
// first run (see BundledSparkInstaller). We download it at build time and verify its checksum so
// the binary never lives in source control.
val bundledSparkUrl = providers.gradleProperty("conduit.spark.velocity.url")
val bundledSparkSha256 = providers.gradleProperty("conduit.spark.velocity.sha256")
val bundledSparkJar = layout.buildDirectory.file("conduit/bundled/spark-velocity.jar")

val downloadBundledSpark by tasks.registering {
    inputs.property("url", bundledSparkUrl)
    inputs.property("sha256", bundledSparkSha256)
    outputs.file(bundledSparkJar)

    doLast {
        val target = bundledSparkJar.get().asFile
        target.parentFile.mkdirs()
        val tmp = target.resolveSibling("${target.name}.tmp")

        URI(bundledSparkUrl.get()).toURL().openStream().use { input ->
            tmp.outputStream().use { output ->
                input.copyTo(output)
            }
        }

        val actualSha256 = MessageDigest.getInstance("SHA-256")
            .digest(tmp.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(actualSha256 == bundledSparkSha256.get()) {
            "Downloaded spark Velocity jar checksum mismatch: " +
                "expected ${bundledSparkSha256.get()}, got $actualSha256"
        }

        Files.move(
            tmp.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING
        )
    }
}

// ── Conduit: bundled LuckPerms Velocity permission plugin ────────────────────
// Conduit ships the official LuckPerms Velocity plugin inside the proxy jar and installs it on
// first run (see BundledLuckPermsInstaller). LuckPerms remains a normal Velocity plugin at runtime;
// the bundled permission-integration LuckPerms resolver lights up automatically once it is present.
// We download it at build time and verify its checksum so the binary never lives in source control.
val bundledLuckPermsUrl = providers.gradleProperty("conduit.luckperms.velocity.url")
val bundledLuckPermsSha256 = providers.gradleProperty("conduit.luckperms.velocity.sha256")
val bundledLuckPermsJar = layout.buildDirectory.file("conduit/bundled/luckperms-velocity.jar")

val downloadBundledLuckPerms by tasks.registering {
    inputs.property("url", bundledLuckPermsUrl)
    inputs.property("sha256", bundledLuckPermsSha256)
    outputs.file(bundledLuckPermsJar)

    doLast {
        val target = bundledLuckPermsJar.get().asFile
        target.parentFile.mkdirs()
        val tmp = target.resolveSibling("${target.name}.tmp")

        URI(bundledLuckPermsUrl.get()).toURL().openStream().use { input ->
            tmp.outputStream().use { output ->
                input.copyTo(output)
            }
        }

        val actualSha256 = MessageDigest.getInstance("SHA-256")
            .digest(tmp.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(actualSha256 == bundledLuckPermsSha256.get()) {
            "Downloaded LuckPerms Velocity jar checksum mismatch: " +
                "expected ${bundledLuckPermsSha256.get()}, got $actualSha256"
        }

        Files.move(
            tmp.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING
        )
    }
}

tasks {
    jar {
        manifest {
            attributes["Implementation-Title"] = "Conduit"
            attributes["Implementation-Vendor"] = "Conduit Contributors"
            // Conduit: report the real Conduit version in the manifest so it matches the internal
            // version and the update checker, rather than the upstream -SNAPSHOT coordinate.
            attributes["Implementation-Version"] = conduitVersion
            attributes["Conduit-Version"] = conduitVersion
            attributes["Multi-Release"] = "true"
            attributes["Enable-Native-Access"] = "ALL-UNNAMED"
            attributes["Enable-Final-Field-Mutation"] = "ALL-UNNAMED"
        }
    }

    processResources {
        // Embed each permission integration module as a jar-in-jar at
        // `<permissionIntegrationsResourceDir>/<module-dir-name>.jar`, alongside the generated index.
        permissionIntegrations.forEach { path ->
            val integrationProject = project(path)
            val integrationJar = integrationProject.tasks.named<Jar>("jar")
            from(integrationJar.flatMap { it.archiveFile }) {
                into(permissionIntegrationsResourceDir)
                rename { "${integrationProject.projectDir.name}.jar" }
            }
        }
        from(generatePermissionIntegrationsIndex)

        // Conduit: generate the version metadata (conduit-build.properties) at build time so the
        // reported version always matches conduit.version.
        from(generateConduitBuildProperties)
        // A stale copy may exist in the generated source tree (older setup scripts wrote it there);
        // the build-time copy is authoritative, so drop duplicates in its favour.
        duplicatesStrategy = DuplicatesStrategy.INCLUDE

        // Conduit: embed the verified spark Velocity jar so it can be installed on first run.
        dependsOn(downloadBundledSpark)
        from(bundledSparkJar) {
            into("com/velocitypowered/proxy/conduit/bundled")
            rename { "spark-velocity.jar" }
        }

        // Conduit: embed the verified LuckPerms Velocity jar so it can be installed on first run.
        dependsOn(downloadBundledLuckPerms)
        from(bundledLuckPermsJar) {
            into("com/velocitypowered/proxy/conduit/bundled")
            rename { "luckperms-velocity.jar" }
        }
    }

    shadowJar {
        // Conduit: name the release artifact conduit-<version>.jar instead of the upstream
        // velocity-proxy-<...>-all.jar coordinate.
        archiveFileName.set(
            "conduit-${providers.gradleProperty("conduit.version").getOrElse(project.version.toString())}.jar")

        filesMatching("META-INF/org/apache/logging/log4j/core/config/plugins/**") {
            duplicatesStrategy = DuplicatesStrategy.INCLUDE
        }

        transform(Log4j2PluginsCacheFileTransformer::class.java)

        // Exclude Checker Framework annotations
        exclude("org/checkerframework/checker/**")

        relocations.forEach { (from, to) -> relocate(from, to) }

        // Include Configurate 3
        val configurateBuildTask = project(":deprecated-configurate3").tasks.named("shadowJar")
        dependsOn(configurateBuildTask)
        from(zipTree(configurateBuildTask.map { it.outputs.files.singleFile }))
    }

    // A minimal shaded jar containing the proxy classes plus relocated copies of `relocatedLibraries`
    // (and nothing else). The bootstrap embeds this as the proxy jar, while resolving every other
    // dependency from Maven.
    register<ShadowJar>("proxyRelocatedJar") {
        archiveClassifier.set("relocated")
        from(sourceSets["main"].output)
        configurations = listOf(relocatedLibraries)
        relocations.forEach { (from, to) -> relocate(from, to) }
    }

    runShadow {
        workingDir = file("run").also(File::mkdirs)
        standardInput = System.`in`
        jvmArgs("-Dvelocity.packet-decode-logging=true")
    }
    named<JavaExec>("run") {
        workingDir = file("run").also(File::mkdirs)
        standardInput = System.`in` // Doesn't work?
    }
}

dependencies {
    implementation(project(":velocity-api"))
    implementation(project(":velocity-native"))
    implementation(project(":velocity-permission-integration-spi"))

    implementation(libs.bundles.log4j)
    implementation(libs.kyori.ansi)
    implementation(libs.netty.codec)
    implementation(libs.netty.codec.haproxy)
    implementation(libs.netty.codec.http)
    implementation(libs.netty.handler)
    implementation(libs.netty.transport.native.epoll)
    implementation(variantOf(libs.netty.transport.native.epoll) { classifier("linux-x86_64") })
    implementation(variantOf(libs.netty.transport.native.epoll) { classifier("linux-aarch_64") })
    implementation(libs.netty.transport.native.iouring)
    implementation(variantOf(libs.netty.transport.native.iouring) { classifier("linux-x86_64") })
    implementation(variantOf(libs.netty.transport.native.iouring) { classifier("linux-aarch_64") })
    implementation(libs.netty.transport.native.kqueue)
    implementation(variantOf(libs.netty.transport.native.kqueue) { classifier("osx-x86_64") })
    implementation(variantOf(libs.netty.transport.native.kqueue) { classifier("osx-aarch_64") })

    implementation(libs.lettuce.core)
    implementation(libs.httpclient5)
    implementation(libs.jopt)
    implementation(platform(libs.pearl.bom))
    implementation(libs.pearl.console.log4j)
    implementation(libs.jline.terminal)
    implementation(libs.jline.reader)
    runtimeOnly(libs.jline.terminal.jni)
    runtimeOnly(libs.jline.terminal.ffm)
    runtimeOnly(libs.disruptor)
    implementation(libs.fastutil)
    implementation(platform(libs.adventure.bom))
    implementation(libs.adventure.text.serializer.json.legacy.impl)
    implementation(libs.completablefutures)
    implementation(libs.component)
    implementation(libs.nightconfig)
    relocatedLibraries(libs.bstats)
    implementation(libs.lmbda)
    implementation(libs.asm)
    implementation(libs.bundles.flare)
    implementation(libs.uuid.creator)
    compileOnly(libs.spotbugs.annotations)
    compileOnly(libs.auto.service.annotations)
    testImplementation(libs.mockito)

    annotationProcessor(libs.auto.service)
}
