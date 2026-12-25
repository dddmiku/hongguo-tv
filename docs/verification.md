# TV 1.3.32 预约季过滤与“0 集”修复验收

2026-12-26（Asia/Shanghai），版本 `1.3.32` / `versionCode 48`，构建提交 `d2b853f8e0839bac5e3948201f3cb43774235dc9`。正式包名仍为 `cn.hongguo.tv`，沿用原发布签名，同时包含 ARM64 与 ARM32 依赖。

## 已执行验证

- JVM：`:app:testDebugUnitTest` 为 **56 个测试套件 / 465 项，0 failure / 0 error / 0 skipped**。
  - `SeasonRepositoryTest` 新增 3 项：季 1 可播 + 季 2 预约 0 集仅返回季 1 且为 `single`；季 1、季 3 可播且季 2 预约返回 `[1,3]` 且不会跳过预约季自动切换；当前预约季保留且不失败。
  - `SeasonPresentationTest` 3 项：非当前预约季不进入可选列表、当前预约季显示“即将上线”且不含“0 集”、单季完整概览隐藏区块。
- 构建与 lint：`:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease` 成功；lint **0 error / 26 warning**，不声称 warning-free。
- Release APK `app/build/outputs/apk/release/hongguo-tv-1.3.32.apk` 为 **3,358,906 字节**，SHA-256 `07851680e92e65b3ed56c905b654296f732a40bf37e3cb4c6833c28a17981b37`；`publish.verify_candidate` 与离线发布预检通过。
- MuMu Android 15 实例 `127.0.0.1:16384`（独立 `cn.hongguo.tv.qa` 包，媒体音量归零）：
  - `tools/verify-seasons.py --install`：`PlayerSeasonDeviceTest` **10/10** 通过。
  - `tools/verify-seasons.py --details`：`SeriesSeasonsDeviceTest` **2/2** 通过，并拉取详情截图。
  - `tools/verify-player-lifecycle.py --install --full`：**27/27** 通过；同步修正旧测试注入点，使其在 pinned `RequestSigner` 播放路径上仍能触发受控失败。
  - `tools/verify-mobile-playback.py --install --serial 127.0.0.1:16384 --abi arm64-v8a`：**4/4** 通过，截图 `_work/mobile-playback/episode54.png`。
  - `UpdatePromptDeviceTest`：**OK (1 test)**，2.751 秒；主动更新提示状态机、持久化去重、设置页挂起与回首页补弹均未回归。
- 发布复验：`tools/verify-release.py` 通过，`independentUpdateFeed=true`、`checksumsVerified=true`、`deliveryAssetsVerified=1`，Release：https://github.com/dddmiku/hongguo-tv/releases/tag/v1.3.32 。

## 验收范围

- 最终验收证据仅来自 MuMu 模拟器 `127.0.0.1:16384`。此前一次真机覆盖安装不计入验收，收到要求后已停止全部真机操作，后续未再操作任何实体手机。
- 紧邻下一季为预约季时不会跳过它自动切到更后面的可播季；部分季信息仍保留刷新入口。

# TV 1.3.31 在线更新广播与一次性提示验收

2026-12-26（Asia/Shanghai），版本 `1.3.31` / `versionCode 47`，构建提交 `f290df3779a1c1fd176576efa299ab2970f6cf79`。正式包名仍为 `cn.hongguo.tv`，沿用原发布签名，同时包含 ARM64 与 ARM32 依赖。

- JVM：`:app:testDebugUnitTest` 为 **55 个测试套件 / 459 项，0 failure / 0 error / 0 skipped**；`UpdateMonitorTest` 8 项，覆盖首次提示、同版本不重复、新版再次提示、开关关闭、失败指数退避、播放中挂起、进程重启持久化和手动检查去重；`UpdaterTest` 增加远端版本名与 `versionCode` 必须同时高于本机的回归。
- Release 构建与 lint：`:app:assembleRelease :app:lintRelease` 成功，lint **0 error / 26 warning**，不声称 warning-free。Python 工具测试 **59/59** 通过。
- 设备更新提示验收（MuMu ARM64 隔离 QA 包，`UpdatePromptDeviceTest`）：**OK (1 test)**。实测首页自动弹出一次 `1.3.32` 更新提示并持久化 `48:1.3.32`；关闭弹窗后强制再次检查同版本不再弹；停留在设置页时只挂起不弹窗，进入首页后补弹一次新版本并写入去重键。
- 既有设备回归：`SettingsDeviceTest` **3/3**、`HomeResumeDeviceTest` **4/4**、`tools/verify-mobile-playback.py --install` **4/4** 全部通过，确认自动更新开关、首页焦点/返回与真实播放链路未回归。
- 正式设备覆盖安装：一加 PKR110 覆盖安装 `cn.hongguo.tv` 1.3.31（versionCode 47）成功，启动 `MainActivity` 正常；首页与既有观看历史/追剧数据可见，截图位于 `_work/installed-1.3.31/main.png`。
- Release APK `app/build/outputs/apk/release/hongguo-tv-1.3.31.apk` 为 **3,358,474 字节**，SHA-256 `535b26d94ee4e6576c8126a49aec5fe2bc79ab1cc0aa09d466ba01a1bd43b7b9`；`publish.verify_candidate` 通过，包名、versionCode 47、versionName 1.3.31、原签名、非 debuggable、双 ABI 与内容校验通过。
- 发布复验：`tools/verify-release.py` 通过，`independentUpdateFeed=true`、`checksumsVerified=true`、`deliveryAssetsVerified=1`，Release：https://github.com/dddmiku/hongguo-tv/releases/tag/v1.3.31 。
- 边界：前台在线用户约每 15 分钟检查一次，退后台或关闭后不检查；普通 sideload 应用仍由用户在系统安装器确认最终安装。已安装 1.3.30 及更早版本没有新状态机，必须先升级到 1.3.31 一次，后续版本才会自动提示。

# TV 1.3.29 APP 端播放修复与身份稳定性验收

2026-12-25（Asia/Shanghai），版本 `1.3.29` / `versionCode 45`，构建提交 `3c45b6773e74a212e4777a6e404d69047b811089`。正式包名仍为 `cn.hongguo.tv`，沿用原发布签名，同时包含 ARM64 与 ARM32 依赖。

## 根因与修复

- 官方 7.4.7.32 播放主路径为 gzip JSON + 原生签名的 `/novel/player/multi_video_model/player/v1`；旧实现仍优先便携 V5、使用旧版本画像与旧请求头，主模型接口返回 HTTP 200 空正文。
- 注册响应会下发 `klink_egdi`，官方客户端持久化并随请求发送；旧实现丢弃该字段，匿名设备连续取流后会被上游判成无效状态并持续返回 HTTP 200 空响应。新版在 revision 3 一次性迁移中保存该字段并注入查询参数。
- 补齐设备注册与播放画像、官方 UA、播放 headers、gzip 请求与响应解码，并保留单视频模型与 `video_tab` 兼容回退；登录失效、风控、取消与身份未就绪继续快速终止。

## 已执行验证

- JVM：`:app:testDebugUnitTest` 为 **51 个测试套件 / 427 项，0 failure / 0 error / 0 skipped**。
- Python 工具测试：`python -X utf8 -B -m unittest discover -s tools -p "test_*.py"` 为 **59/59** 通过。
- Release 构建与 lint：`:app:assembleRelease :app:lintRelease --rerun-tasks` 成功，lint **0 error / 25 warning**，不声称 warning-free。
- MuMu Android 15 实例 0（`127.0.0.1:16384`，2560×1440，640dpi）独立匿名 QA 包，最终提交重新构建并执行：
  - `tools/verify-live-qa.py --abi arm64 --install --suite identity --suite signer --suite host-probe --suite diagnostics`：身份注册与持久化 **1/1**、原生签名 **2/2**、当前 host 生产播放模型 **1/1**、原生启动诊断 **1/1**；fresh 身份一次注册提交，持久化 `klink_egdi`，当前 host 返回 `code=0` 与 **5 条轨道**。
  - `MobilePlaybackDeviceTest` **4/4**（10.883 秒）：模型与 1080p 轨道解析、真实 `MediaPlayer` 对 3 集连续解码播放、主 CDN 失败后的官方备用源下载解码、下一集预加载与无二次取流切换全部通过。证据：`_work/live-arm64/mobile-playback-final.txt`。
  - 同实现新身份连续 20 轮模型请求与间隔后复测均通过；缺少 `klink_egdi` 的对照请求会触发后续 HTTP 200 空响应。
- Release APK `app/build/outputs/apk/release/hongguo-tv-1.3.29.apk` 为 **3,347,170 字节**，SHA-256 **`d75c915e7555c53cd3849f891bffb5580e7d8b7cf92aeab10b18ad52bf42721a`**。
- 发布复验：`tools/verify-release.py` 通过，`independentUpdateFeed=true`、`checksumsVerified=true`、`deliveryAssetsVerified=1`，Release：https://github.com/dddmiku/hongguo-tv/releases/tag/v1.3.29 。

## 覆盖与边界

