import javax.inject.Inject
import org.gradle.process.ExecOperations

// ONNX Runtime, which reads the text in photos of lists (see the app's data/ocr). Built from the
// third_party/onnxruntime submodule rather than taken from Maven, because Microsoft's own builds
// send usage data to Microsoft from 1.29.0 on. To update it, check out a newer tag in the submodule.

plugins {
    alias(libs.plugins.android.library)
}

val upstream = rootProject.file("third_party/onnxruntime")

android {
    namespace = "ai.onnxruntime"
    compileSdk = 36
    ndkVersion = "29.0.14206865"

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.named("main") {
        manifest.srcFile(upstream.resolve("java/src/main/AndroidManifest.xml"))
        // Not java/src/main/android-telemetry, which upstream adds when telemetry is on.
        java.setSrcDirs(listOf(upstream.resolve("java/src/main/java"), upstream.resolve("java/src/main/android")))
    }
    lint {
        // Someone else's code: not ours to tidy.
        checkReleaseBuilds = false
        abortOnError = false
    }
}

/** Runs build-native.sh. Slow the first time (minutes per phone type), then only when its inputs change. */
abstract class BuildOnnxRuntime @Inject constructor(private val execs: ExecOperations) : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val script: RegularFileProperty

    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val operators: RegularFileProperty

    /** Stands for the whole submodule, which is too big to hash on every build. */
    @get:Input
    abstract val upstreamVersion: Property<String>

    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Input
    abstract val abis: ListProperty<String>

    @get:Internal
    abstract val sdkDir: DirectoryProperty

    @get:Internal
    abstract val ndkDir: DirectoryProperty

    @get:Internal
    abstract val workDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val sdk = sdkDir.get().asFile
        // ONNX Runtime needs CMake 3.28 or later. The SDK's comes with the Ninja it uses.
        val cmake = sdk.resolve("cmake").listFiles().orEmpty()
            .mapNotNull { dir ->
                val parts = dir.name.split('.').mapNotNull(String::toIntOrNull)
                if (parts.size >= 2) (parts[0] * 1000 + parts[1]) to dir.resolve("bin") else null
            }
            .filter { (version, _) -> version >= 3028 }
            .maxByOrNull { (version, _) -> version }?.second
            ?: throw GradleException("ONNX Runtime needs CMake 3.28 or later: sdkmanager \"cmake;4.1.2\"")
        val out = outputDir.get().asFile
        out.deleteRecursively()
        execs.exec {
            commandLine(
                listOf(script.get().asFile, sdk, ndkDir.get().asFile, cmake, workDir.get().asFile, out).map { it.toString() } +
                    abis.get(),
            )
        }
    }
}

val buildOnnxRuntime = tasks.register<BuildOnnxRuntime>("buildOnnxRuntime") {
    script = layout.projectDirectory.file("build-native.sh")
    operators = layout.projectDirectory.file("required_operators.config")
    upstreamVersion = providers.fileContents(
        rootProject.layout.projectDirectory.file("third_party/onnxruntime/VERSION_NUMBER"),
    ).asText.map(String::trim).orElse("missing")
    ndkVersion = android.ndkVersion
    // One phone type is much quicker while working on the app: -PonnxAbis=x86_64
    abis = providers.gradleProperty("onnxAbis").map { it.split(',') }
        .orElse(listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
    sdkDir = androidComponents.sdkComponents.sdkDirectory
    ndkDir = androidComponents.sdkComponents.ndkDirectory
    workDir = layout.buildDirectory.dir("native-work")
}

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildOnnxRuntime, BuildOnnxRuntime::outputDir)
}
