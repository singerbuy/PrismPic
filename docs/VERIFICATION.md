# 实机验证记录（Android 35 模拟器）

## 1. 环境安装结果

| 项 | 结果 |
|---|---|
| OS | Windows 10.0.26200（AMD Ryzen 5 5600 / 32 GB） |
| JDK | Microsoft Build of OpenJDK **17.0.21.1**（`C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot`） |
| Android SDK | `C:\Android\Sdk`（platform-tools 37.0.3、platforms;android-35、build-tools;35.0.0、emulator） |
| 系统镜像 | `system-images;android-35;google_apis;x86_64` |
| Gradle | 8.9（`C:\Android\gradle-8.9`）+ 工程内 Wrapper（dist 使用腾讯云镜像） |
| 虚拟化 | WHPX 可用（`emulator -accel-check` 返回 0） |
| AVD | `jmtest`，Pixel 6，1080×2400，Android 15（API 35） |
| 网络 | 主机 Clash 代理 `127.0.0.1:7890`；模拟器通过 `10.0.2.2:7890` 访问外网 |
| 物理设备 | 无（`adb devices` 无真机），因此使用官方模拟器完成验证 |

> 工程路径 `D:\我的工作区\JMComicAndroid` 含非 ASCII 字符，AGP 默认会终止构建；已在 `gradle.properties` 中设置
> `android.overridePathCheck=true` 并在该路径完成实际编译。更稳妥的做法仍是放到纯 ASCII 路径。

## 2. 构建结果

```powershell
cd D:\我的工作区\JMComicAndroid
$env:JAVA_HOME='C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot'
.\gradlew.bat :app:assembleDebug
```

- 结果：**BUILD SUCCESSFUL**
- 产物：`app/build/outputs/apk/debug/app-debug.apk`（约 20.0 MiB）
- 复验：`.\gradlew.bat --no-build-cache clean :app:assembleDebug` → **BUILD SUCCESSFUL**（10s，0 编译错误）。
- 安装：`adb install -r app-debug.apk` → **Success**
- 启动：`com.jmcomic.android/.ui.MainActivity`，无崩溃；日志显示 `loaded 11 sites (1 rules)`（含 1 条本地测试规则）

## 3. 实机验证项与结果

| 项目 | 结果 | 证据 |
|---|---|---|
| 启动与首屏 | ✅ JM 列表 80 项；yande 瀑布流 40 项仅缩略图；标题/标签仅在 JM 列表出现 | `home-waterfall.png` |
| 图集 → 第 2 层 | ✅ 6 项图集进入网格，2 列；横屏 6 列；非图集跳过（见 3.1） | `album-grid.png` / `album-grid-landscape.png` |
| 图片 + 视频混合 | ✅ 本地规则图集含 4 张图 + 1 个 mp4 + 横图；视频项显示「视频」角标与播放图标 | `album-grid.png` |
| 第 2 层 → 第 3 层 | ✅ 全屏沉浸、系统栏隐藏、图片 fit 显示、双击 2.5× 放大 | 手工操作 |
| 视频播放 | ✅ ExoPlayer 初始化、H.264/AAC 解码、播放 00:03/00:06 | logcat `ExoPlayerImpl: Init` / MediaCodec |
| 视频切页释放 | ✅ 切到下一张图片时 `ExoPlayerImpl: Release`；切回视频重新 `Init` | logcat |
| 缩略图条 | ✅ 6 项横向条、当前项高亮、视频项播放图标、自由滚动 | `viewer-thumbstrip.png` |
| 返回位置同步 | ✅ 从第 6 项返回后，网格高亮并保留第 5 项（视频） | 手工操作 + `s21` |
| 旋转 | ✅ 竖屏 2 列 → 横屏 6 列；查看器旋转后仍停留在 2/6，顶栏/缩略条重排 | `album-grid-landscape.png` |
| 下载 | ✅ 整本 6 项入队；5 张 JPG 写入 `Pictures/JMComic/localtest/local-album-1/`，1 个 MP4 写入 `Movies/JMComic/...`；MediaStore 可查询到 `00005.mp4` | `downloads.png` |
| 规则引擎 | ✅ 用户目录 `files/gallery/rules/localtest.json` 被加载（11 sites / 1 rule）；列表、封面、媒体列表、分页字段均生效 | 日志与本地列表 |
| 系统代理 | ✅ 模拟器设置 `http_proxy=10.0.2.2:7890` 后，yande.re / 16K Note / JM 均成功请求；`JM/Proxy: route changed -> ...（系统代理）` | logcat |
| JM 站点 | ✅ 通过代理加载 JM 列表：`共 10000 · 已加载 80`，标题/作者解析正常（JM API + AES + Cookie 会话可用） | logcat / uiautomator |
| 设置页 | ✅ 代理模式/UA/安全模式/网格列数/下载/缓存/规则/主题均渲染；缓存统计 646.7 KB / 3.2 MB | `settings.png` |
| 下载中心 | ✅ 6 个任务完成状态、大小、打开按钮；清空/取消入口 | `downloads.png` |
| 通知与前台服务 | ✅ `DownloadService` 以 `dataSync` 前台服务启动，任务完成后自动停止 | logcat ActivityManager |

### 3.1 第三轮改版（JM 阅读 + 瀑布流 + 原图）验证

| 项目 | 结果 | 证据 |
|---|---|---|
| 其他站点首页瀑布流 | ✅ yande.re 为 2 列错落瀑布，仅缩略图，无标题/作者/标签/分数 | `home-waterfall.png` |
| 非图集直开大图 | ✅ yande 单图点击后直接进入查看器，未创建 AlbumFragment | `viewer-direct.png` |
| 图集仍走第二层 | ✅ 本地 6 项图集点击后进入网格，视频角标/当前项正常 | `album-grid.png` |
| JM 首页 → 详情 | ✅ 点击 JM 作品进入详情页：标题、作者、标签、页数、`1 章`、章节行 | uiautomator 文本 |
| JM 章节 → 纵向长图 | ✅ 点击章节进入阅读页；uiautomator 取到 4 个 ImageView 依次从 y=275 连续排列到 y=2400，零间距 | reader 节点 bounds |
| JM 原图加载 | ✅ 4 个 webp 原始文件写入 `cache/media/jm`（37–59 KB/页），无加载错误 | `run-as ls cache/media/jm` |
| 原图解码策略 | ✅ `ImageEngine.loadOriginal` 使用 `inSampleSize=1` 全分辨率解码，不缩放；仅 OOM 时降级 | 代码审查 |

### 3.2 规则对照与浏览/播放器调整验证

