# Uruchamia pomiary z docs/pomiary.md. Nie zmienia ustawien Windows.
# Uzycie: powershell -ExecutionPolicy Bypass -File scripts\measure.ps1 [lookup|cache|memory|load]
param([ValidateSet('all', 'lookup', 'cache', 'memory', 'load')][string]$What = 'all')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
if (-not $env:JAVA_HOME -or -not (Select-String -Quiet -Path "$env:JAVA_HOME\release" -Pattern 'JAVA_VERSION="25')) {
    $env:JAVA_HOME = (Get-ChildItem "$env:ProgramFiles\Eclipse Adoptium" -Filter 'jdk-25*' | Select-Object -First 1).FullName
}
Push-Location $root
try {
    & .\mvnw.cmd -B -q test-compile org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath '-Dmdep.outputFile=target\classpath.txt'
    if ($LASTEXITCODE -ne 0) { throw 'Kompilacja sie nie udala' }
    $java = "$env:JAVA_HOME\bin\java.exe"
    $classpath = "target\classes;target\test-classes;" + (Get-Content target\classpath.txt)
    if ($What -in 'all', 'memory') { & $java -Xmx3g -cp $classpath dnsblocker.bench.MemoryBenchmark }
    if ($What -in 'all', 'load') { & $java -cp $classpath dnsblocker.bench.LoadBenchmark }
    if ($What -in 'all', 'lookup') { & $java -cp $classpath org.openjdk.jmh.Main DomainLookupBenchmark -rf text -rff target\jmh-lookup.txt }
    if ($What -in 'all', 'cache') { & $java -cp $classpath org.openjdk.jmh.Main CacheBenchmark -rf text -rff target\jmh-cache.txt }
} finally {
    Pop-Location
}
