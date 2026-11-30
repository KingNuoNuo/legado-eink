# 阅读EINK

![Profile Views](https://komarev.com/ghpvc/?username=KingNuoNuo&label=views&color=1a1a1a&style=flat-square)
![Stars](https://img.shields.io/github/stars/KingNuoNuo/legado-eink?style=flat-square)
![Forks](https://img.shields.io/github/forks/KingNuoNuo/legado-eink?style=flat-square)

![阅读EINK 海报](docs/images/poster.png)

面向**墨水屏 / 电子纸设备**定制的 Legado（阅读）分支。保留 Legado 的书源生态与排版内核，
重做桌面、翻页与触控反馈，并可与 [FnReader](https://github.com/TZYLXS/FnReader) 协同，
把飞牛服务器上的书架和书源直接读到本机。

- 包名 `com.eink.yuedu`，可与官方「阅读」共存安装
- Android 8.0+（API 26+），arm64-v8a / armeabi-v7a 双产物
- 无广告、开源、可持续迭代

> 需要 Android 4.4–5.1（API 19–22）的老设备，请移步 [yuedu-android4](https://github.com/TZYLXS/yuedu-android4)。

---

## ✨ 特性

### 🖥 墨水屏原生适配

- **波形 / 灰阶控制**：通过 `SwtconControl` 桥接墨水屏驱动，波形 + 灰阶可调
- **局部刷新**：触控反馈用静态黑框代替 ripple / 缩放动画，无残影；累计局部刷新后自动全刷
- **翻页**：无动画直翻，音量键翻页；翻页条提供文字与胶囊箭头两种样式，按下反馈统一为 4dp 圆角矩形
- **桌面**：自绘 Today 桌面（时钟 / 日历 / 电池 / 快捷格子），可设为系统主屏

### 📖 排版与阅读

- 基于上游排版内核，移植了**标点挤压、悬挂缩进、段落排版、章节标题独立字体**等增强
- **高亮样式体系**：左右边距、胶囊宽度、下划线宽度 / 距离独立设置
- **CanvasRecorder 渲染缓存**：记录绘制指令，降低翻页重绘开销
- **排版代际闸门**：改字号 / 行距时丢弃过期排版结果，避免旧版式闪回

### 🔄 FnReader 协同

这是本项目区别于其他 Legado 分支的核心能力——它不是可选插件，而是与
[FnReader](https://github.com/TZYLXS/FnReader)（飞牛 fnOS 上的服务端）配套使用的客户端。

- 书架同名去重、删除墓碑：服务端推书不会覆盖本地已删项
- **软总线**：搜索 / 目录 / 正文 / 书源解析任务可由在线手机代跑，按设备性能加权路由
- 封面 / 简介拆分任务、加权幂等回传；缓存上传与书源双向同步每 5 分钟自动执行
- 网页传书：局域网内上传书籍 / 字体、浏览与管理手机文件

不使用飞牛服务端时，本项目也是一个完整的本地阅读器。

### 🎨 视觉规范

D / G / L 三套统一设计规范，按钮按下效果统一 4dp 圆角矩形。

---

## 📱 下载与选包

前往 [Releases](../../releases) 下载。

| 产物 | 适用设备 | 说明 |
| --- | --- | --- |
| `...-arm64.apk` | 2017 年后的手机 / 平板 / 电视盒子（绝大多数） | arm64-v8a，64 位原生库 |
| `...-armv7.apk` | 老一些的 32 位设备、部分低端盒子 | armeabi-v7a，兼容性优先 |

不确定选哪个：先装 arm64，闪退或提示「应用未安装」再换 armv7。两者 Java 侧一致，只差原生库。
安装时允许「未知来源」即可，包名独立，装了官方「阅读」无需卸载。

> **文件权限**：Android 11+ 往存储根目录 / 自定义目录写文件需要「允许管理所有文件」权限。
> 未授权时网页传书会提示，可改存到 `Download`，或到 系统设置 → 应用 → 阅读EINK 开启。

---

## 🔌 接入 FnReader

服务端是装在飞牛 fnOS 上的 [FnReader](https://github.com/TZYLXS/FnReader)，
它会生成一份 Legado 书源，把搜索 / 详情 / 目录 / 正文映射到自己的 API，客户端无需改代码。

1. 按 [FnReader README](https://github.com/TZYLXS/FnReader/blob/main/README.md) 安装 fpk 并导入书源
2. 飞牛「阅读」→ 设置 →「阅读 APK 接入」→ 复制**书源导入链接**
3. 阅读EINK → 我的 → 书源管理 → 右上角菜单 → **网络导入** → 粘贴链接
4. 搜索并打开一本书，首次不在书架的书会自动入架

阅读EINK → 我的 →「接入 FnReader 服务器」面板可管理书架同步、软总线代理、文件互传等。

---

## 🛠 从源码构建

需要 JDK 17、Android SDK（platform 34 / build-tools 34）、Gradle 8.3（wrapper 自动下载）。

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk

./gradlew :app:assembleAppRelease -PtargetAbi=armv7
./gradlew :app:assembleAppRelease -PtargetAbi=arm64
```

产物在 `app/build/outputs/apk/app/release/`。发布签名用 `keystore/yuedu.jks`（**不入库**），
本地构建需自行放置并在 `app/build.gradle` 的 `signingConfigs` 中配置。
同一 variant 连续构建会清空输出目录，打完一个 ABI 请先拷贝再打下一个。

---

## 🏗 底座与结构

- 底座：[LegadoTeam/legado](https://github.com/LegadoTeam/legado) tag `3.23.110211`（commit `56c3301d`），
  而非当前 HEAD；选它是因为依赖组合在 JDK 17 上可稳定构建
- 模块：`app`（UI / 数据 / 领域 / 服务）、`modules:book`（EPUB / TXT 解析）、`modules:rhino`（书源 JS 引擎）
- 界面以传统 View 体系为主，墨水屏相关实现集中在 `ui/today/` 与 `ui/widget/eink/`

---

## 🔗 配套项目与参考

本项目不是一个孤立的 Legado 分支，而是「本机 App + 飞牛服务端」这套组合里的客户端：

- **[TZYLXS/FnReader](https://github.com/TZYLXS/FnReader)** —— 配套服务端，装在飞牛 fnOS 上。
  它生成一份 Legado 书源，把书架、书源、搜索、目录、正文映射到自己的 API；本 App 的
  「接入 FnReader 服务器」面板、软总线代跑、缓存上传、书源同步都是围绕它做的。
  **这是本项目区别于其他 Legado 分支的核心依赖**，不使用飞牛的话可以完全忽略。

底座与视觉参考：

- [gedoor/legado](https://github.com/gedoor/legado) —— 原作者与 Legado 底座
- [LegadoTeam/legado](https://github.com/LegadoTeam/legado) —— 持续维护的上游分支，标点挤压 / 悬挂缩进等排版增强从这里挑选移植

本仓库不对上游做整仓 merge，采用「按文件差异挑选移植」的方式维护。

详细改动说明见 [docs/阅读Pro.md](docs/阅读Pro.md) 与 [TODAY_LAUNCHER.md](TODAY_LAUNCHER.md)。

---

## ⚠️ 免责

本项目只提供阅读工具，不内置任何书籍内容或书源规则，请自行确认所用书源的合法性。
底层 Legado 遵循其原项目许可。
