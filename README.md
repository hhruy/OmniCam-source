# 全能相机 OmniCam（Android）

一个用 Kotlin + CameraX 编写的安卓相机 App（当前版本 1.2），包含基础拍照、滤镜 / 水印、视频录制、扫码和文档扫描。

## v1.2 新增

- **视频录制**：模式栏新增「视频」，点快门开始 / 停止录制（FHD，首次会申请录音权限，拒绝则录无声视频），保存到相册 `Movies/OmniCam`，录制时画面顶部显示 ● 计时。
- **曝光控制**：参数条新增「曝光」格，上下滑调曝光补偿（每档 0.5EV，范围由设备决定），再点一次归零；底部图标栏点曝光图标也可归零。
- **专业模式**：设置 → 专业模式，可手动 ISO、快门时间、对焦距离（Camera2 互操作，关闭自动曝光/AF；不支持的机型会提示）。
- **连拍**：拍照模式下长按快门连拍 5 张，沿用当前滤镜、强度、水印和画幅设置。
- **更多滤镜**：新增 胶片、青橙、负片。
- **英文界面**：新增 `values-en` 英文资源，系统语言为英文时自动切换。
- **水印增强**：水印位置（左下 / 右下 / 左上 / 右上）、大小 50%~200%、不透明度 20%~100%。
- **拍照后编辑**：更多面板新增「编辑照片」，可左转 / 右转 / 水平翻转，另存为新照片（原图保留）。
- **画幅比例**：4:3 / 16:9 / 1:1（1:1 拍后居中裁成正方形）。
- **滤镜显示管理**：长按滤镜面板里的滤镜格可隐藏；设置 → 滤镜显示管理里勾选恢复。
- **九宫格样式**：九宫格 / 黄金分割 / 九宫格+对角线。

| 功能 | 说明 |
| --- | --- |
| 基础拍照 | 前后摄像头切换、闪光灯开关、点击对焦、双指变焦、九宫格、定时拍照、保存到相册 |
| 滤镜 | 原图 / 黑白 / 复古 / 冷色 / 暖色 / 高对比，以及两个 3D LUT 滤镜：**Apple Log 2**（65³）、**小米·繁华如梦**（32³）；**取景器实时预览**；支持 0~100% 滤镜强度 |
| 水印 | 可开关的时间水印 + 自定义多行文字水印 |
| 扫码相机 | ML Kit 识别二维码、Code128/39/93、EAN/UPC、DataMatrix、PDF417；识别后可复制、打开链接、继续扫描 |
| 相册识码 | 从系统相册选一张图片，识别其中的二维码 / 条形码；不需要存储权限 |
| 扫码历史 | 自动记录最近 50 条识别结果，可回看、清空；同一码连续识别只更新时间 |
| 拍完分享 | 拍完弹出“已保存到相册”提示并可立即分享；"更多"面板里也有分享图标 |
| 文档扫描 | ML Kit Document Scanner：自动识别文档边缘并裁正，多页扫描，页面存相册、PDF 存下载文件夹 |
| 正式签名 | 支持通过 GitHub Secrets 注入正式签名，Actions 自动构建签名的 Release APK |

## 界面布局（仿 Blackmagic Camera 风格）

整体是深色电影感取景器：全黑背景、半透明深色底栏、红色作为唯一强调色。**所有功能都用图标表示，没有文字按钮和外框**；图标白色，开启状态变红，不可用变半透明灰。

- **左上角实时状态牌**：显示当前拍照分辨率和变焦倍率（例如 `12.0MP  1.0x`），双指缩放时实时更新；点击打开「实时相机参数」面板（摄像头方向、分辨率、变焦、闪光灯、滤镜、模式）。
- **底部第一行 · 参数条（常驻，Blackmagic 风格）**：横向一排可调项目（闪光灯 / 九宫格 / 滤镜 / 水印 / 定时…）。
  - **整条任意位置左右滑动**都是滚动换项目，选中格、未选中格和格间空隙都可以，不会触发开关或改档位；最靠近正中的那一格自动放大、标题变红，其余缩小变暗。
  - 点一下未选中的项目会把它选中；再点一下已选中的项目才触发对应操作（如闪光灯开关、滤镜栏）。
  - 在**选中格上纵向滑动**：滤镜是调强度（向上滑增加，每次 10%）；其他项目换档位：滤镜在 原图 → 黑白 → 复古 → 冷色 … 之间切换；闪光灯 / 网格 / 水印 在 关 ↔ 开 之间切换；定时 在 关 → 3秒 → 5秒 → 10秒 之间切换。
  - **滤镜不再弹出对话框**。点一下「滤镜」格或底部「滤镜」图标，参数条上方会展开滤镜面板：全部 8 个滤镜按 4 列完整显示（不用横向滑动），下面是一条 0~100% 强度滑杆；选择或拖动时取景画面实时变化。
