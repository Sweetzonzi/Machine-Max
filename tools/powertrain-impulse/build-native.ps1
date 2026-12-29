# Build only the lab DLL. No files in Spark-Core, Libbulletjme or the runtime native directory are written.
param(
    [string]$Libbulletjme = (Join-Path $PSScriptRoot '../../../Libbulletjme'),
    [string]$Jdk = $env:JAVA_HOME,
    [string]$Spark = (Join-Path $PSScriptRoot '../../../Spark-Core')
)
$ErrorActionPreference = 'Stop'
$project = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$lab = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../build/axle-native'))
[IO.Directory]::CreateDirectory($lab) | Out-Null
$commit = 'f06cb29c87745558de04482e716a4aff7238807d'
$patch = (Resolve-Path "$Spark/tools/native/libbulletjme-compound-contact-tolerance.patch").Path
& git -C $Libbulletjme archive --format=tar "--output=$lab/axle.tar" --prefix=upstream/ $commit src/main/native
if ($LASTEXITCODE -ne 0) { throw 'Libbulletjme 23.2.0 is required.' }
& tar.exe -xf "$lab/axle.tar" -C $lab
if ($LASTEXITCODE -ne 0) { throw 'Failed to extract native sources.' }
& git -C $project apply --directory=build/axle-native/upstream $patch
if ($LASTEXITCODE -ne 0) { throw 'Failed to apply the Spark compound contact patch.' }
$src = Join-Path $lab 'upstream/src/main/native'
$solver = Join-Path $src 'bullet3/BulletDynamics/ConstraintSolver'
if (!(Test-Path -LiteralPath "$Jdk/include/jni.h")) { throw 'Set JAVA_HOME to a JDK 21 installation.' }
if (!(Get-Command cl.exe -ErrorAction SilentlyContinue)) {
    $vcvars = Get-ChildItem -Path "$env:ProgramFiles\Microsoft Visual Studio\*\*\VC\Auxiliary\Build\vcvars64.bat" |
        Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
    if (!$vcvars) { throw 'MSVC x64 is required.' }
    & cmd.exe /d /c "`"$vcvars`" >nul && set" | ForEach-Object {
        if ($_ -match '^([^=]+)=(.*)$') { [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process') }
    }
}

& git -C $project apply --directory=build/axle-native/upstream "$PSScriptRoot/axle-hooks.patch"
if ($LASTEXITCODE -ne 0) { throw 'Failed to apply the axle probe hooks.' }
Copy-Item -LiteralPath "$PSScriptRoot/AxleRows.inl" -Destination $solver -Force
$files = @(Get-ChildItem -LiteralPath $src -Filter '*.cpp' -File -Recurse | ForEach-Object { $_.FullName })
$objects = @($files | ForEach-Object { [IO.Path]::GetFileNameWithoutExtension($_) + '.obj' })
if (($objects | Sort-Object -Unique).Count -ne $objects.Count) { throw 'Duplicate native object names.' }
Push-Location -LiteralPath $lab
try {
    [IO.File]::WriteAllLines("$lab/input.rsp", [string[]]($files | ForEach-Object { '"' + $_ + '"' }), [Text.Encoding]::Default)
    $includes = @("$Jdk/include", "$Jdk/include/win32", $solver, $PSScriptRoot, "$src/bullet3",
        "$src/bullet3/LinearMath", "$src/bullet3/BulletDynamics/Featherstone", "$src/glue",
        "$src/v-hacd/inc", "$src/v-hacd/public") | ForEach-Object { "/I$_" }
    & cl.exe /nologo /c /MP6 /EHsc /O2 /Ob3 /MT /DNDEBUG /DBT_USE_DOUBLE_PRECISION /DWIN32 $includes '@input.rsp'
    if ($LASTEXITCODE -ne 0) { throw 'Native compilation failed.' }
    & link.exe /nologo /DLL /OUT:axle-probe.dll ws2_32.lib $objects
    if ($LASTEXITCODE -ne 0) { throw 'Native link failed.' }
    Write-Output "$lab\axle-probe.dll"
} finally {
    Pop-Location
}