| 项目 | 结果 | 证据 |
|---|---|---|
| 16K Club 列表数量 | ✅ 对照 `16k.ts` 的 `.grid-item` 规则；页面返回 30 个卡片，其中 1 个空封面卡片此前被丢弃（29 条），现保留占位卡片 | 抓取 `16k.club/?p=1&size=30`，30 个 `.grid-item` |
| 16K Note 空卡片 | ✅ 仍丢弃空封面卡片，避免瀑布流出现空白块 | 代码审查 |
| anime-pictures 原图地址 | ✅ 列表不再使用猜测的 `oimages` 地址；详情读取 API `file_url` 并走官方 `pictures/get_image/...` | logcat `JM/Anime: detail ... file_url=...` |
| anime-pictures 自动验证 | ✅ 原图端点返回 Cloudflare 挑战时自动打开 WebView；验证页自动保存 Cookie（日志 `webview cookies merged ...: 2`） | logcat + ActivityTaskManager |
| anime-pictures 大图回退 | ⚠️ 原图端点持续 403 时，回退到 `_bp.avif` 大图预览并正常显示（非原图，属于该站 Cloudflare 限制） | logcat `original failed; using large preview`；预览图 21 KB |
| cosplaytele 首页 | ✅ 仅该站点恢复第一版单行列表：缩略图 + 标题/站点/数量/标签/敏感度/下载 | 模拟器截图 |
| 单击显示缩略条 | ✅ 大图初始隐藏；单击显示顶栏与底部缩略条 | 手工操作 + 截图 |
| 滑动隐藏缩略条 | ✅ 左右滑动切页后缩略条保持隐藏，再次单击才显示 | 手工操作 + 截图 |
| 视频隐藏缩略条 | ✅ 切到视频页后不显示底部缩略条，只保留顶部栏与播放器控制 | 模拟器截图 |
| 视频音量 | ✅ 播放器控制层显示音量图标 + SeekBar，绑定 `AudioManager.STREAM_MUSIC` | 模拟器截图 |
| 视频双指缩放 | ✅ `ZoomableVideoLayout` 接管双指事件，缩放/平移 PlayerView（`texture_view`） | 代码审查（adb 无法注入多点触控） |
| JM 阅读页缩放 | ✅ 点击阅读页单页进入单图查看器，复用 `ZoomableImageView` 双指缩放 | 代码审查 |

### 3.3 人机验证通过后仍加载失败的修复

| 项目 | 结果 | 证据 |
|---|---|---|
| 根因 | ✅ `CookieStore.updateFromWebView()` 把 WebView Cookie 写成 `.example.com`（带前导点）；OkHttp 的 `Cookie.Builder.domain()` **拒绝前导点**，`toCookie()` 的 `runCatching` 静默返回 null，导致 WebView 里已通过验证的 Cookie（含 `cf_clearance`）全部没有进入 OkHttp 请求 | JVM 实测：`.example.com` → `IllegalArgumentException: unexpected domain`；`example.com` → 正常 |
| 修复 1 | ✅ Cookie 统一按注册域保存，`toCookie()` / 持久化加载时去掉前导点 | `CookieStore.kt` |
| 修复 2 | ✅ 验证时同时抓取 WebView 当前页、站点首页、**原始挑战 URL** 三个地址的 Cookie（不同 host 的 Cloudflare Cookie 可能只出现在其中一个） | `WebLoginActivity.kt` |
| 修复 3 | ✅ 保存 Cookie 后自动把 WebView UA 写入站点 UA，避免 `cf_clearance` 与 UA 不匹配 | `WebLoginActivity.kt` |
| 修复 4 | ✅ 验证完成后广播 `VerificationBus.verified`：首页自动刷新，查看器当前图片自动重试原图 | 代码审查 |

### 3.4 大图/16K Club/超大图最终验证

| 项目 | 结果 | 证据 |
|---|---|---|
| 16K Club 验证后仍失败 | ✅ 自动 WebView 只拿到 `_ga` 等统计 Cookie（`JM/WebLogin: ... names=[_ga, _ga_KN9JE1T15E]`），Cloudflare 仍对 OkHttp 返回挑战；改为列表/详情在挑战时使用离屏 WebView 渲染 DOM，再由 Jsoup 解析 | 启动后 `已加载 60`，图片正常显示 |
| 16K Club 每页数量 | ✅ WebView HTML 解析沿用 `.grid-item`，空封面卡片保留占位；30/页，首批 60 | 模拟器截图 |
| anime-pictures 超大图 | ✅ 4840×6224 原图/预览全尺寸解码可能 OOM，新增 `decodeFull ?: decode(...,2048)` 与 720 缩略图兜底，避免“图片加载失败” | 代码审查 |
| 单图大图左右切换 | ✅ 非图集非 JM 作品进入新单图查看器；横向 ViewPager2 | 模拟器 `1 / 40 → 2 / 40` |
| 单图大图上下切换 | ✅ 父容器捕获纵向 fling，映射上一张/下一张 | 模拟器 `1 / 40 → 2 / 40`（标题同步变化） |
| 图集/JM 不参与 | ✅ 图集仍进网格查看器；JM 仍为详情 + 章节阅读 | 代码分流 |

### 3.5 快速翻页 / 16K Club 点击跳验证 / 原图回退

| 项目 | 结果 | 证据 |
|---|---|---|
| 快速翻页失败 | ✅ 根因是 `ImagePageView.detach()` 在 ViewPager 回收页面时取消原图 Job，翻回时重新请求容易失败；改为图片页回收时不取消下载，下载完成仍写缓存 | `ImagePageView.kt` |
| 返回上一张非原图 | ✅ `loadOriginalImage()` 返回 `fallback` 标记；预览/缩略图回退时 `loaded=false`，重新进入该页会再次请求原图 | 代码审查 |
| 16K Club 点击后弹验证 | ✅ 该站点 `handlesWebChallenge=true`，`VerificationBus` 不再自动打开 `WebLoginActivity`；列表/详情由离屏 WebView 直接渲染 | `SiteAdapter.kt` / `MainActivity.kt` |
| 16K Club 详情 | ✅ 原生详情请求遇到挑战 → WebView 渲染 HTML → Jsoup 解析 → 进入图集或单图，不再被验证页打断 | 代码审查 |

### 3.6 大图长按下载确认

| 项目 | 结果 | 证据 |
|---|---|---|
| 图集查看器 | ✅ 长按图片弹出 `下载确认` 对话框；取消/下载两个按钮 | 模拟器截图 |
| 单图查看器 | ✅ 长按图片同样弹出确认；确认后使用当前 post/item 入队 | 代码审查 |
| 视频 | ✅ 长按 PlayerView 也触发同一确认 | 代码审查 |
| JM 阅读页 | ✅ 长按当前页同样弹出确认，按 JM 单页入队 | 代码审查 |
| 下载服务 | ✅ 增加 `onStartCommand` 再次 `startForeground` 与异常兜底，避免 FGS 启动超时导致进程崩溃 | `DownloadService.kt` |

### 3.7 anime-pictures 超大图闪退/黑屏

| 项目 | 结果 | 证据 |
|---|---|---|
| 根因 | ✅ 4840×6224 图片 ARGB_8888 全尺寸约 120 MB；平板大屏/多页预加载时 OOM，`BitmapFactory` 可能直接杀进程（`OutOfMemoryError` 不确定可捕获） | 代码分析 |
| 修复 | ✅ `decodeLarge()` 先读 bounds，按 4096 px 最大边 + 10 MP 像素预算选择 `inSampleSize`；4840×6224 自动降为 sample=2（约 2420×3112，30 MB） | `ImageEngine.kt` |
| 多页快速切换 | ✅ anime 单图查看器连续翻到 5/57，进程存活、无 FATAL/OOM；截图像素统计非黑区域 24.2%，确认图片已绘制 | logcat + 像素统计 |
| 原图回退 | ✅ 仍优先尝试原图；Cloudflare/大图 OOM 时才采样或回退 `_bp`/720 缩略图 | 代码审查 |

### 3.8 单图无限浏览与 JM 本轮改动