- **底部第二行 · 常用功能图标**：可**左右滑动**的横向图标栏，默认放闪光灯、翻转、九宫格、滤镜、水印；末尾固定一个「更多」图标。
- **更多面板**：点「更多」从底部**滑出**一块面板（位于底栏上方，可上下滚动），默认放定时、相册识码、扫码历史、分享、**设置**。再点一次「更多」或按返回键收起。
- **设置**：点「更多」里的「设置」进入**独立的设置页**（不再是弹窗），左上角返回键回到取景页。页内按行列出**滤镜与强度、水印与自定义文字、定时拍照、九宫格、底部布局、恢复默认设置**，每行下方显示当前值；返回取景页后改动立即生效。恢复默认只重置拍摄与布局选项，不会删除照片和扫码历史。
- **编辑布局**：在「设置」里打开，分成「常用栏」和「更多面板」两组；每项可用 `↑ ↓` 调顺序、`» «` 在两组之间移动，确定后保存到本地。「恢复默认」可一键还原。旧版本保存的「编辑布局」入口会自动迁移为「设置」，原有分组与顺序不变。
- **底部第三行**：左侧最近照片缩略图（点开查看）；中间是**纯圆圈快门**（白色圆环 + 白色圆芯）。竖屏下右侧有等宽占位，快门严格位于屏幕水平正中；功能图标栏与快门之间另有 16dp 的空白安全区，减少滑动功能栏时误触快门。
- **底部第四行 · 模式切换**：拍照 / 扫码 / 文档，纯文字，当前模式为红色。文档模式下快门圆芯变红，表示点击会启动文档扫描。
- 取景辅助只有**九宫格**（已去掉水平仪）。
- **横屏**：旋转手机自动切换到横屏布局（Blackmagic 风格）——常用图标竖排在左侧、快门和缩略图竖排在右侧、参数条横贯底部、模式切换在左下角。「更多」面板在横屏下从左侧滑出。
- 定时拍照只在拍照模式下可用；扫码模式下闪光灯隐藏、滤镜/水印/定时禁用；文档模式下滤镜/水印/定时禁用。
- 网格、定时、滤镜强度、水印、最近照片 URI、**底部布局**会保存在本地，下次打开 App 自动恢复。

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
   git commit -m "OmniCam 1.1"
   git branch -M main
   git remote add origin https://github.com/你的用户名/你的仓库.git
   git push -u origin main
   ```
3. 打开仓库的 **Actions** 页面，等待 `Build APK` 工作流跑完（约 3~5 分钟）。
4. 点进这次运行，在页面底部 **Artifacts** 里下载 `OmniCam-apk`，解压后就是 `OmniCam.apk`，传到手机上安装即可。
   - **没有配置签名 Secrets**：输出的是 debug 签名 APK，可以直接安装。
   - **四个签名 Secrets 都配置好**：输出的是正式签名的 Release APK。
5. 可选：给仓库打一个 `v` 开头的标签（如 `v1.1`）并推送，工作流会自动创建一个 Release，并把 `OmniCam.apk` 作为附件上传：
   ```bash
   git tag v1.1
   git push origin v1.1
   ```

> 说明：云端编译使用 Gradle 官方 action 直接安装 Gradle 8.7，不依赖 `gradle-wrapper.jar`。第一次运行会自动下载依赖，耗时稍长属正常。

### 配置正式签名（可选，但推荐）

不配置签名也能编译、安装，但那是 debug 签名。要得到**正式签名的 Release APK**，按下面做一次即可：

1. 用 JDK 17 的 `keytool` 生成签名文件（在工程目录外执行，不要把 `.jks` 提交到仓库）：
   ```powershell
   keytool -genkeypair -v -keystore OmniCam-release.jks -alias omnicam -keyalg RSA -keysize 2048 -validity 10000
   ```
   记住你输入的密钥库密码和密钥密码；`-alias` 这里是 `omnicam`，也可以换成别的名字。
2. 把 `.jks` 转成 Base64 单行文本（Windows PowerShell）：
   ```powershell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\OmniCam-release.jks")) | Set-Content -Encoding ascii .\OmniCam-release.jks.base64
   ```
   macOS / Linux 可以用：
   ```bash
   base64 < OmniCam-release.jks | tr -d '\n' > OmniCam-release.jks.base64
   ```
3. 打开 GitHub 仓库的 **Settings → Secrets and variables → Actions → New repository secret**，依次添加四个 Repository secret：

   | Secret 名称 | 值 |
   | --- | --- |
   | `RELEASE_KEYSTORE_BASE64` | 上一步生成的 `.base64` 文件里的全部内容 |
   | `RELEASE_KEYSTORE_PASSWORD` | 密钥库密码（keytool 提示的 store password） |
   | `RELEASE_KEY_ALIAS` | 密钥别名，例如 `omnicam` |
   | `RELEASE_KEY_PASSWORD` | 密钥密码（keytool 提示的 key password） |

4. 推送一次代码，或到 Actions 页面手动运行 `Build APK`。四个 Secrets 都存在时，工作流会执行 `assembleRelease` 并生成签名后的 `dist/OmniCam.apk`；缺任意一个会自动回退到 debug APK。
5. **首次安装注意**：如果手机上装过之前 debug 签名的旧版，需要先卸载旧版再安装签名 Release（两者签名不同，不能直接覆盖）。卸载会清掉 App 内的设置和扫码历史，相册里的照片不受影响。之后只要继续用同一个签名文件，就可以直接覆盖更新。

> 密钥文件、Base64 文件和密码不要提交到 GitHub（`.gitignore` 已经忽略 `*.jks`、`*.keystore`、`*.base64`、`keystore.properties`）。密钥丢失后将无法再给同一个包名发布覆盖更新，只能卸载重装，请妥善备份。

本地构建签名 Release 时可设置环境变量后执行：

```powershell
$env:RELEASE_KEYSTORE_FILE="C:\path\to\OmniCam-release.jks"
$env:RELEASE_KEYSTORE_PASSWORD="密钥库密码"
$env:RELEASE_KEY_ALIAS="omnicam"
$env:RELEASE_KEY_PASSWORD="密钥密码"
.\gradlew.bat assembleRelease
```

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

- **拍照**：打开底部“拍照”模式，点白色圆形快门。
  - 点预览画面任意位置可对焦，出现白色对焦框。
  - 双指捏合可变焦，画面上方会短暂显示倍率。
  - 底部"九宫格"图标可开关取景网格。
  - “更多”里的“定时”图标可选 3 / 5 / 10 秒；倒计时显示在画面中央，点屏幕或按返回/切到后台会取消。
  - “闪光灯”图标在扫码模式下隐藏；没有闪光灯的前摄上该图标变为半透明灰。
- **滤镜**：点底部的“滤镜”图标（或参数条里的“滤镜”格）展开滤镜面板，8 个滤镜一次全部显示，点选即可，取景器会实时显示效果；下面的滑杆调强度（0% 为原图，100% 为完整效果）。拍照保存的照片使用与预览相同的滤镜和强度。也可以在参数条选中“滤镜”格后上下滑动调强度。
- **水印**：底部“水印”按钮打开设置，可开关时间水印、输入自定义水印（支持换行）。
- **扫码**：切到“扫码”模式，把二维码/条形码放进白色方框。识别后弹窗显示内容，可复制、打开链接（URL 时）或继续扫描；扫过的结果自动进入扫码历史。
- **相册识码**：点“更多”里的“相册识码”，从系统相册选一张图，识别结果会进入扫码历史。扫码模式下也可以使用，相册识别期间会先暂停相机扫码。
- **扫码历史**：点“更多”里的“扫码历史”，列表按时间倒序显示最近 50 条；点某一条可再次查看结果，点“清空”会二次确认。
- **分享**：拍照保存完成后，底部“分享”按钮可用；屏幕下方的“已保存到相册”提示里也有“分享”。分享的是最近一次保存到相册的照片。
- **文档**：切到“文档”模式，点“扫描”，按提示拍摄文档页面；可多页，结束后页面自动存相册，PDF 存到 `Download/OmniCam`。
- **照片保存位置**：`Pictures/OmniCam`。
- 左下角缩略图显示最近一张照片，点击可打开查看。

## 项目结构

```
OmniCam/
├─ app/
│  ├─ build.gradle.kts              # 依赖与构建配置（含 Release 签名读取）
│  └─ src/main/
│     ├─ AndroidManifest.xml
│     ├─ java/com/example/omnicam/
│     │  ├─ MainActivity.kt         # 相机控制、模式切换、拍照/扫码/文档/手势、底部控件布局
│     │  ├─ SettingsActivity.kt     # 独立设置页（滤镜、水印、定时、九宫格、布局、恢复默认）
│     │  ├─ AppPrefs.kt             # SharedPreferences 名称与设置键（主界面与设置页共用）
│     │  ├─ ImageProcessor.kt       # 滤镜强度混合、水印、相册识码解码、保存相册/下载
│     │  ├─ PreviewFilter.kt        # 实时滤镜预览用色彩矩阵（LUT 近似矩阵拟合）
│     │  ├─ Lut3D.kt                # .cube 3D LUT 解析与加载缓存
│     │  ├─ BarcodeAnalyzer.kt      # ML Kit 相机扫码分析器
│     │  ├─ ControlStrip.kt        # Blackmagic 风格参数条（左右滑切换、上下滑调值）
│     │  ├─ ControlItem.kt         # 底部可调项目定义 + 布局持久化（常用/更多分组与顺序）
│     │  ├─ GridLevelOverlay.kt     # 九宫格自定义 View
│     │  └─ ScanHistory.kt          # 扫码历史本地保存（SharedPreferences JSON）
│     ├─ assets/luts/               # apple_log2.cube、mi_fanhua.cube（3D LUT 滤镜文件）
│     └─ res/
│        ├─ layout/activity_main.xml
│        ├─ drawable/…              # 矢量图标 / 快门 / 取景框 / 对焦框
│        ├─ mipmap-…dpi/            # 应用图标（各分辨率 PNG）
│        ├─ mipmap-anydpi-v26/      # 自适应图标配置
│        └─ values/…                # 字符串、主题、颜色
├─ .github/workflows/build-apk.yml  # GitHub Actions：自动编译 APK（可选正式签名）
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
- 最低系统 Android 10（API 29）