- 本轮未在实体电视或 ARM32 真机上运行；MuMu 为 Android 15 ARM64/Houdini。设备验证使用独立匿名 QA 包，未覆盖正式用户应用，也未执行真实账号云端写入。
- 本轮没有操作实体手机；所有 adb 命令均显式指定 MuMu serial `127.0.0.1:16384`。

# TV 1.3.28 客厅大屏设置页与设备回归验收

2026-12-24（Asia/Shanghai），版本 `1.3.28` / `versionCode 44`。正式包名仍为 `cn.hongguo.tv`，沿用原发布签名，同时包含 ARM64 与 ARM32 依赖。

## 已执行验证

- JVM：`:app:testDebugUnitTest` 为 **51 个测试套件 / 424 项，0 failure / 0 error / 0 skipped**；新增 `PlayerPreferencesTest` 覆盖偏好兼容、档位归一、缓存上限与格式化。
- Python 工具测试：`python -m unittest discover -s tools -p 'test_*.py'` 为 **59/59** 通过。
- Release 构建与 lint：`:app:assembleRelease :app:lintRelease` 成功，lint **0 error / 25 warning**，不声称 warning-free。
- AndroidTest：`:app:compileDebugAndroidTestJavaWithJavac --rerun-tasks` 成功；新增 `SettingsDeviceTest` 覆盖首页入口、四分组焦点链、滚动裁剪、偏好持久化、缓存上限与清理、自动更新开关。
- 实机（MuMu Android 15，2560×1440）最终复跑：
  - `ui.SettingsDeviceTest` **3/3**；
  - `ui.PlayerQuickSettingsDeviceTest` **7/7**；
  - 合并复跑 **10/10**；
  - 既有关联回归 `ui.HomeResumeDeviceTest` **4/4**；
  - `ui.TvUiDeviceTest` **2/3**：唯一未过项 `testActualVideoPauseAndExactResume` 等待 180 秒后报「接口无响应（HTTP 200）」，logcat 同时记录真实上游空响应，属于当前直播链路环境问题，未计入设置页通过项。
- 视觉验收：四分组实机截图保存在 `_work/settings-verify/settings-{playback,storage,account,about}.png`；修复了右栏 `ScrollView` 未裁剪导致滚动卡片覆盖顶栏的问题，最终截图确认滚动内容仅在新视口内绘制。
- Release APK `app/build/outputs/apk/release/hongguo-tv-1.3.28.apk` 为 **3,346,618 字节**，SHA-256 **`cfc65f56d4ee2e5a696de71a447b26831421667cdfb229d8d68a649b088f021`**。

## 覆盖与边界

- 设置页覆盖播放偏好、视频/封面/片单与详情占用统计、512 MB / 1 GB / 2 GB / 4 GB 缓存上限、分项与一键清理、账号与本机数据入口、自动更新开关、手动检查下载安装与遥控器按键指南；清理不触碰账号、观看历史和追剧数据。
- 本轮未在实体电视或 ARM32 真机上运行；MuMu 为 Android 15 ARM64/Houdini。`TvUiDeviceTest` 的直播链路失败已如实保留，不写成全绿。

# TV 1.3.25 对照桌面版补全片单真实指标与设备回归验收

2026-12-23（Asia/Shanghai），版本 `1.3.25` / `versionCode 41`。正式包名仍为 `cn.hongguo.tv`，沿用原发布签名，同时包含 ARM64 与 ARM32 依赖。

## 对照范围（GitHub `dddmiku/hongguo-desktop` 1.5.29–1.5.40）

- 已移植并验证：1.5.29 榜单与详情真实指标（本次补齐累计点赞、期待、预约与片单/搜索卡片指标展示）、1.5.32 榜单快速首屏与指标/标签去噪、1.5.33 片单/封面磁盘缓存与容量边界、1.5.34 榜单自动连续补批、1.5.35 详情磁盘缓存/焦点预取/榜单竞态、1.5.37–1.5.40 观看徽标（最终只留「看到第 N 季」与已看完/集数进度/进度条）。
- 平台不适用或 TV 无入口：1.5.29–1.5.31 的 MSE/HLS/fMP4 播放修复（TV 为本地 `MediaPlayer`）；1.5.36「为你推荐/换一批」（TV 无该入口）；1.5.39 Electron 热更新（TV 为完整 APK 更新）；1.5.35 悬浮回到顶部按钮（TV 已有遥控返回键回到顶部，不改焦点导航）。

## 已执行验证

- JVM：`:app:testDebugUnitTest` 为 **49 个 suite / 409 项，0 failure / 0 error / 0 skipped**。
- Python 工具测试：`python -m unittest discover -s tools -p 'test_*.py'` 为 **59/59** 通过。
- Debug 构建：`:app:assembleDebug :app:assembleDebugAndroidTest` 成功。
- Release 构建：`:app:assembleRelease :app:lintRelease` 成功；lint **0 error / 22 warning**，不声称 warning-free。
- Release APK `app/build/outputs/apk/release/hongguo-tv-1.3.25.apk` 为 **3,322,842 字节**，SHA-256 **`33923ba53746fe2426a8e7e51cd394ef2a508d0a73fd5c3fea84ed1c2f2f01ab`**。
- 实机（MuMu Android 15 实例 0，`127.0.0.1:16384`，2560×1440，640dpi）安装 `hongguo-tv-1.3.25-qa-debug.apk` 与测试包后实际执行：
  - `cache.HistoryStoreDeviceTest` **9/9**（含新增观看徽标 SQLite 用例）。
  - `ui.WatchBadgeViewDeviceTest` **4/4**（真实海报叠加层：看到第 N 季、已看完、进度条、未看过/单季隐藏）。
  - `ui.CatalogRefreshDeviceTest` **7/7**、`ui.FeaturedFallbackDeviceTest` **2/2**、`ui.ImageLoaderDeviceTest` **5/5**。
  - `ui.SearchGridDeviceTest` **6/6**、`ui.SearchAndFocusDeviceTest` **17/17**、`ui.HomeResumeDeviceTest` **4/4**、`ui.TvUiDeviceTest` **3/3**。
  - `ui.RankingsDeviceTest` **5/6**：切榜隔离、延迟结果/错误、失败/空榜重试、首页入口与返回等 5 项通过；`testDenseGridShowsTwelveAndRemoteReachesAllNinetyNine` 在当前 MuMu 默认 640dpi 的 2560×1440 屏幕上失败（viewport 2390×1112，卡片高 294px，仅 9 张完整可见）。已在同一 MuMu 上降级安装基线 **1.3.23（versionCode 39，commit `af78f3e`）** 复测：同一断言同样失败、卡片几何完全一致（`firstTwelveCardGeometry` 相同），确认不是本次改动引入。

## 覆盖与边界

- 本轮新增 `WatchBadgeViewDeviceTest`、`HistoryStoreDeviceTest` 徽标用例与 `RankingsLiveDeviceTest`/排行榜夹具适配；JVM 覆盖观看徽标规则、封面缓存键、片单/详情磁盘缓存、榜单游标与指标/标签解析。
- 本轮未在实体电视或 ARM32 真机上运行；`RankingsDeviceTest` 的 12 卡首屏断言受当前 MuMu 密度配置影响未通过（基线同样失败），不写成全绿。

# TV 1.3.24 观看徽标、榜单快速首屏与磁盘缓存验收

2026-12-23（Asia/Shanghai），版本 `1.3.24` / `versionCode 40`。正式包名仍为 `cn.hongguo.tv`，沿用原发布签名，同时包含 ARM64 与 ARM32 依赖。

## 已执行验证

- JVM：`:app:testDebugUnitTest` 为 **49 个 suite / 409 项，0 failure / 0 error / 0 skipped**；新增观看徽标规则、封面缓存键、片单与详情磁盘缓存、榜单游标与指标/标签回归。
- Python 工具测试：`python -m unittest discover -s tools -p 'test_*.py'` 为 **59/59** 通过。
- Debug 构建：`:app:assembleDebug :app:assembleDebugAndroidTest` 成功；已同步更新排行榜夹具/实时夹具、搜索进度文案与历史徽标设备测试的编译。
- Release 构建：`:app:assembleRelease :app:lintRelease` 成功；lint **0 error / 22 warning**，不声称 warning-free。
- Release APK `app/build/outputs/apk/release/hongguo-tv-1.3.24.apk` 为 **3,322,510 字节**，SHA-256 **`56d5383d51e3d8b42220a906482c2decb8d37a0c579f489adf8706ca75fd0c5a`**。

## 覆盖与边界

