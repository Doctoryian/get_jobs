// Application build, dependency management, and packaging.
import java.time.LocalDate
import org.springframework.boot.gradle.tasks.run.BootRun
import org.springframework.boot.gradle.tasks.bundling.BootJar
import org.gradle.language.jvm.tasks.ProcessResources

plugins {
    java
    id("org.springframework.boot") version "3.5.16"
    // 使用 BOM(platform) 管理版本，不需要 dependency-management 插件
    // id("io.spring.dependency-management") version "1.1.6"
}

group = "com.getjobs"
version = "2.7.2"

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
}

repositories {
    // 优先国内镜像提速，官方 Maven Central 兜底
    maven { url = uri("https://maven.aliyun.com/repository/public") }
    mavenCentral()
}

dependencies {
    // 用 Spring Boot 官方 BOM 管理版本（推荐）
    implementation(platform("org.springframework.boot:spring-boot-dependencies:3.5.16"))

    // 受 BOM 管理的依赖（不写版本）
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
    implementation("org.apache.httpcomponents.client5:httpclient5-fluent")

    // 不在 BOM 中的依赖（写版本）
    // 1.62.0 是为了和 patchright-core 1.62.1 对齐（见 installPatchrightDriver 任务）。
    // 不要降到 1.51：patchright-core 1.51.3 的 locator.count() 是坏的（_progress is not defined）
    implementation("com.microsoft.playwright:playwright:1.62.0")
    implementation("com.baomidou:mybatis-plus-spring-boot3-starter:3.5.9")
    implementation("org.xerial:sqlite-jdbc:3.45.1.0")
    implementation("org.apache.pdfbox:pdfbox:3.0.4")
    implementation("org.json:json:20231013")
    implementation("io.github.cdimascio:dotenv-java:2.2.0")
    implementation("jakarta.annotation:jakarta.annotation-api:2.1.1")
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    // Lombok：两行不是重复声明，两个配置各管一段，缺一不可
    //   compileOnly         -> 只在编译期可见，不进运行时 classpath、不打进 jar
    //   annotationProcessor -> 注解处理器，@Data/@Slf4j 这些代码是它生成的
    // 少了 compileOnly，src/main 里的 import lombok.* 会全部编译失败；
    // 少了 annotationProcessor，编译能过但生成的方法不存在，留到运行时才炸。
    // 版本号提成变量，避免两行各写一遍、日后升级漏改。
    val lombok = "org.projectlombok:lombok:1.18.42"
    compileOnly(lombok)
    annotationProcessor(lombok)

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }

// Exercises this HTTP boundary without starting the normal runner or using its database.
val localAccessTest = sourceSets.create("localAccessTest") {
    java.setSrcDirs(listOf("src/test/fixtures"))
    compileClasspath += sourceSets.main.get().runtimeClasspath
    runtimeClasspath += compileClasspath
}
tasks.register<JavaExec>("testLocalAccess") {
    group = "verification"
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = localAccessTest.runtimeClasspath
    mainClass.set("com.getjobs.application.config.LocalAccessIntegration")
    // 只在本测试进程解析合成域名；让非白名单校验不依赖机器的 DNS 响应时间。
    systemProperty("jdk.net.hosts.file", temporaryDir.resolve("fixture.hosts").absolutePath)
    doFirst {
        temporaryDir.resolve("fixture.hosts").writeText("127.0.0.1 localhost\n192.0.2.1 evil.invalid\n")
    }
}

tasks.register<JavaExec>("testResumeImport") {
    group = "verification"
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = localAccessTest.runtimeClasspath
    mainClass.set("com.getjobs.application.config.ResumeImportIntegration")
}

tasks.register<JavaExec>("testLocalPreview") {
    group = "verification"
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = localAccessTest.runtimeClasspath
    mainClass.set("com.getjobspreview.LocalPreviewIntegration")
}

tasks.register<JavaExec>("testResumeAdvice") {
    group = "verification"
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = localAccessTest.runtimeClasspath
    mainClass.set("com.getjobspreview.ResumeAdviceIntegration")
}

tasks.register<JavaExec>("testArchitectureGuard") {
    group = "verification"
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = localAccessTest.runtimeClasspath
    mainClass.set("com.getjobs.application.config.ArchitectureAndPolicyIntegration")
}

tasks.register<JavaExec>("testDesktopReleaseCheck") {
    group = "verification"
    description = "Test Windows trial update checks without GitHub traffic or local user data."
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = localAccessTest.runtimeClasspath
    mainClass.set("com.getjobspreview.DesktopReleaseCheckIntegration")
    jvmArgs("-Djava.awt.headless=true")
}