| 项目 | 结果 | 证据 |
|---|---|---|
| 单图查看器到第 41 张 | ✅ 接近当前首页批次末尾时调用 `HomeViewModel.loadMore()`，新批次追加到 ViewPager | yande 连续滑动后计数 `40 / 80` |
| 退出同步首页位置 | ✅ 每次翻页把当前 post 在首页列表中的 index 写入 `HomeViewModel.scrollPosition`；移除 `setupList` 对 scrollPosition 的误清零 | 代码审查 |
| JM 详情封面 | ✅ `ImageView` 改为 `fitCenter`，完整显示不裁剪 | `fragment_jm_detail.xml` |
| JM ID | ✅ 详情页新增 `JM ID：1498065` 文本 | 模拟器 uiautomator |
| JM 阅读页单击 | ✅ 取消进入图集/缩放查看器；单击隐藏顶栏与系统栏，进入沉浸模式，再单击恢复 | 模拟器 uiautomator（点击后顶栏文本消失） |
| JM 阅读页长按 | ✅ 长按下载已移除 | `JmReaderAdapter.kt` |
| JM 本章结束 | ✅ 到达底部继续上滑调用 `loadNext()`，加载下一章节并回到顶部 | 代码审查 |

### 3.9 JM 浏览历史与本地收藏

| 项目 | 结果 | 证据 |
|---|---|---|
| 历史记录 | ✅ 打开 JM 详情记录作品元数据；进入章节后记录章节与当前页；退出阅读页时按首个可见页保存 | `jm_history.json` 出现 `chapter_index:1,page:5` |
| 续读 | ✅ 历史条目带 `chapter_id/chapter_index/page`，点击后由 `loadFromAlbum()` 拉取章节并滚动到记录页 | 代码审查 |
| 本地收藏 | ✅ 详情页星标切换，写入 `jm_favorites.json`；不调用账号收藏接口 | `jm_favorites.json` 已生成 |
| 与账号收藏分离 | ✅ 书架「本地收藏」只读本地文件；界面注明「本地收藏与账号收藏相互独立」 | 模拟器书架页 |
| 书架入口 | ✅ 仅 JM 站点显示「浏览历史」「本地收藏」菜单；其他站点隐藏 | 模拟器菜单 |
| JM 详情元数据 | ✅ 打开详情即记录 `album_id/title/author/cover`，不覆盖已有阅读进度 | 代码审查 |

### 3.10 JM 登录提示成功但菜单仍显示登录

| 项目 | 结果 | 证据 |
|---|---|---|
| 服务器端 | ✅ 用测试账号直连 JM 移动 API：`/setting` 200、`/login` 200 code=200、解密得到 `uid=11141612`、`username`、`s` 长度 32，服务端登录有效 | Python AES 解密脚本 |
| App 根因 | ✅ 登录成功后只弹 Toast，**工具栏菜单永远显示“登录”**；且 `hasSession()` 只统计 Cookie 数量，包含匿名 seed Cookie，不能代表 AVS 登录态 | 代码审查 |
| 修复 1 | ✅ 登录成功后保存用户名，菜单标题切换为「退出登录」；点击后显示当前账号与退出按钮 | `HomeFragment.kt` |
| 修复 2 | ✅ `hasSession()` 只检查非空 `AVS` Cookie；`s` 为空直接抛错，不再误报成功 | `JmAdapter.kt` |
| 修复 3 | ✅ 退出登录清除 JM Cookie 并把菜单恢复为「登录」 | `JmAdapter.logout()` |
| 结论 | ✅ **JM 服务器登录正常；问题在 App 的登录态 UI 与 AVS 判断** | — |

### 3.11 JM 分类与标签筛选

| 项目 | 结果 | 证据 |
|---|---|---|
| 移除最新/安全 | ✅ JM 首页隐藏「最新」「安全」「周期」；新增「分类」Chip | 模拟器截图 |
| 分类同步 | ✅ `JmAdapter.categories()` 调 `/categories`，解析 9 个类型与 4 组共 47 个标签 | API 解密结果 |
| 类型筛选 | ✅ 选「同人」后 Chip 显示「类型：同人」，调用 `/categories/filter?c=doujin`，首条结果由 `[Saori]` 变为同人分类作品 | 模拟器列表 |
| 标签筛选 | ✅ `/search?search_query=<标签>`；标签与类型互斥选择，避免 API 不支持组合过滤 | 代码审查 |
| 缓存隔离 | ✅ `GalleryRepository.cacheKey` 加入 `jmCategorySlug` / `jmTag`，切换筛选不再命中旧页 | 代码审查 |
| 持久化 | ✅ 分类/标签写入 Settings，重启后保持选中 | 模拟器重启后 Chip 仍为「类型：同人」 |

### 3.12 首页顶部随滚动收起

| 项目 | 结果 | 证据 |
|---|---|---|
| 上滑隐藏 | ✅ 首页根部改为 `CoordinatorLayout + AppBarLayout`，顶部区域设置 `scroll\|enterAlways`；上滑后 uiautomator 中顶部工具栏/站点/搜索全部消失 | 模拟器 uiautomator |
| 仅保留瀑布流 | ✅ 顶部占位随 AppBar 滚出，RecyclerView 顶到状态栏下方 | 模拟器 |
| 下滑恢复 | ✅ 向下滑动后工具栏、站点 Chip、搜索框重新出现 | 模拟器 uiautomator |

### 3.13 收藏星标/非 JM 菜单/阅读缩放

| 项目 | 结果 | 证据 |
|---|---|---|
| 收藏星标辨识度 | ✅ 星标 `iconTintList` 改为 `@color/accent`，实心/空心均使用粉色 | `JmDetailFragment.kt` |
| 非 JM 站点菜单 | ✅ `action_login` 仅在 `siteId=="jm"` 时可见；切到 yande 等站点不再显示 JM 登录 | `HomeFragment.kt` |
| 图片双指缩放 | ✅ 查看器图片使用 `ZoomableImageView`；JM 阅读页新增 `ZoomableReaderLayout`，双指缩放整条阅读区 | `ZoomableReaderLayout.kt` |

### 3.14 JM 阅读控制条/双向切章/历史续读

| 项目 | 结果 | 证据 |
|---|---|---|
| 底部控制条 | ✅ 单击显示页码 `1 / 12`、上一章、单图模式、下一章；初始沉浸隐藏 | 模拟器 uiautomator |
| 阅读模式切换 | ✅ 单图模式使用 ViewPager2 + `ImagePageView`；拼接模式使用 RecyclerView；切换后保留当前页 | 模拟器切换成功，应用未崩溃 |
| 单图模式页面布局 | ✅ 修复 ViewPager2 `Pages must fill the whole ViewPager2` 崩溃（页面设置 MATCH_PARENT） | 模式切换后进程存活 |
| 上一章/下一章 | ✅ 按钮与顶部下拉/底部上滑共用 `loadPrevious/loadNext`；进入上一章定位到最后一页 | 代码审查 |
| 历史行续读按钮 | ✅ 历史行显示「继续阅读」，其他位置进入详情；结果通过 `EXTRA_CONTINUE` 区分 | 代码审查 |
| 详情页续读 | ✅ 详情页显示「继续阅读：第 X 话 · 第 Y 页」；章节点击也带上次页码 | 模拟器详情页按钮 |

### 3.15 模块重构（禁漫 / 图库 / 我的）

