param(
    [ValidateSet('install','sources','compile','build','run')][string]$Task = 'run'
)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if (!$env:JAVA_HOME) {
    $jdk = Get-ChildItem (Join-Path $env:ProgramFiles 'Eclipse Adoptium') -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | Select-Object -First 1
    if (!$jdk) { throw 'Set JAVA_HOME to a JDK 17 installation before running this helper.' }
    $env:JAVA_HOME = $jdk.FullName
}
$env:Path = "$env:JAVA_HOME/bin;$env:Path"
if (!$env:GRADLE_USER_HOME) {
    $env:GRADLE_USER_HOME = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../.gradle-cache'))
}
New-Item -ItemType Directory -Force $env:GRADLE_USER_HOME | Out-Null
if ($Task -eq 'install') {
    $env:CI = 'true'
    & cmd.exe /d /c 'call install.bat <nul'
} else {
    $gradleTask = @{sources='genSources'; compile='compileJava'; build='build'; run='runClient'}[$Task]
    & ./gradlew.bat $gradleTask --console=plain
}
if ($LASTEXITCODE -ne 0) { throw "Development task failed: $Task" }
