param(
    [Parameter(Mandatory)][string]$FirstZip,
    [Parameter(Mandatory)][string]$SecondZip,
    [switch]$Gui
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
Add-Type -AssemblyName System.IO.Compression.FileSystem

function Assert-DesktopCheck([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw $Message }
}

foreach ($path in $FirstZip, $SecondZip) {
    Assert-DesktopCheck (Test-Path -LiteralPath $path -PathType Leaf) 'The Windows portable package has not been produced.'
}

$root = Join-Path ([IO.Path]::GetTempPath()) ('getjob-package-test-' + [Guid]::NewGuid().ToString('N'))
$fixtureProfile = Join-Path $root 'profile'
New-Item -ItemType Directory -Path $root, $fixtureProfile | Out-Null
[IO.Compression.ZipFile]::ExtractToDirectory($FirstZip, (Join-Path $root 'first'))
[IO.Compression.ZipFile]::ExtractToDirectory($SecondZip, (Join-Path $root 'second'))
$firstExe = Join-Path $root 'first\GetJob\GetJob.exe'
$secondExe = Join-Path $root 'second\GetJob\GetJob.exe'
foreach ($path in $firstExe, $secondExe) {
    Assert-DesktopCheck (Test-Path -LiteralPath $path -PathType Leaf) 'GetJob.exe is missing from the portable package.'
    Assert-DesktopCheck (Test-Path -LiteralPath (Join-Path (Split-Path $path) 'runtime\bin\server\jvm.dll')) 'Bundled Java runtime is missing.'
}
Assert-DesktopCheck ((Get-Item -LiteralPath $firstExe).VersionInfo.FileVersion -ne (Get-Item -LiteralPath $secondExe).VersionInfo.FileVersion) 'Installations must have different version metadata.'

$reserve = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
$reserve.Start()
$port = $reserve.LocalEndpoint.Port
$reserve.Stop()
$origin = "http://127.0.0.1:$port"
$code = [Guid]::NewGuid().ToString('N')

function Start-DesktopFixture {
    [CmdletBinding(SupportsShouldProcess, ConfirmImpact = 'Low')]
    [OutputType([Diagnostics.Process])]
    param([string]$Exe, [AllowEmptyString()][string]$Arguments, [bool]$SupplyCode)

    $start = [Diagnostics.ProcessStartInfo]::new($Exe, $Arguments)
    $start.UseShellExecute = $false
    $start.CreateNoWindow = -not $Gui
    $start.WorkingDirectory = $root
    $vars = $start.EnvironmentVariables
    foreach ($key in @($vars.Keys)) {
        if ($key -match '^(GETJOBS_|SPRING_|JAVA_HOME$|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$|CLASSPATH$|NODE_PATH$)') {
            $vars.Remove($key)
        }
    }
    $vars['PATH'] = "$env:SystemRoot\System32;$env:SystemRoot\System32\WindowsPowerShell\v1.0;$env:SystemRoot"
    $vars['LOCALAPPDATA'] = $fixtureProfile
    $vars['GETJOBS_DESKTOP_PORT'] = $port.ToString()
    if ($SupplyCode) { $vars['GETJOBS_LOCAL_ACCESS_CODE'] = $code }
    if ($PSCmdlet.ShouldProcess($Exe, 'Start isolated desktop test process')) {
        return [Diagnostics.Process]::Start($start)
    }
}

function Get-LocalTestClient {
    $handler = [Net.Http.HttpClientHandler]::new()
    $handler.UseProxy = $false
    $handler.AllowAutoRedirect = $false
    $client = [Net.Http.HttpClient]::new($handler)
    $client.BaseAddress = [Uri]$origin
    $client.Timeout = [TimeSpan]::FromSeconds(35)
    return ,$client
}

function Send-LocalRequest($Client, [string]$Method, [string]$Path, $Content, [string]$RequestOrigin = $origin) {
    Assert-DesktopCheck ($Path.StartsWith('/') -and -not $Path.StartsWith('//')) 'Only loopback-relative paths may be used.'
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method), $Path)
    try {
        $request.Content = $Content
        $request.Headers.Add('Origin', $RequestOrigin)
        $response = $Client.SendAsync($request).GetAwaiter().GetResult()
        try {
            [pscustomobject]@{ Status = [int]$response.StatusCode; Body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() }
        } finally { $response.Dispose() }
    } finally { $request.Dispose() }
}

