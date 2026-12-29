# JM 图集（Android）· 架构与分步实现方案

> 最低 Android 10（API 29），纯 Kotlin + View/XML；单 Activity + 分层 Fragment：JM 详情/纵向阅读器，其他站点图集网格/沉浸查看器。
> 本文先对齐 Windows 版 `JMComicDownloader/` 的核心模块与数据流，再给出 Android 端架构、平台差异决策与分步计划。

---

## 1. 对照 Windows 源码：核心模块与数据流

### 1.1 关键结论（先读）

- Windows 版的 **JM 协议不在本仓库内**：`jmdownloader/gallery/upstream.py` 是「多站点规则同步器」，与 18comic 无关；JM 搜索/详情/章节/图片解密全部来自 `jmcomic` 2.7.x（`curl_cffi` + Chrome TLS 指纹）。
- 真正可复用的「站点/图集」规则在 `jmdownloader/gallery/`：`http.py`（代理、UA、Cookie、重试、挑战检测）、`adapters/*`（13 个站点）、`rule_loader.py`（JSON 规则）、`models.py`（`GalleryPost`/`GalleryImage`/`GalleryPage`）。
- 桌面 UI 是「瀑布流 + 模态查看器」两层；本需求要求 **第 2 层独立纯网格**，因此 Android 把查看器拆成第 3 层全屏页，并把查看器内部「图集缩略条」升格为第 3 层底部缩略图条。

### 1.2 模块映射表

| Windows 源码 | 职责 | Android 对应 |
|---|---|---|
| `gallery/models.py` | `GalleryPost` / `GalleryImage` / `GalleryPage` / `SearchQuery` / `Capabilities` | `data/model/Models.kt`（`Post` / `MediaItem` / `GalleryPage` / `SearchQuery` / `SiteCapabilities`） |
| `gallery/adapters/base.py` | 站点协议、URL/扩展名/标签工具 | `site/SiteAdapter.kt`（`SiteAdapter` + `BaseSiteAdapter`）、`core/TextUtils.kt` |
| `gallery/adapters/moebooru.py` | yande.re / konachan JSON | `site/adapters/MoebooruAdapter.kt` |
| `gallery/adapters/danbooru.py` | danbooru JSON | `site/adapters/DanbooruAdapter.kt` |
| `gallery/adapters/gelbooru.py` | gelbooru HTML 列表 | `site/adapters/GelbooruAdapter.kt`（Jsoup） |
| `gallery/adapters/wallhaven.py` | wallhaven API | `site/adapters/WallhavenAdapter.kt` |
| `gallery/adapters/cosplaytele.py` | WordPress REST + 视频 iframe 解密 | `site/adapters/CosplayteleAdapter.kt`（AES-CBC + m3u8 variant） |
| `gallery/adapters/sixteenk.py` | 16knote / 16k.club HTML + 视频 | `site/adapters/SixteenKAdapter.kt` |
| `gallery/adapters/animepictures.py` | anime-pictures JSON + `kira=2` | `site/adapters/AnimePicturesAdapter.kt` |
| `jmcomic`（依赖库） | 18comic 搜索/本子/章节/解密 | `site/adapters/JmAdapter.kt` + `net/JmCrypto.kt` |
| `gallery/registry.py` | 内置适配器 + 用户规则 + 白/黑名单 | `site/SiteRegistry.kt` |
| `gallery/rule_loader.py` | 受限 JSONPath 声明式规则 | `site/rule/RuleAdapter.kt`、`JsonPath.kt`、`RuleLoader.kt` |
| `gallery/http.py` | 站点限速、重试退避、429、Cloudflare 挑战、代理降级 | `net/HttpEngine.kt` |
| `gallery/proxy.py` | system/manual/off + bypass + 路由记忆 | `net/ProxyController.kt` |
| `gallery/cookies.py` | 域名/路径感知 Cookie + JSON 持久化 + WebView 回写 | `net/CookieStore.kt`（OkHttp `CookieJar`） |
| `gallery/service.py` | 门面 + 页/详情 TTL 缓存 | `repo/GalleryRepository.kt` |
| `gallery/thumbs.py` | 缩略图线程池 / 内存 / 磁盘 / 去重 | `media/ImageEngine.kt` |
| `gallery/media_cache.py` | 原图/视频磁盘缓存 + LRU 上限 | `media/ImageEngine.kt` 的 `media/` 目录 |
| `gallery/downloads.py` | 图库下载队列、站点目录、命名、历史 | `download/DownloadManager.kt`、`DownloadModels.kt`、`DownloadHistory.kt` |
| `jmdownloader/download.py` | JM 章节下载、zip/pdf/images、续传、`.jmdone` | Android 简化为原文件下载 + 可续传 + 相册发布；目录规则对齐 |
| `gallery/hls_proxy.py` | 本地 HLS 反向代理（补 Cookie/Referer/代理） | **删除**：Media3 HLS + `DefaultHttpDataSource` 直接注入请求头，无需本地代理 |
| `widgets/viewer.py` | 全屏查看器、缩放、翻页、缩略条、视频 | `ui/viewer/`（Fragment + ViewPager2 + ZoomableImageView + ExoPlayer 页） |
| `pages/gallery.py` | 第 1 层瀑布流（BATCH=40、token、has_more） | `ui/home/HomeViewModel` + `HomeFragment` |
| `settings.py` | JSON 设置、默认值、迁移 | `core/Settings.kt`（SharedPreferences，键名保持 `gallery_*` 前缀） |

