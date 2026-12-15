#Requires -Version 7.2
# Build only. No installation, network downloads, signing or publishing.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$JdkHome,
    [Parameter(Mandatory)][string]$WixBin,
    [Parameter(Mandatory)][string]$NodeExe,
    [Parameter(Mandatory)][string]$ApacheLicense,
    [string]$JarFile = "$PSScriptRoot/../../build/desktop-full/jar/GetJob.jar",
    [string]$Destination
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path -LiteralPath "$PSScriptRoot/../..").Path
$version = (Get-Content -LiteralPath "$repo/front/package.json" -Raw | ConvertFrom-Json).version
if (-not $IsWindows -or $env:PROCESSOR_ARCHITECTURE -ne 'AMD64' -or $version -notmatch '^\d+\.\d+\.\d+$') {
    throw 'A three-part release version and Windows x64 are required.'
}
if (-not $Destination) { $Destination = "$repo/build/desktop-full/package-$version" }
if (Test-Path -LiteralPath $Destination) { throw 'Use a new, empty output location. Previous packages are never overwritten.' }
$jpackage = (Resolve-Path -LiteralPath "$JdkHome/bin/jpackage.exe").Path
$wix = (Resolve-Path -LiteralPath $WixBin).Path
foreach ($tool in 'candle.exe', 'light.exe') {
    if (-not (Test-Path -LiteralPath "$wix/$tool" -PathType Leaf)) { throw "Missing WiX tool: $tool" }
}

# Never package a Gradle output directory wholesale or accept a user database as a seed.
$template = "$repo/db/getjobs.db.template"
if ((Get-FileHash -LiteralPath $template).Hash -ne '83FEDC1FA4B5CE8669AA76D3B3172253D60AAAAD197D97F093B81BFFBC42FD1E') {
    throw 'Review the changed database template for private data before releasing it.'
}
$jar = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $JarFile).Path)
try {
    $reader = [IO.StreamReader]::new($jar.GetEntry('META-INF/MANIFEST.MF').Open())
    try { $manifest = $reader.ReadToEnd() -split '\r?\n' } finally { $reader.Dispose() }
    if ($manifest -notcontains 'Start-Class: com.getjobs.FullDesktopLauncher' -or
        $manifest -notcontains "Implementation-Version: $version" -or
        -not $jar.GetEntry('BOOT-INF/classes/dist/candidates.html') -or
        $jar.Entries.FullName -match '(?i)(^|/)(.*\.db|\.env|cookies?\.txt|local-access-code\.txt|resume\.png)$') {
        throw 'Wrong release JAR, missing full frontend or unexpected private resources.'
    }
    $icon = $jar.GetEntry('BOOT-INF/classes/desktop/GetJob.ico')
    if (-not $icon -or $icon.Length -lt 150 -or $icon.Length -gt 1MB) {
        throw 'Missing or invalid Get Job desktop icon. Rebuild fullDesktopBootJar.'
    }
    $iconReader = [IO.BinaryReader]::new($icon.Open())
    try { $iconBytes = $iconReader.ReadBytes([int]$icon.Length) } finally { $iconReader.Dispose() }
    if ($iconBytes.Length -ne $icon.Length -or [BitConverter]::ToUInt32($iconBytes, 0) -ne 65536 -or
        [BitConverter]::ToUInt16($iconBytes, 4) -ne 9) {
        throw 'Expected a complete nine-size Windows ICO.'
    }
} finally { $jar.Dispose() }

$node = (Resolve-Path -LiteralPath $NodeExe).Path
$signature = Get-AuthenticodeSignature -LiteralPath $node
if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notmatch 'OpenJS Foundation' -or
    (Get-FileHash -LiteralPath $node).Hash -ne 'D702DAA815EABBFF763C7D3808E235CF031CF2CA70211B56847BC72F51E240E5') {
    throw 'Expected the reviewed, signed Node.js 24.22.1 x64 executable.'
}
$nodeLicense = Join-Path (Split-Path -LiteralPath $node) 'LICENSE'
if ((Get-FileHash -LiteralPath $nodeLicense).Hash -ne 'ED34DD8E3F0A78DBAF00D0444CE8E285B015B765379C2E17880455F70370F8E9' -or
    (Get-FileHash -LiteralPath $ApacheLicense).Hash -ne 'CFC7749B96F63BD31C3C42B5C471BF756814053E847C10F3EB003417BC523D30') {
    throw 'Missing or unrecognized Node or Apache 2.0 license text.'
}

