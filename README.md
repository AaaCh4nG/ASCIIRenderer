# ASCIIRenderer

把任意常见格式的视频实时渲染成**纯 ASCII 字符画**的 Swing 桌面应用。

- 解码：JavaCV 1.5.11 + FFmpeg 7.1（支持 MP4 / MOV / MKV / AVI / WebM / FLV / GIF 等 FFmpeg 可解码的格式）
- 渲染：每个字符格对源画面做多点采样，再按亮度映射到可打印 ASCII 字符（`0x20`–`0x7E`）
- 界面：Swing + FlatLaf 深色主题，支持拖放、时间轴拖动定位、实时调参、键盘快捷键
- 说明：本工具专注 ASCII 画面渲染，**不播放音轨**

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

打开指定视频（程序启动后会自动播放）：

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

- 点击右上角「打开视频」，或把视频文件直接**拖进窗口**，或按 `Ctrl+O`
- 加载成功后自动播放；点击画面或底部「播放 / 暂停」按钮控制播放
- 拖动时间轴定位到任意时间点（基于 `FFmpegFrameGrabber#setVideoTimestamp` 的帧精确 seek）
- 右侧面板可实时调整：
  - **字符列数**：40–220 列（行数按视频宽高比自动计算）
  - **字符集**：Classic 10 级、Extended 70 级、Minimal 5 级、Binary 3 级
  - **配色**：原色（保留视频色彩）、荧光绿 Matrix、琥珀 Amber、黑白 Mono
  - **亮度 / 对比度**：实时重新映射字符密度
  - **反相显示**：明暗对调
- 底部时间轴旁可开关「循环播放」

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
│   ├── CharsetPreset.java        # ASCII 字符集（全部为可打印 ASCII）
│   ├── Palette.java              # 配色方案
│   ├── RenderSettings.java       # 渲染参数快照
│   ├── VideoInfo.java            # 视频元数据
│   └── PlayerEngine.java         # 单线程解码/节拍/seek 引擎，FFmpeg 仅在此使用
└── ui/
    ├── MainFrame.java            # 主窗口、控制栏、侧边栏、快捷键、拖放
    ├── AsciiCanvas.java          # ASCII 画面绘制 + 空状态/加载/结束提示
    ├── PillButton.java           # 胶囊按钮
    ├── RoundedPanel.java         # 圆角面板
    └── Theme.java                # 配色与字体
src/test/java/...                 # AsciiConverter / CharsetPreset 单元测试
```

## 实现要点

- **线程模型**：`PlayerEngine` 独占一个后台线程持有 `FFmpegFrameGrabber`，UI 通过无锁命令队列发送打开/播放/暂停/seek/调参指令；回调到 EDT 时使用帧合并（只保留最新一帧），避免解码速度高于绘制速度时事件队列堆积。
- **节拍控制**：播放时使用视频帧时间戳（微秒）对齐 `System.nanoTime()`；没有音频时钟，画面按自身时间戳匀速推进。等待下一帧的间隙也会响应暂停、seek、调参等命令。
- **帧精确 seek**：`setVideoTimestamp()` 内部会从关键帧解码到目标时间；随后 `grabImage()` 返回目标帧。
- **显示管线**：`Java2DFrameConverter` 复用内部图像缓冲，所有解码/转换只在引擎线程进行；暂停时不会解码新帧，因此调参后会直接基于当前缓冲重新生成 ASCII 帧，无需每帧克隆整张位图（4K 视频下也能减少大量内存分配）。
- **字符绘制**：`AsciiCanvas` 使用真实等宽字体逐字符 `drawChars` 绘制（不做位图近似），并按字体度量自适应计算字号、基线与网格比例，因此字符始终是真正的 ASCII 字形。
- **跨平台**：配置了 Windows / Linux / macOS 的 Maven profile，自动选择对应的 JavaCPP/FFmpeg 原生库 classifier。

## 常见问题

- **提示「无法加载 FFmpeg 原生库」**：通常是 Maven 依赖未下载完整。执行 `mvn -U clean compile` 后重试；若使用代理，请检查 Maven `settings.xml`。
- **某些格式打不开**：取决于 FFmpeg 的解码支持；可先用 FFmpeg 转为 H.264 MP4 再试。
- **首次启动较慢**：JavaCPP 会把原生库解压到临时目录，之后启动会快很多。