tasks.register<JavaExec>("testDesktopSettings") {
    group = "verification"
    description = "Verify desktop settings, background checks, and the protected localhost API."
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = localAccessTest.runtimeClasspath
    mainClass.set("com.getjobspreview.DesktopSettingsIntegration")
}

// Use the existing Next static export without the normal browser driver or resource-copy task.
tasks.register<JavaExec>("runLocalPreview") {
    group = "application"
    description = "Start the localhost-only simulation using an existing front/out export."
    dependsOn(tasks.named("compileJava"))
    val main = sourceSets.main.get()
    classpath = files(main.output.classesDirs, main.resources.srcDirs, configurations.runtimeClasspath)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    mainClass.set("com.getjobs.GetJobsApplication")
    args("--local-preview")
    doFirst {
        check(layout.projectDirectory.file("front/out/run-preview.html").asFile.isFile) {
            "Build the static workspace first: run npm run build in front with local dependencies."
        }
    }
}

// 显示已过时 API 的详细告警，便于定位并修复
tasks.withType<JavaCompile> {
    options.compilerArgs.addAll(listOf("-Xlint:deprecation"))
}

// 让 bootJar 里带上 build-info（可在 Actuator /info 里看到）
springBoot {
    buildInfo()
}

// ---------------------------------------------------------------------------
// Patchright driver
//
// playwright-java 本身只是个壳，真正干活的是它拉起的 Node driver 进程。
// Patchright 是打过反检测补丁的 Playwright（去掉 Runtime.enable / Console.enable 泄漏、
// 加 --disable-blink-features=AutomationControlled 等），官方只出 Python/Node/.NET，
// 没有 Java 版；但 Java 客户端支持 -Dplaywright.cli.dir 指向一个预装的 driver 目录，
// 所以可以让 Java 客户端去驱动 patchright 的 Node driver。
//
// 目录结构要求（见 com.microsoft.playwright.impl.driver.Driver）：
//     <driverDir>/package/cli.js   <- patchright-core 包内容
// node 可执行文件用本机的，通过 PLAYWRIGHT_NODEJS_PATH 传进去。
// ---------------------------------------------------------------------------
val patchrightVersion = "1.62.1"
val patchrightDriverDir = layout.buildDirectory.dir("patchright-driver")

val installPatchrightDriver = tasks.register("installPatchrightDriver") {
    group = "playwright"
    description = "下载 patchright-core 并装配成 playwright-java 能识别的 driver 目录"

    val outDir = patchrightDriverDir
    outputs.dir(outDir)

    doLast {
        val driverDir = outDir.get().asFile
        val packageDir = File(driverDir, "package")
        val marker = File(driverDir, ".version")

        if (marker.isFile && marker.readText().trim() == patchrightVersion && File(packageDir, "cli.js").isFile) {
            logger.lifecycle("patchright-core $patchrightVersion 已就绪: $packageDir")
            return@doLast
        }

        driverDir.deleteRecursively()
        driverDir.mkdirs()

        logger.lifecycle("正在下载 patchright-core@$patchrightVersion ...")
        val npm = if (System.getProperty("os.name").lowercase().contains("windows")) "npm.cmd" else "npm"
        providers.exec {
            commandLine(npm, "install", "patchright-core@$patchrightVersion",
                    "--prefix", driverDir.absolutePath, "--no-audit", "--no-fund", "--loglevel=error")
        }.result.get().assertNormalExitValue()

        val installed = File(driverDir, "node_modules/patchright-core")
        if (!File(installed, "cli.js").isFile) {
            throw GradleException("patchright-core 安装后没找到 cli.js: $installed")
        }
        // Driver 期望的是 <driverDir>/package/cli.js，把包整个搬过去
        copy {
            from(installed)
            into(packageDir)
        }
        marker.writeText(patchrightVersion)
        logger.lifecycle("patchright driver 已装配: $packageDir")
    }
}

val isWindowsOs = System.getProperty("os.name").lowercase().contains("windows")

/** 在 PATH 里找可执行文件，Windows 上要连 .cmd / .exe 一起找 */
fun findOnPath(name: String): File? {
    val candidates = if (isWindowsOs) listOf("$name.cmd", "$name.exe", "$name.bat", name) else listOf(name)
    val dirs = System.getenv("PATH")?.split(File.pathSeparator).orEmpty()
    for (dir in dirs) {
        if (dir.isBlank()) continue
        for (candidate in candidates) {
            val file = File(dir.trim(), candidate)
            if (file.isFile) return file
        }
    }
    return null
}