### 1.3 数据流（Windows → Android）

```
[Windows]
GalleryPage(UI) → GalleryService.fetch/detail → SiteAdapter → HttpClient(限速/重试/代理/Cookie)
                → ThumbnailLoader(URL 去重/内存/磁盘)
                → GalleryViewerDialog(原图/视频/HLS 代理/图集条)
                → GalleryDownloadManager(命名/目录/历史)

[Android]
HomeFragment ── HomeViewModel ── GalleryRepository.fetchBatch ── SiteAdapter.search ─┐
AlbumFragment ─ AlbumViewModel ─ GalleryRepository.albumFlow ── SiteAdapter.album ──┤
ViewerFragment ─ AlbumViewModel(共享) ─ VideoHost.resolve ───────────────────────────┤
                                                                                    ▼
                                                                              HttpEngine
                                                              (UA/Referer/Cookie/限速/重试/代理/挑战)
                                                                                    │
                      ImageEngine(缩略图/原图/视频帧, 内存+磁盘) ◄────────────────────┤
                      DownloadManager(队列/续传/MediaStore) ◄────────────────────────┘
```

关键约定沿用桌面端：

- 适配器方法**同步语义、可取消**（Android 上是 `suspend`，取消靠协程）。
- 页/详情缓存 TTL：列表 90s、详情 300s；代理切换后清空列表缓存（`Settings` + `GalleryRepository.invalidate()`）。
- 列表一次上屏最多 `BATCH_SIZE = 40`，最多合并 4 个适配器页；用递增 token 丢弃过期结果。
- 站点限速默认：yande/konachan 0.9s、danbooru 0.3s、gelbooru 1.1s、wallhaven 0.45s、其他 0.6s；图片按 `img:<host>` 0.02s。
- 挑战检测：状态码 `403/503/521/522/523/524` + `cf-mitigated` 头或 8 个特征串（`just a moment` 等），命中抛 `ChallengeException`，UI 打开 WebView 验证并回写 Cookie。

---

## 2. Android 端架构

### 2.1 分层