- JVM 回归覆盖：观看徽标完成态、进度与同系列多季识别（只保留「看到第 N 季」）；`rec_type=0` 分享数不误当点赞、期待/预约/热搜识别、热度值回退与标签去噪；榜单游标首批与连续补批、续页会话、跨页去重；片单快照完整字段回读、空回包覆盖、损坏/过期忽略与容量裁剪；详情缓存 fresh/stale/过期/非法不落盘；封面缓存键跨 CDN 子域与格式归一。
- 本轮无 MuMu 模拟器或实体电视在线，**未安装 QA 包、未执行 androidTest 设备回归**；不把设备测试编译通过与 JVM 测试写成实机已验证。设备测试与夹具已按新行为调整，待设备可用时复跑 `ui.RankingsDeviceTest`、`ui.SearchGridDeviceTest`、`ui.CatalogRefreshDeviceTest`、`ui.FeaturedFallbackDeviceTest`、`ui.ImageLoaderDeviceTest`、`cache.HistoryStoreDeviceTest` 与 `api.RankingsLiveDeviceTest`。
- Android TV 播放链路为本地 `MediaPlayer`，桌面 MSE/HLS 播放修复不适用；TV 无「为你推荐/换一批」入口，桌面 Electron 小体积热更新不适用 Android APK，本次均未移植。

# TV 1.3.23 完整官方榜单、详情资料与预约剧修复验收

2026-12-17（Asia/Shanghai），版本 `1.3.23` / `versionCode 39`。正式包名仍为 `cn.hongguo.tv`，沿用原发布签名，同时包含 ARM64 与 ARM32 依赖。

## 已执行验证

- JVM：`:app:testDebugUnitTest --rerun-tasks` 为 **45 suites / 383 tests，0 failure / 0 error**；Python 工具测试 **59/59** 通过。
- Release 构建：`:app:assembleRelease :app:lintRelease` 成功，lint **0 error / 20 warning**。
- MuMu Android 15 独立匿名 QA 包：
  - `api.RankingsLiveDeviceTest` **5/5** 通过；真实 99 条渲染、详情真实评分与主创、漫剧分类筛选与菜单打开通过。
  - `api.RankMatrixDeviceTest` **1/1** 通过：21 个官方榜单组合全部成功；漫剧/真人/AI 预约榜按真实库存波动验收（本次 96/98/97，阈值 90），其余按真实末页阈值。
  - `ui.SeriesSeasonsDeviceTest` **2/2** 通过：两季详情、预约无剧集作品详情及“暂无可播放剧集”成功态通过。
- 修复后定向离线 UI：`ui.Rankings` **6/6**、`ui.HomeResume` **4/4** 通过。全量 15 组离线 UI 在本轮修复前跑过 100/100，修复后未重复整套（无关 `ui.SearchAndFocus` 首轮末段超时）；不把定向结果当作整套复跑。
- 接口与规则：四类共 21 个官方榜单直接走 `cell/change/v`，榜单分类与历史背景参数随分页保留；99 深度、去重、末页、0 分不显示、标签过滤、直返详情兼容、详情加载失败重试与预约详情禁用播放均有 JVM 回归覆盖。

## 打包与边界

- Release APK `app/build/outputs/apk/release/hongguo-tv-1.3.23.apk` 为 **3,314,258 字节**，SHA-256 **`bf29c0d314fa3061967737f282d131a677a9d2e55c057bdf4633309d09ffebae`**；`tools/publish.py verify_candidate` 通过，包名/versionCode 39/versionName 1.3.23/原签名/非 debuggable 与双 ABI 校验通过。
- APK 内仅保留 `assets/licenses/GPL-3.0-only.txt`，不含已移除的 `THIRD_PARTY_NOTICES` 与旧非开源客户端引用；`assets/device.json` 保持未注册初始标记。
- 未做实体电视与 ARM32 Android 运行时验证；MuMu 为 Android 15 ARM64/Houdini。真实账号云端写入未执行。

# TV 1.3.22 播放期间媒体状态与 Android TV 待机识别验收

2026-12-16（Asia/Shanghai），版本 `1.3.22` / `versionCode 38`。正式包名仍为 `cn.hongguo.tv`，沿用原发布签名，并同时包含 ARM64 与 ARM32 依赖。

## 补充根因与实现

- issue #6 的补充反馈指出：关闭系统屏保后，连续播放到系统无操作待机时间仍会自动休眠或关机。播放器此前只设置窗口 `FLAG_KEEP_SCREEN_ON`，没有向 Android TV 发布 `MediaSession` 播放状态，也没有持有媒体音频焦点；部分厂商系统因此仍将无遥控输入视为空闲。
- 播放器新增 `PlayerPlaybackSession`：在活跃播放时创建并激活 `MediaSession`，发布 `STATE_PLAYING`、当前标题、时长和真实播放位置，每秒随 ticker 更新，同时申请 `USAGE_MEDIA` / `CONTENT_TYPE_MOVIE` 音频焦点；换集加载与自动连播准备期间发布 `STATE_BUFFERING` 并保持窗口常亮。
- 用户暂停、离开前台、播放失败、关闭连播后自然结束、退出或销毁时，立即清除窗口常亮、把 `MediaSession` 置为 `STATE_NONE` 并撤销活跃状态、释放音频焦点，恢复系统默认屏保与待机计时。仅作用于播放器，不改变其他页面，不申请 `WAKE_LOCK`。

## 已执行验证

- JVM：最终代码串行执行 **44 个 suite、365 项**，0 failure、0 error、0 skipped。
- 工具合同：`python -m unittest discover -s tools -p 'test_*.py'` 为 **59/59**。
- 离线 Android 套件：MuMu Android 15 实例 0 上，`ui.PlayerScreenAwake` **4/4**，覆盖真实窗口 `FLAG_KEEP_SCREEN_ON`、播放/暂停/继续、切集准备与失败清除、离前台与退出清除，以及 `MediaSession` 活跃状态、`STATE_PLAYING` 与音频焦点在播放/暂停/退出时同步切换。整套 15 组 100/100 中的前 13 组通过；`TouchActivation` 首轮因模拟器输入注入超时 6/8，唤醒并 force-stop QA 包后独立复跑 **8/8**，随后 `PlayerScreenAwake` **4/4**，确认不是本次改动回归。
- 真实解码预加载套件 `EpisodePrefetchDeviceTest`：MuMu Android 15 上 **8/8**，覆盖真实本地 H.264 自然播放结束进入已预热下一集、阻塞下载期间保持常亮、失败后清除，以及关闭连播且 `nextPreparing` 仍为真时自然结束必须清除常亮。
- Release 构建：`:app:clean :app:assembleRelease :app:lintRelease` 通过；lint 为 **0 error、20 warning**，不声称 warning-free。
- Release APK `hongguo-tv-1.3.22.apk` 为 **3,307,415 字节**，SHA-256 **`ad8b619d291accbecc523456384457d1ab820528aff835758ecbb83e2a5a780e`**；`apksigner` 与 `aapt` 验证原签名、包名、`versionCode 38`、`versionName 1.3.22`、非 debuggable 及 ARM64/ARM32 原生代码。
- 未在索尼 XR70 实体电视上验证厂商自定义待机逻辑，需用户覆盖安装 `1.3.22` 复测。

# TV 1.3.21 播放期间防止 Android TV 系统屏保验收

2026-12-16（Asia/Shanghai），版本 `1.3.21` / `versionCode 37`。正式包名仍为 `cn.hongguo.tv`，沿用原发布签名，并同时包含 ARM64 与 ARM32 依赖。

## 根因与实现

- 旧版播放器没有任何窗口常亮设置。Android TV 按系统不活跃时间进入屏保或 Ambient Mode，所以即使视频持续播放，索尼 XR70 在长时间没有遥控输入后仍会进入系统屏保。
- 播放器窗口在“前台、可交互、播放意图仍开启、未暂停、未失败，且解码器正在播放或正在准备下一项”时设置 `FLAG_KEEP_SCREEN_ON`。用户暂停、离开前台、播放失败、关闭连播后自然结束或退出播放器时清除该标志，恢复系统默认屏保计时。
- 换集、清晰度切换、自动连播及下一季准备期间保持常亮；关闭连播时即使后台预取仍在进行也不会误保持常亮。只改播放器窗口，不修改主界面、片库、账号等页面，不申请 `WAKE_LOCK` 权限。

## 已执行验证

- JVM：最终代码串行执行 **44 个 suite、365 项**，0 failure、0 error、0 skipped。新增 `PlayerScreenAwakePolicyTest` 覆盖播放中、准备中、暂停、离前台、失败、无连播结束与窗口失效等状态组合。
- 工具合同：`python -m unittest discover -s tools -p 'test_*.py'` 为 **59/59**。
- 独立离线 Android 套件：MuMu Android 15 实例 0 上 **15 组 100/100**，全部 cleanup 通过，安装 APK 摘要与构建匹配。新增 `ui.PlayerScreenAwake` 3/3，验证真实 `Window.getAttributes().flags`：活跃播放置位，遥控确定键暂停后清除、继续后恢复，切集准备期间保持且失败后清除，`onPause` 与 `finish/onDestroy` 清除；其他既有 14 组 97/97 无回归。
- 真实解码预加载套件 `EpisodePrefetchDeviceTest`：MuMu Android 15 上 **8/8**，覆盖真实本地 H.264 自然播放结束进入已预热下一集、自然结束进入受控阻塞的下一集下载并在失败后清除常亮，以及关闭连播且后台 `nextPreparing` 仍为真时自然结束必须清除常亮。该套件使用本地回环 HTTP 与真实 MediaPlayer，不访问公网。
- Release 构建：`:app:clean :app:assembleRelease :app:lintRelease` 通过；lint 为 **0 error、20 warning**，不声称 warning-free。
- Release APK `hongguo-tv-1.3.21.apk` 为 **3,305,959 字节**，SHA-256 **`81180f97938c7e8745642e1c1a5b9a512d1806ecaa7250e4218cc6f69787bb96`**。
- `apksigner` 验证 v2 签名有效且证书与原 TV 发布证书一致；`aapt` 确认包名 `cn.hongguo.tv`、`versionCode 37`、`versionName 1.3.21`、非 debuggable、含 ARM64 与 ARM32 原生代码；`publish.verify_apk_contents` 同时通过未注册设备标记、双 ABI 库与随包许可/来源声明校验。

