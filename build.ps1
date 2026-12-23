# 编译 JinkraTabSlim，成品在 dist。需要 JDK 25 以上；依赖放在 libs，见 README.md
param([string]$Libs = "$PSScriptRoot\libs", [string]$Jdk = $env:JAVA_HOME)
$ErrorActionPreference = 'Stop'; $name = 'JinkraTabSlim'
if (-not $Jdk -or -not (Test-Path "$Jdk\bin\javac.exe")) { throw '找不到 JDK，请用 -Jdk 指定 JDK 25 以上的文件夹' }
function Find([string[]]$names) { foreach ($n in $names) { $f = Get-ChildItem $Libs -Filter $n | Select-Object -First 1; if (-not $f) { throw "libs 里缺少 $n" }; $f.FullName } }
$cp = Find 'velocity-4*.jar', 'TAB*.jar', 'VelocityScoreboardAPI*.jar'
$tmp = Join-Path $env:TEMP "$name-$PID"; [void](New-Item -ItemType Directory "$tmp\out", "$PSScriptRoot\dist" -Force)
try {
    # 写进参数文件，免得命令行太长；里面的反斜杠要写成斜杠
    $java = Get-ChildItem "$PSScriptRoot\src" -Recurse -Filter *.java | ForEach-Object { "`"$($_.FullName)`"" }
    $line = "--release 21 -proc:none -nowarn -encoding UTF-8 -cp `"$($cp -join ';')`" -d `"$tmp\out`" $java" -replace '\\', '/'
    [IO.File]::WriteAllText("$tmp\args.txt", $line, (New-Object Text.UTF8Encoding $false))
    & "$Jdk\bin\javac.exe" "@$tmp\args.txt"; if ($LASTEXITCODE) { throw '编译失败' }
    Copy-Item "$PSScriptRoot\resources\*" "$tmp\out"
    & "$Jdk\bin\jar.exe" --create --file "$PSScriptRoot\dist\$name.jar" -C "$tmp\out" .; if ($LASTEXITCODE) { throw '打包失败' }
} finally { Remove-Item $tmp -Recurse -Force }
"已生成 dist\$name.jar"
