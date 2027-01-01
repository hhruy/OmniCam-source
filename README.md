# 全能相机 OmniCam（Android）

一个用 Kotlin + CameraX 编写的安卓相机 App，包含你要求的全部功能：

| 功能 | 说明 |
| --- | --- |
| 基础拍照 | 前后摄像头切换、闪光灯开关、预览、保存到相册 |
| 滤镜 | 原图 / 黑白 / 复古 / 冷色 / 暖色 / 高对比，以及两个 3D LUT 滤镜：**Apple Log 2**（65³）、**小米·繁华如梦**（32³） |
| 水印 | 可开关的时间水印 + 自定义文字水印 |
| 扫码相机 | ML Kit 识别二维码、Code128/39/93、EAN/UPC、DataMatrix、PDF417；识别后可复制、打开链接、继续扫描 |
| 文档扫描 | ML Kit Document Scanner：自动识别文档边缘并裁正，多页扫描，页面存相册、PDF 存下载文件夹 |

## 环境要求

- Android Studio（推荐 Ladybug 2024.2 或更新版本）
- JDK 17（用 Android Studio 自带的 JBR 即可）
- Android SDK 34（首次同步时 Android Studio 会提示安装）
- 手机系统 Android 10（API 29）及以上

## 用 GitHub 云端编译出 APK（推荐，不用装 Android Studio）

工程已内置 GitHub Actions 工作流 `.github/workflows/build-apk.yml`，推送代码后自动编译出 APK：

1. 在 GitHub 新建一个仓库（可以是私有仓库）。
2. 解压 `OmniCam-source.zip`，把**解压出来的 OmniCam 目录里的全部内容**推送到仓库根目录：
   ```bash
   cd OmniCam
   git init
   git add .
   git commit -m "first commit"
   git branch -M main
   git remote add origin https://github.com/你的用户名/你的仓库.git
   git push -u origin main
   ```
3. 打开仓库的 **Actions** 页面，等待 "Build APK" 工作流跑完（约 3~5 分钟）。
4. 点进这次运行，在页面底部 **Artifacts** 里下载 `OmniCam-apk`，解压后就是 `OmniCam.apk`，传到手机上安装即可（这是调试签名的 APK，可以直接安装）。
5. 可选：给仓库打一个 `v` 开头的标签（如 `v1.0`）并推送，工作流会自动创建一个 Release，并把 `OmniCam.apk` 作为附件上传，方便直接下载：
   ```bash
   git tag v1.0
   git push origin v1.0
   ```

> 说明：云端编译使用 Gradle 官方 action 直接安装 Gradle 8.7，不依赖 `gradle-wrapper.jar`，所以推送后开箱即用。第一次运行会自动下载依赖，耗时稍长属正常。

## 如何用 Android Studio 编译运行

1. 用 Android Studio 打开 `OmniCam` 目录（**Open** → 选择 `OmniCam` 文件夹）。
2. 首次同步前，如果工程里缺少 `gradle/wrapper/gradle-wrapper.jar`（本工程生成时所在机器无网络，所以没有携带该二进制文件），在工程根目录运行一次：
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\setup-wrapper.ps1
   ```
   脚本会从 Gradle 官方仓库下载 8.7 版的 `gradle-wrapper.jar`。
   （也可以联网后在 Android Studio 终端里执行 `gradle wrapper` 生成。）
3. 等待 Gradle Sync 自动下载依赖（CameraX、ML Kit 等）。
4. 连接手机（开启 USB 调试）或启动模拟器，点击 **Run ▶**。
   模拟器一般没有摄像头，建议用真机。

命令行构建（可选）：

```powershell
.\gradlew.bat assembleDebug
# 产物：app\build\outputs\apk\debug\app-debug.apk
```

## 使用说明

- **拍照**：打开底部“拍照”模式，点白色圆形快门；`滤镜`、`水印` 按钮在拍照后处理并保存。
- **扫码**：切到“扫码”模式，把二维码/条形码放进白色方框；识别后弹窗显示内容，可复制或打开链接。
- **文档**：切到“文档”模式，点“扫描”，按提示拍摄文档页面；可多页，结束后页面自动存相册，PDF 存到 `Download/OmniCam`。
- **照片保存位置**：`Pictures/OmniCam`。
- 左下角缩略图显示最近一张照片，点击可打开查看。

## 项目结构

```
OmniCam/
├─ app/
│  ├─ build.gradle.kts              # 依赖与构建配置
│  └─ src/main/
│     ├─ AndroidManifest.xml
│     ├─ java/com/example/omnicam/
│     │  ├─ MainActivity.kt         # 相机控制、模式切换、扫码弹窗、文档扫描
│     │  ├─ ImageProcessor.kt       # 滤镜、水印、保存相册/下载
│     │  ├─ Lut3D.kt                # .cube 3D LUT 解析与加载缓存
│     │  └─ BarcodeAnalyzer.kt      # ML Kit 条码识别分析器
│     ├─ assets/luts/               # apple_log2.cube、mi_fanhua.cube（3D LUT 滤镜文件）
│     └─ res/
│        ├─ layout/activity_main.xml
│        ├─ drawable/…              # 按钮/取景框
│        ├─ mipmap-…dpi/            # 应用图标（各分辨率 PNG）
│        ├─ mipmap-anydpi-v26/      # 自适应图标配置
│        └─ values/…                # 字符串、主题、颜色
├─ .github/workflows/build-apk.yml  # GitHub Actions：推送自动编译 APK
├─ gradle/wrapper/gradle-wrapper.properties
├─ gradlew / gradlew.bat
├─ setup-wrapper.ps1                # 下载缺失的 gradle-wrapper.jar
├─ build.gradle.kts / settings.gradle.kts / gradle.properties
└─ README.md
```

## 依赖版本

- Android Gradle Plugin 8.5.2，Gradle 8.7，Kotlin 1.9.24，compileSdk/targetSdk 34
- CameraX 1.3.4
- ML Kit 条码识别 17.2.0（内置模型，离线可用）
- ML Kit 文档扫描 `play-services-mlkit-document-scanner:16.0.0-beta1`

## 注意事项 / 已知限制

1. **文档扫描依赖 Google Play 服务**：ML Kit Document Scanner 需要设备上有 Google Play 服务。没有 GMS 的国产机型上扫描界面无法启动，App 会自动退回普通拍照保存，不会崩溃。
2. **滤镜和水印是拍照后处理**，不实时显示在预览画面上。
   - 两个 LUT 滤镜（Apple Log 2 / 小米·繁华如梦）会在拍照后按像素做三线性插值。首次选择某个 LUT 时需要解析 .cube 文件（Apple 的 65³ 文件约 12MB，首次可能慢 1~3 秒），之后会缓存。LUT 文件会让 APK 体积增加几 MB。
   - Apple Log 2 是给 Apple Log 素材转 Rec.709 用的 LUT，直接套在普通照片上颜色会明显变化，属于正常现象。
3. 扫码识别在“扫码”模式下运行；同一结果不会重复弹窗，关闭弹窗后自动继续识别。
4. 首次构建依赖需要联网下载（本工程生成环境没有 Android SDK 且无法联网，因此**尚未在本机实际编译验证**）。如果 Android Studio 报错，把报错信息发给我即可继续修复。

## 可以继续加的功能

- 实时滤镜预览
- 连拍 / 定时拍照 / 变焦手势
- 图片编辑（裁剪、旋转）
- 扫码历史记录