```
┌──────────────────────────── View / XML ─────────────────────────────┐
│ MainActivity（唯一 Activity，管理分层 Fragment 回退栈 + 沉浸式）       │
│ ui/home     HomeFragment / PostAdapter                              │
│ ui/album    AlbumFragment / MediaGridAdapter                        │
│ ui/viewer   ViewerFragment / ViewerPagerAdapter / ZoomableImageView │
│             ImagePageView / VideoPageView / ThumbStripAdapter        │
│ ui/settings SettingsActivity    ui/downloads DownloadsActivity       │
│ ui/web      WebLoginActivity（登录 / Cloudflare 验证 + Cookie 同步） │
└──────────────────────────────┬───────────────────────────────────────┘
                               │ StateFlow（方向：VM → UI）
┌──────────────────────────────▼───────────────────────────────────────┐
│ ViewModel：HomeViewModel / AlbumViewModel（Activity 作用域，跨旋转）   │
│  - token 丢弃过期批次；BATCH=40；has_more；当前索引                   │
└──────────────────────────────┬───────────────────────────────────────┘
┌──────────────────────────────▼───────────────────────────────────────┐
│ Repository：GalleryRepository（页/详情 TTL 缓存、albumFlow 渐进解析）  │
└──────────────────────────────┬───────────────────────────────────────┘
┌──────────────────────────────▼───────────────────────────────────────┐
│ Site 层：SiteRegistry → 内置 Adapter / RuleAdapter（JSON+HTML 规则）   │
│  JM / Moebooru / Danbooru / Gelbooru / Wallhaven / Cosplaytele        │
│  16K / AnimePictures + 用户规则                                       │
└──────────────────────────────┬───────────────────────────────────────┘
┌──────────────────────────────▼───────────────────────────────────────┐
│ 基础设施                                                              │
│  HttpEngine（site 限速 / 重试 / 代理优先 / 挑战 / 429 / Range 下载）   │
│  CookieStore（OkHttp CookieJar + WebView 同步 + JSON 持久化）          │
│  ProxyController（system / manual / off + bypass + 失败冷却）         │
│  ImageEngine（内存 LRU + 磁盘缓存 + 去重 + EXIF + JM 切带还原）        │
│  DownloadManager（队列 / 续传 / MediaStore / 前台服务 / 历史）          │
└───────────────────────────────────────────────────────────────────────┘
```

依赖方向：UI → VM → Repository → SiteAdapter → HttpEngine；`ImageEngine`/`DownloadManager` 只依赖 HttpEngine 与 Settings，避免循环。

### 2.2 三层浏览契约

**流程分流**

- **JM**：首页作品列表 → 详情页（封面/作者/标签/页数/章节）→ 章节纵向长图阅读；不再使用图集网格/横滑查看器。
- **其他图站**：首页瀑布流缩略图 →（若为图集）纯网格 → 沉浸查看器；**非图集**在首页点击后直接进入查看器，跳过网格。cosplaytele 例外，保持第一版单行「缩略图 + 详情」列表。
- **单图查看器**：非图集、非 JM 的图站作品使用 `SinglePostViewerFragment`；左右滑动由 ViewPager2 切换，上下滑动由 `VerticalSwipeLayout` 捕获 fling 后映射上一张/下一张；每页仍用 `ImagePageView` 双指缩放。
- 是否图集由 `post.images.size / itemCount / detail()` 自动判断；16K 等需要详情才能确定媒体数量的站点先解析再决定。

**第 1 层（Home）**

- 站点 Chip（`ChipGroup` 单选）、标签搜索框、分级、榜单/周期、计数。
- **JM**：卡片列表，保留标题/作者/页数/标签与图集数量；点击 → JM 详情页。
- **其他站点**：`StaggeredGridLayoutManager` 瀑布流，**只显示缩略图**（不显示标题/作者/标签/分数）；卡片高度由原图宽高比决定；视频项仅保留播放角标。
- **cosplaytele**：保留第一版单列列表卡片，缩略图 + 标题/站点/数量/标签/分级 + 下载按钮。
- 交互：点击按流程分流；滚动到底 → `loadMore()`（阈值 6 个 item）；下拉刷新；错误 Banner（验证/重试）。
- 状态：`HomeUiState(siteId, posts, total, loading, loadingMore, hasMore, error, challengeUrl, mode, query, rating, period)`。

**第 2 层（Album，仅其他站点的图集）**

- 进入时先显示 `post.images`（若列表阶段已有），否则调用 `SiteAdapter.album()` 渐进解析：
  - 通用站点：`detail()` 补齐 → 单图/多图；
  - 16K：详情页解析 `<video>`/`<img>`；
  - 规则：`images/media` 字段直接映射。