/** 本机 node 可执行文件路径，交给 Driver 用（PLAYWRIGHT_NODEJS_PATH） */
fun resolveNodePath(): String? = findOnPath("node")?.absolutePath

// ---------------------------------------------------------------------------
// 前端（管理页面）构建
//
// 管理页面是 front/ 这个 Next.js 工程静态导出的产物，落在 src/main/resources/dist。
// 那个目录在 .gitignore 里，clone 下来没有；不构建的话启动日志会打
// "未找到可用的管理页面，跳过自动打开浏览器"，浏览器也不会弹出来。
//
// 注意不能用 `pnpm run build:prod`：pnpm 跑脚本前会做依赖检查，而本项目的
// sharp / unrs-resolver 构建脚本被 pnpm 默认忽略，检查会以退出码 1 结束，
// 把真正的构建挡在外面。所以这里直接用 node 调 next 和复制脚本。
// ---------------------------------------------------------------------------
val frontendDir = layout.projectDirectory.dir("front").asFile
val frontendDistDir = layout.projectDirectory.dir("src/main/resources/dist").asFile

val buildFrontend = tasks.register("buildFrontend") {
    group = "frontend"
    description = "构建 Next.js 管理页面并复制到 src/main/resources/dist（已存在则跳过，-PrebuildFrontend 强制重建）"

    val forceRebuild = providers.gradleProperty("rebuildFrontend").isPresent

    onlyIf {
        when {
            !frontendDir.isDirectory -> {
                logger.lifecycle("没有 front 目录，跳过前端构建")
                false
            }
            !forceRebuild && File(frontendDistDir, "index.html").isFile -> {
                logger.lifecycle("管理页面已存在，跳过前端构建（需要重建请加 -PrebuildFrontend）")
                false
            }
            else -> true
        }
    }

    doLast {
        val node = findOnPath("node")
        if (node == null) {
            logger.warn("PATH 里没找到 node，跳过前端构建；管理页面将不可用。" +
                    "装好 Node.js 后执行: gradlew buildFrontend -PrebuildFrontend")
            return@doLast
        }

        // 依赖没装（或只剩个空目录）时先补上
        if (!File(frontendDir, "node_modules/next").isDirectory) {
            val corepack = findOnPath("corepack")
            if (corepack == null) {
                logger.warn("前端依赖未安装，且 PATH 里没有 corepack，跳过前端构建。" +
                        "可手动执行: cd front && pnpm install")
                return@doLast
            }
            logger.lifecycle("安装前端依赖（corepack pnpm install）...")
            // pnpm 会因为"忽略了 sharp/unrs-resolver 的构建脚本"以 1 退出，
            // 这不是真失败，所以不校验退出码，改为下面检查 node_modules 是否到位
            providers.exec {
                workingDir = frontendDir
                commandLine(corepack.absolutePath, "pnpm", "install")
                isIgnoreExitValue = true
            }.result.get()

            if (!File(frontendDir, "node_modules/next").isDirectory) {
                logger.warn("前端依赖安装后仍找不到 next，跳过前端构建")
                return@doLast
            }
        }

        logger.lifecycle("构建管理页面（next build）...")
        providers.exec {
            workingDir = frontendDir
            environment("GETJOBS_DESKTOP_EXPORT", "0")
            commandLine(node.absolutePath, "node_modules/next/dist/bin/next", "build")
        }.result.get().assertNormalExitValue()

        logger.lifecycle("复制构建产物到 src/main/resources/dist ...")
        providers.exec {
            workingDir = frontendDir
            commandLine(node.absolutePath, "scripts/copy-dist.mjs")
        }.result.get().assertNormalExitValue()

        logger.lifecycle("管理页面已就绪: $frontendDistDir")
    }
}

// 打包时也要把管理页面带进 jar：dist 在 src/main/resources 下，由 processResources 收集
tasks.named<ProcessResources>("processResources") {
    dependsOn(buildFrontend)
    // 排除旧版手动简历、赞助收款图、本地开发/浏览器插件等非运行时资源；
    // 仅排除顶层路径，保留 getjobs-tools/resume-import/** 运行时脚本。
    exclude(
        "resume",
        "resume.*",
        "resume-import",
        "resume-import/**",
        "images/**",
        "img.png",
        "settings.xml",
        "xpathHelper.crx",
    )
}