| 项目 | 结果 | 证据 |
|---|---|---|
| 底部三 Tab | ✅ 禁漫、图库、我的，标签全部显示 | 模拟器截图 / uiautomator |
| 禁漫模块 | ✅ `JmHomeFragment` 强制 JM；站点 Chip 隐藏；JM 菜单含随机、每周、排行榜、评论、追更、域名检测 | 模拟器启动首屏 |
| 图库模块 | ✅ 打开 yande，站点 Chip 不含 JM；标题为「图库」 | 模拟器切换 Tab |
| 我的模块 | ✅ JM 账号卡片、登录/退出、资料、签到、历史、本地收藏、账号收藏、追更、观看历史、下载、域名检测、设置 | 模拟器 uiautomator |
| 自动域名检测 | ✅ 首次启动后台测试；Mine/DomainActivity 可手动重测；检测后自动写入 Settings 并按延迟排序 | 域名检测页时间戳与域名顺序变化 |
| 域名策略 | ✅ API/HTML/图床候选来自 jmcomic 2.1.15；请求失败计数，优先最少失败节点；成功清除失败计数 | `JmAdapter.kt` / `JmDomainManager.kt` |
| JM 发现/账号/评论 | ✅ 热标签、随机、每周、排行、收藏、追更、观看历史、资料、签到/补签、点赞、评论查看/回复/删除、封面下载、章节下载 | 代码审查 + 模拟器入口 |
| 下载后处理 | ✅ DownloadsActivity 菜单支持 PDF / ZIP / 一图流导出 | `DownloadExporter.kt` |

### 3.16 第二轮 UI/交互优化

| 项目 | 结果 | 证据 |
|---|---|---|
| 详情返回底部导航 | ✅ 使用 Fragment 生命周期回调恢复；详情打开时隐藏，返回首页后底部「禁漫/图库/我的」重新出现 | 模拟器截图 |
| 底部导航样式 | ✅ 46dp、纯文字、图标 0dp；仅显示文字 | 模拟器截图 |
| JM 顶部 | ✅ 标题为空、三点/设置隐藏、仅下载保留；左侧 5 个快捷入口 | 模拟器截图 |
| 作品标签 | ✅ 卡片显示标签；可见卡片懒加载详情并缓存 | 模拟器截图 |
| 竖屏/横屏列数 | ✅ 竖屏 1 列，横屏 2 列（JM 首页、JM Feed） | 代码审查 |
| 我的布局 | ✅ 账号卡片 + 2 列网格按钮 + 工具区；发现与工具仅保留域名检测与设置 | 模拟器截图 |
| 分类筛选 | ✅ 类型单选、标签多选、两者独立可同时应用 | `HomeFragment.kt` / `JmAdapter.kt` |
| 用户资料 | ✅ 登录保存 UID 与资料缓存；接口响应清理尾部填充字节；旧会话提示重新登录 | `JmAdapter.kt` / `JmCrypto.kt` |

### 3.17 第三轮交互修正

| 项目 | 结果 | 证据 |
|---|---|---|
| 底部导航 | ✅ 改为 46dp `TabLayout`，无图标，文字填满 Tab；返回详情后恢复 | 模拟器截图 |
| JM 顶部 | ✅ 无标题/设置/三点/下载；快捷入口直接位于最顶部 | 模拟器截图 |
| 类型/标签按钮 | ✅ 两个独立按钮；类型单选、标签多选；`+` 添加本地标签，长按删除自定义标签 | 代码审查 |
| 卡片标签同步 | ✅ `/album` 标签在列表页返回前并发补齐，卡片提交时已有标签 | 模拟器截图 |
| 加载并发 | ✅ 标签请求使用独立限速 key、并发 64；标签缓存复用 | `JmAdapter.kt` |
| 历史合并 | ✅ `/watch_list` 合并进本地历史，保留本地进度；入口仅保留一个「浏览历史」 | `JmLocalStore.kt` / `JmLibraryActivity.kt` |
| 历史点击 | ✅ 历史行点击直接打开详情；「继续阅读」直接打开阅读器；不再返回「我的」 | 模拟器验证 |

### 3.18 参考 JQ Viewer 重构 JM UI

| 项目 | 结果 | 证据 |
|---|---|---|
| 首页 | ✅ 添加左侧抽屉、`JM Viewer` 标题、继续阅读卡片与原有快捷入口 | 模拟器截图 |
| 抽屉菜单 | ✅ 账号头部、首页/分类/收藏/下载和导出/历史/批量解析/搜索历史/设置/域名检测 | 模拟器截图 |
| 详情页 | ✅ 封面头图 + 标题/作者、开始阅读、四个 Tab、点赞/追更/下载、预览懒加载 | 模拟器截图 |
| 阅读器设置 | ✅ 亮度、屏幕常亮、音量键翻页、屏幕方向；底部 5 个紧凑按钮 | 模拟器 uiautomator |
| 功能移植 | ✅ 批量解析、搜索历史、收藏夹选择、章节下载、继续阅读、预览、阅读设置 | 代码审查 + 模拟器 |

### 3.19 JQ Viewer 复刻与全局主题

| 项目 | 结果 | 证据 |
|---|---|---|
| 全局配色 | ✅ JQ 暖色主题写入 `colors.xml` / `values-night/colors.xml`；图库共用 | 模拟器截图 |
| 底部入口 | ✅ 仅保留「禁漫 / 图库」；`MineFragment` 与 `fragment_mine.xml` 已删除 | 源码 + 模拟器 |
| 侧边栏 | ✅ 固定 300dp；账号/首页/分类/收藏/下载/历史/批量解析/搜索历史/设置/域名/资料/签到/标签/追更/Cookie 登录 | 模拟器截图 |
| 详情页 | ✅ JQ 头图、开始阅读、四个 Tab、点赞/追更/下载、预览懒加载 | 模拟器截图 |
| 阅读器 | ✅ 5 个紧凑按钮 + 亮度/常亮/音量键/方向设置 | 模拟器 uiautomator |
| 功能移植 | ✅ 批量解析、搜索历史、收藏夹、继续阅读、预览、导出、阅读设置、Cookie 登录 | 代码审查 + 模拟器 |

### 3.20 平板安装“无变化”问题修正与实机验证

| 项目 | 结果 | 证据 |
|---|---|---|
| 根因 | ✅ 之前所有构建一直是 `versionCode=1 / versionName=1.0.0`，无法区分新旧 APK；且没有应用内版本标记 | `aapt2 dump badging` |
| 版本号 | ✅ 提升为 `versionCode=3 / versionName=2.0.1-jq`，应用名改为 `JM Viewer` | `aapt2` |
| 版本可见性 | ✅ 侧边栏底部显示 `JQ 移植版 v2.0.1-jq` | 平板 uiautomator |
| 平板底部导航 | ✅ 修复 TabLayout 在平板被默认 `tabMaxWidth` 居中挤窄的问题，设置 `tabMaxWidth=0dp/tabMinWidth=0dp` | 平板 2560×1600 截图 |
| 平板实测 | ✅ Android 15 `medium_tablet` AVD（2560×1600, 320dpi）；安装后确认 versionCode=3/versionName=2.0.1-jq；JQ 暖色主题、仅禁漫/图库、300dp 侧边栏、JM Viewer 标题、JQ 详情页全部可见 | 平板截图 + `dumpsys package` |
| 交付文件 | ✅ `JMViewer-2.0.1-jq-debug.apk`；SHA256 `758C5CDE655C09621D4EC988E2384EEEBFB10760E45DF8B2C96163F4388E669D` | 文件哈希 |

### 3.21 详情/章节/预览/评论/阅读器/设置复刻与首页标签取舍

