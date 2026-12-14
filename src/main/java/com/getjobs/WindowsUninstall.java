package com.getjobs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Only the installed full desktop can request interactive removal of its own MSI. */
final class WindowsUninstall {
    private WindowsUninstall() {}

    // Same identity as JDK 21 jpackage. Never run a registry-supplied UninstallString.
    static String productCode(String version) {
        if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) throw new IllegalArgumentException("Invalid MSI version");
        String identity = "ProductCode/Get Job (Noncommercial Trial)/GetJob/" + version;
        return "{" + UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString().toUpperCase(Locale.ROOT) + "}";
    }

    static ProcessBuilder command(Path system, String version) {
        return new ProcessBuilder(system.resolve("msiexec.exe").toString(), "/x", productCode(version), "/norestart")
                .directory(system.toFile());
    }

    static ProcessBuilder prepare(Path installDir, String version) throws IOException, InterruptedException {
        Path exe = installDir.resolve("GetJob.exe");
        String running = ProcessHandle.current().info().command().orElseThrow(IOException::new);
        if (!Files.isSameFile(exe, Path.of(running)) || !"GetJob".equals(Files.readString(installDir.resolve("app/.package")))) {
            throw new IOException("Not the installed GetJob launcher");
        }
        Path system = Path.of(System.getenv("SystemRoot"), "System32");
        if (!system.isAbsolute() || !Files.isRegularFile(system.resolve("msiexec.exe"))) {
            throw new IOException("Windows Installer unavailable");
        }
        // Pass paths as data, not as PowerShell source. ProductInfo handles per-user registration in either hive.
        ProcessBuilder check = new ProcessBuilder(system.resolve("WindowsPowerShell/v1.0/powershell.exe").toString(),
                "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", """
                $ErrorActionPreference = 'Stop'
                $msi = New-Object -ComObject WindowsInstaller.Installer
                $id = $env:GETJOB_EXPECTED_PRODUCT
                if (@($msi.RelatedProducts('{7BC7DD61-D082-42A1-86BA-6689602808FE}')) -notcontains $id -or
                    $msi.ProductInfo($id,'AssignmentType') -ne '0' -or
                    $msi.ProductInfo($id,'InstalledProductName') -ne 'GetJob' -or
                    $msi.ProductInfo($id,'Publisher') -ne 'Get Job (Noncommercial Trial)' -or
                    $msi.ProductInfo($id,'VersionString') -ne $env:GETJOB_EXPECTED_VERSION -or
                    $msi.ProductInfo($id,'InstallLocation').TrimEnd([char]92) -ne $env:GETJOB_EXPECTED_DIR) { exit 1 }
                exit 0
                """).directory(system.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        check.environment().put("GETJOB_EXPECTED_PRODUCT", productCode(version));
        check.environment().put("GETJOB_EXPECTED_VERSION", version);
        check.environment().put("GETJOB_EXPECTED_DIR", installDir.toAbsolutePath().normalize().toString());
        Process query = check.start();
        try {
            if (!query.waitFor(12, TimeUnit.SECONDS) || query.exitValue() != 0) {
                throw new IOException("Could not verify this installation");
            }
        } finally {
            if (query.isAlive()) query.destroyForcibly();
        }
        return command(system, version);
    }
}