// 正确地配置 BootRun（注意类型是 BootRun）
tasks.named<BootRun>("bootRun") {
    dependsOn(installPatchrightDriver, buildFrontend)

    systemProperty("file.encoding", "UTF-8")
    systemProperty("sun.stdout.encoding", "UTF-8")
    systemProperty("sun.stderr.encoding", "UTF-8")
    // 示例：把当天日期传给日志或应用
    systemProperty("LOG_DATE", LocalDate.now().toString())
    // 可选：对齐端口
    // systemProperty("server.port", "8888")

    // 让 playwright-java 用 patchright 的 driver，而不是自带的 driver-bundle
    systemProperty("playwright.cli.dir", patchrightDriverDir.get().asFile.absolutePath)
    resolveNodePath()?.let { environment("PLAYWRIGHT_NODEJS_PATH", it) }
}

// Windows portable prototype: packaged assets and the isolated local application only.
val desktopVersion = providers.gradleProperty("desktopPackageVersion").orElse(project.version.toString()).map {
    require(it.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) { "desktopPackageVersion must have the form X.Y.Z." }
    it
}
val desktopRoot = layout.buildDirectory.dir(desktopVersion.map { "desktop/images/$it" })
val desktopFrontend = layout.projectDirectory.dir("front/build/desktop-export")
val buildDesktopFrontend = tasks.register("buildDesktopFrontend") {
    group = "frontend"
    description = "Export the isolated desktop workspace without ordinary platform settings links."
    doLast {
        val node = findOnPath("node") ?: error("Node.js is required on the build machine, not in the installed desktop package.")
        check(File(frontendDir, "node_modules/next/dist/bin/next").isFile) {
            "Install the frontend dependencies before building the desktop package."
        }
        providers.exec {
            workingDir = frontendDir
            environment("GETJOBS_DESKTOP_EXPORT", "1")
            environment("NEXT_TELEMETRY_DISABLED", "1")
            commandLine(node.absolutePath, "node_modules/next/dist/bin/next", "build")
        }.result.get().assertNormalExitValue()
    }
}
val desktopRuntime = configurations.runtimeClasspath.get().copyRecursive().apply {
    exclude(mapOf("group" to "com.microsoft.playwright"))
}
val desktopBootJar = tasks.register<BootJar>("desktopBootJar") {
    group = "distribution"
    description = "Assemble the local desktop launcher without the ordinary recruiting runtime."
    dependsOn(tasks.named("compileJava"), buildDesktopFrontend)
    mainClass.set("com.getjobspreview.DesktopLauncher")
    targetJavaVersion.set(java.targetCompatibility)
    archiveFileName.set("GetJob.jar")
    destinationDirectory.set(layout.buildDirectory.dir("desktop/jar"))
    classpath(desktopRuntime)
    bootInf {
        from(sourceSets.main.get().output.classesDirs) {
            into("classes")
            include("com/getjobspreview/**", "com/getjobs/desktop/DesktopIcon.class",
                "com/getjobs/application/resume/**", "com/getjobs/application/history/**",
                "com/getjobs/application/config/LocalAccessConfiguration*.class",
                "com/getjobs/application/config/LocalAccessController*.class",
                "com/getjobs/application/config/StaticResourceConfiguration*.class",
                "com/getjobs/application/controller/AiConfigController*.class",
                "com/getjobs/application/controller/NotificationController*.class",
                "com/getjobs/application/service/AiService*.class",
                "com/getjobs/application/service/AiProviderCatalog*.class",
                "com/getjobs/application/service/AiProviderSettings*.class",
                "com/getjobs/application/service/ModelCatalogCheck*.class",
                "com/getjobs/application/service/NotificationService*.class",
                "com/getjobs/application/service/AppConfigStore*.class",
                "com/getjobs/application/service/AiContentStore*.class",
                "com/getjobs/application/entity/AiEntity*.class")
        }
        from(layout.projectDirectory.dir("src/main/resources")) {
            into("classes")
            include("schema/resume-import.sql", "schema/run-preview.sql", "schema/desktop-settings.sql",
                "getjobs-tools/resume-import/**")
        }
        from(desktopFrontend) {
            into("classes/dist")
            include("index.html", "index.txt", "__next.*.txt", "404.html", "_not-found.html", "_not-found.txt",
                "resume-import.html", "resume-import.txt", "resume-import/**/*.txt",
                "run-preview.html", "run-preview.txt", "run-preview/**/*.txt",
                "ai-config.html", "ai-config.txt", "ai-config/**/*.txt",
                "favicon.ico", "*.svg", "_next/static/**")
            exclude("**/*.map")
        }
    }
    doFirst {
        check(listOf("index.html", "resume-import.html", "run-preview.html", "ai-config.html").all { desktopFrontend.file(it).asFile.isFile }) {
            "The desktop frontend export is missing its expected pages."
        }
    }
}

