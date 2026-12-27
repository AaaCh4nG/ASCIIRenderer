# Windows 打包

该目录包含 Windows 可分发版本的构建脚本，打包时使用本目录下的程序图标 `ico.ico`（便携版 exe、安装程序以及应用窗口 / 任务栏图标统一使用该图标）。

`package-windows.ps1` 是兼容 Windows PowerShell 5.1 的 ASCII 启动器。
实际打包逻辑位于 `package-windows.core.ps1`，启动器会显式按 UTF-8
读取核心脚本。

## 构建工具

构建机需要：

- JDK 25，建议通过 `ASCIIRENDERER_JDK25_HOME` 指定。
- Maven（用于自动构建 jar 和 `target/lib` 运行时依赖；默认使用 PATH 中的
  `mvn`，找不到时自动使用 `%USERPROFILE%\.m2\wrapper\dists` 下缓存的 Maven，
  也可以用 `ASCIIRENDERER_MVN` 指定 `mvn.cmd` 路径）。
- WiX Toolset 7，建议通过 `ASCIIRENDERER_WIX_BIN` 指定其 `bin` 目录。

终端用户不需要安装 JDK。

WiX 7 首次使用要求接受 OSMF EULA。使用前应自行审阅许可条款：

```powershell
& "C:\Program Files\WiX Toolset v7.0\bin\wix.exe" eula accept wix7
```

## 构建

一条命令完成 Maven 构建 jar、jlink、jpackage 与 WiX 安装包：

```powershell
$env:ASCIIRENDERER_JDK25_HOME = "C:\path\to\jdk-25"
$env:ASCIIRENDERER_WIX_BIN = "C:\Program Files\WiX Toolset v7.0\bin"

.\packaging\package-windows.ps1
```

仅生成免安装便携版：

```powershell
.\packaging\package-windows.ps1 -SkipInstaller
```

已有最新 `target/ASCIIRenderer-1.0-SNAPSHOT.jar` 和 `target/lib` 时，可跳过
Maven 构建直接打包：

```powershell
.\packaging\package-windows.ps1 -SkipBuild
```

## 输出

- 便携版：`dist/app-image/ASCIIRenderer/ASCIIRenderer.exe`
- 安装版：`dist/installer/ASCIIRenderer-1.0.0.exe`

脚本执行以下步骤：

1. 自动调用 Maven 执行 `clean package`，生成 `target/ASCIIRenderer-1.0-SNAPSHOT.jar` 与 `target/lib` 运行时依赖（`-SkipBuild` 可跳过）。
2. 校验 jar、运行时依赖和 JDK 25。
3. 将主 jar 与依赖 jar 平铺到临时输入目录，供 `jpackage` 放入 `app/`。
4. 使用 `jlink` 创建仅包含 `java.base`、`java.desktop`、`java.logging` 的最小运行时。
5. 使用 `jpackage` 生成带私有运行时的 `app-image`。
6. 使用 `jpackage` 调用 WiX 生成可安装 EXE。
7. 清理系统临时目录中的中间运行时，不在项目中保留完整 JDK。

应用内生成的命令行播放脚本会在脚本旁生成同名 `.ascr` 逐帧录制文件，并以相对路径
引用 `app/` 中的 jar 与 `runtime/bin/java.exe`；脚本与 `.ascr` 都只能保存在分发包
目录内，移动或复制时需要一起携带。