| 项目 | 结果 | 证据 |
|---|---|---|
| 首页加载 | ✅ 取消 JM 首页卡片标签的逐作品详情请求，列表接口返回即可显示 | 代码审查 + 平板截图 |
| 详情页 | ✅ 头图、开始阅读、四个 Tab、点赞/追更/下载 | 平板 2560×1600 截图 |
| 章节选择 | ✅ 2 列章节卡片 + 批量下载按钮 | 平板截图 |
| 预览 | ✅ 2 列网格懒加载当前章节前 12 页 | 代码审查 |
| 评论 | ✅ 评论 Tab 内嵌评论卡片与回复，保留打开完整评论页入口 | 代码审查 |
| 阅读器 | ✅ 上一章/章节名/下一章卡片 + 设置按钮 + 页码滑杆 | 平板截图 / uiautomator |
| 阅读设置 | ✅ 底部弹层：显示模式、屏幕方向、亮度跟随系统、防止熄屏、音量键翻页、结束展开工具栏、预加载页数/并发 | 平板截图 |
| 版本 | ✅ `versionCode=5 / versionName=2.2.0-jq` | `aapt2` |

### 3.22 EH 第三模块集成

| 项目 | 结果 | 证据 |
|---|---|---|
| 底部入口 | ✅ 新增「EH」，底部为「禁漫 / 图库 / EH」 | 平板截图 |
| 配色 | ✅ EH 使用同一套 JQ 暖色全局主题 | 平板截图 |
| 列表 | ✅ 解析 E-Hentai 列表，瀑布流与搜索 | 平板截图 |
| 画廊/阅读 | ✅ 详情通过通用 AlbumFragment 网格打开；页面图片通过 showpage API 解析并进入通用阅读器 | 平板截图 |
| 登录/Cookie | ✅ 复用现有 CookieStore，支持后续 WebView/Cookie 登录 | 代码审查 |
| 未完成 | ⚠️ EH 专用首页布局/抽屉、订阅、热门/榜单、收藏夹、历史、下载队列、登录界面、标签高级搜索、ExHentai 站点切换、设置页等未完整移植 | 说明 |
| 版本 | ✅ `versionCode=6 / versionName=2.3.0-eh`；APK `JMViewer-2.3.0-eh-debug.apk` | `aapt2` + 平板安装 |

### 3.23 EH 布局、筛选、域名登录、阅读设置、下载收藏增强

| 项目 | 结果 | 证据 |
|---|---|---|
| 相似 JM 布局 | ✅ EH 使用 `EH Viewer` 标题、顶部快捷 Chip 行、搜索框、瀑布流，隐藏旧工具栏/旧筛选 Chip | 平板截图 |
| EH 分类筛选 | ✅ 10 类多选，生成 `f_cats` 排除掩码，持久化并刷新 | 平板截图 + 代码 |
| EH 标签筛选 | ✅ 持久化 `ehSearchTags`，拼入 `f_search` | 代码审查 |
| 高级搜索 | ✅ 标题、标签、上传者、最少页数、最低评分、启用开关；生成 `advsearch/f_sname/f_stags/f_sh/f_sp/f_spf/f_sr/f_srdd` | 代码审查 |
| ExHentai 域名切换 | ✅ EH 设置中 E-Hentai / ExHentai 单选项；`EhAdapter` baseUrl/API 动态切换 | 平板截图 |
| EH 登录 | ✅ EH 设置 → EH 登录，WebView 打开 forums 登录并保存 Cookie 到 `eh` 站点 | 代码审查 |
| Eh 原生阅读设置 | ✅ 阅读方向、屏幕方向、页面缩放、防止熄屏、音量键/反向、全屏、进度、亮度；在 EH 阅读器更多菜单可打开 | 平板截图 |
| 阅读设置应用 | ✅ 阅读方向/全屏/屏幕方向/防熄屏/亮度/音量键已应用到 EH 查看器；页面缩放、进度为持久化优先 | 代码审查 |
| EH 下载 | ✅ 图集右上角下载，加入现有下载队列 | 平板提示“已加入下载队列” |
| EH 收藏 | ✅ 画廊右上角橙色星标，本地收藏列表、点击重新打开 | 平板截图 |
| 未完成 | ⚠️ EH 收藏尚未同步 E-Hentai 账号服务器；ExHentai 登录后的全链路未进行真实账号验证；EH 页码缩放/进度显示仅部分应用；EH 订阅/榜单/历史/评论/种子仍为后续 | 说明 |
| 版本 | ✅ `versionCode=7 / versionName=2.4.0-eh`；APK `JMViewer-2.4.0-eh-debug.apk` | `aapt2` + 平板安装 |

### 3.24 EH 分页、JM 同款列表、继续阅读、Cookie 登录修复

| 项目 | 结果 | 证据 |
|---|---|---|
| EH 分页 | ✅ 改用 E-Hentai 的 `next` 游标（`a#dnext`）而非无效的 page 查询；连续翻页后已加载数从 50 增至 150 | 平板实测 |
| EH 首页布局 | ✅ 复用 JM 的 PostAdapter 列表卡片：竖屏 1 列 / 横屏 2 列，缩略图 + 标题/作者/页数/标签 | 平板横屏 2 列截图 + 代码 |
| 继续阅读 | ✅ Viewer 保存 EH 阅读进度；首页继续阅读卡片显示标题、页码和封面；点击恢复到上次页 | 平板截图 |
| EH 登录流程 | ✅ EH WebView 登录关闭 autoSave，通过人机验证后停留在登录页面，手动点击保存 Cookie 后才返回 | 代码审查 |
| Cookie 登录 | ✅ EH 设置 → Cookie 登录，输入 ipb_member_id / ipb_pass_hash（可选 igneous）；保存到 e-hentai.org 与 exhentai.org | 平板截图 + 运行态 Cookie 名称核对 |
| 测试 Cookie | ✅ 使用用户提供的测试 Cookie 实际验证：E-Hentai 列表、ExHentai 切换后列表均可加载 | 平板实测 |
| 未完成 | ⚠️ Cookie 登录暂无账号信息展示/退出；ExHentai `igneous` 仍需登录流程生成；服务器账号收藏同步仍未完成 | 说明 |
| 版本 | ✅ `versionCode=8 / versionName=2.5.0-eh`；APK `JMViewer-2.5.0-eh-debug.apk` | `aapt2` + 平板安装 |

### 3.25 EH 独立模块、EhViewer 风格阅读器、单行 Cookie、全页解析

| 项目 | 结果 | 证据 |
|---|---|---|
| 图库独立 | ✅ `selectSite("eh")` 不再写 `gallerySite`；`openGalleryModule` 拒绝 eh；修复后点击图库显示 yande.re 内容 | 平板截图 |
| 全页解析 | ✅ `pageDir` 循环递增，修复 40 页上限；128 页画廊阅读器页数从 37/60 继续增长 | 平板截图 + 代码 |
| EH 专用阅读器 | ✅ 全屏黑色查看器、顶部电量/进度/时钟、底部滑杆/自动翻页按钮，原生左右/中央触控区域 | 平板截图 |
| EH 原生菜单 | ✅ 按 `dialog_gallery_menu.xml` 对齐的菜单：屏幕方向、刷新率、阅读方向、页面缩放、开页位置、自动翻页(秒)、屏幕常亮、显示时钟/进度/电量/页面间隔、音量键翻页/反转、全屏、自定义亮度/屏幕亮度 | 平板截图 |
| 阅读器应用 | ✅ 阅读方向、全屏、屏幕方向、刷新率、常亮、亮度、音量键、自动翻页、时钟/进度/电量/页面间隔已接入；页面缩放/开页位置为持久化设置，未完整作用于图片 GL 布局 | 代码审查 |
| 单行 Cookie | ✅ Cookie 登录改为单行/多行粘贴，自动识别键值、Cookie 前缀、JSON 键值中的 ipb_member_id/ipb_pass_hash/igneous/sk | 代码审查 |
| 未完成 | ⚠️ 使用自有 ViewPager2 查看器复刻 EhViewer 外观/设置，未移植 GL 渲染内核及全部长按页菜单/自动翻页细节；GL 渲染、固定缩放、开页位置、刷新率最高档为后续 | 说明 |
| 版本 | ✅ `versionCode=9 / versionName=2.6.0-eh`；APK `JMViewer-2.6.0-eh-debug.apk` | `aapt2` + 平板安装 |