function ConvertTo-JsonBody($Value) {
    [Net.Http.StringContent]::new(($Value | ConvertTo-Json -Depth 6 -Compress), [Text.Encoding]::UTF8, 'application/json')
}

function Wait-DesktopFixture($Process, $Client) {
    $until = [DateTime]::UtcNow.AddSeconds(30)
    do {
        if ($Process.HasExited) { throw "Desktop process exited during startup ($($Process.ExitCode))." }
        try {
            $status = Send-LocalRequest -Client $Client -Method 'GET' -Path '/api/local-access/session' -Content $null
            if ($status.Status -eq 200 -and ($status.Body | ConvertFrom-Json).configured) { return }
        } catch [Net.Http.HttpRequestException] {
            Start-Sleep -Milliseconds 200
        }
    } while ([DateTime]::UtcNow -lt $until)
    throw 'The isolated desktop application did not become ready.'
}

function Stop-DesktopFixture {
    [CmdletBinding(SupportsShouldProcess, ConfirmImpact = 'Low')]
    param($Process, [switch]$WindowExpected)

    if ($Process.HasExited -or -not $PSCmdlet.ShouldProcess("test process $($Process.Id)", 'Stop isolated desktop test process')) { return }
    if ($WindowExpected) {
        $Process.Refresh()
        Assert-DesktopCheck ($Process.CloseMainWindow()) 'The desktop control window was not available for close.'
        Assert-DesktopCheck ($Process.WaitForExit(15000)) 'The desktop process did not exit after closing its window.'
    } else {
        $Process.Kill()
        Assert-DesktopCheck ($Process.WaitForExit(15000)) 'The isolated desktop test process did not exit.'
    }
}