- 纯网格 `GridLayoutManager`，列数按可用宽度动态计算（手机 2–6、平板 3–8，`values-sw600dp` 覆盖目标列宽），横竖屏重建后重新计算。
- 单元格：图片缩略图 + 序号 + 视频角标 + 当前项选中框；点击 → 第 3 层。
- 菜单：下载整个图集、浏览器打开、刷新；顶部进度条显示「已解析 N 项… / 图集已全部加载」。

**第 3 层（Viewer）**

- `ViewPager2` 横滑切换当前图集内的图片/视频（到头不跨图集、不循环；与桌面 ←/→ 语义一致）。
- 沉浸：隐藏状态栏/导航栏（`WindowInsetsControllerCompat` + 手势上滑临时唤出）；点击画面切换顶栏/底栏；顶栏/底栏 3.5s 自动隐藏（可设置），缩略条触摸/滑动时保持显示。
- 图片：`ZoomableImageView` 适应屏幕基准、双指 1×–4×、双击 2.5×/复位、拖拽边界约束、缩放时阻止 ViewPager 拦截；**直接加载原图**（`inSampleSize=1`，不缩放、不做二次压缩，仅在极端大图 OOM 时降级并记录日志）。
- 底部缩略条：进入查看器时隐藏；单击画面显示；左右滑动切页时隐藏；视频页始终不显示。再次单击可重新显示。
- 视频：每页独立 `ExoPlayer`，`attach` 时创建、`detach`/切页/退出时 `stop + release`；HLS（`.m3u8`）用 `HlsMediaSource`，其余 `ProgressiveMediaSource`；`DefaultHttpDataSource` 注入 UA/Referer/Cookie；自动播放可设置。
- 视频缩放/音量：`ZoomableVideoLayout` 接管双指缩放/平移（`texture_view`）；控制层提供 `SeekBar` 绑定 `AudioManager.STREAM_MUSIC`，硬件音量键同样生效。
- 底部缩略图条：横向 `RecyclerView` 自由滚动，不锁第一个；点击跳转；仅当目标项不可见时才滚动；选中项高亮。
- 返回：系统返回 / 关闭按钮逐级回退；每次翻页把 `currentIndex` 写入 Activity 级 `AlbumViewModel`，第 2 层 `onResume` 滚动到该项并高亮。
- 状态同步：旋转后 `ViewPager2` 恢复到 `currentIndex`；`AlbumViewModel` 持有 items，不重复请求。

### 2.3 平台差异与兼容性决策（API 29+）

| 桌面实现 | 桌面做法 | Android 做法 | 原因 |
|---|---|---|---|
| 下载落盘 | 任意路径 + `.part` 原子替换 | **Scoped Storage**：默认 `MediaStore`（`Pictures/JMComic/...`、`Movies/JMComic/...`，`IS_PENDING` 两阶段）；可选应用专属目录 | API 29+ 不能任意写公共目录；MediaStore 让文件在相册可见、卸载后保留 |
| 视频播放 | `QtMultimedia` + 本地 `HlsProxy` 补 Cookie/Referer | **Media3 ExoPlayer** + `DefaultHttpDataSource` 直接注入请求头 | 播放器直接带 Cookie/Referer，无需本地反向代理；HLS 原生支持 |
| 浏览器验证 | `QWebEngineView` + Cookie 抓取 | `WebView` + `CookieManager` 抓取，`updateFromWebView` 回写 | 平台原生；WebView UA 回写为站点 UA |
| 代理 | Windows 注册表 / 环境变量 / 手动 | `system`（`java.net.ProxySelector`，Wi-Fi 代理可能不可见）/ `manual`（http、socks5 + 认证）/ `off` + bypass | Android 无统一系统代理读取接口；手动模式更可靠 |
| 人机验证 | 内嵌浏览器手动验证 | `ChallengeException` → `VerificationBus` → `MainActivity` 自动打开 `WebLoginActivity`；WebView 轮询页面标题/`cf_clearance` 自动保存 Cookie 并广播刷新 | 减少手动点「保存并返回」；Cloudflare 需要真实浏览器环境 |
| Cookie | `requests` CookieJar + JSON | OkHttp `CookieJar` + 同结构 JSON（`{"sites":{...}}`），域名/路径/secure/expires 匹配 | 与桌面文件结构兼容，便于导出/对照 |
| 缩略图 | QThreadPool + QPixmap | 协程 + `LruCache<String, Bitmap>` + 磁盘 JPEG + in-flight 去重 + `MediaMetadataRetriever` 视频首帧 | 无 QPixmap；视频项可自动出帧 |
| 规则 | JSONPath + `.py` 插件 | JSON（受限 JSONPath）+ HTML（CSS 选择器）规则；**不支持执行代码** | Android 不能安全加载 Python；HTML 模式覆盖更多无 API 站点 |
| 超分 | waifu2x / Real-ESRGAN | **不实现**（需求明确不需要） | 体积/算力/授权 |
| 横竖屏 | 窗口自适应 | 资源限定符 + 运行时列数计算 + ViewModel + 保存状态 | 手机/平板、横竖屏一致 |

