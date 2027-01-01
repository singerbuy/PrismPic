# PrismPic（棱镜图库）

Android 端漫画与图集聚合浏览客户端，纯 Kotlin + View/XML 实现，最低支持 Android 10（API 29），目标平台 Android 15（API 35）。应用将多个内容站点的访问、解析、缓存、下载与阅读体验统一在一套架构下，并提供 JM 专用长图阅读器与 EH 专用阅读器。

> 本项目完全免费、无内购、无广告，仅作为个人学习与备份用途的浏览工具。软件本身不存储、不托管、不分发任何第三方内容；请遵守所在地区法律法规与作品版权。详见文末「免责声明」。

---

## 核心特性

| 模块 | 入口 | 主要能力 |
|---|---|---|
| **禁漫（JM）** | `ui.jm` | 分类/标签组合服务端筛选、榜单与发现、作品详情与章节列表、纵向无缝长图 / 单图横滑双模式阅读、书签与观看历史、本地收藏、账号登录（仅保存 AVS Cookie）、签到、评论、批量解析、域名测速与故障切换 |
| **图库（Gallery）** | `ui.home` | 15 站点统一瀑布流、站点 Chip 与搜索、安全模式、榜单排序、自动识别单图/图集、四层浏览链路（瀑布流 → 详情/网格 → 沉浸查看器）、缩放与视频播放、长按下载 |
| **EH** | `ui.eh` | E-Hentai / ExHentai 列表与高级搜索、10 分类与中文标签库汉化、标签点击反查、画廊详情（JM 风格封面布局）、专用 EhViewer 风格阅读器、本地收藏与观看历史、并发 `showpage` 解析 |
| **多样性（Diversity）** | `ui.diversity` | Gynodiversity `/api/gallery/catalogue` 新接口、三大主类与投稿者过滤、随机换批、站点验证、单/双/三联画并排查看、缩放与整组下载 |

**通用能力**

- 网络层：OkHttp 限速、429/5xx 退避重试、Cloudflare 挑战检测与 WebView 自动验证、域名/路径感知 Cookie、system / manual / off 三态代理及失败冷却、按站点 UA 覆盖、离屏 WebView DOM 回退。
- 媒体层：内存 LRU + 磁盘双级缓存、缩略图/原图/视频首帧、 JM AES 解密与切带还原、有界解码防 OOM（原图优先全分辨率解码，超过 16384px 边长 / 60MP 时降级有界解码）。
- 下载层：`WorkManager` 之外的前台 `dataSync` 服务驱动队列（并发 1–6）、断点续传、取消/重试、MediaStore 或应用专属目录发布、导出 PDF / ZIP / 长图。
- 检查更新：启动后每 24 小时静默检查一次 GitHub Releases；「关于」页可手动检查，发现新版本弹窗展示更新说明并跳转下载，支持「跳过此版本」。

---

## 架构与目录

依赖方向：`UI → ViewModel → Repository → SiteAdapter → 网络/缓存基础设施`，进程级依赖由 `AppContainer` 手动注入。

```text
app/src/main/java/com/jmcomic/android/
├── JmApp.kt / AppContainer.kt       # 应用入口与手动依赖注入
├── core/                            # Settings、UpdateChecker、VerificationBus、Errors、TextUtils
├── data/
│   ├── model/                       # Post / MediaItem / GalleryPage / SearchQuery / AlbumContent
│   └── local/                       # JmLocalStore / EhLocalStore 本地收藏与历史
├── net/                             # HttpEngine、CookieStore、ProxyController、JmCrypto、WebHtmlFetcher
├── site/
│   ├── SiteAdapter.kt / SiteRegistry.kt
│   ├── adapters/                    # 15 个内置站点适配器
│   └── rule/                        # JSON/HTML 声明式规则引擎与 RuleLoader
├── repo/GalleryRepository.kt        # 页/详情 TTL 缓存、批次加载与渐进输出
├── media/ImageEngine.kt             # 缩略图/原图/视频帧解码与缓存
├── download/                        # 下载队列、前台服务、发布器、导出器
└── ui/
    ├── MainActivity.kt              # 单 Activity + 分层 Fragment 回退栈
    ├── jm/  home/  eh/  diversity/  # 四个主模块
    ├── album/  viewer/              # 图集网格与沉浸查看器
    ├── settings/  downloads/  web/  # 设置、关于、下载中心、验证/登录 WebView
    └── common/                      # 动态网格、Insets、缩放控件
```

`docs/ARCHITECTURE.md` 记录了与 Windows 桌面端 `JMComicDownloader` 的模块映射与平台差异决策；`docs/VERIFICATION.md` 记录了全站遍历与问题修复过程。

---

## 站点覆盖

