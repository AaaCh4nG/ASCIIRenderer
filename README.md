# ASCIIRenderer

把任意常见格式的视频实时渲染成**纯 ASCII 字符画**的 Swing 桌面应用。

- 解码：JavaCV 1.5.11 + FFmpeg 7.1（支持 MP4 / MOV / MKV / AVI / WebM / FLV / GIF 等 FFmpeg 可解码的格式）
- 渲染：每个字符格对源画面做多点采样，再按亮度映射到可打印 ASCII 字符（`0x20`–`0x7E`）
- 界面：Swing + FlatLaf 深色主题，支持拖放、时间轴拖动定位、实时调参、键盘快捷键
- 说明：应用内播放与导出视频都会保留原视频音频；命令行脚本为纯画面播放

## 环境

- JDK 25（与 `pom.xml` 中的 `maven.compiler.release=25` 一致）
- Maven 3.9+
- 首次构建需要联网下载依赖；`ffmpeg` 原生库体积较大（约几十 MB，按当前系统只下载对应平台）

## 运行

### 在 IntelliJ IDEA 中

1. 用 IDEA 打开项目根目录，等待 Maven 自动导入（或在 `pom.xml` 上右键 → Maven → Reload Project）。
2. 运行主类 `top.aaachang.asciirenderer.Main`。
3. 也可以用 IDEA 的 Maven 面板执行 `exec:java`，或在 Run Configuration 的 Program arguments 里填入视频路径。

### 命令行

```bash
mvn clean compile
mvn exec:java
```

打开指定视频（程序启动后会自动播放；可同时传入多个文件并建立播放列表）：

```bash
mvn exec:java "-Dexec.args=D:\videos\demo.mp4"
```

Linux / macOS：

```bash
mvn exec:java -Dexec.args="/home/me/videos/demo.mp4"
```

运行单元测试：

```bash
mvn test
```

> 原生 FFmpeg 库的平台（Windows x64、Linux x64/arm64、macOS Intel/Apple Silicon）由 `pom.xml` 中的 Maven profile 自动选择。默认值是 `windows-x86_64`。

## 使用方式

- 点击右上角「打开视频」（可在对话框中**多选**），或把**一个或多个**视频文件直接**拖进窗口**，或按 `Ctrl+O`
- 导入多个文件后左侧会显示「播放列表」面板，点击列表中的任意视频即可切换播放；当前播放项会高亮显示
- 每个视频独立保存自己的画面设置：切换视频时当前设置会随视频保存，切回时自动恢复对应视频的参数
- 切换视频时会保存当前视频的播放进度并暂停当前播放；切回该视频时停留在保存的进度位置并保持暂停，点击播放即可从该处继续
- 首次打开/拖入文件时会自动播放所选中的第一个文件，其余文件追加到播放列表（自动去重）；之后在播放列表切换视频不会自动开始播放
- 首次加载成功后自动播放（有音频的视频会同步播放声音）；切换视频后保持暂停，点击画面或底部「播放 / 暂停」按钮控制播放
- 拖动时间轴定位到任意时间点（基于 `FFmpegFrameGrabber#setVideoTimestamp` 的帧精确 seek），拖动过程中画面实时跟随更新
- 右侧面板可实时调整：
  - **字符列数**：40–220 列（行数按视频宽高比与字符宽高比自动计算）
  - **字符宽高比**：0.30–0.80（默认 0.50），调整单个字符格的宽高比例
  - **画面方向**：正常 / 水平镜像 / 垂直翻转 / 旋转 180°
  - **字符集**：Classic 10 级、Extended 70 级、Minimal 5 级、Binary 3 级
  - **配色**：原色（保留视频色彩）、荧光绿 Matrix、琥珀 Amber、黑白 Mono
  - **亮度 / 对比度**：实时重新映射字符密度
  - **色相**：0°–360° 色相旋转
  - **饱和度**：0%–200%，0% 为灰度（原色配色下可见）
  - **边缘强化**：0%–100%，按 Sobel 边缘强度选择字符，越高越接近线稿效果
  - **反相显示**：明暗对调
  - **抖动处理**：Floyd–Steinberg 误差扩散，使明暗过渡更平滑
  - 侧栏顶部的「重置」按钮可将以上所有设置一键恢复默认值；内容超出高度时可滚动
- 底部右侧提供「音量」滑块（0%–100%），可实时调整应用内播放音量；仅影响试听，不改变导出视频中的音频
- 底部时间轴旁可开关「循环播放」
- 右上角「导出视频」：按当前画面设置把当前视频导出为视频文件（MP4 / MOV / MKV / AVI / WebM / GIF）
- 右上角「生成脚本」：按当前画面设置逐帧录制为离线录制文件 `.ascr` 并生成命令行播放脚本，执行后在终端中用 ASCII 字符重放（与软件内渲染一致，播放时不依赖原视频）
- 右上角「关于」：查看应用信息（由 AaaCh4nG 开发）

### 导出视频

