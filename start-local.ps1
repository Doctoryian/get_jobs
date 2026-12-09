# Start the local application with its Java and database prerequisites.
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME/bin/java.exe")) {
    $jdkCandidates = @()
    if (Test-Path 'C:\Program Files\Java') {
        $jdkCandidates += Get-ChildItem 'C:\Program Files\Java' -Directory -Filter 'jdk-21*' -ErrorAction SilentlyContinue
    }
    if (Test-Path "$env:USERPROFILE/.gradle/jdks") {
        $jdkCandidates += Get-ChildItem "$env:USERPROFILE/.gradle/jdks" -Directory -ErrorAction SilentlyContinue
    }
    $jdk = $jdkCandidates |
        Where-Object { Test-Path "$($_.FullName)/bin/java.exe" } | Select-Object -First 1
    if (-not $jdk) { throw 'Please install JDK 21 and configure JAVA_HOME.' }
    $env:JAVA_HOME = $jdk.FullName
}
$env:Path = "$env:JAVA_HOME/bin;$env:Path"
$env:SERVER_ADDRESS = '127.0.0.1'
if ([string]::IsNullOrWhiteSpace($env:GETJOBS_LOCAL_ACCESS_CODE)) {
    Write-Warning 'GETJOBS_LOCAL_ACCESS_CODE is not set. Protected local endpoints (such as resume import) will remain locked until configured.'
}
if ($env:JAVA_TOOL_OPTIONS -notmatch 'jdk.net.unixdomain.tmpdir') {
    $env:JAVA_TOOL_OPTIONS = "$env:JAVA_TOOL_OPTIONS -Djdk.net.unixdomain.tmpdir=$env:SystemRoot\Temp".Trim()
}
if (-not (Test-Path 'db/getjobs.db')) {
    if (Test-Path 'db/getjobs.db.template') {
        Copy-Item -LiteralPath 'db/getjobs.db.template' -Destination 'db/getjobs.db'
        Write-Host '[INFO] Created db/getjobs.db from sanitized db/getjobs.db.template.'
    } else {
        throw 'Missing db/getjobs.db and db/getjobs.db.template. Download getjobs.db.template from Releases; see README.'
    }
}
& ./gradlew.bat bootRun @args
exit $LASTEXITCODE