| 站点 | 协议 | 图片 | 视频 | 说明 |
|---|---|---|---|---|
| JM（18comic） | 私有 API + AES | ✅ | — | 分类/标签服务端组合筛选、章节长图、切带还原 |
| E-Hentai / ExHentai | HTML + `api.php` | ✅ | — | 游标分页、内容警告处理、标签汉化、并发 showpage |
| yande.re / konachan | Moebooru JSON | ✅ | ✅ | 日/周/月榜单 |
| danbooru | JSON API | ✅ | ✅ | 安全模式 `rating:g`、WebView DOM 回退 |
| gelbooru | HTML | ✅ | ✅ | `pid` 分页 42/页，详情精确原图解析 |
| wallhaven | JSON API | ✅ | — | toplist / views / favorites |
| cosplaytele | WordPress REST | ✅ | ✅（HLS） | `cossora.stream` iframe 解析 |
| anime-pictures | JSON API | ✅ | — | 原图受阻时大图预览回退 |
| 16knote / 16k.club | HTML | ✅ | ✅ | WebView DOM 渲染兜底 |
| misskon / hentaicosplay / everia / anihonetwallpaper | HTML / WP REST | ✅ | ✅ | 3.3.0 起移植的站点规则 |
| Gynodiversity | `/api/gallery/catalogue` | ✅ | — | 多样性模块独立接口 |
| 用户自定义规则 | JSON / HTML | ✅ | ✅ | 见 `app/src/main/assets/rules/README.md` |

---

## 构建

环境要求：JDK 17、Android SDK Platform 35 + Build Tools 35.0.0、Gradle Wrapper（已内置，Gradle 8.9）。

```bash
# 1. 在 local.properties 中写入本机 SDK 路径（该文件已加入 .gitignore）
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 2. 构建 Debug APK
./gradlew :app:assembleDebug       # Windows: .\gradlew.bat :app:assembleDebug

# 3. 输出路径
# app/build/outputs/apk/debug/PrismPic-<versionName>.apk
```

工程路径含中文时 AGP 会拒绝构建，`gradle.properties` 中已设置 `android.overridePathCheck=true`；仍建议使用纯 ASCII 路径。Wrapper 的 `distributionUrl` 指向腾讯云 Gradle 镜像，可按网络环境改回 `services.gradle.org`。

主要依赖：AndroidX、Material 3、OkHttp 4.12、Jsoup 1.18、Media3（ExoPlayer + HLS）、Kotlin Coroutines 1.9。

### 静态检查

```bash
python tools/balance_check.py app/src/main/java
python tools/resource_check.py
python tools/import_check.py
python tools/member_check.py
python tools/string_check.py
```

静态检查用于快速发现括号、资源引用、import、成员与字符串问题，不能替代完整编译。

### Warm WebView 资源边界

- 复用中的 warm WebView 按 origin 以 LRU 缓存，**上限 4 个条目**；同一时刻持有租约的不同 origin **上限 8 个**，超出后 `fetchJson` 以 FIFO 排队等待（上限 10 秒，超时降级为受控失败返回 `null`，不中断调用协程）。
- 生命周期释放有界：最后一个 Activity 销毁后，若无在途租约立即释放；配置变更（`isChangingConfigurations=true`）后安排 3 秒复核，期间新 Activity 创建会取消复核，不会误销毁旋转期间活跃 WebView。
- 释放仍依赖进程回收作为最终兜底；极端情况下（配置变更+finish 且超过 3 秒无 Activity、或超长旋转重建间隙）warm WebView 可能被提前回收，新页面需重新完成 Cloudflare 挑战。该边界不做真机/外网实测，仅以 JVM 回归用例覆盖调度与释放决策。

---

## 更新机制

- 检查地址：`https://api.github.com/repos/singerbuy/PrismPic/releases/latest`（公开只读，不携带任何凭据，遵循应用内代理设置）。
- 每次启动后若距上次检查超过 24 小时则自动检查一次；「关于」页提供手动「检查更新」按钮。
- 通过语义化版本号比较 `tag_name` 与 `BuildConfig.VERSION_NAME`；发现新版本时展示标题、更新说明与下载入口。
- 用户选择「跳过此版本」后不再提醒该版本，直到发布新的版本标签。

---

## 免责声明

1. 本软件为个人学习交流开发的完全免费工具，无任何付费、内购或商业盈利行为，严禁用于倒卖或商用。
2. 软件仅实现浏览、解析与本地缓存/下载功能，不存储、不提供、不传播任何第三方站点内容；所有内容均由用户自行访问第三方来源获得，其版权、合法性与访问风险由对应来源及使用者自行承担。
3. 因网络环境、目标站点改版或风控、个人操作引起的加载失败、账号异常或数据变动，与开发者无关。
4. 请遵守所在地区法律法规与作品版权，仅用于个人合法用途。

---

## 致谢

实现参考了以下开源项目：

- [hect0x7/JMComic-Crawler-Python](https://github.com/hect0x7/JMComic-Crawler-Python) — JM 协议与下载模型
- [asadahimeka/yandere-masonry](https://github.com/asadahimeka/yandere-masonry) — 图站聚合与瀑布流思路
- [Mapaler/EhViewer](https://github.com/Mapaler/EhViewer) — EH 中文标签库与阅读交互参考
