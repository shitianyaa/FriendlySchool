<div align="center">

# FriendlySchool

**校园/常用 App 净化 · 去广告 · 灭活后台采集**

[![Powered by LSPosed](https://img.shields.io/badge/Powered_by-LSPosed-E87DA6?style=flat-square&logo=android&logoColor=white)](https://github.com/LSPosed/LSPosed)
[![License](https://img.shields.io/badge/License-MIT-green?style=flat-square&logo=opensourceinitiative&logoColor=white)](LICENSE)
[![Min SDK](https://img.shields.io/badge/Min_SDK-26-brightgreen?style=flat-square&logo=android&logoColor=white)](https://developer.android.com/about/versions)
[![Android](https://img.shields.io/badge/Android-8.0%2B-brightgreen?style=flat-square&logo=android&logoColor=white)](https://developer.android.com/about/versions)
[![libxposed API](https://img.shields.io/badge/libxposed_API-102-blueviolet?style=flat-square&logo=openjdk&logoColor=white)](https://github.com/libxposed/api)

<!-- 本仓为源码仓；安装包由官方模块收录仓分发，故徽章指向该仓 -->
[![Release](https://img.shields.io/github/v/release/Xposed-Modules-Repo/io.github.shitianyaa.friendlyschool?style=flat-square&color=E87DA6&logo=github&logoColor=white)](https://github.com/Xposed-Modules-Repo/io.github.shitianyaa.friendlyschool/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/Xposed-Modules-Repo/io.github.shitianyaa.friendlyschool/total?style=flat-square&color=orange&logo=github&logoColor=white&label=Downloads)](https://github.com/Xposed-Modules-Repo/io.github.shitianyaa.friendlyschool/releases)
[![Telegram Channel](https://img.shields.io/badge/Telegram-Channel-2CA5E0?style=flat-square&logo=telegram&logoColor=white)](https://t.me/FriendlySchoolRelease)

</div>

---

## 简介

**FriendlySchool** 对下面几个 App 做**客户端侧净化**：拦掉广告与后台采集的出口、收起营销入口，
同时保留刷卡、充值、余额、付款码这些真实业务。

做法上以**拦出口**为主：被拦的广告接口返回「该广告位已关闭」这类成功空响应，让 App 走它自己既有的正常分支，
而不是把请求打断、把状态机掐死。

**安装**：[下载 APK](https://github.com/Xposed-Modules-Repo/io.github.shitianyaa.friendlyschool/releases/latest)（官方模块收录仓，始终为最新版）→ 装好 APK → 在 LSPosed 里启用本模块 → 重启目标 App（目标已在模块里声明，通常无需手动挑选）。

**更新模块后**，请强行停止目标 App 并重新打开。已运行的进程不会自动切换到新版模块。

> 本仓 [Release](https://github.com/shitianyaa/FriendlySchool/releases) 同步一份同哈希镜像，可能滞后于官方仓；两者不一致时以官方仓为准。

## 兼容与版本

- Android 8.0（API 26）及以上；使用支持 **libxposed API 102** 的 LSPosed 框架。
- 模块包名：`io.github.shitianyaa.friendlyschool`；当前版本：`2.6.0`（versionCode `20`）。
- 版本变更见 [更新日志](CHANGELOG.md)。
- **仅 LSPosed 入口**：不提供桌面入口，请在 LSPosed 管理器中启用并管理模块。
- 旧包名 `com.yiran.friendlyschool` 与本包可并存。迁移时先停用旧模块，再启用本模块并重启目标 App，避免重复 Hook。

兼容范围覆盖以下目标版本；其他版本尚未确认：

| 应用 | 已分析 / 验证的版本 |
|---|---|
| 易校园 | 7.8.7–7.9.2、7.9.4、7.9.7 |
| WakeUp 课程表 | 6.5.0–6.7.0（versionCode 540–560）、6.7.6（564，仅下拉推广和自动更新提示）、6.8.2（572）、7.0.0（590） |
| JMComic3 | 2.1.17（20117） |
| 光影边框 | 3.4.5（versionCode 34500）、4.0.2+ |
| 酷安 | 16.6.4（versionCode 2609291）、16.7.5（2612081，含帖子详情页独立广告卡） |
| 人民日报 | 7.4.3.1–7.4.3.2（versionCode 7431–7432） |
| 趣智校园 | 6.5.30（versionCode 680） |
| PicACG | 2.2.1.3.3.4（versionCode 44） |

**升级建议**：依赖 WakeUp 免登录功能时，建议保留 6.5.0–6.7.0。6.8.2 和 7.0.0 的外观适配限于本地偏好与主题缓存。

WakeUp 和光影边框更新到尚未适配的版本后，首次启动可能仍显示广告。模块会在后台尝试识别广告位，匹配成功后从下次启动起生效。

## ✨ 支持的应用

### 易校园 · `cn.com.yunma.school.app`

它自带的链路比较重：内置 2.2 MB 的 ELF `curl` 释放链与透明命令 Activity、广告 SDK 内嵌的 shell 工具、
面向 220 款应用的扫描名单（结果回传第三方域名）、剪贴板抓取，以及 15+ 家广告 SDK。模块的处理：

- **开屏直达**：开屏页起来后直接走官方跳转，不再等广告回调；
- **广告过滤**：拦截开屏、横幅、信息流和营销弹窗。7.9.7 保留异步请求的回调，单独拦截活动口令弹窗，避免影响其他对话框。
- **后台采集与命令执行拦断**：应用列表扫描、剪贴板抓取、Mob 采集、快手探测，以及 curl / Shell / 命令 Activity；
- **界面精简**：首页「课程表」入口与「今日课表」卡片、我的页签到/积分/礼包卡片隐藏；消息中心只留一卡通类通知。

### WakeUp 课程表 · `com.suda.yzune.wakeupschedule`

**6.5.0–6.7.0、6.7.6、6.8.2 和 7.0.0** 屏蔽课表顶部的下拉推广。打开课表或向下滑动时，推广区都不会展开。首页不再自动检查更新。如需手动检查，可在「关于」页点击「当前版本」。模块精简底栏后，「我的」入口可能不可见。

**6.8.2 和 7.0.0** 跳过开屏广告等待，过滤首页推广弹窗，隐藏顶栏礼包并保留添加课程按钮。底栏只保留「日程」和「课表」。夜间和简洁模式偏好保存在本机，主题壁纸会从临时缓存转存到应用目录。6.8.2 还会过滤首页横幅。

**6.5.0–6.7.0** 支持以下功能：

- **去广告**：过滤开屏、插播、商城位、首页横幅与弹窗；
- **关掉付费链路**：卖课 / 会员 / 收银台入口与会员专区全部拦断；
- **免登录**：不弹登录页、不显示登录卡片（**代价见下**）；
- **界面精简**：底栏裁到「日程︱课表」、清除顶栏礼包图标与浮窗商城、隐藏「普通提醒」行。
- **免登录也能解锁外观功能**：不登录账号时夜间 / 简洁模式照常来回切换并在重启后保持，皮肤预览返回不再卡住——做法是本地放行会员判断，服务端账号字段一律不修改；
- **主题缓存防变灰**：应用自定义主题时将临时缓存壁纸自动转存到独立持久目录，壁纸加载失败且非深色模式下恢复官方浅色默认背景，防止系统清缓存后重启发灰变暗。

### JMComic3 · `com.a7m3p9xv.t6qk2z8.app`

（禁漫，成人内容站点客户端）

- **WebView 层去广告**：清空广告缓存，按接口路径拦截广告请求。个人中心的消息广告素材为空时，自动关掉对应的空弹窗；
- **免广告分支**：客户端统一按免广告状态处理启动封面和补签。个人中心和赞助购买页可能显示「超級JM人」或已开通免广告。实际权益、余额和有效期以服务端为准（模块自身的去广告功能除外）；
- **启动与登录**（`2.1.17`）：选线后直接进入年龄确认，忽略迟到的登录响应，避免再次出现约 3 秒的白屏。自动登录遇到断网或超时时，沿用应用自身的登录流程，最多重试 3 次。主动退出或登录被拒绝时停止重试；
- **自动每日签到**：用你自己的账号调官方接口签到，结果会在 App 内弹一条提示（`AUTO_CHECK_IN` 可关）；启动期旧登录态被清空并自动重登后，会用新会话自动补签一次。

### 光影边框 · `com.dengziwl.bk`

（3.4.5 为 Flutter 应用，4.0.2+ 为原生重构版；图片边框 / 水印编辑）

- **首页轮播**：在 4.0.2、4.0.10 和 4.0.14 收起推广轮播及其占位，保留拼图、裁剪等入口。
- **去广告**：3.4.5 在本地设置键固定为「已开通」以断开开屏与导出页等 29+ 处广告位；4.0.2+ 接管原生广告总开关与会员免广告判定，跳过冷热启动与导出页推广并主动收起开屏遮罩，同时保留账号、支付与隐私合规配置；
- **拔掉一条远程代码下发通道**：该应用集成的某个广告 SDK 会用明文 HTTP 从裸 IP 拉配置与 AES 加密的 dex 并反射加载，且无任何完整性校验；模块直接拦断该配置请求（异步上报，不阻塞主流程）；

**边界**：应用内「开通会员」入口的文案读的是服务端返回的会员对象（经 Dart 原生网络层），模块只能改本地设置、改不了这处显示，所以该入口仍会显示原样（不影响去广告效果）。

### 酷安 · `com.coolapk.market`

- **帖子详情页**：在 16.7.5 收起正文与评论之间的独立广告卡，不留空位，保留话题卡和正常回复。
- **信息流与回复列表去广告**：在列表处理前后过滤 `sponsor` 广告卡片，保留普通帖子与回复；
- **开屏去广告**：两条展示路径都覆盖 —— 独立开屏页（含第三方 SDK 的开屏页）起后立即结束；嵌在主界面内的开屏 Fragment 走宿主原生的结束通道收尾，不留白、不卡顿。

### 人民日报 · `com.peopledailychina.activity`

- **开屏秒开直达**：跳过开屏广告的加载与倒计时，启动后直接进入首页，导航栏与首页内容正常加载；
- **信息流去广告**：信息流与各频道的商业推广卡片（长图、冠名卡、视频展播等）全部过滤，列表不留空白占位；
- **首页自动签到**：每天进入首页后自动完成积分签到，成功给一次轻提示；未登录不执行，同一天不重复签，失败会自动重试，换账号后按账号分别记录。

### 趣智校园 · `com.klcxkj.zqxy`

- **广告开关收口**：仅在读取侧清空应用的广告类型配置，让开屏、插屏及多家 SDK 广告位走宿主原有的关闭分支；启动广告阶段保留原生登录 / 主页分流，不修改隐私同意状态。
- **首页精简**：收起商业横幅及其专属容器、活动推广、赚现金任务与外卖返现区；底栏营销图标恢复为原生扫码入口。保留八项校园设备服务、学校选择和消息入口。
- **保留真实业务**：不修改账号、余额、优惠券、充值 / 支付及设备使用配置。真机已验证首页刷新、钱包 / 客服 / 我的导航；未执行真实充值、扣费或设备消费。

### PicACG · `com.picacomic.fregata`

- **去广告与界面精简**：拦截首页顶部广告轮播、底部横幅、定时全屏弹窗、聊天室横幅、分类页宫格广告及漫画列表与阅读页插播广告（不实例化列表/阅读页广告 WebView），并隐藏首页公告区块与新公告弹窗；
- **自动每日打卡**：进入主页后复用应用自身的登录态与分流线路自动完成每日打卡，当天首次打卡成功给一次轻提示；未登录或当日已打卡时静默跳过，网络异常自动重试。

## ⚠️ 已知边界

- **目标 App 升级后可能失效**：升级会改类名/方法名，这是所有 Xposed 模块的共同宿命；可在模块日志里查看未完成的功能和缺失的可选组件。
- **会移除部分非广告入口**：易校园的首页「课程表」入口、「今日课表」卡片与我的页三大积分卡片；WakeUp 的「学习」「我的」等底栏入口，部分版本还会隐藏「普通提醒」行。
- **WakeUp 免登录的代价**：课表只存本机 —— 云同步不可用，卸载 / 清数据 / 换设备会丢失（学校教务系统的导入页不受影响）。
- **WakeUp 外观设置跟设备不跟账号**：夜间 / 简洁模式存放在当前安装的应用数据里（模块自有键），不随账号切换；新键不存在时按当前账号的原值初始化，之后以本地值为准；清除应用数据或卸载后该设置丢失。
- **WakeUp 付费皮肤未验证**：皮肤样式数据与权限仍由服务端下发，本地放行 ≠ 服务端给数据，未购买皮肤的实际行为尚未确认。
- **易校园拦 shell 的副作用**：App 自带的网速探测会失败；易校园自己的设备指纹持久化不在本模块范围内。
- **JMComic3 会以你自己的账号发少量请求**：签到（读日历 →[未签则]提交 → 回读校验；服务端「写后读」有延迟时最多再重读 5 次，故约 3~8 个请求）与一次有界的启动期状态采样（每 3 秒一次、最多 100 次，约 5 分钟后自停）。
- **JMComic3 年龄确认后的首页空白**：进入首页时偶尔可能出现空白。模块检测到该状态会让页面**自动重载一次**（`sessionStorage.state` 跨重载存活，直接进首页）；命中时你会看到约 1~2 秒的刷新。
- **趣智校园适配范围**：仅验证 6.5.30（680）。广告任务与激励功能可能不可用，不伪造广告观看成功或奖励；校园消息及原有优惠券入口保留。其它版本的混淆名与布局变化需要重新核对。
- **有被服务端风控识别的可能**：改客户端行为总有这个风险，请自行评估。

## ⚖️ 免责声明

FriendlySchool 仅供 Android、LSPosed 相关技术研究、学习交流及个人设备使用。

本项目通过运行时 Hook 调整第三方应用的客户端行为，与相关应用、开发者、运营方及服务提供商不存在任何隶属、合作或官方关联关系。项目中提及的应用名称、商标及其他相关权利均归其各自权利人所有。

使用者应自行确认其使用行为符合所在地法律法规、第三方应用的用户协议及服务条款，并自行承担因应用升级、兼容性变化、账号限制、数据异常或其他原因产生的风险。

请勿将本项目用于违法、侵权、商业牟利或其他损害第三方合法权益的用途，并请尊重原应用开发者的劳动成果与正版服务。

## 💬 反馈与交流

- **Telegram 频道**：欢迎加入 [FriendlySchool Release 频道](https://t.me/FriendlySchoolRelease) 交流玩耍，获取第一手更新与发布资讯！
- **问题反馈**：如果在日常使用中遇到 Bug 或异常，欢迎提交 [Issue](https://github.com/shitianyaa/FriendlySchool/issues)；
- **新应用适配**：如果有想要支持或净化的校园 / 常用 App，非常欢迎提交 [Issue](https://github.com/shitianyaa/FriendlySchool/issues) 并附上应用名称、版本及相关功能诉求！

## 🙏 致谢

感谢 [yylsping/coolapk-purifier](https://github.com/yylsping/coolapk-purifier)。FriendlySchool 的酷安内嵌开屏广告处理参考了该项目 `SplashEmbeddedHooks` / `SplashEmbeddedDispatch` 的设计思路，包括在 Fragment 生命周期完成后复用宿主原生结束通道，以及按 Fragment 实例避免重复投递结束信号。

## 从源码构建

源码仓库：[shitianyaa/FriendlySchool](https://github.com/shitianyaa/FriendlySchool)。官方模块收录仓 [Xposed-Modules-Repo/io.github.shitianyaa.friendlyschool](https://github.com/Xposed-Modules-Repo/io.github.shitianyaa.friendlyschool) 用于说明与 APK Release，源码在个人仓库维护。

构建不依赖 Gradle，使用 JDK 17 或以上、Android SDK Build Tools 34.0.0 与 Android 34 平台。构建脚本优先读取本机 Maven、Gradle 缓存中的 DexKit 等依赖。缓存缺失时需要通过 `curl` 访问 Maven Central，所有制品均按固定 SHA-256 校验。SDK Build Tools 内置的 R8 只裁剪 Kotlin 运行库。原生库打包和缓存策略见[依赖说明](module/lib/README.md)。

### Windows

保留原有 `build.sh` / `build.ps1`，脚本内置 Windows 默认路径，可用 `JDK_W`、`BT_W`、`AJ_W` 环境变量覆盖。在源码根目录执行：

```powershell
# PowerShell
.\build.ps1
```

```bash
# Windows Git Bash（需要 cygpath）
bash build.sh
```

### Linux

使用独立的 `build-linux.sh`，需要 Bash 4.4+、GNU 常用工具、`unzip`、util-linux 的 `flock`，以及 **Android SDK Command-Line Tools 22.0** 中的新版 D8。Build Tools 34 自带的旧 D8 无法处理本机 JDK 21 生成的无名参数元数据；Linux 脚本明确使用命令行工具中的 D8，其余打包工具仍来自 Build Tools 34.0.0。已验证 JDK 21 + D8 9.3.16。

Linux 构建必须通过 `KEYSTORE_PASSWORD` 明确提供签名密码，不再使用隐式默认密码。已有密钥请输入原密码；以下交互示例不把密码写入命令历史或工具参数：

```bash
read -r -s -p '签名密钥密码: ' KEYSTORE_PASSWORD
printf '\n'
export KEYSTORE_PASSWORD
bash build-linux.sh
```

同一工作区的 Linux 构建使用 `module/.build-linux.lock` 互斥；已有构建运行时，新调用立即报错，不清理在途产物。锁由进程持有并自动释放，锁文件留存属于正常现象，请勿删除运行中的锁文件。

不需要将 SDK 工具加入 `PATH`，不需要 `cygpath`。SDK 根目录依次取 `ANDROID_HOME`、`ANDROID_SDK_ROOT`、`/opt/android-sdk`；设置了 `JAVA_HOME` 时使用其中的 JDK，否则从 `PATH` 查找 Java 工具。

| 环境变量 | 默认值 / 用途 |
|---|---|
| `BT` | `$SDK_ROOT/build-tools/34.0.0` |
| `AJ` | `$SDK_ROOT/platforms/android-34/android.jar` |
| `D8` | `$SDK_ROOT/cmdline-tools/latest/bin/d8`，可指定其他兼容版本的可执行文件路径 |
| `APPDIR` | 仓库根目录下的 `dist/`，指定交付目录 |
| `KEYSTORE` | 默认 `module/mod.keystore`；可指定已存在的外部签名密钥，不能位于构建输出目录、交付目标或锁文件路径 |
| `KEYSTORE_PASSWORD` | 必填环境变量；新建本地密钥至少 12 个字符，已有密钥仍使用原密码 |
| `KEY_PASSWORD` | 默认同 `KEYSTORE_PASSWORD`；可为已有密钥指定不同的私钥密码，新建 PKCS12 时两者必须相同 |
| `KEY_ALIAS` | 单密钥自动选择；新建本地密钥默认 `mod`，多密钥 keystore 需明确指定别名 |

例如 SDK 安装在用户目录时：

```bash
ANDROID_HOME="$HOME/Android/Sdk" bash build-linux.sh
```

完成构建后可运行 `unset KEYSTORE_PASSWORD KEY_PASSWORD` 清除当前 shell 中的密码变量。自动化构建应从受保护的 secret 注入这些变量，不要把真实密码提交到仓库。

### 产物与签名

三个构建入口均从 Manifest 读取 `versionName`。构建产物为 `module/build/module.apk`，另复制到 `dist/FriendlySchool-LSPosed-v<versionName>.apk`；可用 `APPDIR` 环境变量指定交付目录。首次构建自动生成 `module/mod.keystore`，后续更新须复用同一密钥；密钥与构建产物均不入库。

Linux 仅在未指定 `KEYSTORE` 且默认本地密钥不存在时创建测试签名身份；密码需由调用方提供，建议使用密码管理器生成。密钥先写入 `module/mod.keystore.tmp.*/` 私有临时目录，成功后再原子移动到正式路径，新密钥权限为 `0600`。已有默认本地密钥只收紧文件权限，内容和密码不变；损坏或密码错误时明确失败，不自动重建。

正式分发请通过 `KEYSTORE` 指定仓库外的原发布密钥，并提供相应密码，不能混用本地测试签名。外部密钥只能复用，不能向组或其他用户开放权限（建议 `0600`，只读可用 `0400`）；脚本不会修改其内容或权限。路径检查解析符号链接，拒绝与构建清理、锁文件或交付目标冲突的密钥；外部密钥在编译中途消失也不会被自动创建。

两个 Windows 脚本仍保留原有签名约定，不支持本节新增的密码环境变量。`build.ps1` 在 `module/mod.keystore` 缺失时会自动生成一个 `android` / `android` 的本地密钥，不会像 Linux 入口那样拒绝构建——用正式密钥出包前请确认该文件已存在，否则签名身份会被静默换掉，设备上无法覆盖升级。Linux 新建的强密码密钥若需在 Windows 复用，Windows 侧也必须使用同一密码；不要为迁就旧脚本而重新生成或降级已有密钥。

三个脚本交付 APK 时，先复制到交付目录中的临时文件，再原子替换目标 APK；复制失败时保留上一次的完整产物。Linux 脚本正常退出或捕获到 `SIGINT` / `SIGTERM` 时清理本次临时文件；不可捕获的终止或断电可能留下临时文件，临时密钥目录也已加入忽略规则，避免误提交。

官方模块仓库的 Release 标题使用 `<versionName>`，标签使用 `<versionCode>-<versionName>`。上传验收过的 APK，正文取自 `CHANGELOG.md` 对应版本的完整条目。

先发布官方仓，再同步个人仓镜像。个人仓 Release 标签用 `v<versionName>`，两仓使用相同的正文和 APK，核对附件的 SHA-256。README 的安装入口始终指向官方仓。

## 📜 许可证

本项目采用 [**MIT**](LICENSE)。

`module/lib/api-102.jar` 是 [libxposed API](https://github.com/libxposed/api) 的编译桩，采用 [Apache-2.0](module/lib/LICENSE-libxposed.txt)，来源与哈希见 [依赖说明](module/lib/README.md)。它只用于编译期打桩，不会进入产物 dex。