// Generate the complete Windows icon from the same Java2D master used by Swing.
val desktopIcon = layout.buildDirectory.file("desktop/branding/GetJob.ico")
val generateDesktopIcon = tasks.register<Exec>("generateDesktopIcon") {
    group = "distribution"
    val classes = tasks.named<JavaCompile>("compileJava").flatMap { it.destinationDirectory }
    val writer = layout.projectDirectory.file("packaging/windows/BuildDesktopIcon.java")
    val launcher = javaToolchains.launcherFor(java.toolchain)
    inputs.file(classes.map { it.file("com/getjobs/desktop/DesktopIcon.class") })
    inputs.file(writer)
    outputs.file(desktopIcon)
    doFirst {
        commandLine(launcher.get().executablePath.asFile, "-Djava.awt.headless=true",
            "-cp", classes.get().asFile, writer.asFile, desktopIcon.get().asFile)
    }
}

val desktopAppImage = tasks.register<Exec>("desktopAppImage") {
    group = "distribution"
    description = "Create a self-contained Windows x64 GetJob.exe in the build directory."
    dependsOn(desktopBootJar, generateDesktopIcon)
    inputs.file(desktopIcon)
    inputs.file(desktopBootJar.flatMap { it.archiveFile })
    inputs.property("desktopVersion", desktopVersion)
    val image = desktopRoot.map { it.dir("GetJob") }
    // Gradle creates the declared directory before execution; jpackage creates GetJob itself.
    outputs.dir(desktopRoot)
    val java21 = javaToolchains.launcherFor(java.toolchain)
    doFirst {
        check(isWindowsOs && System.getProperty("os.arch") in setOf("amd64", "x86_64")) { "This prototype targets Windows x64." }
        val output = desktopRoot.get().asFile
        check(!image.get().asFile.exists()) { "The application image already exists. Use a new version or isolated build directory." }
        val tool = java21.get().metadata.installationPath.file("bin/jpackage.exe").asFile
        check(tool.isFile) { "A Windows JDK 21 with jpackage is required for this build." }
        val jar = desktopBootJar.get().archiveFile.get().asFile
        check(jar.parentFile.listFiles()?.toList() == listOf(jar)) { "Desktop jpackage input must contain only GetJob.jar." }
        commandLine(tool.absolutePath, "--type", "app-image", "--name", "GetJob", "--input", jar.parent,
            "--icon", desktopIcon.get().asFile.absolutePath,
            "--main-jar", jar.name, "--dest", output.absolutePath, "--app-version", desktopVersion.get(),
            "--add-modules", "java.se,jdk.unsupported,jdk.zipfs", "--java-options", "-Dfile.encoding=UTF-8",
            "--java-options", "-Dgetjobs.desktop.version=${desktopVersion.get()}")
    }
}

tasks.register<Zip>("desktopPortableZip") {
    group = "distribution"
    description = "Zip the Windows x64 application image; it is not a signed installer."
    dependsOn(desktopAppImage)
    archiveFileName.set(desktopVersion.map { "GetJob-$it-windows-x64.zip" })
    destinationDirectory.set(layout.buildDirectory.dir("desktop/portable"))
    from(desktopRoot.map { it.dir("GetJob") }) { into("GetJob") }
    from(layout.projectDirectory.file("LICENSE")) { into("GetJob") }
}

// 全功能本地桌面安装包 BootJar（包含完整工作台、简历导入、AI 与多渠道通知、四平台辅助与 Patchright 支持）
val fullDesktopRuntime = configurations.runtimeClasspath.get().copyRecursive().apply {
    exclude(mapOf("group" to "com.microsoft.playwright", "module" to "driver-bundle"))
}
tasks.register<BootJar>("fullDesktopBootJar") {
    group = "distribution"
    description = "Assemble the full-featured local Windows desktop BootJar."
    dependsOn(tasks.named("classes"), generateDesktopIcon)
    mainClass.set("com.getjobs.FullDesktopLauncher")
    bootInf { from(desktopIcon) { into("classes/desktop") } }
    targetJavaVersion.set(java.targetCompatibility)
    archiveFileName.set("GetJob.jar")
    destinationDirectory.set(layout.buildDirectory.dir("desktop-full/jar"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    classpath(sourceSets.main.get().output, fullDesktopRuntime)
}