$driver = "$repo/build/patchright-driver"
$package = (Resolve-Path -LiteralPath "$driver/package").Path
$driverVersion = (Get-Content -LiteralPath "$driver/.version" -Raw).Trim()
if ($driverVersion -ne '1.62.1') { throw 'Unexpected driver version.' }
$items = Get-ChildItem -LiteralPath $package -Recurse -Force
if ($items | Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint }) { throw 'Driver package must not contain links.' }
[string[]]$files = foreach ($file in $items) {
    if (-not $file.PSIsContainer) {
        $name = [IO.Path]::GetRelativePath($package, $file.FullName).Replace('\', '/')
        $name + ' ' + (Get-FileHash -LiteralPath $file.FullName).Hash.ToLowerInvariant()
    }
}
[Array]::Sort($files, [StringComparer]::Ordinal)
$bytes = [Text.Encoding]::UTF8.GetBytes([string]::Join([char]10, $files))
if ([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)) -ne '7ADEF5E23A3593CD6AAEC455E9C97C801F3D158CFA18EA0D0955AD4E81BCE41D') {
    throw 'Unexpected driver files. Review the dependency before updating its digest.'
}

$work = (New-Item -ItemType Directory -Path $Destination).FullName
New-Item -ItemType Directory -Path "$work/input", "$work/msi" | Out-Null
Copy-Item -LiteralPath $JarFile -Destination "$work/input/GetJob.jar"
[IO.File]::WriteAllBytes("$work/GetJob.ico", $iconBytes)
$common = @('--name', 'GetJob', '--app-version', $version, '--vendor', 'Get Job (Noncommercial Trial)',
    '--description', 'Get Job Full Desktop Workbench')
$imageArgs = @('--type', 'app-image', '--input', "$work/input", '--main-jar', 'GetJob.jar', '--dest', $work,
    '--icon', "$work/GetJob.ico",
    '--add-modules', 'java.se,jdk.crypto.ec,jdk.unsupported,jdk.zipfs', '--java-options', '-Dfile.encoding=UTF-8',
    '--java-options', '-Djava.net.preferIPv4Stack=true', '--java-options', "-Dgetjobs.desktop.version=$version",
    '--java-options', '-Dgetjobs.app.dir=$APPDIR')
& $jpackage @common @imageArgs
if ($LASTEXITCODE -ne 0) { throw "Application image failed: $LASTEXITCODE" }

$image = "$work/GetJob"
$target = (New-Item -ItemType Directory -Path "$image/patchright-driver").FullName
Copy-Item -LiteralPath $package -Recurse -Destination $target
[IO.File]::WriteAllText("$target/.version", $driverVersion)
Copy-Item -LiteralPath $node -Destination "$target/node.exe"
Copy-Item -LiteralPath $nodeLicense -Destination "$target/NODE-LICENSE.txt"
Copy-Item -LiteralPath $ApacheLicense -Destination "$target/APACHE-LICENSE.txt"
Copy-Item -LiteralPath "$repo/LICENSE", "$repo/NOTICE" -Destination $image
Copy-Item -LiteralPath $template -Destination "$image/app/getjobs.db.template"

