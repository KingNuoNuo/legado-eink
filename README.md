# Eink阅读

> 交流群：778213624 / 339426057 / 1063542188

[Legado（阅读）](https://github.com/LegadoTeam/legado) 源码编译的 **Android 7.0+（API 24+）** 版本，
分 **armv7 / arm64** 两个产物，应用名「Eink阅读」，包名 `com.eink.yuedu`（可与官方「阅读」共存安装）。

同时提供「接入飞牛服务器」能力：把 [FnReader](https://github.com/TZYLXS/FnReader) 的书架 / 书源 / 正文直接读进来，
手机上不用再重复导入一堆书源。

> 需要 Android 4.4–5.1（API 19–22）的老设备，请用 [yuedu-android4](https://github.com/TZYLXS/yuedu-android4)。

## 下载与选包

| 产物 | 适用设备 | 说明 |
| --- | --- | --- |
| `yuedu_pro_app_2.6.18.2-arm64.apk` | 2017 年后的手机 / 平板 / 电视盒子（绝大多数） | arm64-v8a，64 位原生库 |
| `yuedu_pro_app_2.6.18.2-armv7.apk` | 老一些的 32 位设备、部分低端盒子 | armeabi-v7a，兼容性优先 |

不确定选哪个：先装 arm64，闪退或提示「应用未安装」再换 armv7。
两者 Java 侧完全一致，只差 APK 里打包的原生库（.so）。

安装：允许「未知来源」安装 → 直接装即可。包名独立，装了官方「阅读」也不用卸载。

## 参数

| 项 | 值 |
| --- | --- |
| 包名 / 应用名 | `com.eink.yuedu` / Eink阅读 |
| minSdk / targetSdk | 24 / 33 |
| versionCode | 2061802（2.6.18.2） |
| 签名 | v1 (JAR) + v2 都在包里。`jarsigner -verify` 对 v1 报「jar 已验证」；`apksigner` 在 minSdk ≥ 24 时只校验 v2，会把 v1 显示成 false |
| 依赖底座 | Legado `3.23.110211` |

## 2.0 主线：跟飞牛服务端对齐

2.0.0 – 2.0.5 六轮把书架与软总线捋顺，2.4 / 2.6 再补上电子书、传书与正文净化：

1. **书架同名去重**：同名（不同书源）的书只留一本，优先保留本地已有 `.nb` 缓存的那本，
   其余副本的阅读进度先并过去再删掉；推送与自动同步都按这个规则取书。
2. **删除墓碑**：用户手动删掉的书不会被自动同步补回来——同步时记住上一轮服务端推过的书，
   本地已删的记成墓碑，之后服务端再推同一本一律跳过（通知栏显示「跳过已删 N 本」）。
3. **⑧⑨ 转后台**：上传本机缓存、书源双向同步不再手点，连上服务端就每 5 分钟自动跑一轮；
   缓存只上传整本已下完的，通知栏汇总「上传 N 本 / 待命 M 本未下完」。
4. **软总线三条线程池**（2.0.2 起，2.6.13.1 改为真线程池）：
   `bookinfo`（简介与封面补全）独占一条线程池，检索再忙也不会把补简介排到最后；
   search / toc / content / rank 走解析线程池，**线程数按 CPU 核数自适应**（8 核及以上 6 条、6 核 4 条、4 核 3 条、
   再低 2 条），任务真正并行，一个慢源不再堵住后面的任务；电子书整本解析独占 1 条线程。
5. **`bookinfo` 超时 9 秒**（2.0.2）：对齐服务端 `docs/APP同步接口.md` §18.2 的「超时 10 秒」，
   手机先放手，服务端按时按原样返回，不再白等啃不动的详情页。
6. **启动页**换成「飞牛阅读」竖版毛笔字。
7. **目录分页**（2.0.3，仅跟进文档）：服务端 2.0.3 / 2.0.4 把目录引擎分页上限从 5 页放到 40 页、
   没写 `nextTocUrl` 时按页面「下一页」兜底，客户端一行代码没改；实测同一本单书源从「只回 50 章」
   变成一次回完全量目录（末条「第3139章 白骨王座（三更）」）。
8. **加书架即抓完整目录**（2.0.5 / 2.0.6，仅跟进文档）：服务端加入书架后立刻强制 `refresh` 抓全量目录
   （含分页），有手机在线优先走软总线（能过反爬），无设备或失败自动回落本机解析，按钮与提示显示章数和来源。
   客户端 `toc` 任务本来就是每次现抓整本、无缓存，收到即回全量，一行没改。
9. **缓存目录去重**（2.0.7 / 2.0.8 / 2.0.9，仅跟进文档）：服务端把 `<下载目录>/cache` 下同一本书的重复目录
   合并复用，新增 `/api/cache/dedupe` 做异步清理（跨书源按「书名+作者」归并、合并走 rename）；纯服务端落盘逻辑，客户端零改动。
10. **`ebook-parse` 软总线任务**（2.0.6）：飞牛扫到 EPUB / MOBI 时把整本文件发给手机，手机用本机解析器回传
    `fnreader.ebook.v1` JSON 分片，服务端只按 JSON 渲染；PDF / TXT 仍由服务端本机解析，解析队列与检索队列互不挤占。
11. **目录先行 + 按章回传**（2.4.3）：解析电子书时先只回目录，正文按章按需补齐，首屏不用等整本解析完。
12. **传书到飞牛**（2.4.4.1）：面板 ⑧ 选本机 pdf / mobi / azw3 / epub / txt 直接推给飞牛，上传令牌每次现取
    （`GET /api/ebook/upload` → `POST /api/m/ebook/upload?name=…` 带 `X-Upload-Token`），服务端重置令牌也不用改配置。
13. **正文净化对齐**（2.6.6，仅跟进文档）：服务端把「替换·屏蔽」规则也应用到 `/api/m/content`，App 与网页正文一致；
    返回的 `title` / `paragraphs` 结构不变，客户端零改动。
14. **网页端新入口**（2.6.7，仅跟进文档）：服务端新增「离线缓存」页、`GET /api/ebook/export` 导出整本 TXT、
    `GET /api/update/check` 启动检查 GitHub 最新 Release，三个入口都只在网页端用，客户端零改动。
15. **IPv6 双栈**（2.6.8，仅跟进文档）：服务端监听从 `0.0.0.0` 改成 `::`（IPv4/IPv6 双栈），设置页「其它地址」
    多列出本机公网 IPv6（只展示 `2xxx` / `3xxx` 前缀），手机走流量也能直连；`docs/APP同步接口.md` 零改动，
    `/api/m/info` 只是多返回一个 `ipv6Lans` 数组，客户端只读版本号，不改代码。
16. **地址分行显示**（2.6.9 / 2.6.10，仅跟进文档）：网页设置页把「其它地址」的 IPv4 与 IPv6 分行显示，2.6.10 再给 IPv6
    单独一行 + 独立复制按钮（IPv4 的复制只复制 IPv4，并过滤 `[::1]` 回环）；`server.js` 与 `/api/m/*` 均未改，客户端零改动。
17. **调试设备识别**（2.6.12 / 2.6.13）：服务端把 ID 含 `bus-debug` / `busmon` / `monitor` / `mock` / `fake` / `e2e` / `debug`、
    或名称含「调试」「监控」「测试机」的设备判为调试设备，其回传一律丢弃（2.6.13 起放宽了判定，修掉调试工具把真实书籍目录
    写成 `http://debug.local/...` 的问题）；`pending` 响应新增 `debug` 标记，`result` 返回 `ignored:true`。
    客户端 2.6.16.1 的提示文案已按新规则同步：命中时通知栏提示改设备 ID / 名称，回传被忽略按明确失败记录，不再静默当成功。
18. **软总线加权路由与封面/简介拆分**（2.6.17 / 2.6.18）：服务端把任务分 `book` / `content` / `media` 三类，按设备隐藏性能分（0–100，
    不对外暴露）路由，领取即锁定 30 秒、在途上限高分 3 / 低分 2，结果幂等（重复回传 `duplicate`、非锁定回传 `stale`）；2.6.18 按实际锁定
    重算在途数修掉设备卡死。客户端 2.6.18.1 已支持拆分任务 `cover`（只回封面）/ `intro`（回简介与元数据），`submit()` 识别 duplicate/stale 不重试。
19. **软总线设备字段说明**（2.6.18.2，仅跟进文档）：上游补充 `/api/bus` 的 `id/name/model/version/lastSeen/handled/enabled/debug/online/idle`
    与 `pending/recent/usage` 只读字段及调试快照；三份重点文档 SHA 未变，`/api/m/*` 契约零变化，客户端代码未改。

### lean LEDE 更新日志与许愿（1.11 引入，仍在）

`coolsnowwolf/lede` 没有独立 CHANGELOG，它的「更新日志」就是 master 分支的提交历史。两件事：

- **内置订阅**：`https://github.com/coolsnowwolf/lede/commits/master.atom`（GitHub 官方 Atom 源，分组「固件」），
  「订阅」页右上角菜单与「我的」页都能进；内置 RSS 解析器已补 Atom（`<entry>` / `<link href>` / `<updated>`）支持。
- **给 lean 许愿（GitHub）**：`我的 → 给 lean 许愿（GitHub）`，输入框写愿望、点「提交 PR」，
  App 用你自己的 GitHub 账号 fork lede、建 `wish-<时间>` 分支、写 `wishlist/<时间>-<账号>.md`，再向上游开 PR；
  不想等 fork 可以点「改发 Issue」。Token 只存本机（SharedPreferences），不进备份、不写日志，退出登录立刻清除。

权限：classic token 勾 `public_repo`；细粒度 token 需要 `Contents` 读写 + `Pull requests` 读写，
另加 `Repository creation` 才能自动 fork（缺权限时界面直接回显 GitHub 原文与建议）。

## 接入飞牛服务器（FnReader）

服务端是 [FnReader](https://github.com/TZYLXS/FnReader)：装在飞牛 fnOS 上的「阅读」，提供书架、书源、搜索与正文。
客户端不需要改一行代码——服务端会生成一份 Legado 书源，把「搜索 / 详情 / 目录 / 正文」映射到 `/api/m/*`。

### 1. 服务端装好并配好书源

按 [FnReader README](https://github.com/TZYLXS/FnReader/blob/main/README.md) 的「安装」一节装 fpk，
再在飞牛「阅读」里导入 Legado 书源（粘贴 / 链接 / 文件都行），点一次「检测」，把没通过的源停用。

### 2. 取接入链接

打开飞牛「阅读」→ 设置 → **「阅读 APK 接入」** 区块：

- **书源导入链接**：`legado://import/bookSource?src=http%3A%2F%2F<飞牛IP>%2Fapp%2Flegado-web%2Fapi%2Fm%2Fbooksource%3Ftoken%3D<令牌>`
- 也可以只取 **书源 JSON** 地址（粘贴同一地址到 App 也能导入）

令牌在「设置 → 手机接入」里；重置令牌后书源要重新导入。

### 3. 在Eink阅读里导入

Eink阅读 → 我的 → 书源管理 → 右上角菜单 → **网络导入** → 粘贴上面的链接。
成功后书源列表会出现分组「飞牛」的书源「飞牛书库」。

### 4. 搜书与阅读

书 → 搜索 → 输入书名 → 结果来自飞牛上已配置的书源。
第一次点开不在飞牛书架里的书，服务端会自动按 `addedBy=apk` 入架；之后在飞牛网页端也能看到。

### 接口对应（排障用）

| Eink阅读的动作 | 实际请求 |
| --- | --- |
| 搜索 | `GET /api/m/legado/search?token=…&key=…&page=…` |
| 详情 | `GET /api/m/legado/book?token=…&u=<b64url(bookUrl)>&s=<b64url(源)>&n=<书名>` |
| 目录 | `GET /api/m/legado/toc?token=…&u=<b64url(bookUrl)>` |
| 正文 | `GET /api/m/content?token=…&url=<bookUrl>&index=<i>` |
| 封面 | `GET /api/m/cover?token=…&url=<bookUrl>` |

### 客户端接入面板（我的 → 接入 FnReader 服务器，①–⑧）

服务端 2.0.x 起，这个面板负责书架、书源、软总线的对接；缓存上传与书源同步已改自动，不再占按钮：

| 项 | 干什么 | 接口 |
| --- | --- | --- |
| ① | 导入书源（推荐接法，含「飞牛书库」源） | `GET /api/m/sources.json` |
| ② | 全部同步到飞牛书架（新书自动建、重名跳过、封面一起回传） | `POST /api/m/books` + `/api/m/progress/batch` + `/api/m/cover` |
| ③ | 打开飞牛阅读网页 | 内置浏览器 |
| ④ | 接入手册 | 同步接口 / APK 接入 / 手机接入 API 三份文档 |
| ⑤ | 手机解析待命（飞牛跑不了的源派给本机解析） | `GET /api/m/remote/pending` + `POST /api/m/remote/result` |
| ⑥ | 接入书源桥（一个「飞牛书库」源读完所有，本机不装书源规则也能看书） | `GET /api/m/legado/*`（服务端生成的单品书源） |
| ⑦ | 查看软总线（哪台设备在代理解析、在线状态、累计次数） | `GET /api/bus` |
| ⑧ | 传书到飞牛（本机电子书直推，令牌每次现取） | `GET /api/ebook/upload` + `POST /api/m/ebook/upload?name=…` |

后台自动动作（连上服务端即开启，每 5 分钟一轮，不再有 ⑧⑨ 按钮）：

- **缓存上传**：`POST /api/m/cache`，传 `.nb` 原文，服务端转码落 `cache/<书名>/`；单次请求上限 30 MB，超了整本跳过
- **书源双向同步**：首次 `POST /api/m/sources` 合并；之后 `POST/GET /api/m/sources/sync` 按 `lastUpdateTime` 增量，
  不推「全量 + since=0」（服务端会当成整库快照删源，详见 `docs/app回传接受规范.md` §9）

### 软总线任务类型

`GET /api/m/remote/pending` 派下来的任务由手机用本机书源规则跑完，再 `POST /api/m/remote/result` 回传：

| 类型 | 手机干什么 | 超时 |
| --- | --- | --- |
| `search` | 本机书源搜索；站点限流时用本机书架同源同名兜底 | 18 s |
| `toc` | 本机书源抓目录 | 18 s |
| `content` | 本机书源抓正文 | 23 s |
| `rank` | 本机书源抓榜单 | 23 s |
| `bookinfo` | 用本机书源详情规则补简介 / 封面 / 作者 / 分类 / 字数 / 最新章节 / 章数 | 9 s（服务端等 10 s） |
| `cover` | 2.6.17 拆分任务，只回 `coverUrl`；不支持时服务端回退 bookinfo | 20 s（当前 default；服务端等 8 s） |
| `intro` | 2.6.17 拆分任务，只回简介与元数据（作者/分类/字数/最新章/章数） | 20 s（当前 default；服务端等 8 s） |

队列：`bookinfo` / `cover` / `intro` 独占 1 条线程池（8 核机 2 条）；其余四种走解析线程池，线程数按核数自适应 6 / 4 / 3 / 2；
电子书整本解析独占 1 条线程。三组线程互不占位。服务端另按 `maxInflight`（高分 3 / 低分 2）在派发侧限流，重复回传返回 `duplicate`、
非锁定回传返回 `stale`，客户端均不重试。

## 与「阅读（API19 版）」的区别

| 项 | Eink阅读 | 阅读（yuedu-android4） |
| --- | --- | --- |
| 最低系统 | Android 7.0 / API 24 | Android 4.4 / API 19 |
| 包名 | `com.eink.yuedu` | `io.legado.api19` |
| ABI | arm64-v8a、armeabi-v7a 各一包 | 仅 armeabi-v7a |
| targetSdk | 33 | 30 |
| 4.4 兼容补丁 | 保留但不再触发（TLS1.2 兜底、TTS 三参、PFD 回退等） | 全局生效 |

两者可以同时装在一台设备上，书源与书架各自独立。两仓共用版本号（当前 2.6.18.2 / 2061802）。

## 构建

需要 JDK 17、Android SDK（platform 34 / build-tools 34）、Gradle 8.3（wrapper 自动下载）。

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk

./gradlew :app:assembleAppRelease -PtargetAbi=armv7
./gradlew :app:assembleAppRelease -PtargetAbi=arm64
```

产物在 `app/build/outputs/apk/app/release/`。签名用 `keystore/yuedu.jks`（**不入库**），
本地没有该文件时放一份并改 `app/build.gradle` 的 `signingConfigs`。

## 已验证 / 未验证

已验证：两个包编译通过；`aapt2 dump badging` 显示 `sdkVersion 24`、`targetSdkVersion 33`、包名 `com.eink.yuedu`、
标签「Eink阅读」、ABI 正确；`apksigner verify` v2 通过，`jarsigner -verify` v1 通过。

未验证：**真机运行**。测试机 adb 掉线，接上 USB 后可跑 `scripts/verify_device.bat`。

## 免责

本项目只提供阅读工具，不附带任何书籍内容，请自行确认所用书源的合法性。
底层 Legado 遵循其原项目许可，改动见 [docs/阅读Pro.md](docs/阅读Pro.md)。