## 注意事项 / 已知限制

1. **文档扫描依赖 Google Play 服务**：ML Kit Document Scanner 需要设备上有 Google Play 服务。没有 GMS 的国产机型上扫描界面无法启动，App 会自动退回普通拍照保存，不会崩溃。
2. **滤镜会实时显示在取景画面上**（拍照模式），成片使用相同设置处理；水印仍是拍照后叠加，不在预览中显示。拍照开始时会把当前滤镜、强度、水印设置固定下来；处理后保存期间快门按钮会暂时禁用，完成后自动恢复。
   - 黑白 / 复古 / 冷色 / 暖色 / 高对比 与成片完全一致；强度按与原图的混合比例实时变化。
   - 两个 LUT 滤镜的预览是用最小二乘法从 LUT 表拟合出的近似色彩矩阵：**小米·繁华如梦**几乎一致，**Apple Log 2** 是非线性 Log 转换，预览只近似显示色调；成片仍按像素做完整三线性 LUT 插值。首次选择某个 LUT 时后台会解析 `.cube` 文件并计算近似矩阵（Apple 的 65³ 文件约 12MB，首次可能慢 1~3 秒），之后会缓存。
   - Apple Log 2 是给 Apple Log 素材转 Rec.709 用的 LUT，直接套在普通照片上颜色会明显变化，属于正常现象。
3. 扫码识别在“扫码”模式下运行；同一结果不会重复弹窗，关闭弹窗后自动继续识别。扫码历史只保存在本机，最多 50 条，卸载 App 或清除应用数据会清空。
4. 相册识码使用系统照片选择器（Android 13+ 为系统 Photo Picker，低版本会回退到文件选择界面），不需要申请存储权限。
5. 只有相机权限。扫码 / 文档扫描所需的 Google Play 服务由系统提供，如缺失会给出提示。
6. 本工程生成环境没有 Android SDK 且无法联网，**尚未在本机实际编译验证**；请以 GitHub Actions 的构建结果为准。如果 Actions 或 Android Studio 报错，把报错信息发我即可继续修复。

## 可以继续加的功能

- 连拍
- 图片编辑（裁剪、旋转）
- 水印位置 / 字体 / 大小自定义
- 扫码历史搜索、导出或同步
- 拍照后局部重做滤镜（目前只能重新拍下）