### 2.4 JM 协议移植要点（`JmAdapter` + `JmCrypto`）

- API 域名：`www.cdnhjk.net`、`www.cdngwc.cc`、`www.cdngwc.net`、`www.cdngwc.club`（启动打乱，失败轮换）。
- 图床：`cdn-msp.jmapiproxy1.cc` 等 6 个（随机选一个）。
- 请求头：`User-Agent`（App UA）、`token = md5(ts + secret)`、`tokenparam = "{ts},2.1.13"`。
- 响应：`{"code":200,"data":"<base64>"}` → AES/ECB/PKCS5，key = `md5(ts + "185Hcomic3PAPP7R")`。
- 图片：`https://{imgHost}/media/photos/{photoId}/{fileName}`；按 `scramble_id` 纵向切带重排（`aid < scramble_id` 不处理；`<268850` 固定 10 段；否则 md5 尾字符取模）。
- 登录：`POST /login`（表单）→ 响应内 `s` 作为 `AVS` Cookie；**只保存 Cookie，不保存密码**。
- 详情页：`/album?id=` 取 `series` 章节列表与元数据，点击章节再逐章进入阅读。
- 阅读页：`/chapter?id=` 取 `images`、`/chapter_view_template` 取 `scramble_id`；每页原图按宽度连续堆叠为纵向长图（`RecyclerView` + `LinearLayoutManager`，零间距），上下滑动阅读。

> 注意：JM 没有缩略图端点，首页封面使用 `_3x4` 封面；阅读页不生成缩略图，直接加载并解码原图。

---

## 3. 分步实现计划（M0–M8）

| 里程碑 | 内容 | 状态 |
|---|---|---|
| **M0 工程骨架** | Gradle（AGP 8.7 / Kotlin 2.0 / minSdk 29 / target 35）、ViewBinding、主题（深/浅）、资源、Manifest（权限、Service、FileProvider） | ✅ 已完成 |
| **M1 网络基础设施** | `HttpEngine`（限速/重试/429/挑战/代理优先/Range 下载）、`CookieStore`、`ProxyController`、`JmCrypto` | ✅ |
| **M2 模型与站点适配器** | `Post/MediaItem`、`SiteAdapter` 协议、JM/Moebooru/Danbooru/Gelbooru/Wallhaven/Cosplaytele/16K/AnimePictures、`SiteRegistry` | ✅（13 个桌面站点中 10 个已原生移植，其余可用规则补） |
| **M3 规则引擎** | 受限 JSONPath、JSON/HTML 规则、`RuleLoader`（assets + 私有 + 外部目录）、示例规则 | ✅ |
| **M4 第 1 层** | `HomeViewModel`（BATCH=40/token/has_more）、站点 Chip、搜索/分级/榜单、JM 列表 / 其他站点瀑布流、加载更多、错误 Banner | ✅ |
| **M5 第 2 层** | `AlbumViewModel` 渐进解析、动态列数纯网格、视频角标、下载整个图集、进度；非图集自动跳过 | ✅ |
| **M6 第 3 层** | 沉浸全屏、ViewPager2、缩放/双击/拖拽、视频 ExoPlayer 释放、缩略图条自动隐藏、位置回写 | ✅ |
| **M7 下载与存储** | `DownloadManager`（队列/续传/取消/重试）、MediaStore/应用目录、前台服务、历史、设置 | ✅ |
| **M8 打磨与验收** | 平板/横竖屏、深色/浅色、WebView 验证、缓存清理、静态检查、文档 | ✅ 已安装 JDK 17 / Android SDK 35 / Gradle 8.9，`assembleDebug` 通过并在 API 35 模拟器完成三层浏览、视频、下载、代理、规则与旋转实测 |
| **M9 JM 阅读改版** | JM 首页 → 详情页（章节）→ 纵向长图阅读；原图全分辨率；其他站点瀑布流/非图集直开 | ✅ 已完成并在模拟器验证 |