## 未覆盖边界

本轮在 MuMu Android 15 与真实 H.264 解码上验证窗口常亮标志和生命周期，没有索尼 XR70 实体电视或其它 Android TV 厂商系统屏保实现。标准 `FLAG_KEEP_SCREEN_ON` 是 Android TV 播放器的通用接口，最终视觉效果仍需 issue 用户覆盖安装 `1.3.21` 后复测；不把模拟器验证扩展为所有厂商系统屏保均已通过。

# TV 1.3.20 升级首启身份竞态、触屏首击与全页面密度验收

2026-12-16（Asia/Shanghai），版本 `1.3.20` / `versionCode 36`。正式包名仍为 `cn.hongguo.tv`，沿用原发布签名，并同时包含 ARM64 与 ARM32 依赖。

## 根因与实现

- 用户在一加手机上疑为“更新后旧进程没有退出”。设备证据是否定的：系统覆盖更新时以 `killDueToPackageUpdate` 终止旧进程，随后自动启动新版本进程；用户再次手动重开后页面故障仍出现。真正的根因是新进程首启的设备身份迁移竞态：候选新身份尚未提交时，旧身份仍被发布给部分普通请求，候选校验和播放请求却可能使用新身份，交替操作使签名器切换全局上下文并重新初始化失败，最终显示“播放组件初始化失败”。冷启动后身份已提交，只走单一上下文，因此恢复。
- `DeviceIdentity` 改为 committed-only：旧身份只保留在磁盘迁移状态，不进入运行时；`awaitReady`、`awaitSnapshot` 与 `awaitCommitted` 在迁移提交前等待，失败时返回固定且可重试的错误。`RequestSigner` 在进程进入 `READY` 后禁止切换身份上下文，不再重置全局 HTTP 管理器或重复初始化原生环境；发现上下文不一致时返回固定 `CONTEXT_SWITCH`。
- 修复触屏首击被 `focusableInTouchMode=true` 吃掉的问题。`TvFocus.enableSingleTapActivation` 让未聚焦按钮或卡片在首击时聚焦并激活；拖动、多指和取消手势不误触，已聚焦控件保持系统单击一次，遥控方向键和输入框语义未变。
- 全页面压缩无效留白并改造成可读的多列/多行布局：精选主推压缩到约 88dp、横栏卡片 80dp 宽；片库为响应式 6 至 7 列并合并体裁、排序和刷新工具栏；追剧最多 5 列紧凑横卡；历史改为紧凑日期头与约 64dp 记录行；详情封面改为 68×90dp、季卡单行横滚、选集 13 列；播放器选集最多 12 列并自动聚焦当前集，全部季最多 3 列。搜索保留三列紧凑网格及窄屏降列，排行保留三列十二部，底部快捷播放设置不变。

## 已执行验证

- JVM：最终代码串行执行 **43 个 suite、361 项**，0 failure、0 error、0 skipped。新增或更新的用例覆盖身份 readiness 策略、签名器单上下文、迁移并发、布局列数和发布工具合同。
- 工具合同：`python -m unittest discover -s tools -p 'test_*.py'` 为 **59/59**。
- 独立离线 Android 套件：MuMu Android 15 实例 0 上 **14 组 97/97**，全部 cleanup 通过，安装 APK 摘要与构建匹配；该离线包无网络权限、无产品 native 库且抑制真实启动。关键分组为 SearchAndFocus 17/17、CatalogRefresh 7/7、Rankings 6/6、HomeResume 4/4、HistoryStore 8/8、PlayerSeason 10/10、PlayerQuickSettings 7/7、SearchGrid 6/6、TouchActivation 8/8，其余账号、收藏与播放器控制组均通过。
- Live QA（ARM64，真实匿名接口）：identity 1/1、signer 2/2、diagnostics 1/1、journey 1/1。Journey 实际完成搜索（10 条结果）、详情（204 集）、1080×1920 解码、底部快捷设置、画质切换至 720×1280 实际解码、倍速和历史保存。它验证真实接口和媒体链路，不等同于真实账号短信或云端写入。
- 一加 PKR110 真机：正式 `1.3.20` 以原签名覆盖安装，账号、历史、追剧和设置保留，应用页面显示 `1.3.20`。人工检查精选、片库、排行、追剧、历史和详情：精选可见第二栏开头，片库约 7 列，排行加载 50 部，9 部追剧完整排成两行，历史首屏约 4 条，详情首屏可见 13 列两排选集。
- 一加 PKR110 的隔离 QA 专项：CatalogRefresh 7/7、TvUi 3/3、TouchActivation 8/8、SeriesSeasons 1/1、SearchJourneyLive 1/1、PlayerSeason 10/10、PlayerQuickSettings 7/7、HistoryStore 8/8、FavoriteContract 6/6、确定性迁移竞态测试 1/1。新增 TouchActivation 已在真机验证未聚焦按钮与卡片首击、拖动/多指/取消不误触，以及已聚焦控件只触发一次。

## 构建、签名与发布前检查

- `:app:clean :app:assembleRelease :app:lintRelease` 通过；lint 为 **0 error、20 warning**，不声称 warning-free。
- Release APK `hongguo-tv-1.3.20.apk` 为 **3,305,983 字节**，SHA-256 **`953c92dd972287524ecb3c5f46fedd8990dc06b74d6a3c328cd4c9bce201e030`**。
- `apksigner` 验证 v2 签名有效且证书与原 TV 发布证书一致；`aapt` 确认包名 `cn.hongguo.tv`、`versionCode 36`、`versionName 1.3.20`、非 debuggable、含 ARM64 与 ARM32 原生代码；`publish.verify_apk_contents` 同时通过未注册设备标记、双 ABI 库与随包许可/来源声明校验。
- 升级安装不要求卸载或清数据；实际发布资产、更新清单、校验和、源码标签与下载摘要由 `tools/verify-release.py` 另行验收。

## 未覆盖边界

本轮没有实体电视，也未在 ARM32 Android 运行时、真实短信/MFA、正式账号云端写入或所有厂商硬件解码器上验证。旧上游兼容路由仍可能返回空响应，但当前 V5 主路径已由本轮 Live Journey 验证；不能将离线 UI、QA 包或模拟器结果扩展为所有电视和所有上游状态均可用。

# TV 1.3.19 当前播放接口、便携 V5 签名与设备身份迁移验收

2026-12-16（Asia/Shanghai），版本目标 `1.3.19` / `versionCode 35`，继续使用正式包名 `cn.hongguo.tv` 与原发布签名配置。

## 已确定的测试规模与实现事实

- 已执行测试：`app/src/test` 42 个 suite 共 355 项通过（0 failure/error/skip）；`tools` 测试 59 项通过；Debug/Release Gradle 构建通过。
- V5 播放签名与接口：`PlaybackV5Test`、`PortableV5SignerGoldenTest`、`PortableV5SignerTest`、`Sm3Test` 等覆盖固定向量、canonical 查询、时间戳、摘要、安全头和篡改结果拒绝；V5 主路径之后保留 player bucket、单视频与 `video_tab` 已签名兼容路由，登录失效、风控、取消和身份未就绪立即终止，最终全失败时保留真实错误。
- 设备身份迁移：`DeviceIdentityMigrationFileStoreTest` 与 `DeviceRegistrationTest` 等覆盖 revision 1→2 一次性迁移、每安装独立注册、候选恢复不重复注册、失败/中断恢复、跨进程锁与文件双副本恢复；注册改为已验证 JSON profile，不依赖旧本地编码组件，不携带账号 session 材料。
- 搜索迁移窗口：`PlaybackV5Test` 覆盖搜索、季发现/季查询、详情核对与全部播放回退共用一个已提交身份快照；未提交时在手机接口、官网备用和签名器前终止，普通详情读取可继续使用 active 身份。
- 既有修复回归：搜索网格、快捷播放设置、下一集预热与 EOS 恢复的既有设备/JVM 验收保留在下方历史记录。
## 隔离 Android 设备验收