### 3.26 EH 画廊详情、渐进加载、账号状态与缩放设置

| 项目 | 结果 | 证据 |
|---|---|---|
| EH 画廊详情 | ✅ `EhDetailFragment` 顶部标题/作者/页数/标签 Chip，下方预览网格；点击预览进入对应页 | 平板截图 |
| 阅读中翻页 | ✅ `ViewerPagerAdapter.updateItems` 追加页项；移除 EhReaderFragment 替换 adapter 的旧逻辑；实测 2→3→4 页连续翻页 | 平板 UI 文本 2/33、3/33、4/33 |
| 账号显示 | ✅ EH 设置显示 Forums `#profilename` 解析名；Forums 被 Cloudflare 拦截或解析失败时回退 UID；仅 EH 设置显示 | 平板截图（当前网络下回退 UID） |
| 退出登录 | ✅ EH 设置「退出登录」清空 EH Cookie 与账号缓存，隐藏按钮并刷新 | 代码审查 |
| 设置补齐 | ✅ 页面缩放/开页位置接入 ZoomableImageView 矩阵；显示页面间隔接入 pager padding；刷新率最高档请求 120Hz | 代码审查 |
| 未完成 | ⚠️ 仍未移植 EhViewer 的 GL 渲染内核/全部原生手势与动画；“完全移植”未达成；Forums 账号名在本测试网络被 Cloudflare 403 拦截，仅显示 UID；设置未做全项逐一手动回归 | 实测与限制 |
| 版本 | ✅ `versionCode=10 / versionName=2.7.0-eh`；APK `JMViewer-2.7.0-eh-debug.apk` | `aapt2` + 平板安装 |

### 3.27 预览指定页开始阅读与 EH 观看历史

| 项目 | 结果 | 证据 |
|---|---|---|
| 预览指定页 | ✅ 新增 `pendingInitialIndex` 保护，ViewPager2 初始上报 page 0 时拉回调用方指定页 | 平板实测：点击预览 #3，进入阅读器显示 `3 / 28` |
| 观看历史 | ✅ 新增 EH 快捷栏「观看历史」；列表显示封面、标题、作者、上次阅读页/总页数、时间 | 平板截图 |
| 历史位置 | ✅ `EhLocalStore.history` 保存 page/total；进入、翻页、解析追加页面时更新；最近阅读优先 | 平板截图与实测 |
| 从历史继续 | ✅ 点击历史按保存页恢复；实测第一行（第 4 / 56 页）点击后阅读器显示 `4 / 56` | 平板 UI 文本 |
| 历史管理 | ✅ 清空全部；长按单条删除 | 代码审查/Activity 实现 |
| 版本 | ✅ `versionCode=11 / versionName=2.8.0-eh`；APK `JMViewer-2.8.0-eh-debug.apk` | `aapt2` + 平板安装 |

### 3.28 EH 首页源项目风格卡片

| 项目 | 结果 | 证据 |
|---|---|---|
| 卡片布局 | ✅ 新 `EhPostAdapter` + `item_eh_gallery.xml`：左缩略图，右标题/上传者，底部彩色分类、语言、页数、上传时间 | 平板截图 |
| 分类色块 | ✅ 使用 Ehviewer `EhUtils.BG_COLOR_*` 同款颜色；截图可见 MISC 粉、ARTIST CG 黄、DOUJINSHI 红、WESTERN 浅绿 | 平板截图 |
| 上传时间 | ✅ 解析 `[id^=posted_]` 并显示在卡片右下；示例 `2026-12-16 20:15` | 平板截图 |
| 语言 | ✅ `language:*` 标签解析为 EN/ZH/JA 等；标题 `[Chinese]` 等回退；无语言时隐藏；截图可见 EN、JA | 平板截图 |
| 页数 | ✅ 卡片右侧显示 `137 页`、`46 页` 等 | 平板截图 |
| 列数 | ✅ 横屏 2 列、竖屏 1 列 | 代码 + 平板横屏截图 |
| 版本 | ✅ `versionCode=12 / versionName=2.9.0-eh`；APK `JMViewer-2.9.0-eh-debug.apk` | `aapt2` + 平板安装 |

### 3.29 EH 详情标签汉化与快捷搜索

| 项目 | 结果 | 证据 |
|---|---|---|
| 标签库 | ✅ 打包源项目使用的 zh-rCN 标签库（1,153,997 字节，35,588 条）；按原二进制格式解析 | 资源核对 + 运行 |
| 命名空间/标签体汉化 | ✅ 按 `EhTagDatabase`/`TagTranslationUtil` 前缀规则转换，如 `语言:英语`、`女性:巨乳`、`其他:3D` | 平板截图 |
| 未收录标签 | ✅ 回退显示原标签 | 代码逻辑 |
| 快捷搜索 | ✅ 点击「女性:巨乳」→ 返回 EH 首页，搜索框为原始 `female:big breasts` 并已加载搜索结果 | 平板截图 |
| 版本 | ✅ `versionCode=13 / versionName=2.10.0-eh`；APK `JMViewer-2.10.0-eh-debug.apk` | `aapt2` + 平板安装 |

### 3.30 PrismPic 品牌、图标、开屏声明与关于页

| 项目 | 结果 | 证据 |
|---|---|---|
| 应用名称 | ✅ 启动器 label `PrismPic`；JM 首页标题 `PrismPic`；关于页名 `棱镜图库` / `PrismPic` | `aapt2 dump badging` + 平板截图 |
| 应用图标 | ✅ 替换为用户提供图片；manifest icon/roundIcon 指向 `res/drawable-nodpi/ic_prism_pic.png`；关于页显示 | `aapt2` + 关于页截图 |
| 启动声明 | ✅ 首次启动/升级弹出不可取消「声明」；同意后持久化，不同意调用 `finishAffinity()` | 平板截图 |
| 侧边栏版本号 | ✅ 移除 `menu_version` 视图与 `JQ 移植版 v...` 赋值 | 平板侧边栏截图 |
| 关于入口 | ✅ JM 侧边栏新增「关于」；设置页版本文字也可进入 | 平板侧边栏截图 |
| 关于内容 | ✅ 图标、棱镜图库、PrismPic、版本 3.0.0、JM / 图库 / EH 三个开源项目链接、完整「关于与声明」（完全免费 / 来源免责 / 风险提示） | 平板关于页截图 |
| 版本 | ✅ `versionCode=14 / versionName=3.0.0`；APK `PrismPic-3.0.0-debug.apk` | `aapt2` + 平板安装 |

### 3.31 JM 单本+全彩筛选分页修复

| 项目 | 结果 | 证据 |
|---|---|---|
| 复现 | ✅ 类型=单本、标签=全彩；首屏加载 14，继续滚动停在约 44 | 平板 + 日志 |
| 根因 | ✅ `/search` 原始每页 80 条，客户端按分类仅保留 3～5 条/页（部分页为 0）；`hasMore` 错用 80 判断，且批量遇到筛选为空的页就停止 | 日志：`raw=80 kept=3/0` |
| 修复 | ✅ 过滤路径 `hasMore` 非空即继续；repository 对 JM 每批最多扫描 24 原始页，遇到空筛选页继续、凑够 40 条或接口结束才停止 | 代码 |
| 验证 | ✅ 首次批次改为累计到 40 条；继续滚动后显示「已加载 50」，突破原 44 上限，日志显示持续请求到 page 45 | 平板截图 + 日志 |
| 版本 | ✅ `versionCode=15 / versionName=3.0.1`；APK `PrismPic-3.0.1-debug.apk` | `aapt2` + 平板安装 |