### 后续可扩展（不在本期）

- 原生移植剩余站点（allgirl / anihonet / eshuushuu / nekomaru / huamao / uhdpaper）；
- SAF 目录选择（`DocumentFile` 写入用户选定目录）；
- 动图（GIF/动态 WebP）播放、视频手势（亮度/音量/倍速）；
- JM 收藏夹/评论/签到（协议已在 `JmAdapter` 内预留 `api()`）；
- 单元测试（JsonPath、命名规则、`JmCrypto.segments`）。

---

## 4. 数据模型与状态

```kotlin
data class Post(site, id, title, previewUrl, sampleUrl, fileUrl, width, height,
                ext, tags, tagTypes, score, rating, pageUrl, author,
                itemCount, images: List<MediaItem>, kindHint, extra)

data class MediaItem(id, url, previewUrl, sampleUrl, width, height, ext,
                     kind: IMAGE|VIDEO, embedUrl, pageUrl, chapter, title,
                     sizeBytes, descramble: Descramble?)

data class Descramble(aid, scrambleId, fileName)
```

- `Post.images` 为空时按站点分两种：列表已带原图（yande/danbooru/...）直接单图查看；需要详情的站点（16K）先解析，若仍只有一项则跳过第 2 层。
- `MediaItem.kind` 由 `media_type` 或扩展名决定；视频保留 `embedUrl`（cosplaytele 的 `cossora.stream` iframe）供第 3 层懒解析。
- `descramble` 只由 JM 适配器填写，`ImageEngine` 解码后按 `JmCrypto.segments()` 还原。

---

## 5. 验证方式与已知限制

**已验证（无网络/无 SDK）**

- `tools/balance_check.py`：全部 Kotlin 文件括号平衡（模板字符串感知）。
- `tools/resource_check.py`：`@string/@color/@dimen/@drawable/@menu` 引用与 ViewBinding 字段全部存在。
- `tools/import_check.py`：工程内 import 均可解析。
- 所有 XML 经 .NET `XmlDocument` 校验为良构。

**实机验证（API 35 模拟器）**

- JDK 17 + Android SDK 35 + Gradle 8.9 环境下 `assembleDebug` 成功，APK 安装启动无崩溃。
- yande.re、16K Note、JM 列表通过主机代理加载成功（JM `共 10000 · 已加载 80`）。
- 本地 JSON 规则 + 本地媒体服务验证了多图/视频图集、网格、查看器缩放、视频 ExoPlayer 播放与切页释放、缩略图条、返回位置同步。
- 整本下载实测：5 张 JPG 写入 `Pictures/JMComic/...`、1 个 MP4 写入 `Movies/JMComic/...`，MediaStore 可查询。
- 竖屏 2 列 / 横屏 6 列，查看器旋转保持 2/6；详见 `docs/VERIFICATION.md`。

**仍需专项验证**

- JM 章节图片的切带解密涉及成人内容，仅代码审查，未做视觉回归；HLS 未做真实播放回归。
- AVIF 预览、动画 GIF/WebP、SAF 目录、断点续传中断恢复未做专项回归。
- 无物理真机；仅 API 35 x86_64 模拟器，未覆盖 ARM/厂商 ROM。