# Standard WiX dialogs reserve the left strip (welcome) and right edge (banner)
# for artwork. Leave the rest white so localized Windows text remains legible.
function New-GetJobWizardArtwork {
    [CmdletBinding(SupportsShouldProcess)]
    param([string]$OutputDirectory, [string]$IconPath)
    if (-not $PSCmdlet.ShouldProcess($OutputDirectory, 'Create the Get Job welcome and banner bitmaps')) { return }
    Add-Type -AssemblyName System.Drawing
    foreach ($name in 'welcome', 'banner') {
        $welcome = $name -eq 'welcome'
        $height = if ($welcome) { 312 } else { 58 }
        $edge = if ($welcome) { 72 } else { 38 }
        $bitmap = [Drawing.Bitmap]::new(493, $height, [Drawing.Imaging.PixelFormat]::Format24bppRgb)
        $graphics = [Drawing.Graphics]::FromImage($bitmap)
        $logo = [Drawing.Icon]::new($IconPath, $edge, $edge)
        $rect = if ($welcome) { [Drawing.Rectangle]::new(0, 0, 156, $height) }
                else { [Drawing.Rectangle]::new(330, 0, 164, $height) }
        $brush = [Drawing.Drawing2D.LinearGradientBrush]::new($rect,
            [Drawing.Color]::White, [Drawing.Color]::FromArgb(222, 208, 255), [single]$(if ($welcome) { 90 } else { 0 }))
        $pen = [Drawing.Pen]::new([Drawing.Color]::FromArgb(184, 157, 246), [single]1)
        try {
            $graphics.Clear([Drawing.Color]::White)
            $graphics.SmoothingMode = [Drawing.Drawing2D.SmoothingMode]::AntiAlias
            $graphics.FillRectangle($brush, $rect)
            if ($welcome) {
                $graphics.SetClip($rect)
                $graphics.TranslateTransform(78, 142)
                $graphics.RotateTransform(-30)
                foreach ($radius in 57, 72, 87) {
                    $graphics.DrawEllipse($pen, -130, -$radius, 260, 2 * $radius)
                }
                $graphics.ResetTransform()
                $graphics.DrawIcon($logo, [Drawing.Rectangle]::new(42, 106, $edge, $edge))
            } else {
                $graphics.DrawIcon($logo, [Drawing.Rectangle]::new(440, 10, $edge, $edge))
            }
            $bitmap.Save("$OutputDirectory/$name.bmp", [Drawing.Imaging.ImageFormat]::Bmp)
        } finally {
            $pen.Dispose()
            $brush.Dispose()
            $logo.Dispose()
            $graphics.Dispose()
            $bitmap.Dispose()
        }
    }
}

New-GetJobWizardArtwork -OutputDirectory $work -IconPath "$work/GetJob.ico"
$msiArgs = @('--type', 'msi', '--app-image', $image, '--dest', "$work/msi", '--resource-dir', $PSScriptRoot,
    '--win-per-user-install', '--win-dir-chooser', '--win-upgrade-uuid', '7bc7dd61-d082-42a1-86ba-6689602808fe',
    '--win-menu', '--win-menu-group', 'Get Job', '--win-shortcut')
$previousPath = $env:PATH
$previousArt = $env:GETJOB_WIZARD_ART
try {
    $env:PATH = "$wix;$previousPath"
    $env:GETJOB_WIZARD_ART = $work
    & $jpackage @common @msiArgs
    if ($LASTEXITCODE -ne 0) { throw "MSI build failed: $LASTEXITCODE" }
} finally {
    $env:PATH = $previousPath
    $env:GETJOB_WIZARD_ART = $previousArt
}

