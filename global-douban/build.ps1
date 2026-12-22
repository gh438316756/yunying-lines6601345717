$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$sdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$buildTools = Join-Path $sdkRoot 'build-tools\36.0.0'
$androidJar = Join-Path $sdkRoot 'platforms\android-36\android.jar'
$apiJar = $env:CATVOD_API_JAR
if (-not $apiJar -or -not (Test-Path -LiteralPath $apiJar)) { throw 'Set CATVOD_API_JAR to the matching CatVod catvod-api.jar.' }
$classes = Join-Path $PSScriptRoot 'build\classes'
$dex = Join-Path $PSScriptRoot 'build\dex'
New-Item -ItemType Directory -Force -Path $classes, $dex | Out-Null
& javac -nowarn -encoding UTF-8 --release 8 -cp "$androidJar;$apiJar" -d $classes (Join-Path $PSScriptRoot 'GlobalDouban.java')
if ($LASTEXITCODE -ne 0) { throw "javac failed with exit code $LASTEXITCODE" }
$classFiles = Get-ChildItem -LiteralPath (Join-Path $classes 'com\github\catvod\spider') -Filter '*.class' | ForEach-Object { $_.FullName }
& (Join-Path $buildTools 'd8.bat') --min-api 24 --lib $androidJar --output $dex $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed with exit code $LASTEXITCODE" }
$dexFile = Join-Path $dex 'classes.dex'
$jarFile = Join-Path $repoRoot 'global-douban.jar'
py -c "import pathlib,zipfile; z=zipfile.ZipFile(r'$jarFile','w',zipfile.ZIP_DEFLATED); z.write(r'$dexFile','classes.dex'); z.writestr('META-INF/MANIFEST.MF','Manifest-Version: 1.0\r\n'); z.close()"
if ($LASTEXITCODE -ne 0) { throw "jar packaging failed with exit code $LASTEXITCODE" }
py (Join-Path $PSScriptRoot 'update_line.py')
if ($LASTEXITCODE -ne 0) { throw "line update failed with exit code $LASTEXITCODE" }