- 在新建隔离 MuMu Android 15 实例 1 上全新安装 `1.3.19` Debug/QA 包：冷启动 448ms，匿名设备一次注册即提交 `COMMITTED`（revision 2、attempts=1）。日志确认 V5 主路径多次返回 `code=0 tracks=5`。
- 真实 Journey 通过：搜索 10 条、详情 129 集、本集与下一集均实际解码 1080×1920，Surface 多次采样变化且非空、媒体时钟推进；底部快捷设置同窗显示且不中断播放，倍速应用/持久化通过；真实遥控选集进入下一集，历史保存成功，缓存时间线显示下一集预热。
- 实例 2 执行 `1.3.18` revision 1 → `1.3.19` 覆盖安装：首启完成新候选注册并持久化，第二次冷启动沿用候选在约 1 秒内提交 `COMMITTED`，`migratedFromRevision=1`、attempts=1，不重复注册；迁移后身份再次通过完整真实 Journey。
- 受控设备测试 93/93 通过，覆盖下一集预热 7/7、底部播放设置 7/7、搜索焦点 17/17、搜索网格 6/6。旧模型回退路由独立测试 2 项及旧签名 host 对照失败：它们均返回 `HTTP 200 + 空 body`，当前产品主路径已由 V5 接管；该结果保留为上游旧路由不可用的已知边界，不改写为通过。

## 许可、打包与边界

- V5 Java 源文件已补充 GPL-3.0-only SPDX 头；APK 内 `assets/licenses/GPL-3.0-only.txt` 与仓库根文件逐字节一致，`tools/publish.py` 会在发布预检中校验。
- 最终 Release APK `hongguo-tv-1.3.19.apk` 为 **3,302,183 字节**，SHA-256 **`d5862480d0bfa7f0d3af7ada6a85068e2f67f76e4c5ac436ec4625122e8905ca`**；`verify_apk_contents` 通过。正式包继续使用原包名、versionCode 35、非 debuggable 与原签名证书。
- 未操作实体电视和已连接实体手机；ARM32 Android 运行时、真实账号短信/MFA、云端写入、所有电视硬件解码器与正式 Release 包整机 Journey 未在本轮覆盖。

# TV 1.3.18 搜索多列与快捷设置验收

2026-12-14（Asia/Shanghai）。版本为1.3.18 / code34。本轮生产改动仅为 SearchActivity/PlayerActivity 的 UI 与遥控交互，不改接口、签名、native、设备迁移或打包设备标记。所有设备操作通过 MuMu 管理器确认实例0并显式指定ADB，不操作默认连接的实体手机，不覆盖正式用户应用或清数据。以下将离线UI、匿名真实接口与媒体、正式签名构建和早期失败分开记录。

## 最新已执行的验证

- 旧搜索真实红：受控20项结果，一行一项、卡片宽2304px/高320px，首屏只完整显示3项。新搜索采用系列排行榜式最多三列紧凑横卡，6项Grid几何/遥控/末排/600dp→2列/280dp→1列/IME缩高/进度/详情返回，以及17项既有搜索回归通过。正常首屏至少9项，长标题保留两行及总集数；不足一排时左右不跨行、上下按同列钳位。结果保留原Series对象、显示顺序及点击行为，重排不重新请求或抢输入焦点。
- 大播放设置菜单先被真实快捷入口红测捕获。新的同窗口底部快捷条不使用中心AlertDialog或全窗dim；目标画质、倍速、比例、连播直接显示可选档位与已选状态。确定暂停/继续、左右10秒seek、下键选集，以及全部季、追剧保留。设置内返回依次从档位回快捷类别、再回画面，关闭按键的KEY_UP被消费，不额外退出或触发播放器动作。
- 失败提示透明消失、类别大字/窄宽裁字，以及直接档位的大字/窄宽裁字均先在MuMu得到红测后修复。类别和档位分别按实际Paint全文、compound padding与字体高度计算最小尺寸；正常TV仍单排均分，窄窗口有界横滚，按钮高度wrap且至少44dp。不缩字号、不删除任何功能。两项大字测试使用fontScale=2配置Context计算真实SP字号，再作用于对应TextView子树，并将快捷容器缩至520dp；这是受控布局测试，不是修改系统字体或宣称所有厂商字体已验证。
- 最新 `_work/ui-1.3.18/offline-final.json`：独立Android离线包完整13组 **86/86**，无failure/missing，各组cleanup通过。其中快捷设置 **7/7**、原遥控控制5/5、季播放9/9、搜索Grid6/6和既有搜索17/17。直接档位第7项检查完整“1.25× · 已选”、单行全文/行底、所有目标的DPAD完整可见，不只检查ellipsis计数。该包无网络权限、无产品native、跳过注册；UI、SQLite1500条、账号表单、播放定时及本地季媒体不冒充公网播放。先前85项快照、季菜单窗口焦点误判8/9及各edge红报告保留，不称历史每轮均绿。
- 截图只在显式capture参数时对匿名受控fixture执行当前Window的PixelCopy，默认不截图。主代理已查看搜索三列和底部快捷选项的实际受控窗口；早期UiAutomation整设备截图抓到launcher，明确作废，不用于验收或README。离线截图不是实际用户媒体画面。
- 最新 `_work/ui-1.3.18/live-current-readonly.json`：同一个已COMMITTED的ARM64 QA安装覆盖更新后，冷恢复1/1、native signer2/2、正常只读接口10/10，共 **13/13**，registrationAttempts仍1。没有为复验清数据、换seed或重新注册。该文件只确认上述三组，不混入搜索/快捷实播结论。

## 最终匿名实播与正式包

- 最终同一QA安装连续三轮完整Journey均 **1/1**，14.32/15.20/14.14秒，记录为 `live-current-journey.json`、`live-current-journey-2.json`、`live-current-journey-3.json`。每轮真实搜索→所选原SID详情→同SID播放器均通过，未手动重试；设置打开时同decoder/播放意图不变、无全窗dim，快捷条274px/1440px，约占窗口19%。当前质量目标不重取；1.25×直接应用不重建decoder/请求世代，观察期媒体时钟推进2237/2245/2218ms。
- 三轮切到720p目标均保留同剧同集、一次重取和播放意图，位置偏差为-1121/-1043/-1109ms。随后真实Surface均6次采样、5对发生变化且非黑，媒体时钟推进2182/2165/2180ms。第二轮实际720×1280，另外两轮1922×1080：既有TrackPicker在偏好上限内没有可解码轨道时允许回退到可播放档，不能把三轮都写成720p实际输出。界面区分目标与实际画质，并说明以片源和设备能力为准。
- 第二轮首个Surface样本确实报告 `pixel-copy-source-no-data`，在有界等待实际首帧后完成严格连续画面/时钟观察。测试仅首样本的SOURCE_NO_DATA允许最多3秒等待，每次前后核同decoder/同剧同集/前台播放；其他错误及后续连续样本失败仍立即红，首个成功样本后才启动观察计时。没有降低画面变化、非黑和时钟断言。三轮偏好恢复均硬断言通过、`qaPreferencesRestored=true`，原媒体历史保存通过。
- 早期 `_work/ui-1.3.18/live-quick.json` 为 **0/1**，Java737行PixelCopy结果判定失败；当时具体ERROR编号未保存，不能断言与第二轮SOURCE_NO_DATA完全同因。该红报告原样保留，不以部分阶段成功冒充整轮绿。随后未改测试的最小复现 `live-quality-repro.json` 为1/1，再对固定错误诊断和首样本时序作上述最小测试修正；生产媒体/接口逻辑未因这次测试调整改变。
- `_work/ui-1.3.18/live-quick.pre-option.json` 曾有旧阶段完整1/1实播绿记录，但它早于直接档位第7项和对应生产修复，只保留为历史证据，不替代当前代码的实播。旧的首条标题必须literal包含查询词的假设失败也单列保留；测试从同query的原UI顺序中选首个相关结果，不改生产排序或关键词，选中SID/title仍与正常API和详情核对。
- 真实Journey为确定目标可调用结果View的requestFocus，再通过真实确认操作进入详情/播放器。它不是逐步左右遍历全部搜索卡片；方向键网格、边缘、末排及窄宽横滚由独立离线遥控测试覆盖，不能混称同一个公网Journey已经遍历全部控制路径。
- 最终源码重新执行35文件 **283/283 JVM**、**57/57工具**，无failure/error/skip。普通构建使用 `--rerun-tasks :app:testDebugUnitTest :app:assembleRelease :app:lintRelease`，66任务全部实际执行，R8/资源压缩通过。lint 0 Error/Fatal、21 Warning，不称warning-free。独立Android UI 86项、真实只读13项与三次真实媒体Journey合计102次设备测试完成，但三次Journey为同一方法重复验证，不称102个不同功能。
- 最终 `hongguo-tv-1.3.18.APK` 为 **3268412字节**，SHA-256 **`0c0a0dea113751aa440105d9be68b37a235bbbdd9f545e3e205cf0418c360b9f`**。原正式签名、包名/code、ARM32+ARM64 ELF依赖、未注册marker、7个native条目与旧候选字节一致、关键JNI类descriptor均核验通过。最终记录为 `final-static-acceptance.json`；旧3268004字节候选仅留 `apk-pre-option.json` 历史摘要，绝不用于发布。

## 参考与边界