### 3.32 多样性模块（Gynodiversity）

| 项目 | 结果 | 证据 |
|---|---|---|
| 底部入口 | ✅ 底部为 禁漫 / 图库 / EH / 多样性，多样性在最末尾 | 平板截图 |
| API | ✅ `/api/gallery` 返回 total/contributors/page/items/shots；支持 view/sort/size/page/seed/requires | 实测 JSON（3104 条）+ 适配代码 |
| 筛选 | ✅ 躺式/站立/前厅三大主类；投稿者必须拥有其他大类；排序最新/最早/随机；每页 12/24/48/96；缩略图 小/中等/大；换一批 | 平板截图 + ViewModel |
| 分页 | ✅ 上一页/下一页/点击页码跳转；状态栏显示贡献者与区间，如「来自 3104 位投稿者的 3104 张照片中的第 1-24 张」 | 平板截图 |
| 站点验证 | ✅ 首次访问自动进入 WebView 验证；验证后 Cookie 保存并刷新；手动「站点验证」按钮 | 平板实测（首次 403 challenge → 验证后加载成功） |
| 列表 | ✅ 7 列方形卡片（中等缩略图，平板）；投稿者 ID 与可用大类展示；图片按域名限速/退避，绝大多数缩略图加载成功 | 平板截图 |
| 查看器三联画 | ✅ 3 个 view 的投稿者 5192664b9b857fd1（11/24）：单个 → 双联画 → 三联画；三联画最终同时显示站立 / 躺式 / 前厅 | 平板截图 |
| 查看器 | ✅ 多个主类按钮（躺式/站立/前厅）；单个 / 双联画 / 三联画切换；双联画对比候选 Spinner；上一张/下一张投稿者（7/24 → 13/24）；原站/验证 | 平板截图 |
| 图片限速 | ✅ gynodiversity 图片 host 503 时按 0.35s 间隔 + 0.9/1.8/2.7/3.6s 退避重试；三联画第三张在退避后成功，未出现崩溃 | logcat + 平板截图 |
| 未完成/限制 | ⚠️ 站点验证依赖 WebView 网络可达；Hostinger 人机验证通过后可能仍需等待 Cookie 生效；图片 503 时使用自动退避 | 说明 |
| 版本 | ✅ `versionCode=16 / versionName=3.1.0`；APK `PrismPic-3.1.0-debug.apk` | `aapt2` + 平板安装 |

### 3.33 多样性缩略图、缩放/沉浸与下载

| 项目 | 结果 | 证据 |
|---|---|---|
| 首页缩略图 | ✅ 取消投稿者文字与底部渐变压暗；直接在缩略图左上角显示拥有分类小标签（如「躺式 · 站立」「躺式 · 站立 · 前厅」） | 平板截图 |
| 双指缩放 | ✅ 查看器图片替换为现有 `ZoomableImageView`（fit base + pinch scale 1x–4x + pan + double tap zoom），每帧独立缩放 | 代码 + 复用已验证的缩放控件 |
| 单击沉浸 | ✅ 单击图片隐藏系统状态栏/导航栏、顶部栏与底部工具，图片区扩展全屏；再次单击恢复 | 平板截图（沉浸前后） |
| 下载全部 | ✅ 顶栏「下载全部」→ 确认对话框列出该投稿者全部 3 张（躺式/站立/前厅）→ 入队 3 张图片；Toast「已加入下载队列：3 张图片」 | 平板截图 |
| 版本 | ✅ `versionCode=17 / versionName=3.2.0`；APK `PrismPic-3.2.0-debug.apk` | `aapt2` + 平板安装 |

### 3.34 图库四条新站点规则

| 项目 | 结果 | 证据 |
|---|---|---|
| 站点注册 | ✅ 图库站点选择器出现 Misskon / HentaiCosplay / Everia / Anihonetwallpaper，顺序在 Cosplaytele 之后 | 平板截图 |
| Misskon | ✅ 单列卡片（已加载 57）；点击首帖进入相册，WP REST 返回 36 张；需要可用网络代理（直连 Connection reset，代理下正常） | 截图：列表与 36 项相册 |
| Everia | ✅ 单列卡片（已加载 60）；点击首帖相册标题与 90 项图片；需要可用网络代理（直连超时，代理下正常） | 截图：列表与 90 项相册 |
| HentaiCosplay | ⚠️ 3.3.0 时适配器已注册；首次请求被误报 Cloudflare 并打开 WebView，保存 Cookie 后仍报挑战（3.3.1 已修复，见 3.35） | 截图 + 日志说明 |
| Anihonetwallpaper | ✅ 普通瀑布流缩略图展示，已加载 40；图片/卡片正常显示（直连） | 平板截图 |
| 数据显示方式 | ✅ 前三条走 `HomeFragment.COSPLAY_STYLE_SITES` 单列列表；第四条不在该集合，走瀑布流 | 代码 + 截图 |
| 版本 | ✅ `versionCode=18 / versionName=3.3.0`；APK `PrismPic-3.3.0-debug.apk` | `aapt2` + 平板安装 |

### 3.35 HentaiCosplay 实机检查与修复（3.3.1）

| 项目 | 结果 | 证据 |
|---|---|---|
| 根因 1：误判挑战 | ✅ curl 实测 `/search/` 返回 HTTP 200、合法 `<title>New Images - Hentai Cosplay</title>`，页面仅因 Cloudflare 注入的正常脚本名 `challenge-platform` 命中 HttpEngine 挑战标记；移除该标记后不再误报 | 响应头/HTML 检查 + 修复后日志 |
| 根因 2：UA 导致布局不同 | ✅ 桌面 UA 返回 `.image-list-item` / `.image-list-item-title`；Android WebView UA 返回移动版 `ul#entry_list`，规则无法解析；WebLogin 自动保存移动 UA 后覆盖了站点 UA | curl 双 UA 对比 + 日志 |
| 修复：桌面 UA | ✅ HentaiCosplayAdapter 的列表/详情请求和 `mediaHeaders()` 固定使用 `UserAgents.DEFAULT`（Windows Chrome） | 代码 + 实机 |
| 列表实测 | ✅ HentaiCosplay 单列卡片「Bunny Ayumi / Kalinka Fox / Ayame」等加载成功，已加载 64 | 平板截图 |
| 相册实测 | ✅ 首帖相册标题 `Bunny Ayumi | Princess Zelda (Tears of the Kingdom) 1`，22 项，缩略图正常 | 平板截图 |
| 查看器实测 | ✅ 点击首图进入全屏阅读器，原图成功加载 | 平板截图 |
| 版本 | ✅ `versionCode=19 / versionName=3.3.1`；APK `PrismPic-3.3.1-debug.apk` | `aapt2` + 平板安装 |

### 3.36 全站点人机验证复测（3.4.0）

测试条件：模拟器 `jmtablet`，`pm clear com.jmcomic.android` 清空数据，授予通知权限，声明同意，系统代理 `10.0.2.2:7890`（Host 代理 127.0.0.1:7890）；逐站点点击首个加载。测试结束后代理重置 `:0`。