# Inspect the compiled package: a missing jpackage hook must never ship a recursive remover.
function Test-GetJobUninstall {
    param([string]$PackagePath, [string]$AppVersion)
    $installer = New-Object -ComObject WindowsInstaller.Installer
    $database = $installer.OpenDatabase($PackagePath, 0)
    function Read-MsiColumn([string]$Query) {
        $view = $database.OpenView($Query)
        try {
            [void]$view.Execute()
            while ($null -ne ($record = $view.Fetch())) { $record.StringData(1) }
        } finally {
            [void]$view.Close()
            [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($view)
        }
    }

    # UUID v3 is jpackage's product identity algorithm, not an integrity check.
    $identity = [Text.Encoding]::UTF8.GetBytes("ProductCode/Get Job (Noncommercial Trial)/GetJob/$AppVersion")
    $uuid = [Security.Cryptography.MD5]::HashData($identity)
    $uuid[6] = ($uuid[6] -band 15) -bor 48
    $uuid[8] = ($uuid[8] -band 63) -bor 128
    $expected = [Guid]::ParseExact([Convert]::ToHexString($uuid), 'N').ToString('B')
    try {
        $product = Read-MsiColumn 'SELECT `Value` FROM `Property` WHERE `Property` = ''ProductCode'''
        $upgrade = Read-MsiColumn 'SELECT `Value` FROM `Property` WHERE `Property` = ''UpgradeCode'''
        $condition = Read-MsiColumn 'SELECT `Condition` FROM `InstallExecuteSequence` WHERE `Action` = ''RemoveOwnedAutoStart'''
        $action = Read-MsiColumn 'SELECT `Type` FROM `CustomAction` WHERE `Action` = ''RemoveOwnedAutoStart'''
        $removals = @(Read-MsiColumn 'SELECT `FileName` FROM `RemoveFile`')
        # jpackage 21 supplies the branded EXE as JpIcon when packaging a prebuilt image.
        $appIcon = Read-MsiColumn 'SELECT `Value` FROM `Property` WHERE `Property` = ''ARPPRODUCTICON'''
        if ($appIcon -ne 'GetJobIcon.exe' -or (Read-MsiColumn 'SELECT `Name` FROM `Icon`') -notcontains $appIcon -or
            (Read-MsiColumn 'SELECT `Icon_` FROM `Shortcut` WHERE `Shortcut` = ''UninstallGetJobShortcut''') -ne $appIcon) {
            throw 'Missing Windows application or uninstall shortcut icon.'
        }
        $tables = @(Read-MsiColumn 'SELECT `Name` FROM `_Tables`')
        if ('Dialog' -notin $tables -or
            (Read-MsiColumn 'SELECT `Directory_` FROM `Shortcut` WHERE `Shortcut` = ''UninstallInFolder''') -ne 'INSTALLDIR' -or
            (Read-MsiColumn 'SELECT `Target` FROM `Shortcut` WHERE `Shortcut` = ''UninstallInFolder''') -ne '[System64Folder]msiexec.exe' -or
            (Read-MsiColumn 'SELECT `Arguments` FROM `Shortcut` WHERE `Shortcut` = ''UninstallInFolder''') -ne '/x [ProductCode] /norestart' -or
            (Read-MsiColumn 'SELECT `Icon_` FROM `Shortcut` WHERE `Shortcut` = ''UninstallInFolder''') -ne $appIcon) {
            throw 'Missing install wizard or unsafe installation-folder uninstall shortcut.'
        }
        $dialogs = @(Read-MsiColumn 'SELECT `Dialog` FROM `Dialog`')
        $sequence = @(Read-MsiColumn 'SELECT `Action` FROM `InstallExecuteSequence`')
        if ('InstallDirDlg' -notin $dialogs -or 'BrowseDlg' -notin $dialogs -or 'GetJobReadyDlg' -notin $dialogs -or
            (Read-MsiColumn 'SELECT `Value` FROM `Property` WHERE `Property` = ''ARPNOMODIFY''') -ne '1' -or
            (Read-MsiColumn 'SELECT `Value` FROM `Property` WHERE `Property` = ''WIXUI_INSTALLDIR''') -ne 'INSTALLDIR' -or
            (Read-MsiColumn 'SELECT `Text` FROM `Control` WHERE `Dialog_` = ''GetJobReadyDlg'' AND `Control` = ''Location''') -ne '[INSTALLDIR]' -or
            (Read-MsiColumn 'SELECT `Condition` FROM `InstallExecuteSequence` WHERE `Action` = ''ResolveGetJobFolder''') -ne 'WIX_UPGRADE_DETECTED OR Installed' -or
            (Read-MsiColumn 'SELECT `Condition` FROM `InstallUISequence` WHERE `Action` = ''ResolveGetJobFolder''') -ne 'WIX_UPGRADE_DETECTED OR Installed' -or
            'CheckGetJobFolder' -notin $sequence -or 'RejectGetJobFolder' -notin $sequence) {
            throw 'Installation folder selection, review or maintenance protection is missing.'
        }
        if ($product -ne $expected -or $upgrade -ne '{7BC7DD61-D082-42A1-86BA-6689602808FE}' -or
            (Read-MsiColumn 'SELECT `Name` FROM `_Tables`') -contains 'WixRemoveFolderEx' -or
            (Read-MsiColumn 'SELECT `Action` FROM `CustomAction`') -contains 'WixRemoveFoldersEx' -or
            ($removals | Where-Object { $_ }) -or $action -ne '5669' -or
            $condition -ne 'Installed AND REMOVE~="ALL" AND NOT UPGRADINGPRODUCTCODE AND GETJOB_RUN_VALUE ~= RemoveOwnedAutoStart') {
            throw 'Unexpected MSI identity, file deletion rules or startup cleanup policy.'
        }
    } finally {
        [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($database)
        [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($installer)
    }
}

Test-GetJobUninstall "$work/msi/GetJob-$version.msi" $version
$msi = "$work/msi/GetJob-$version-full-windows-x64.msi"
Rename-Item -LiteralPath "$work/msi/GetJob-$version.msi" -NewName (Split-Path -Leaf $msi)
Get-FileHash -LiteralPath $msi
