# Core implementation. The ASCII launcher reads this file explicitly as UTF-8.
[CmdletBinding()]
param(
    [string]$JarPath = "",
    [string]$LibDir = "",
    [string]$JdkHome = $env:ASCIIRENDERER_JDK25_HOME,
    [string]$WixBin = $env:ASCIIRENDERER_WIX_BIN,
    [string]$AppVersion = "1.0.0",
    [switch]$SkipBuild,
    [switch]$SkipInstaller
)

$ErrorActionPreference = "Stop"

$appName = "ASCIIRenderer"
$mainClass = "top.aaachang.asciirenderer.Main"
$vendor = "AaaCh4nG"
$description = "Render video files as pure ASCII art"

function Resolve-MavenCommand {
    if (-not [string]::IsNullOrWhiteSpace($env:ASCIIRENDERER_MVN)) {
        $configured = $env:ASCIIRENDERER_MVN
        if (Test-Path -LiteralPath $configured) {
            return (Resolve-Path -LiteralPath $configured).Path
        }
        $configuredCommand = Get-Command $configured -ErrorAction SilentlyContinue
        if ($configuredCommand) {
            return $configuredCommand.Source
        }
        throw "ASCIIRENDERER_MVN 指定的 Maven 不存在：$configured"
    }
    foreach ($name in @("mvn.cmd", "mvn")) {
        $found = Get-Command $name -ErrorAction SilentlyContinue
        if ($found) {
            return $found.Source
        }
    }
    $wrapperRoot = Join-Path $env:USERPROFILE ".m2\wrapper\dists"
    if (Test-Path -LiteralPath $wrapperRoot) {
        $wrapped = Get-ChildItem -LiteralPath $wrapperRoot -Recurse -Filter "mvn.cmd" -File -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending |
            Select-Object -First 1
        if ($wrapped) {
            return $wrapped.FullName
        }
    }
    return $null
}

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ([string]::IsNullOrWhiteSpace($JdkHome)) {
    $jpackageCommand = Get-Command "jpackage.exe" -ErrorAction SilentlyContinue
    if ($jpackageCommand) {
        $JdkHome = Split-Path -Parent (
            Split-Path -Parent $jpackageCommand.Source
        )
    }
}
if ([string]::IsNullOrWhiteSpace($JdkHome)) {
    throw "请通过 -JdkHome 或 ASCIIRENDERER_JDK25_HOME 指定 JDK 25。"
}
$JdkHome = (Resolve-Path -LiteralPath $JdkHome).Path

if (-not $SkipBuild) {
    $maven = Resolve-MavenCommand
    if ([string]::IsNullOrWhiteSpace($maven)) {
        throw "未找到 Maven。请安装 Maven 或用 ASCIIRENDERER_MVN 指定 mvn.cmd 路径，或使用 -SkipBuild 跳过构建。"
    }
    Write-Host "使用 Maven 构建 jar 与运行时依赖：$maven"
    $previousJavaHome = $env:JAVA_HOME
    $env:JAVA_HOME = $JdkHome
    try {
        & $maven -f (Join-Path $repoRoot "pom.xml") clean package
        if ($LASTEXITCODE -ne 0) {
            throw "Maven 构建失败，退出码：$LASTEXITCODE"
        }
    } finally {
        $env:JAVA_HOME = $previousJavaHome
    }
}

if ([string]::IsNullOrWhiteSpace($JarPath)) {
    $JarPath = Join-Path $repoRoot "target\ASCIIRenderer-1.0-SNAPSHOT.jar"
}
if (-not (Test-Path -LiteralPath $JarPath)) {
    throw "未找到 jar：$JarPath。请先执行 mvn package，或不要使用 -SkipBuild。"
}
$JarPath = (Resolve-Path -LiteralPath $JarPath).Path
$jarDirectory = Split-Path -Parent $JarPath
$jarName = Split-Path -Leaf $JarPath
if ([string]::IsNullOrWhiteSpace($LibDir)) {
    $LibDir = Join-Path $repoRoot "target\lib"
}
if (-not (Test-Path -LiteralPath $LibDir)) {
    throw "未找到依赖目录：$LibDir。请先执行 mvn package 生成 jar 与运行时依赖。"
}
$LibDir = (Resolve-Path -LiteralPath $LibDir).Path
$iconPath = Join-Path $PSScriptRoot "ico.ico"
if (-not (Test-Path -LiteralPath $iconPath)) {
    throw "未找到程序图标：$iconPath"
}

$jlink = Join-Path $JdkHome "bin\jlink.exe"
$jpackage = Join-Path $JdkHome "bin\jpackage.exe"
$releaseFile = Join-Path $JdkHome "release"
foreach ($required in @($jlink, $jpackage, $releaseFile)) {
    if (-not (Test-Path -LiteralPath $required)) {
        throw "JDK 25 不完整，缺少：$required"
    }
}

$releaseText = Get-Content -Raw -LiteralPath $releaseFile
if ($releaseText -notmatch 'JAVA_VERSION="25(?:\.|")') {
    throw "构建工件为 Java 25 字节码，必须使用 JDK 25 打包：$JdkHome"
}

$dependencyJars = @(Get-ChildItem -LiteralPath $LibDir -Filter "*.jar" -File)
if ($dependencyJars.Count -eq 0) {
    throw "依赖目录中没有 jar：$LibDir。请先执行 mvn package 生成运行时依赖。"
}

