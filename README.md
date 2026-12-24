# 红果客厅 TV

专为 Android TV、电视盒子与智能投影打造的客厅大屏短剧播放器。采用 10-foot 客厅暗场影院界面，支持遥控器方向键流畅导航与触屏单次点击，提供精选发现、探索片库、官方榜单、实时搜索、多季连播与账号同步。

**[下载 TV 安装包](https://github.com/dddmiku/hongguo-tv/releases/latest)** · [遥控器操作](#遥控器操作) · [问题反馈](https://github.com/dddmiku/hongguo-tv/issues) · [电脑版](https://github.com/dddmiku/hongguo-desktop)

## 界面预览

全新客厅大屏布局为远距离观看与遥控器操作重新排布信息层级：精选首页顶部配备**随焦点实时联动的大屏主舞台**，遥控器移至下方 6 张大海报横廊时自动展示完整剧名、热度、题材与简介，聚焦卡片自动居中滚入视野，2 行大字剧名在 3 米外同样一目了然。

[![红果客厅 TV 精选首页与动态焦点舞台](docs/screenshots/home.png)](docs/screenshots/home.png)

<table>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/playback.webp"><img src="docs/screenshots/playback.webp" alt="TV 播放页与底部快捷设置" width="450"></a><br><strong>沉浸播放，遥控器掌控</strong><br>底部暗场渐变控制栏与不暂停快捷设置</td>
    <td width="50%" align="center"><a href="docs/screenshots/details.webp"><img src="docs/screenshots/details.webp" alt="宽屏剧集详情、统计指标与选集网格" width="450"></a><br><strong>宽屏详情，首屏直达选集</strong><br>真实评分热度、全部季与 13 列选集一屏呈现</td>
  </tr>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/browse.webp"><img src="docs/screenshots/browse.webp" alt="5 列大海报探索片库与双行筛选" width="450"></a><br><strong>5 列大海报片库</strong><br>体裁、排序与题材筛选，海报与片名清晰舒展</td>
    <td width="50%" align="center"><a href="docs/screenshots/rankings.webp"><img src="docs/screenshots/rankings.webp" alt="3 列官方榜单与金银铜名次徽章" width="450"></a><br><strong>官方榜单，完整指标</strong><br>金银铜名次徽章、季数与点赞收藏一目了然</td>
  </tr>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/settings.webp"><img src="docs/screenshots/settings.webp" alt="客厅大屏设置页播放偏好" width="450"></a><br><strong>客厅大屏设置</strong><br>默认画质、倍速、画面比例与自动连播一屏管理</td>
    <td width="50%" align="center"><a href="docs/screenshots/settings-account.webp"><img src="docs/screenshots/settings-account.webp" alt="客厅大屏设置页账号与数据" width="450"></a><br><strong>账号与本机数据</strong><br>查看登录态、观看历史与追剧数量，直达常用入口</td>
  </tr>
</table>

点击图片可查看原图。

## 功能

- **客厅大屏影院界面**：暗场渐变底色与 48dp 全站电视防裁边安全边距，高对比度暖金焦点框配合层级浮起与自动居中滚动，远距离遥控操作定位清晰。
- **动态焦点舞台与大海报横廊**：精选首页展示 6 卡宽幅大海报横廊与 2 行完整剧名，遥控器移动焦点时顶部主舞台同步预览完整标题、集数、题材、真实热度与简介；有观看记录时展示带封面缩略图与进度条的「继续观看」卡片。
- **探索片库与官方榜单**：片库采用双行大屏筛选栏与 5 列大海报网格，支持短剧、漫剧、AI 短剧与题材/排序筛选；排行榜直连全部官方榜单，以 3 列大屏宽卡展示金银铜名次徽章、真实热度、推荐、点赞、收藏、评分与更新季数。
- **宽屏剧集详情**：将海报、简介、播放/追剧主操作、四格数据统计、全部季切换与 13 列选集网格集中排布在首屏，基本信息与演职员资料收纳于下方，减少遥控器翻页。
- **大屏搜索与观看徽标**：独立大屏搜索页提供统一遥控器按钮、3 列结果网格与跨行焦点导航；全站卡片与详情支持多季进度「看到第 N 季」、「已看完」及底部进度条，并兼容 HEIC 封面解码与本地磁盘缓存。
- **沉浸播放与多季连播**：支持暂停、快进退、清晰度、倍速、画面比例、选集、全部季与自动连播，底部快捷设置不中断画面；支持下一集预取、季末连续续播以及播放期间的系统常亮与媒体会话保活。
- **客厅大屏设置**：首页顶栏直达独立设置页，集中管理默认清晰度、默认倍速、画面比例、自动连播与启动更新检查；支持查看视频/封面/片单占用、切换 512 MB–4 GB 缓存上限、分项或一键清理缓存，并提供账号、追剧、历史与遥控器按键指南入口。
- **账号与本机数据**：支持手机扫码登录与验证码登录；观看历史按账号隔离保存在本机 SQLite，支持日期分组、搜索和分页，未登录或断网时仍可完整查看，联网后自动按账号同步。

## 安装与更新

安装包发布在 [Releases](https://github.com/dddmiku/hongguo-tv/releases)，问题反馈在 [Issues](https://github.com/dddmiku/hongguo-tv/issues)。PC 客户端独立维护于 [hongguo-desktop](https://github.com/dddmiku/hongguo-desktop)。

请直接覆盖安装新版，不要先卸载或清除应用数据；账号、观看历史、追剧、收藏和设置会保留。安装包同时包含 ARM64 与 ARM32 的本地组件，实际运行架构由设备和系统决定。

客户端会检查新版本，并在本机校验下载安装包的大小与 SHA-256。

## 遥控器操作

- 普通播放：确定键暂停或继续，左右键快进或快退 10 秒，上键或菜单键打开底部快捷设置，下键打开选集。
- 快捷设置：左右键切换功能，确定键展开并选择档位；返回键先收起选项，再收起快捷条回到画面。
- 设置页：上下键切换「播放偏好 / 存储与缓存 / 账号与数据 / 更新与关于」，右键进入选项，左键返回当前分组，返回键退出设置页。
- 清晰度选项表示目标上限，实际清晰度取决于片源和本机解码能力；当前档位和已选项会明确标识。
- 支持遥控器与触屏操作；遥控器方向键切换焦点，确定键选择，返回键逐级返回。
- 短于 5 秒的播放位置也会保存；退出播放器前会立即写入本机进度。

## 账号与数据

账号页支持手机红果短剧 App 扫码登录，也保留验证码登录。二维码到期可刷新，取消、返回或切换账号后不会继续使用旧扫码结果。

观看进度先保存在本机，再同步到账号；跨设备观看或回看时按最近观看时间更新，切换账号后各账号的片库和历史保持独立。

## 构建

需要 JDK 11、Gradle 7.5 和 Android SDK 33。工程使用纯 Java 与系统 View，JNA 是第三方 Java 运行依赖。

```powershell
gradle :app:assembleRelease
```

Gradle 产物位于 `app/build/outputs/apk/release/hongguo-tv-<版本>.apk`。正式签名使用本机 `keystore.properties` 和 `keystore/hongguo-tv.jks`，两者均不进入源码仓库。

安装包、入口图标和 TV banner 使用 PNG。LEANBACK_LAUNCHER 与 LAUNCHER 保持独立 intent-filter；签名上下文由 Application 统一初始化，直接启动账号、历史或播放器也可使用。

仓库包含 GitHub Actions 工作流，用于检查发布合同并构建隔离 QA 包。正式发布继续使用维护者保存的原签名密钥。

## 验证

```powershell
gradle :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
python tools/verify-player-lifecycle.py --install --full
python tools/verify-tv-experience.py --install
python tools/verify-seasons.py --install
python tools/verify-seasons.py --details
python tools/verify-seasons.py --live
python -m unittest discover -s tools -p test_publish.py
```

`.qa` 使用独立应用 ID 和数据，不操作已安装正式版的账号。验证入口覆盖 SQLite 历史分页、搜索、账号隔离、进度冲突、过期确认、删除隐藏、遥控器焦点、真实内容读取、解码播放、暂停与精确续播。

季测试分为受控播放器集成、真实详情与真实解码续季三个入口，运行前会自动将媒体音量设为零。真实解码测试要求独立 `.qa` 未登录，并核对旧季进度归属。测试报告写入 `_work/`；具体实现与边界见 `docs/architecture.md` 与 `docs/verification.md`。

## 发布

从构建验收记录取得正式包路径、SHA-256 和构建时的 40 位 Git 提交号，填入 `$apk`、`$sha256`、`$commit`，先在干净源码树执行离线预检：

```powershell
python tools/publish.py --check --apk $apk --sha256 $sha256 --source-commit $commit
```

预检会核对提交号、APK 摘要、包名、版本、调试标志和原签名证书。安装包内 `assets/device.json` 必须是未注册标记；两套 ARM 架构都检查设备初始化和 JNI 所需本地库，64 位额外检查 `libc++_shared.so`。预检不读取发布凭据，也不访问 GitHub。

完成设备验收并推送对应源码后，使用相同参数去掉 `--check` 发布。发布器先创建草稿，核对资产大小和 SHA-256 后再公开；已公开版本不替换资产，需要修复时递增版本号。
