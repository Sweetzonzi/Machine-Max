# Run from the Machine-Max root in Windows PowerShell, with JAVA_HOME pointing at JDK 21.
param([switch]$BuildBase, [switch]$BaseOnly,
    [string]$SparkJar="$HOME/.m2/repository/io/github/solarmoonqaq/spark-core-neoforge/2.1.7/spark-core-neoforge-2.1.7.jar")
$ErrorActionPreference = 'Stop'
$root = (Get-Location).Path
$lab = Join-Path $root 'build/rotary-api-lab'
$src = Join-Path $lab 'upstream/src/main/native'
$upstream = Join-Path $root '../Libbulletjme'
$pin = 'f06cb29c87745558de04482e716a4aff7238807d'
$jdk = $env:JAVA_HOME
if (!(Test-Path "$jdk/include/jni.h") -or !(Test-Path $SparkJar) -or !(Test-Path "$root/gradle.properties")) {
    throw 'Run in Machine-Max with the local Spark JAR and a JDK 21.'
}
$SparkJar=(Resolve-Path -LiteralPath $SparkJar).Path
if (!(Get-Command cl.exe -ErrorAction SilentlyContinue)) {
    $vcvars=Get-ChildItem -Path "$env:ProgramFiles\Microsoft Visual Studio\*\*\VC\Auxiliary\Build\vcvars64.bat" | Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
    if (!$vcvars) {throw 'MSVC x64 is required.'}
    & cmd.exe /d /c ('"'+$vcvars+'" >nul && set') | ForEach-Object {
        if ($_ -match '^([^=]+)=(.*)$') { [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process') }
    }
}
$includes=@("$jdk/include","$jdk/include/win32","$src/bullet3","$src/bullet3/LinearMath","$src/bullet3/BulletDynamics/Featherstone","$src/glue","$src/v-hacd/inc","$src/v-hacd/public") | ForEach-Object { "/I$_" }
$flags=@('/nologo','/c','/EHsc','/O2','/Ob3','/MT','/DNDEBUG','/DBT_USE_DOUBLE_PRECISION','/DWIN32')
New-Item -ItemType Directory -Path "$lab/obj","$lab/classes" -Force | Out-Null
if ($BuildBase -or !(Test-Path -LiteralPath "$lab/objects.rsp")) {
    & git -C $upstream archive --format=tar "--output=$lab/source.tar" --prefix=upstream/ $pin src/main/native
    if ($LASTEXITCODE -ne 0) {throw 'Failed to archive Libbulletjme 23.2.0'}
    & tar.exe -xf "$lab/source.tar" -C $lab
    if ($LASTEXITCODE -ne 0) {throw 'Archive extraction failed'}
    & git -C $root apply --directory=build/rotary-api-lab/upstream "$root/../Spark-Core/tools/native/libbulletjme-compound-contact-tolerance.patch"
    if ($LASTEXITCODE -ne 0) {throw 'Contact patch failed'}
    $files=@(Get-ChildItem -LiteralPath $src -Filter '*.cpp' -File -Recurse | Sort-Object FullName)
    $objects=@($files | ForEach-Object { $_.BaseName+'.obj' })
    if (($objects | Sort-Object -Unique).Count -ne $objects.Count) {throw 'Duplicate objects'}
    [IO.File]::WriteAllLines("$lab/compile.rsp",[string[]]($files | ForEach-Object {'"'+$_.FullName+'"'}),[Text.Encoding]::Default)
    Push-Location "$lab/obj"
    try {
        & cl.exe @flags /MP6 @includes "@$lab/compile.rsp"
        if ($LASTEXITCODE -ne 0) {throw 'Libbulletjme compilation failed'}
        [IO.File]::WriteAllLines("$lab/objects.rsp",[string[]]$objects,[Text.Encoding]::Default)
    } finally { Pop-Location }
}
if ($BaseOnly) { return }
Push-Location "$lab/obj"
try {
    & "$jdk/bin/javac.exe" -proc:none -encoding UTF-8 -h "$lab" -cp "$SparkJar" -d "$lab/classes" "$PSScriptRoot/RotaryGraph.java" "$PSScriptRoot/RearDrive.java" "$PSScriptRoot/Demo.java" "$PSScriptRoot/MeshProbe.java"
    if ($LASTEXITCODE -ne 0) {throw 'Demo compilation failed'}
    & cl.exe @flags /utf-8 /std:c++17 @includes "/I$lab" "$PSScriptRoot/RotaryBridge.cpp"
    if ($LASTEXITCODE -ne 0) {throw 'Solver extension compilation failed'}
    & link.exe /nologo /DLL "/OUT:$lab/rotary-lab.dll" ws2_32.lib RotaryBridge.obj "@$lab/objects.rsp"
    if ($LASTEXITCODE -ne 0) {throw 'Link failed'}
    & "$jdk/bin/java.exe" -ea -cp "$lab/classes;$SparkJar" lab.Demo "$lab/rotary-lab.dll"
    if ($LASTEXITCODE -ne 0) {throw 'Demo failed'}
} finally {Pop-Location}