function Connect-DesktopFixture($Client) {
    $before = Send-LocalRequest -Client $Client -Method 'GET' -Path '/api/resume-imports' -Content $null
    Assert-DesktopCheck ($before.Status -eq 401) 'Personal data was accessible before local approval.'
    $cross = Send-LocalRequest -Client $Client -Method 'POST' -Path '/api/local-access/session' `
        -Content (ConvertTo-JsonBody @{code=$code}) -RequestOrigin 'https://example.invalid'
    Assert-DesktopCheck ($cross.Status -eq 403) 'Cross-origin authorization was not rejected.'
    $allowed = Send-LocalRequest -Client $Client -Method 'POST' -Path '/api/local-access/session' -Content (ConvertTo-JsonBody @{code=$code})
    Assert-DesktopCheck ($allowed.Status -eq 200 -and ($allowed.Body | ConvertFrom-Json).authorized) 'Local approval failed.'
    Assert-DesktopCheck (-not $allowed.Body.Contains($code)) 'The access code was echoed.'
    $legacy = Send-LocalRequest -Client $Client -Method 'GET' -Path '/api/config' -Content $null
    Assert-DesktopCheck ($legacy.Status -eq 404) 'The ordinary platform application is reachable.'
}

function Test-DesktopPageRouting($Client) {
    foreach ($path in '/resume-import', '/run-preview', '/ai-config?from=channels') {
        $page = Send-LocalRequest -Client $Client -Method 'GET' -Path $path -Content $null
        Assert-DesktopCheck ($page.Status -eq 200 -and $page.Body.Contains('Get Jobs')) "Packaged page did not open: $path ($($page.Status))."
    }
    foreach ($path in '/env-config', '/boss/', '/liepin', '/51job', '/zhilian', '/missing-desktop-page') {
        $missing = Send-LocalRequest -Client $Client -Method 'GET' -Path $path -Content $null
        Assert-DesktopCheck ($missing.Status -eq 404) "Missing desktop page did not return 404: $path ($($missing.Status))."
        Assert-DesktopCheck (-not $missing.Body.Contains('__next_f')) "Missing desktop page served a Next document for a different route: $path."
    }
}

$argsForExe = if ($Gui) { '' } else { '--headless' }
$content = 'Synthetic desktop package test. No real resume.'
$null = New-Item -ItemType Directory -Path (Join-Path $root 'front\out') -Force
Set-Content -LiteralPath (Join-Path $root 'front\out\index.html') -Value 'UNEXPECTED_DESKTOP_WORKING_DIRECTORY_FILE'
$invalid = Start-DesktopFixture -Exe $firstExe -Arguments '--unsupported-argument' -SupplyCode $true
try {
    Assert-DesktopCheck ($invalid.WaitForExit(15000) -and $invalid.ExitCode -eq 2) 'Unsupported arguments did not fail closed.'
} finally {
    if (-not $invalid.HasExited) { Stop-DesktopFixture -Process $invalid }
    $invalid.Dispose()
}
Assert-DesktopCheck (-not (Test-Path -LiteralPath (Join-Path $fixtureProfile 'GetJob'))) 'Invalid arguments initialized a profile.'
foreach ($exe in $firstExe, $secondExe) {
    $client = Get-LocalTestClient
    $process = Start-DesktopFixture -Exe $exe -Arguments $argsForExe -SupplyCode $true
    try {
        Wait-DesktopFixture $process $client
        $page = Send-LocalRequest -Client $client -Method 'GET' -Path '/' -Content $null
        Assert-DesktopCheck ($page.Status -eq 200 -and $page.Body.Contains('Get Jobs') -and -not $page.Body.Contains('UNEXPECTED_DESKTOP_WORKING_DIRECTORY_FILE')) 'Packaged home page was not served from the application image.'
        Connect-DesktopFixture $client
        if ($exe -eq $firstExe) {
            $png = [Convert]::FromBase64String('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+Xh1sAAAAASUVORK5CYII=')
            $image = [Net.Http.ByteArrayContent]::new($png)
            $image.Headers.ContentType = [Net.Http.Headers.MediaTypeHeaderValue]::new('image/png')
            $form = [Net.Http.MultipartFormDataContent]::new()
            $form.Add($image, 'file', 'synthetic.png')
            $uploaded = Send-LocalRequest -Client $client -Method 'POST' -Path '/api/resume-imports' -Content $form
            Assert-DesktopCheck ($uploaded.Status -eq 201) "Synthetic resume import failed ($($uploaded.Status))."
            $source = ($uploaded.Body | ConvertFrom-Json).source.id
            $created = Send-LocalRequest -Client $client -Method 'POST' -Path "/api/resume-imports/$source/versions" `
                -Content (ConvertTo-JsonBody @{label='Synthetic portable record'; confirmed=$true; fields=@{summary=$content}})
            Assert-DesktopCheck ($created.Status -eq 201) "Reviewed synthetic version was not written ($($created.Status))."
            $version = ($created.Body | ConvertFrom-Json).id
        } else {
            Test-DesktopPageRouting $client
            $existing = Send-LocalRequest -Client $client -Method 'GET' -Path "/api/resume-imports/$source" -Content $null
            $retained = @((($existing.Body | ConvertFrom-Json).versions) | Where-Object {$_.id -eq $version})
            Assert-DesktopCheck ($existing.Status -eq 200 -and $retained.Count -eq 1 -and $retained[0].fields.summary -eq $content) 'A different application image did not retain the verified record.'
        }
        if ($Gui) {
            $until = [DateTime]::UtcNow.AddSeconds(20)
            do {
                $process.Refresh()
                if ($process.MainWindowHandle -ne [IntPtr]::Zero) { break }
                Start-Sleep -Milliseconds 200
            } while ([DateTime]::UtcNow -lt $until)
            Assert-DesktopCheck ($process.MainWindowHandle -ne [IntPtr]::Zero) 'No desktop control window appeared.'
        }
        Stop-DesktopFixture -Process $process -WindowExpected:$Gui
    } finally {
        if (-not $process.HasExited) { Stop-DesktopFixture -Process $process }
        $client.Dispose()
        $process.Dispose()
    }
}

Assert-DesktopCheck (Test-Path -LiteralPath (Join-Path $fixtureProfile 'GetJob\workspace.db') -PathType Leaf) 'Records were not stored outside the application image.'
Write-Output "DESKTOP_PASS: loopback, auth deny+allow, packaged pages, 7 missing routes return 404, 2 images, synthetic resume retained, GUI=$([bool]$Gui)"
