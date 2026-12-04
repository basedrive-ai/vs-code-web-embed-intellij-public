import org.apache.tools.ant.filters.ReplaceTokens

plugins {
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "ai.basedrive"
version = "1.0.0-beta.1"

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

// The IDE to build against: the one installed at `ideaPath` (gradle.properties) when there is one, which needs no
// download; otherwise (CI, other machines) IntelliJ IDEA `ideaVersion` from JetBrains' repository.
val localIde = providers.gradleProperty("ideaPath").orNull?.takeIf { it.isNotBlank() && file(it).exists() }
val ideVersion = providers.gradleProperty("ideaVersion").getOrElse("2026.3")

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    intellijPlatform {
        if (localIde != null) local(localIde) else intellijIdea(ideVersion)
        // JCEF = Chromium Embedded Framework, bundled with IntelliJ.
        bundledPlugin("com.intellij.modules.jcef")
        // IntelliJ's MCP server: the plugin adds its tools to it (mcp/VsCodeEmbedMcpToolset.kt).
        bundledPlugin("com.intellij.mcpServer")
    }
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263"
            untilBuild = provider { null }
        }
        // The Marketplace's "What's New": this version's section of CHANGELOG.md.
        changeNotes = provider { changeNotesHtml(file("CHANGELOG.md").readText(), project.version.toString()) }
    }
    // Marketplace signing and upload: the secrets come from the environment (docs/PUBLISHING.md), never from files here.
    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }
    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
        // ./gradlew publishPlugin -Pchannel=beta for a pre-release channel; the default channel otherwise.
        channels = providers.gradleProperty("channel").map { listOf(it) }.orElse(listOf("default"))
    }
    buildSearchableOptions = false
    instrumentCode = false
    // ./gradlew verifyPlugin: JetBrains' Plugin Verifier (as on the Marketplace) against the IDE built against.
    pluginVerification {
        ides { if (localIde != null) local(file(localIde)) else recommended() }
    }
}

// Asked to sign without the key or the certificate: Gradle would skip the task and report success. Say so instead.
// (Checking a signature takes the certificate only.)
run {
    val asked = gradle.startParameter.taskNames
    val needed = when {
        asked.any { it.endsWith("signPlugin") } -> listOf("CERTIFICATE_CHAIN", "PRIVATE_KEY")
        asked.any { it.endsWith("verifyPluginSignature") } -> listOf("CERTIFICATE_CHAIN")
        else -> emptyList()
    }
    val missing = needed.filter { providers.environmentVariable(it).orNull.isNullOrBlank() }
    if (missing.isNotEmpty()) {
        throw GradleException("Nothing was signed or checked: ${missing.joinToString(" and ")} empty or not set (docs/PUBLISHING.md, Signing and uploading).")
    }
}

kotlin {
    // IntelliJ 2026.3 runs on (and is compiled for) Java 25.
    jvmToolchain(25)
    compilerOptions {
        // Use the platform interfaces' default methods as they are, instead of generating overrides that call them
        // (the Plugin Verifier reports those as uses of deprecated and experimental API).
        jvmDefault = org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY
    }
}

// VS Code Embed Bridge, the VS Code extension in vscode-bridge/, packaged as a .vsix and shipped inside the plugin.
val vsix = tasks.register<Zip>("vsix") {
    val tokens = mapOf("tokens" to mapOf("VERSION" to project.version.toString()))
    inputs.property("version", project.version.toString())
    archiveFileName = "vscode-embed-bridge.vsix"
    destinationDirectory = layout.buildDirectory.dir("generated/vsix")
    from("bridge") {
        exclude("test/**")
        into("extension")
        filesMatching("package.json") { filter(tokens, ReplaceTokens::class.java) }
    }
    from("bridge-vsix") {
        filesMatching("*.vsixmanifest") { filter(tokens, ReplaceTokens::class.java) }
    }
}
tasks.processResources {
    from(vsix)
    from("SETUP.md") { into("guide") } // the guide, shown in the IDE (Guide.kt)
    // The plugin reads its own version from here (server/VsCodeBridge.kt), not through IntelliJ's internal API.
    val tokens = mapOf("tokens" to mapOf("VERSION" to project.version.toString()))
    inputs.property("version", project.version.toString())
    filesMatching("dev/vscodeembed/build.properties") { filter(tokens, ReplaceTokens::class.java) }
}