- 点击「导出视频」，选择保存路径与格式（MP4、MOV、MKV、AVI、WebM、GIF）；确认后会弹出「导出设置」窗口，可调整视频码率与画面质量，导出过程带进度条并支持取消
- **视频码率**：默认 6 Mbps，可从预设（2 / 4 / 6 / 8 / 12 / 16 / 24 Mbps）选择或手动输入 0.1–100 Mbps；码率越低文件越小。GIF 格式不使用码率设置
- **画面质量**：省空间 / 标准（推荐）/ 高画质。通过调整编码器的量化范围控制画质与文件大小的取舍；高画质会保留更多细节并增大文件，低码率下可能超过目标码率。GIF 格式不使用质量设置
- 导出画面与画布一致：同样的字符集、配色、方向、边缘强化、抖动等设置，使用真实等宽字体绘制在深色背景上；在 YUV 色度平面上补偿 4:2:0 色度抽样损失（并轻微补偿亮度），避免导出后饱和度偏低发灰且不会像 RGB 提亮那样截断亮色；同时为 MP4 / MOV / MKV / WebM 写入 BT.601 有限范围色彩标签，避免播放器误按 BT.709 解码导致偏色
- 导出保留源视频的帧率与音轨（GIF 动图不支持音频）：MP4 / MOV / MKV 使用 AAC，WebM 使用 Opus，AVI 使用 PCM 16-bit

### 命令行脚本

- 点击「生成脚本」，Windows 会生成 `.bat` 文件，其他系统生成带可执行权限的 `.sh` 文件。应用会按当前画面设置把整个视频逐帧渲染并录制为脚本旁的同名 `.ascr` 文件（例如 `demo.bat` 对应 `demo.ascr`），过程带进度条并支持取消；取消或失败不会留下半成品文件。若已存在同名脚本或录制文件会先确认是否覆盖
- 录制文件保存每一帧的时间戳、字符格数、字符宽高比、帧率以及完整的字符与颜色数据：采用相对上一帧的增量编码（只记录发生变化的字符格）并做 GZIP 压缩。字符集、配色、亮度、对比度、色相、饱和度、边缘强化、抖动、方向、宽高比等画面设置都已烘焙进录制内容，因此脚本只包含启动 `TerminalPlayer` 和 `.ascr` 路径，不再引用原视频或设置参数
- 播放时完全按录制时的帧时间戳离屏重放，不需要原视频文件，也不需要再经过 FFmpeg 解码；请将脚本与同名 `.ascr` 保持在同一目录并一起移动或复制。修改画面设置后需要重新生成，届时会同时覆盖脚本和 `.ascr`
- 终端显示使用 24 位真彩色与光标归位原地重绘，每一行内的字符颜色随时变化，效果与软件内录制时的实时渲染一致
- 终端播放进入备用屏幕并在退出时恢复；每帧只归位光标、重绘各行并清除行尾与画面下方多余内容，不再每帧清空整屏，避免播放频闪。窗口宽度不足时会截断超出部分以避免换行，窗口高度不足时仅显示上部画面以避免滚动，建议放大或最大化终端窗口后执行以完整显示
- 播放过程中支持缩放：按住 `Ctrl` 滚动鼠标滚轮放大/缩小，字符大小改变而录制时的字符列数与画面细节保持不变。Windows Terminal 中使用终端自带的字体缩放（播放时会关闭备用滚轮模式，避免 Ctrl+滚轮被转成方向键）；经典控制台窗口直接调用控制台字体 API 缩放字体；`+` / `-` 键和 `0` 键在经典控制台窗口中可用（离线录制播放仅支持字体缩放）
- 在分发包（`dist/app-image/ASCIIRenderer`）中运行时，脚本使用相对路径引用分发包自带的 `runtime/bin/java`、`app/` 下的 jar 和脚本旁的 `.ascr`，不依赖本机 JDK、项目目录或 Maven 仓库；脚本与 `.ascr` 都只能保存在分发包目录内，整个分发包可复制到其他位置或其他机器直接运行
- 在开发环境（IDE / `target/classes`）中运行时，脚本回退为通过当前 Java 环境和项目 classpath 启动，并用绝对路径引用 `.ascr`；移动脚本或 `.ascr` 后需重新生成；终端窗口高度过小时仍建议放大窗口后重新执行
- 兼容性：旧版脚本仍可直接执行，`TerminalPlayer` 会识别并继续支持「视频路径 + 画面设置参数」的旧调用方式；新生成的脚本统一使用离线录制。命令行脚本始终为纯画面播放，不包含音频

### 快捷键

| 按键 | 功能 |
| --- | --- |
| `Space` | 播放 / 暂停 |
| `←` / `→` | 后退 / 前进 5 秒 |
| `↑` / `↓` | 字符列数 +4 / -4 |
| `Ctrl+O` | 打开视频 |
| `S` | 停止并回到开头 |
| `L` | 切换循环播放 |
| `I` | 切换反相显示 |

## 项目结构

