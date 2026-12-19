param([Parameter(Mandatory=$true)][string]$Root,[Parameter(Mandatory=$true)][string]$Output)
$ErrorActionPreference='Stop'
# The full path and dev launcher must match: do not attach to an unrelated game.
$Root=[IO.Path]::GetFullPath($Root)
$outputRoot=[IO.Path]::GetFullPath((Join-Path $Root 'run/benchmarks'))+[IO.Path]::DirectorySeparatorChar
$Output=[IO.Path]::GetFullPath($Output)
if(!$Output.StartsWith($outputRoot,[StringComparison]::OrdinalIgnoreCase)){throw 'Unexpected telemetry destination.'}
$clock=[Diagnostics.Stopwatch]::StartNew()
$game=$null
while($clock.Elapsed.TotalMinutes -lt 15 -and !$game){
    $games=@(Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
        Where-Object {$_.CommandLine -match 'devlaunchinjector\.Main' -and $_.CommandLine.IndexOf($Root,[StringComparison]::OrdinalIgnoreCase) -ge 0})
    if($games.Count -gt 1){throw 'Ambiguous benchmark game PID.'}
    if($games.Count -eq 1){$game=Get-Process -Id $games[0].ProcessId -ErrorAction SilentlyContinue}
    if(!$game){Start-Sleep -Milliseconds 500}
}
if(!$game){throw 'No matching game process.'}
$writer=[IO.StreamWriter]::new([IO.File]::Open($Output,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::Read))
$writer.AutoFlush=$true
try {
    while(!$game.HasExited -and $clock.Elapsed.TotalMinutes -lt 25){
        $game.Refresh()
        $before=[DateTime]::UtcNow.ToString('o')
        $rss=$game.WorkingSet64; $private=$game.PrivateMemorySize64
        $errorText=$null;$usage=@()
        try {
            $prefix="pid_$($game.Id)_"
            $usage=@(Get-CimInstance Win32_PerfFormattedData_GPUPerformanceCounters_GPUProcessMemory -Filter "Name LIKE '$($prefix)%'" |
                Where-Object {$_.Name.StartsWith($prefix)} |
                Select-Object Name,@{n='dedicatedBytes';e={[long]$_.DedicatedUsage}},@{n='sharedBytes';e={[long]$_.SharedUsage}},@{n='totalCommittedBytes';e={[long]$_.TotalCommitted}})
        } catch {$errorText=$_.Exception.Message}
        $sample=[ordered]@{startUtc=$before;endUtc=[DateTime]::UtcNow.ToString('o');pid=$game.Id;workingSetBytes=$rss;privateBytes=$private;gpuRows=$usage;counterError=$errorText}
        $writer.WriteLine(($sample | ConvertTo-Json -Depth 4 -Compress))
        Start-Sleep -Milliseconds 750
    }
} finally {$writer.Dispose()}