tasks.test {
    useJUnitPlatform { excludeTags("integration") }
}

// ./gradlew integrationTest: the server code against the real `code serve-web` (needs Visual Studio Code; starts a
// VS Code web for a few seconds). With its own home folder under build/, so your own VS Code Embed is left alone.
tasks.register<Test>("integrationTest") {
    description = "Runs the tests that start the real VS Code web."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = tasks.test.get().classpath // with the IDE's own libraries, which the IntelliJ plugin adds there
    useJUnitPlatform { includeTags("integration") }
    val home = layout.buildDirectory.dir("integration-home").get().asFile
    doFirst { home.mkdirs() }
    systemProperty("user.home", home.path)
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true; events("passed", "failed", "skipped") }
}

// The bridge's own tests (bridge/test), run with Node.js: -PnodePath=..., else `node` from PATH, else the one inside
// Visual Studio Code (its Electron, run as Node). `check` runs them along with the Kotlin tests.
val bridgeTest = tasks.register<Exec>("bridgeTest") {
    val path = (System.getenv("PATH") ?: "").split(File.pathSeparator).filter { it.isNotBlank() }
    fun onPath(vararg names: String) = path.flatMap { dir -> names.map { File(dir, it) } }.firstOrNull { it.isFile }
    // Visual Studio Code's own executable, found from its `code` command:
    // macOS <app>/Contents/Resources/app/bin/code → <app>/Contents/MacOS/*; Linux <dir>/bin/code → <dir>/code;
    // Windows <dir>\bin\code.cmd → <dir>\Code.exe
    fun vsCode(): File? {
        val code = onPath("code", "code.cmd")?.canonicalFile ?: return null
        val contents = generateSequence(code) { it.parentFile }.firstOrNull { it.name == "Contents" }
        val inApp = contents?.resolve("MacOS")?.listFiles()?.firstOrNull { it.isFile && it.canExecute() }
        val home = code.parentFile?.parentFile
        return inApp ?: listOf("code", "Code.exe").mapNotNull { home?.resolve(it) }.firstOrNull { it.isFile }
    }
    val node = providers.gradleProperty("nodePath").orNull ?: onPath("node", "node.exe")?.path ?: vsCode()?.path
        ?: throw GradleException("bridgeTest needs Node.js: put node on PATH, or pass -PnodePath=/path/to/node")
    inputs.dir("bridge")
    outputs.upToDateWhen { true }
    workingDir = file("bridge")
    environment("ELECTRON_RUN_AS_NODE", "1") // only matters when `node` is VS Code's Electron
    commandLine(node, "test/run.js")
}
tasks.check { dependsOn(bridgeTest) }

/**
 * The `## <version>` section of a changelog as HTML for the plugin's change notes: bullets (with indented continuation
 * lines), **bold**, *italics* and `code`. Fails the build when the section is missing, so a release can't ship without
 * notes.
 */
fun changeNotesHtml(changelog: String, version: String): String {
    // git on Windows may check the file out with CRLF line ends
    val section = changelog.replace("\r\n", "\n").substringAfter("\n## $version\n", "").substringBefore("\n## ").trim()
    require(section.isNotEmpty()) { "CHANGELOG.md has no \"## $version\" section" }
    // Odd-numbered pieces between backticks are code: kept as they are (a `*` in them isn't emphasis).
    fun inline(text: String) = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .split('`')
        .mapIndexed { i, piece ->
            if (i % 2 == 1) "<code>$piece</code>"
            else piece.replace(Regex("""\*\*(.+?)\*\*"""), "<b>$1</b>").replace(Regex("""\*(.+?)\*"""), "<i>$1</i>")
        }
        .joinToString("")
    val items = section.split(Regex("""\n(?=- )""")).map { it.removePrefix("- ").lines().joinToString(" ") { line -> line.trim() } }
    return items.joinToString("", "<ul>", "</ul>") { "<li>${inline(it)}</li>" }
}