```text
src/main/java/top/aaachang/asciirenderer/
├── Main.java                     # 入口：FlatLaf 主题 + 启动窗口
├── core/
│   ├── AsciiConverter.java       # 图像 → ASCII 网格（采样、亮度、配色）
│   ├── AsciiFrame.java           # 不可变的 ASCII 帧（字符 + 每格颜色）
│   ├── AsciiRecording.java       # 离线逐帧录制格式 .ascr 的增量编码读写（GZIP）
│   ├── AsciiRecordingExporter.java # 按当前设置将视频逐帧渲染录制为 .ascr
│   ├── CharsetPreset.java        # ASCII 字符集（全部为可打印 ASCII）
│   ├── Palette.java              # 配色方案
│   ├── RenderSettings.java       # 渲染参数快照
│   ├── RenderSettingsCodec.java  # 画面设置与命令行 key=value 参数互转
│   ├── AsciiVideoExporter.java   # 按当前设置将视频渲染并编码导出为视频文件（含音频）
│   ├── ExportOptions.java        # 导出码率与画面质量选项
│   ├── AudioPlayer.java          # 独立音频线程：FFmpeg 解码 + Java Sound 输出
│   ├── CommandScriptGenerator.java # 生成命令行播放脚本（引用 .ascr 录制，兼容旧视频脚本）
│   ├── VideoInfo.java            # 视频元数据
│   └── PlayerEngine.java         # 单线程解码/节拍/seek 引擎，驱动画面与音频
├── cli/
│   └── TerminalPlayer.java       # 无界面终端 ASCII 播放器（播放 .ascr 录制或旧脚本视频）
└── ui/
    ├── MainFrame.java            # 主窗口、控制栏、侧边栏、播放列表、导出/脚本/关于
    ├── AsciiCanvas.java          # ASCII 画面绘制 + 空状态/加载/结束提示
    ├── PillButton.java           # 胶囊按钮
    ├── RoundedPanel.java         # 圆角面板
    └── Theme.java                # 配色与字体
src/test/java/...                 # 转换器、字符集、设置编码、离线录制与脚本生成单元测试
```

## 实现要点

- **线程模型**：`PlayerEngine` 独占一个后台线程持有 `FFmpegFrameGrabber`，UI 通过无锁命令队列发送打开/播放/暂停/seek/调参指令；回调到 EDT 时使用帧合并（只保留最新一帧），避免解码速度高于绘制速度时事件队列堆积。
- **节拍控制**：播放时使用视频帧时间戳（微秒）对齐 `System.nanoTime()`；等待下一帧的间隙也会响应暂停、seek、调参等命令。
- **音频播放**：`AudioPlayer` 在独立后台线程用 FFmpeg 解码音频并通过 Java Sound `SourceDataLine` 输出；播放、暂停、seek、循环与切换视频时由 `PlayerEngine` 同步控制，不阻塞画面线程。
- **每视频状态**：界面按视频路径分别保存画面设置与播放进度；切换视频时保存当前设置与进度，切回时恢复设置并停留在保存位置暂停播放。
- **帧精确 seek**：`setVideoTimestamp()` 内部会从关键帧解码到目标时间；随后 `grabImage()` 返回目标帧。
- **显示管线**：`Java2DFrameConverter` 复用内部图像缓冲，所有解码/转换只在引擎线程进行；暂停时不会解码新帧，因此调参后会直接基于当前缓冲重新生成 ASCII 帧，无需每帧克隆整张位图（4K 视频下也能减少大量内存分配）。
- **字符绘制**：`AsciiCanvas` 使用真实等宽字体逐字符 `drawChars` 绘制（不做位图近似），并按字体度量自适应计算字号、基线与网格比例，因此字符始终是真正的 ASCII 字形。
- **跨平台**：配置了 Windows / Linux / macOS 的 Maven profile，自动选择对应的 JavaCPP/FFmpeg 原生库 classifier。

## Windows 打包

项目使用 `jlink` 裁剪最小运行时，`jpackage` 生成 app-image，并调用 WiX 7 生成安装包；脚本会自动调用 Maven 构建 jar 与 `target/lib`：

```powershell
$env:ASCIIRENDERER_JDK25_HOME = "C:\path\to\jdk-25"
.\packaging\package-windows.ps1
```

已有最新构建产物时可加 `-SkipBuild` 跳过 Maven，仅生成便携版时加 `-SkipInstaller`。

输出位于 `dist/`：

- 便携版：`dist/app-image/ASCIIRenderer/ASCIIRenderer.exe`（整个 `ASCIIRenderer` 目录即分发包）
- 安装版：`dist/installer/ASCIIRenderer-1.0.0.exe`

详见 [packaging/README.md](packaging/README.md)。`mvn package` 会在 `target/lib` 生成运行时依赖，并写入主 jar 的 `Class-Path` 清单。

## 常见问题

- **提示「无法加载 FFmpeg 原生库」**：通常是 Maven 依赖未下载完整。执行 `mvn -U clean compile` 后重试；若使用代理，请检查 Maven `settings.xml`。
- **某些格式打不开**：取决于 FFmpeg 的解码支持；可先用 FFmpeg 转为 H.264 MP4 再试。
- **首次启动较慢**：JavaCPP 会把原生库解压到临时目录，之后启动会快很多。