| 模块 / 站点 | 人机验证 / 结果 | 实测结果 |
|---|---|---|
| 禁漫（JM） | 无挑战，直接加载 | `共 10000 · 已加载 80` |
| 图库 yande | 无挑战，直接加载 | 已加载 40 |
| 图库 Konachan | ✅ Cloudflare 挑战通过；WebView 经历 `Just a moment...` → JSON，约 37s 自动保存 `cf_clearance`，重载成功 | 已加载 40 |
| 图库 Danbooru | ✅ API WebView 回退（OkHttp 403 → `WebHtmlFetcher.fetchText` JSON）无需人工干预 | 已加载 40 |
| 图库 Gelbooru | 无挑战 | 已加载 42 |
| 图库 Wallhaven | 无挑战 | 共 632091 · 已加载 48 |
| 图库 Cosplaytele | 无挑战；修复默认安全模式下评分过滤导致空列表 | 已加载 40 |
| 图库 Misskon | 无挑战 | 已加载 57 |
| 图库 HentaiCosplay | 无挑战（修复误判与桌面 UA 后） | 已加载 64 |
| 图库 Everia | 无挑战 | 已加载 60 |
| 图库 Anihonetwallpaper | 无挑战 | 已加载 40 |
| 图库 16K Note | 无挑战 | 已加载 90 |
| 图库 16K Club | 安全模式按站点 rating 过滤为空（设计如此）；切「全部」后 WebView 回退加载 | 已加载 60 |
| 图库 Anime Pictures | 无挑战 | 共 672749 · 已加载 43 |
| EH 模块 | 无挑战（默认 e-hentai，未清空前登录 Cookie 失效后仍可加载公开列表） | 已加载 50 |
| 多样性 Gynodiversity | ✅ 清空数据后首次进入自动打开 WebView → 自动勾选成人确认 → `ENTER GALLERY` → 保存 `__Host-gd_access` / `__Host-gd_until` → 重载新 API | 3104 位投稿者 / 3104 张 / 第 1-24 张，缩略图加载 |

**Konachan 根因与修复证据**：

- 旧逻辑：`autoCheckRunnable` 只要 Cookie 中出现 `cf_clearance` 就立刻 `saveCookies()`；实测云控挑战的 `cf_clearance` 在页面仍为 `Just a moment...`、Turnstile 尚未完成时就出现（日志：`autoCheck ... title=Just a moment... challenged=true json=false cookies=[cf_clearance, cf_chl_rc_ni]`），提前关闭 WebView 留下无效 Cookie，重试继续被挑战，形成“人机验证失败”。
- 新逻辑：JS 探测 `{title, body}`；挑战标题/正文（`Just a moment...`、`Performing security verification`、`Verify you are human` 等）期间绝不保存；等挑战完成、页面变为正常 HTML 或顶层 JSON（JSON API 文档无 document.title）并连续稳定 3.2 秒后才保存。日志：`t=29454 title= challenged=false json=true cookies=[cf_clearance]` → `saving cookies... names=[cf_clearance]` → `已加载 40`。
- 另修：Gynodiversity 验证页/API 均已更新（原 `/api/gallery` 返回 403，gallery 新增成人确认），现已使用新 catalogue 接口并自动通过确认页，详见上表。

**限制**：16K Club 是成人 rating 站点，默认「安全」筛选下 0 条为既定筛选行为，不是加载失败；切「全部」即可加载 60 条。网络环境不同（代理/地区/IP 信誉）可能影响 Cloudflare 挑战是否需要更久或人工点击；本测试环境的结果如上。

| 版本 | ✅ `versionCode=20 / versionName=3.4.0`；APK `PrismPic-3.4.0-debug.apk` | `aapt2` + 平板安装 |

### 本地测试规则

为避免用真实站点的成人内容做 UI 验证，额外搭建了本地 HTTP 测试服务（仅用于本次验证，不进入工程）：

- `C:\Android\testserver\server.py`：`/api/posts` 返回 3 个图集/单图条目，`/media/*` 提供 6 张生成图片 + 1 个 5 秒 mp4。
- 规则文件推送到 `files/gallery/rules/localtest.json`，`base_url=http://10.0.2.2:8000`。
- 该规则验证了：声明式 JSON 规则、图集媒体数组、图片/视频混合、媒体类型保留、缩略图、下载命名与 MediaStore 发布。

## 4. 验证中发现并已修复的问题

1. **AGP 拒绝非 ASCII 工程路径** → 添加 `android.overridePathCheck=true`（并建议迁移到 ASCII 路径）。
2. **OkHttp 4.12 的 `HttpUrl.get` 为 ERROR 级弃用** → 改用 `String.toHttpUrlOrNull()`。
3. **`HttpEngine.readTimeout` 参数类型** → `maxOf(10L, timeoutSec)`。
4. **Fragment `onCreateView` 的 `parent` 必须可空** → `ViewGroup?`。
5. **ViewBinding `inflate` 缺少 `attachToParent` 参数** → 改为三参数重载。
6. **`ViewerPage` 接口缺少 `bind()`** → 补充接口方法并让图片/视频页 override。
7. **站点 Chip 选中文字使用资源 ID 当颜色** → 改为 `ContextCompat.getColor(android.R.color.white)`。
8. **Toolbar 菜单矢量图标为白色，浅色主题不可见** → XML `iconTint` + `tintMenuIcons()` 双重处理。
9. **模拟器 IPv6 路由不可用导致请求失败** → OkHttp 自定义 DNS 优先返回 IPv4。
10. **图集封面被当作视频帧解码**（含视频的图集 `Post.isVideo=true`，封面走 `MediaMetadataRetriever` 失败）→ 封面 kind 改由封面 URL 扩展名判断。
11. **快速本地加载时 `bindingAdapterPosition == NO_POSITION` 丢弃缩略图结果** → 仅用绑定 key 判断回调有效性。
12. **下载页打开应用目录文件使用 `file://`** → 改为 `FileProvider` content URI。

## 5. 未覆盖/限制

- 无物理真机，只有 API 35 x86_64 模拟器；未覆盖 ARM 设备与厂商 ROM。
- 外网需代理（本机环境直连 yande/danbooru 等超时）；系统代理模式已验证，手动代理与 SOCKS5 仅代码审查。
- JM 的 API/列表已验证；JM 章节图片的切带还原涉及成人内容，未做视觉回归。
- HLS（m3u8）未做真实播放验证；本地测试为渐进式 MP4。
- AVIF 预览、动画 GIF/WebP、SAF 目录、断点续传中断恢复未做专项回归。
- 未跑 Lint/单元测试；仅执行 `assembleDebug` 与手工 UI 验证。

## 6. 静态检查（工程内）

| 检查 | 命令 | 结果 |
|---|---|---|
| Kotlin 括号/模板平衡 | `python tools/balance_check.py app/src/main/java` | `issues=0` |
| XML 良构 | PowerShell `XmlDocument.Load` | `ALL XML OK` |
| 资源引用 / ViewBinding 字段 | `python tools/resource_check.py` | 仅 Material 库样式 2 条（预期） |
| 工程内 import | `python tools/import_check.py` | `unresolved imports: 0` |
| 字符串 key | `python tools/string_check.py` | 无缺失/重复 |

## 7. 复现验证

```powershell
adb devices
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb shell am start -n com.jmcomic.android/.ui.MainActivity
adb logcat -s JM/Registry JM/Proxy JM/Http
```

模拟器内配置系统代理：

```powershell
adb shell settings put global http_proxy 10.0.2.2:7890
```

清除：

```powershell
adb shell settings put global http_proxy :0
```