$distRoot = Join-Path $repoRoot "dist"
$appImageParent = Join-Path $distRoot "app-image"
$appImage = Join-Path $appImageParent $appName
New-Item -ItemType Directory -Path $appImageParent -Force | Out-Null
if (Test-Path -LiteralPath $appImage) {
    $resolvedOutput = (Resolve-Path -LiteralPath $appImage).Path
    $resolvedParent = (Resolve-Path -LiteralPath $appImageParent).Path
    if (-not $resolvedOutput.StartsWith(
            $resolvedParent + [IO.Path]::DirectorySeparatorChar
    )) {
        throw "拒绝清理非 dist/app-image 下的路径：$resolvedOutput"
    }
    Remove-Item -LiteralPath $resolvedOutput -Recurse -Force
}

$buildRoot = Join-Path $env:TEMP (
    "asciirenderer-package-" + [Guid]::NewGuid().ToString("N")
)
$runtimeImage = Join-Path $buildRoot "runtime"
$inputDir = Join-Path $buildRoot "input"
New-Item -ItemType Directory -Path $inputDir | Out-Null
Copy-Item -LiteralPath $JarPath -Destination $inputDir
foreach ($dependencyJar in $dependencyJars) {
    Copy-Item -LiteralPath $dependencyJar.FullName -Destination $inputDir
}

try {
    Write-Host "生成最小 Java 25 运行时..."
    & $jlink `
        --add-modules java.base,java.desktop,java.logging `
        --strip-debug `
        --no-man-pages `
        --no-header-files `
        --compress=zip-6 `
        --output $runtimeImage
    if ($LASTEXITCODE -ne 0) {
        throw "jlink 失败，退出码：$LASTEXITCODE"
    }

    Write-Host "生成可双击运行的 app-image..."
    $appImageArguments = @(
        "--type", "app-image",
        "--name", $appName,
        "--app-version", $AppVersion,
        "--vendor", $vendor,
        "--description", $description,
        "--input", $inputDir,
        "--main-jar", $jarName,
        "--main-class", $mainClass,
        "--runtime-image", $runtimeImage,
        "--java-options", "--enable-native-access=ALL-UNNAMED",
        "--dest", $appImageParent
    )
    if (Test-Path -LiteralPath $iconPath) {
        $appImageArguments += @("--icon", $iconPath)
    }
    & $jpackage @appImageArguments
    if ($LASTEXITCODE -ne 0) {
        throw "jpackage app-image 失败，退出码：$LASTEXITCODE"
    }

    if ($SkipInstaller) {
        Write-Host "已跳过安装版生成。"
        return
    }

    if ([string]::IsNullOrWhiteSpace($WixBin)) {
        $wixCommand = Get-Command "wix.exe" -ErrorAction SilentlyContinue
        if ($wixCommand) {
            $WixBin = Split-Path -Parent $wixCommand.Source
        } elseif (Test-Path -LiteralPath "C:\Program Files\WiX Toolset v7.0\bin") {
            $WixBin = "C:\Program Files\WiX Toolset v7.0\bin"
        }
    }
    $wixExe = if ([string]::IsNullOrWhiteSpace($WixBin)) {
        ""
    } else {
        Join-Path $WixBin "wix.exe"
    }
    if ([string]::IsNullOrWhiteSpace($WixBin) -or -not (Test-Path -LiteralPath $wixExe)) {
        throw "未找到 WiX 7。请通过 -WixBin 或 ASCIIRENDERER_WIX_BIN 指定 bin 目录。"
    }
    $WixBin = (Resolve-Path -LiteralPath $WixBin).Path
    $env:PATH = $WixBin + ";" + $env:PATH

    $installerDirectory = Join-Path $distRoot "installer"
    New-Item -ItemType Directory -Path $installerDirectory -Force | Out-Null
    $installerExe = Join-Path $installerDirectory "$appName-$AppVersion.exe"
    if (Test-Path -LiteralPath $installerExe) {
        Remove-Item -LiteralPath $installerExe -Force
    }
    Write-Host "调用 WiX 生成 Windows 安装 EXE..."
    $installerArguments = @(
        "--type", "exe",
        "--name", $appName,
        "--app-version", $AppVersion,
        "--app-image", $appImage,
        "--dest", $installerDirectory,
        "--win-menu",
        "--win-shortcut",
        "--win-dir-chooser",
        "--win-per-user-install",
        "--install-dir", $appName
    )
    if (Test-Path -LiteralPath $iconPath) {
        $installerArguments += @("--icon", $iconPath)
    }
    & $jpackage @installerArguments
    if ($LASTEXITCODE -ne 0) {
        throw @"
jpackage 安装版生成失败，退出码：$LASTEXITCODE
如果日志包含 WiX7015，请先自行审阅并接受 WiX 7 OSMF EULA：
  & "$WixBin\wix.exe" eula accept wix7
"@
    }

    Write-Host "安装包：$installerExe"
} finally {
    if (Test-Path -LiteralPath $buildRoot) {
        Write-Host "清理临时运行时：$buildRoot"
        try {
            [System.IO.Directory]::Delete($buildRoot, $true)
        } catch {
            Write-Warning "临时运行时未能完全清理：$buildRoot"
        }
    }
}

$portableExe = Join-Path $appImage "$appName.exe"
Write-Host "可双击运行：$portableExe"