参考官方 [Playback controls on TV](https://developer.android.com/training/tv/playback/controls)、[Navigation on TV](https://developer.android.com/design/ui/tv/guides/foundations/navigation-on-tv) 和 [TV navigation](https://developer.android.com/training/tv/start/navigation)。`_work/player-quick-settings/public-guidance.json` 保留这三页的HTTP200读取证据；返回HTTPError的组件/对话框页不作为有效引用。公开指南是设计依据，不替代本地测试或证明所有电视兼容。

证据固定在 `_work/ui-1.3.18/`、`_work/search-grid/` 和 `_work/player-quick-settings/`。ARM32 Android运行时/实体电视、真实SMS/MFA、既有用户账号覆盖更新与云端写入不在本轮验证；正式包未覆盖安装用户应用。发布使用独立TV仓库的v1.3.18及原签名大写.APK；公开资产、更新feed、tag提交和外部下载SHA由 `tools/verify-release.py` 单独验收，结果保存 `release-verification.json`，不把构建成功等同于已发布。

# TV 1.3.17 独立设备与搜索播放验收

2026-12-13（Asia/Shanghai）。所有 Android 操作显式指定 MuMu 管理器确认的实例 0，不操作默认 ADB 所连实体手机，不卸载正式客户端或清除用户数据。

- 原 MuMu 0 网络恢复后报告 VALIDATED，DNS 与外网连通，模拟器全局代理关闭。为 ARM32 另行创建 index 1 / Android 12 的请求返回 60014「android engine not installed」；现有 Android 15 只支持 ARM64/x86_64，本轮没有 ARM32 Android 运行时或实体电视验收。
- 单变量真 A/B 找到模型空响应的根因：同一已登记候选、签名/query 与两组 host 中，精简 package/version UA 都返回 HTTP 200 空体；仅改为实际 Build 的完整 Android/Build/tt-ok UA，两组均返回 code=0 和 5 个有效轨道，是否携带 manifest_version_code 不影响这一结论。没有更换同字节签名库、灌入证书或放宽 ready gate。
- 正常 Application 使用同一旧候选恢复，REGISTERED → COMMITTED，注册次数仍为 1，validationStage=ACCEPTED。随后冷恢复 1/1、native signer 2/2、正常只读接口 10/10，共 13 项通过。详情、三个模型 route 等分别有真实结果；证书回调未被请求，不将缺证书作为已确认根因。
- 两项真实搜索 Journey 均通过：精确标题返回 9 项，选中真实 UI listener 对象后与正常 API 的 SID/title 核对，再打开原 SID 详情 122 集并进入同 SID Player；默认「重生」返回 10 项，详情 129 集。两项分别有 1920×1080 / 1080×1920 的真实解码，6 次 surface 采样中 5 对发生变化，画面非空，时钟推进 1785/1787ms，本机当前集历史保存成功。官方语义搜索不保证所有候选标题 literal 包含关键词；旧的 all-title 断言失败保留，修正测试没有修改生产搜索结果。
- 当前普通 Debug 全 JVM 套件 35 文件、283/283，0 failure/error/skip。工具完整套件 53/53，包含发布合同、外部验收合同、离线/真实 QA parser 与 Windows CRLF 元数据回归；CI 已改为发现全部 `test_*.py`，不再漏掉后验脚本测试。`lintRelease` 退出 0、无 Error/Fatal，仍有 21 项 Warning，不能称 warning-free。工具测试不访问凭据或公网。
- 离线 UI 独立包没有 Internet 权限、没有产品 native、跳过注册。MuMu 0 最终 11 组 73/73，SQLite 1500 条分页、历史隔离/确认与遥控 UI 等通过；首轮 ADB 255 的 68/73 失败报告保留，不称连续两轮全绿。离线 parser 普通及 `-O` 各 15/15。
- ARM32 `libEncryptor.so` 与真实 `com.cmic.applog.encryptor.EncryptorUtil` 宿主已补齐，按进程位数选库及固定摘要；缺件传 null registrar 不消耗预算。四个官方版本、两 ABI 的 22 组 fixture 与样本密文逐字节一致，相关 JVM 11/11。native VM 对照不是 Android 实机证据。
- 正式 R8 双 ABI 原签名候选 `hongguo-tv-1.3.17.APK` 为 3264480 字节，SHA-256 `2d0423f40aafecdabdcb28ccbb9304c0e4f39031e5931596e69b8855c217daff`，包名 `cn.hongguo.tv`、code 33，非 debuggable、未注册 marker。7 个 native 文件逐字节与源码一致；实际 release DEX 中两个 JNI 宿主及 public static native `byte[] ttEncrypt(byte[], int)` 保留。该正式包没有覆盖安装到用户应用，不能以 QA 的真实播放冒充正式用户覆盖升级。

证据：`_work/live-arm64/production-readonly-green.json`、`production-journey-exact-title.json`、`production-journey-default-final.json`、`_work/offline-ui/results.json`、`_work/live-arm32/environment.json`、`_work/release-readiness/tv-final/`。真实短信/MFA、既有用户账号连续性与云端写入没有本轮人工交互验证；状态机、匿名初始化和受控测试分开记录。公开发布与下载 SHA 以最终交付报告为准。

ARM64 注册 leaf 来源于用户提供的官方 7.4.7.32 APK；ARM32 来源于官方 `com.bytedance.frameworks:encryptor:1.0.2.noasan-alpha.3` AAR，详细来源与固定摘要见 D 盘 APK 分析报告。来源/兼容性证据不构成专有组件再分发许可已确认。

# TV 1.3.15 排行榜布局验收

2026-12-06。排行榜从单列大卡改为三列紧凑网格，标题/分类和榜单/状态各占一行。MuMu Android 15 的 2560×1440 窗口实际完整显示 12 部作品，长标题保留两行，季信息与推荐数没有纵向裁切。窗口变窄按可用宽度减少列数。

- 6 项排行榜设备回归通过，包含首屏 12 项可见、长标题文字高度、左右同排/上下同列、滚动到第 50 名、末排边界与返回筛选区；原切榜竞态、错误/空榜重试及首页返回焦点保持通过。
- 1 项实际榜单界面检查通过：请求和渲染均为 50 部，逐项比对同次官方响应顺序，首屏至少 12 项完整可见，点开第一部加载到可播放集列表，关闭详情恢复原卡片焦点。真实窗口截图位于 `_work/rank-grid.png`，测试结果为 `_work/rank-layout-final-device.txt`。
- 138 项 JVM 单测与 8 项发布工具测试通过，Debug、AndroidTest、正式 Release、R8 与完整 lintRelease 通过；lint 无 error，20 项既有 warning。
- 正式 1.3.15/code31 使用原包名与原签名，ARM64/ARM32 均包含。MuMu 覆盖安装前后 13 个应用数据文件与历史内容摘要一致，设备实际安装字节与构建一致。APK 3192712 字节，SHA-256 `00982c051b8e546ba096029d06b91ecfcff79b8ada4ea9f96c9632f585304dcf`。本轮没有实体电视验证。

# TV 1.3.14 切集预加载验收

2026-12-06。版本 1.3.14 / code 30，正式包名 `cn.hongguo.tv`、原签名不变，同时包含 ARM64 与 ARM32。APK 为 3191768 字节，SHA-256 `ee850c73429fc748ac9e6054fb80da16454f0fb5b64ef6e179c8bfa2b7c794fa`。

- 已复现旧行为：选择未缓存集时旧 decoder 立即变为 null；新增 Activity 断言先失败，修复后通过。切集改为保留并暂停旧 decoder，下载完成才交接，旧进度不归到新集。
- MuMu Android 15 的隔离用户 10 / `cn.hongguo.tv.qa` 上，预加载 7 项、季切换 6 项、生命周期 7 项、遥控控制 5 项，合计 25 项通过。预加载使用本地受控慢 HTTP、真实 H.264 解码与 PixelCopy，覆盖缓存复用、接管在途下载且只下载一次、原画面非黑且稳定、晚回调丢弃、换画质、自然完成、关闭连播和退出取消。版本递增后又跑过 7 项预加载回归，全部通过。
- 实际观察到自然完成时进度从 11013ms 回退到 100ms，时长仍为 12000ms，完成回调已触发；用最近运行采样校验 EOS 后恢复自动切集，关闭连播时仍正确保存总时长。新增 6 项 JVM 用例覆盖正常结束、EOS 回退、过早回调、仍播放、过期/不同媒体、seek 重置与倍速。
- 4 项真实片源测试通过：第 54/55/70 集真实播放、主源失败后官方备用地址解码、可播放轨道、下一集预加载复用。预加载后阻断重新取视频模型，54→55 集仍在约 238ms 内开始真实播放；该时间只代表本次模拟器条件。
- 另一个真实跨季用例通过了第一季第 79 集→第二季第 1 集和 Activity 重建，后续全部季菜单未完成；再次独立运行在播放开始前就读取失败。只读探针确认详情返回 code=0，搜索接口返回 code=101144 且没有 search_tabs。这一整项未计为通过，不把外部失败隐藏为成功。
- 全部 138 项 JVM 单测、8 项发布合同测试通过。Debug、AndroidTest、正式 Release、R8 与完整 lintRelease 构建通过；lint 无 error，20 项既有 warning。测试媒体不进入正式包。
- MuMu 正式包原签名覆盖安装成功，安装 APK 字节与正式构建完全一致；安装前后 13 个应用数据文件、1 条历史及空收藏/待上传队列摘要一致。主用户没有账号文件，本轮未导入或替换账号，保留用户 11 的扫码 QA 数据。没有连接华为或实体电视，不将模拟器结果当作实体电视验收。

本地证据位于 `_work/issue4-red-device.txt`、`_work/issue4-completion-evidence.txt`、`_work/issue4-regression.txt`、`_work/issue4-live.txt`、`_work/issue4-final-device.txt`、`_work/issue4-season-transport.txt`、`_work/issue4-package.json` 与 `_work/tv-upgrade/preservation.json`。

测试媒体可用 `ffmpeg -f lavfi -i testsrc2=s=160x90:r=20 -t 12 -c:v libx264 -preset ultrafast -crf 32 -pix_fmt yuv420p -an -movflags +faststart app/src/androidTest/assets/prefetch-fixture.mp4` 重建。隔离用户 10 是 managed profile，以 `am start-user -w 10` 启动，使用 `am instrument --user 10`；不要切换主用户或清理正式账号。

# TV 1.3.13 登录组件与遥控键盘验收

2026-12-02。版本 1.3.13 / code 29，正式包仍使用 `cn.hongguo.tv` 原签名，APK SHA-256 为 `b30715b7a7c0cfd44a4e28d96229280a7553829f36007df6949a9ff8367f4b57`。

- JVM 单测 132 项通过；正式 Debug、AndroidTest、Release、R8 与完整 `lintRelease` 通过，lint 无错误（保留 20 条 warning）。播放地址解码新增 Android 7 兼容路径，Base64 回归覆盖官方 envelope、空白、可选 padding、非法格式和 513 组随机二进制输入。
- 华为 Mate 40 Pro（NOH-AN00，Android 12）独立 QA 包分别以 ARM64 和 ARM32 进程验证。ARM32 实测 JNI 签名、第二次 ready 路径及匿名官方剧集接口 2/2 通过；ARM64 签名与匿名接口 2/2 通过。根因是双 ABI 设备误选 32 位校验值，以及 ARM32 初始化成功却没有备用句柄时的旧误判。
- 同一华为设备的 6 项遥控导航/数字输入/删除/完成/返回测试通过；数字盘外框、13 个数字/操作键、登录按钮和导入按钮在短屏窗口均完整可见。测试截图：`_work/huawei-remote-layout.png`。
- MuMu 用户 10 的空账号隔离回归 44 项通过，覆盖播放器生命周期、首页焦点、账号表单、历史、收藏、搜索、二维码界面、遥控数字键盘与 ARM64 签名。未清除正式账号或卸载应用；用户 11 的扫码 QA 账号也未触及。
- 华为正式包以原签名覆盖安装到 1.3.13/code 29，安装身份保持不变，设备实际 APK 字节与正式构建一致，应用可正常启动。MuMu 正式包覆盖安装前后 13 个应用文件、历史/收藏/移除/待上传数据摘要一致；正式账号数据未被替换。

本轮没有把华为手机测试扩展为所有实体电视通过；真实电视仍需用户按更新后的正式包自行扫码和遥控复测。

# TV 1.3.0 全部季验收

2026-11-10，版本 1.3.0/code 16。新增详情全部季、真实总集数、遥控切季及季末缓存自动续播。季关系来自官方详情；只有同关联 ID、连续季号与可播首集均确认时允许自动接续，标题匹配仅提供概览，重复季号不自动跳转。批量详情省略关系或集列表时，先筛选身份，仅对已匹配季或严格同标题家族的缺身份候选单剧补读，补读不放宽自动跳转条件。`is_multi_season` 省略时仍核对官方 album/index，显式关闭时拒绝官方多季关系。

- 最终 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease` 全部通过；63 项 JVM 测试无失败，其中原合同 20 项、季接口与缓存 36 项、季播放协调 5 项、准备取消 2 项。四项发布合同测试通过；R8、资源压缩与关键 lint 通过。
- `tools/verify-seasons.py` 受控集成 5 项、真实详情 1 项、真实解码 1 项均通过。使用独立 `cn.hongguo.tv.qa`，媒体音量设为零。真实详情核对《家里家外》第一季 79 集与第二季 111 集、遥控焦点及正反切季；真实解码从第一季第 79 集自动进入第二季第 1 集，Activity.recreate 后仍播放第二季，旧第 79 集位置保持不变。
- 原生命周期、界面、账号、完整历史与收藏设备回归 24 项全部通过，29.348 秒；与季功能 7 项合计本轮 31 项设备测试。媒体场景全部静音，测试账号与数据位于隔离 QA 应用，未改写正式账号观看位置。
- 状态恢复与缓存取消已纳入本轮测试：切季更新 Intent，Bundle 保留当前季、index、位置和设置，恢复前核对账号 session；旧当前集与下一季准备可取消阻塞 socket 和解密，手动播放优先，`.part` 完整提交后才作为视频缓存。
- 正式 1.3.0/code 16 以原包名 `cn.hongguo.tv`、原签名覆盖安装成功。安装前后七份完整账号、设备、偏好与数据库文件的字节摘要均一致；1419 条历史、3 部收藏、移除记录 0、待上传 0 的全部内容一致，账号仍保持登录。
- 正式安装包 2598419 字节，SHA-256 `275abc99ab92cf0b3fa010911fcc8a7a2f62782bfb2c0938ced4f757d4305275`。设备实际安装 APK 字节与本次正式构建一致。

设备验收使用同一 MuMu，真实解码结果来自 TV 播放器。公开发行包的下载摘要和独立 TV 更新清单可通过 `python -B tools/verify-release.py --apk $apk --sha256 $sha256 --source-commit $commit` 复验，参数取自同一份构建验收记录；发布器同时核对原签名、已推送的源码提交与不可覆盖的版本标签。

# TV 1.1.0 验收记录

2026-11-07，MuMu Android 设备 `127.0.0.1:16384`。屏幕 2560×1440，应用大屏密度适配后为约 960×540dp。

- 原版本为 1.0.8/code 9，本轮 1.1.0/code 11 覆盖安装成功。正式包与原版本证书 SHA-256 均为 `7009c6ca8eedca64e259e16964e4112f6b181aaf7e47d9680a8d05b33af364e8`。设备身份文件摘要不变，APK 与设备实际安装字节完全一致。
- 真实界面显示上游片单、精选详情和海报，墨蓝暖金主题与新首屏布局截图检视。焦点从推荐按钮到剧集、左右同行移动、上键跨区回到主导航验证通过。修复了 ScrollView 拦截外部导航焦点的问题。
- 9 项设备测试通过：独立 SQLite 1500 条分页、账号隔离、真实时间回看合并、旧确认不能清掉新进度、云时间冲突和元数据、移除后旧云记录不回流、两份上报合同同一毫秒时间、遥控器与真实分类、全量历史检索及分页、实际视频暂停与精确续播。部分语义合并在同一设备测试方法内，不把每个断言另算一项。
- 真实《人前小保姆，人后是亲妈》视频实际解码播放超过 2 秒，暂停后保存第 1 集、对应 vid 和毫秒位置。短于 5 秒的位置保留，重开从保存处继续；遥控器上键打开含 6 项的播放设置。
- 合成历史检索在专用 `.qa` 应用中执行，不修改正式版账户与历史。正式版原先未登录、没有旧观看历史，因此没有声称本轮迁移过某个真实 TV 账号。
- 3 项发布测试通过：继承 PC 顶层版本、Windows 平台及迁移字段；只更新 TV 平台；公开版本拒绝覆盖资产；缺少 PC 清单时停止发布。
- 正式构建、R8 和资源压缩通过；包大小 2571495 字节，SHA-256 `84f31147539381e3ff016f1b4efb9bf0b10b593c3829388fd22a41cbc6fa6c36`。

没有进行 TV 真人短信登录/MFA，也没有在 TV 登录同一账号后逐条验证手机 UI 的历史与续播显示。两份同步协议基于本轮既有官方协议证据，并由设备合同测试确认字段与时间单位；不将合同测试写成真人跨端 UI 验收。

# TV 1.1.1 修复验收

2026-11-07。用户报告登录成功后数字键盘残留、追剧按钮显示“过几分钟再试”。

- 17 项设备回归通过：新增登录成功隐藏输入表单/键盘、关闭后不因输入框焦点重开、已追剧不重复写、读状态失败不写、写失败保持实际状态、失败后读回成功与压缩字节摘要测试。包括上一版本 9 项完整历史、实际解码和遥控器回归。
- 真实 TV 登录态下覆盖升级到 1.1.1/code 12，原账号文件逐字节不变；实际进入账号页可见输入框 0、数字键 0，完整历史入口保留。通过了用户当前账号界面的检查。
- 用户报告的《和离后我带女儿横扫魔域》曾返回 101144，而稍后查询真实书架已经包含该作品。新版读取真实状态后确认已追剧，验收没有再次写入（writes=0），同一账号列表包含 3 部追剧。不能把 101144 未经证实地解释为“过几分钟即可恢复”。
- 内容 POST 补齐 gzip 与压缩字节 MD5，摘要参与签名；这里只改内容请求，不改已有护照短信表单约定。遇到不明确失败只重读状态，不自动重放写请求。
- 原签名保持不变，正式安装包 2573159 字节，SHA-256 `864dece0aaad7feafbe366a684d5fca1edacbf237a783a63f9da628102ec0002`。

本轮没有代替用户发送短信或取消再恢复追剧，也没有将现有已追剧的幂等确认写成一部未追剧作品的真实新增验证。

# TV 1.1.2 闪退修复验收

2026-11-07，用户报告返回首页、历史或追剧时偶发闪退。正式应用日志保留了 11:59:41 的 `episode-load` / `CalledFromWrongThreadException`，系统退出记录同时确认为 `APP CRASH(EXCEPTION)`。模拟器的 `uiautomator` 原生退出异常属于另一个进程，不作为 TV 闪退依据。

- 原 1.1.1 代码在独立 `.qa` 包运行 `python -u -B tools/verify-player-lifecycle.py --install`，五项后台错误/返回场景全部失败，错误与正式日志一致。通过受控传输延迟固定 finish 与 onDestroy 之间的间隙，测试仍经过实际 `episode-load → Api → Http → catch → 状态更新` 调用链。额外复现了空集列表退出时 `cache-trim` 访问未初始化缓存的空指针异常。
- 回调统一交到主线程后检查请求世代、isFinishing 与 isDestroyed；状态与实际清晰度仅在主线程修改。播放器回调检查当前实例，释放时解绑监听、清空待播放文件、收起两种弹窗并取消本页面 Handler 任务。空集列表允许安全退出。
- 最终 `python -u -B tools/verify-player-lifecycle.py --install --full`：24 项设备测试通过，20.814 秒。包含上述错误与退出场景、空集退出、旧集结果隔离、九轮真实视频解码后返回三个入口并核对保存位置/播放器释放，以及原历史、登录表单、收藏合同、焦点与精确续播回归。等待实际页面销毁后核对资源释放，不把 finish 调用返回等同于已完成销毁。
- 三项发布合同测试通过，正式构建、R8、资源压缩与关键 lint 通过。包 2573415 字节，SHA-256 `d247817896e5b8cd2c45f16444ee6741f5a743879cc7cf506e070f387384df3b`，原证书保持不变。
- 1.1.2/code 13 正式覆盖安装成功。安装前后五份偏好文件逐字节相同；全部历史、追剧与移除记录按内容摘要一致，共 1382 条历史、3 部追剧、待同步 0。实际已安装 APK 字节与签名构建完全一致。
- 正式版本重开后首页显示真实片单与续播入口，进程正常运行；临时 `.qa` / `.qa.test` 已移除。正式包安装后的系统退出记录没有新增应用崩溃。

设备验证使用同一 MuMu；真实解码压力场景在独立未登录 `.qa` 中完成，没有反复改写用户正式账号的观看位置。保留原账号、历史与设置经过正式安装前后的核对；未声称覆盖所有电视厂商的硬件解码器或所有潜在闪退类型。

# TV 1.1.3 独立仓库迁移

2026-11-07。新仓库 `dddmiku/hongguo-tv` 从旧仓库的 TV 子目录提取三次源码提交，未带入旧 PC 代码和补丁。应用包名、正式证书、数据结构与上一版保持一致；仅应用更新仓库改为独立 TV 地址，版本为 1.1.3/code 14。

- 四项发布合同测试通过：新仓库与更新器一致、独立 TV 清单不依赖 PC、版本和安装名校验、公开资产不可覆盖。
- 新工程离线构建 Debug、AndroidTest 与 Release 成功，R8、资源压缩和关键 lint 通过。正式包 2573411 字节，SHA-256 `3bdf3a74409c6666dce57c8732e4eb2d55582171832e63855f2ad91a80339f94`；原证书 `7009c6ca8eedca64e259e16964e4112f6b181aaf7e47d9680a8d05b33af364e8` 不变。
- 独立发布器生成 `v1.1.3` / `hongguo-tv-1.1.3.APK`，清单顶层和 `platforms.android-tv` 均为 TV 自己的版本，不复制 PC 或旧桥版本。
- 此时 `adb devices` 没有在线设备；本轮没有把 1.1.2 的设备验收改写成 1.1.3 设备安装验证。1.1.3 的变更为更新来源迁移，既有播放、历史和闪退实现与上次已验收源码一致。

旧仓库停止维护说明与最终迁移清单用于旧安装第一次升级；后续 TV 更新不再写旧仓库，问题反馈在新仓库处理。

# TV 1.2.0 扫码登录发布准备

本文件的历史版本记录按时间保留，最新播放修复与验证见文末 TV 1.3.1。

2026-11-10，功能版本升为 1.2.0/code 15，正式包名与原签名配置保持不变。新增手机 App 扫码与验证码切换、有效期、刷新/取消、断网重试、临时账号三读验证及遥控焦点；旧在途扫码在返回或换号后不能提交账号。

版本升级后的 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease` 全部通过，20 项 JVM 合同单测无失败，R8、资源压缩和关键 lint 通过。新增隔离真实扫码测试入口后，又串行编译 AndroidTest 成功。PC 同协议已真实扫码进入 confirmed，手机账号、历史与收藏均可读，隔离验证读到 1438 条历史和 3 部收藏。

正式包 `hongguo-tv-1.2.0.apk` 为 2583695 字节，SHA-256 `a755edd7f78d75ec198447e44ccc81e654b07617f406fd79439307b1fe52b4e1`；元数据为 `cn.hongguo.tv` / 1.2.0 / code 15，v2 签名有效，证书 SHA-256 仍为 `7009c6ca8eedca64e259e16964e4112f6b181aaf7e47d9680a8d05b33af364e8`。临时目录与固定构建日志在工程 `_work/qr-build`。

本轮 TV 独立设备验收已完成：4 项扫码模式、刷新、取消及遥控焦点测试通过。用户在 MuMu 中实际扫描 TV 二维码，真实扫码测试 OK(1 test)，随后手机账号、历史和收藏均可读，1439 条云历史、3 部收藏。该结果来自 TV 自身的验证，不以 PC 的协议验证替代。

扫码后退出原因已核对：测试 runner 完成记录为 USER REQUESTED / finished inst；随后测试收尾也主动 force-stop QA 包。QA 无自身 FATAL/ANR，已重新手动打开账号页确认登录状态。崩溃缓冲中两条 uiautomator 退出 SIGSEGV 属设备工具进程，不属于红果客户端。

正式 1.2.0 已覆盖安装，包名 cn.hongguo.tv、code15、原签名不变，设备已安装 APK 字节与签名构建相同。安装前后 7 份账号、设备、偏好及数据库文件摘要一致；1382 条完整本机历史、3 部追剧、移除记录与待上传队列内容一致，原正式账号保留。重开正式账号页与首页正常，进程持续存活；没有把 QA 扫码账号替换进原正式账号。源码与安装包发布在独立 TV 仓库。

# TV 1.3.1 国内手机播放修复

2026-11-12，版本 1.3.1 / code17。本轮现有 MuMu ARM64，用户确认没有实体测试机器；32位国内组件尚未完成适配，本次正式包仅 ARM64。

- 同一第54集旧接口返回空 HTTP 200，改用国内注册 JNI 的 feature-hash、gzip 实际字节签名与手机当前入口后返回5条轨道。
- 3项真实手机播放检查通过：原剧第54集模型可解码、TV 实际播放第54/55/70集、主源连接失败后官方备用地址完成下载与帧解码。截图位于 `_work/mobile-playback/episode54.png`。
- 24项生命周期、焦点、账号与完整历史设备测试，5项受控季播放器、1项真实季详情和1项真实自动续季全部通过。31项既有设备检查与3项新增检查串行运行，合计34项模拟器检查。
- 66项 JVM 单测、4项发布合同测试通过，Debug、AndroidTest、正式 Release、R8及关键 lint 均成功。
- 原签名覆盖安装到正式 cn.hongguo.tv，安装前后7份账号、设备、偏好与数据库文件摘要一致；1424条历史、3部追剧、待补传队列和已登录账号均保留。设备安装 APK 与正式构建字节一致。
- 已安装 R8 包使用 TV 自己的原登录态重新取第54集，code0且5条轨道，未上传测试观看进度。
- 正式 APK 2763507字节，SHA256 c17ad404c0a968dbd5f9588cd29f6452b92639f3bde789f27c3ac65120e94f0a。原证书7009c6ca8eedca64e259e16964e4112f6b181aaf7e47d9680a8d05b33af364e8保持一致。

发布使用独立 TV 仓库、v1.3.1、hongguo-tv-1.3.1.APK 和 platforms.android-tv；清单标明 supportedAbis=arm64-v8a。没有实体电视测试，也未验证 ARM32，不把模拟器通过扩展为所有电视厂商通过。详细证据见 [播放修复报告](2026-11-12-TV手机播放修复.md)。
