# AstrLocal · 手机本地 AI（含机器人）

把大模型完整跑在 Android 手机上的应用：模型从 ModelScope 下载，推理在 App 进程内由 llama.cpp 完成。
机器人能力（消息平台接入、插件、人格、知识库、定时任务、子代理、会话管理）由本项目用 Kotlin
**从零独立实现**，不依赖、也不包含 AstrBot 的任何代码或资源。装好之后，手机本身就是一台
AI 机器人主机，并对局域网/公网暴露 OpenAI 兼容接口。

- 包名：`com.astrlocal.ai`
- 版本：2.0.1（versionCode 25）
- 最低系统：Android 8.0（API 26），**仅 arm64-v8a**
- 推理：llama.cpp b12921 静态库 + JNI 进程内运行（CPU，纯离线）
- 脚本：内置 CPython 3.12（Chaquopy，libpython3.12.so 在 APK 内）
- 沙箱：内置 PRoot 5.1 + Alpine 3.20 minirootfs（4 MB，随包）

## 2.0.1 更新（AstrLocal 账号）

| 项目 | 说明 |
| --- | --- |
| AstrLocal 账号 | 新增「账号」页：用邮箱注册 / 登录，账号统一显示为「AstrLocal账号」；注册接口 cat-email.cnplaymc.xyz（POST JSON，邮箱字段 target），登录状态只保存在本机 |
| 侧边栏 | 登录后侧边栏标题下方显示「AstrLocal账号」 |
| 版本号 | 升级到 2.0.1（versionCode 25） |

## 2.0.0 更新（GBox 外部 AI 应用）

| 项目 | 说明 |
| --- | --- |
| GBox 容器 | 机器人页「GBox」（开发者模式里打开「GBox（实验）」开关后才会出现在侧边栏）可下载并安装 GBox 容器（gboxlab.com，约 122 MB，自带 Google Play 商店）；也可以选择不装，直接用手机上已安装的应用 |
| GBox 商店自动下载 | 装了 GBox 后，在各应用卡片点「GBox 商店下载」，AI 通过无障碍打开 GBox 里的 Google Play 商店并自动点安装（登录 Google 账号之类仍要手动） |
| 外部 AI 应用 | Gemini、ChatGPT、Claude、Grok、Copilot、Perplexity、DeepSeek 七个应用；打开开关即加入模型列表，在聊天页 / 模型页选中它，QQ 等平台收回的消息会转发进应用并读回回答。此功能并非反代，被封号我们概不负责！ |
| 版本号 | 升级到 2.0.0（versionCode 24）；2.0.0 起新版本只发 GitHub Releases，不再上传香港服务器 |

## 1.10.2 更新

| 项目 | 说明 |
| --- | --- |
| 应用背景 | 设置 → 背景：从相册选择图片做整个应用的壁纸，可调压暗程度；附带 N0VA 人工桌面官网入口 |

## 1.10.1 更新

| 项目 | 说明 |
| --- | --- |
| 隐藏 gbox 入口 | 实验功能收进开发者模式，默认不在侧边栏显示 |

## 1.10.0 更新（强保活）

| 项目 | 说明 |
| --- | --- |
| 后台保活增强 | 在原有前台服务 + WakeLock/WiFiLock 的基础上：5 分钟一次的 AlarmManager 看门狗、开机/重装广播自动拉起、服务内 30 秒巡检——机器人没在跑、平台运行时丢失或持续 ERROR 会自动重启/重连（120 秒限流，避免死循环）。 |
| QQ 断线自动重连 | QQ 官方机器人断线后按指数退避自动重连并刷新 token；服务被系统回收后也能凭看门狗自动恢复。 |

## 1.9.5 更新（机器人表情包）

| 项目 | 说明 |
| --- | --- |
| 表情包图库 | 机器人页新增「表情包」：可手动添加图片、起名字、写一句画面说明并改名/删除；AI 提示词里会带上所有名字，合适时在回复里写 `[表情:名字]` 就会发出来（最多 1 个） |
| 识图自动取名 | 添加表情包时用本机 ML Kit 认字 + 画面标签自动拟名（如「笑死」「猫」），可手动改 |
| 自动收藏群友表情包 | 群里别人发的表情包（含 QQ 官方 / Telegram）自动下载收藏并用识图取名，重复图片按内容去重；可在表情包页关闭 |
| 发得出表情包 | Telegram 用 sendPhoto / sendSticker，QQ 官方走富媒体上传（`/v2/groups|users/{id}/files` → `msg_type:7`）后发图，群聊私聊都支持；平台发不了图时退回文字 `[表情：名字]` |
| 开关 | 「机器人使用表情包」「自动收藏群里的表情包（识图自动取名）」两个开关都在表情包页 |
| 内置打包升级 | 「AI 打包」移植打包助手 v1.2：Gradle 8.5 + Termux bionic openjdk-17（.deb，按架构自动下载并装依赖闭包，不再需要手填 Temurin 地址），自带 ar/tar/xz 解包；Android 10+ 通过 linker64 启动 java，打包前自动修 0775 权限，自动找 /sdcard/Android/Sdk 等常见 SDK 位置 |

## 1.9.4 更新（AI 工具不再卡无障碍 + AI 打包 + 模型分组）

| 项目 | 说明 |
| --- | --- |
| 不开无障碍也能用 AI | 「操控」开关不再强制要求无障碍权限：沙箱 `shell`、文件读写、`pack` 打包都能用；只有屏幕点击 / 滑动这类动作需要无障碍，没开时 AI 会提示你去开 |
| AI 打包（Gradle） | 把 AppPackager 的 Gradle + JDK 工具链搬了进来：开发页「AI 打包」下载 Gradle / JDK（地址可填，需要 aarch64 的 Linux JDK，比如 Termux 打包版 openjdk-17）、填 SDK 路径和项目目录即可开始打包；操控模式新增 `pack` 工具，AI 改完工程可以自己调工具链出 APK（弹窗确认 → assembleDebug / assembleRelease → 回传 APK 路径和日志尾部） |
| 模型按提供商分组 | 模型页与聊天页的模型选择器改成「一个提供商 → 多个模型」：同一地址的模型折叠在一组里（显示在线状态和模型数量），点开选具体模型；云端添加框改称「提供商名称」 |
| 机器人 /model 切换 | `/model` 列出软件里全部模型（本机 + 云端），每条给出 `/model 提供商 模型名` 示例；`/model DeepSeek DeepSeek-v4.1-Flash-1214` 或 `/model 2` 直接切换当前平台模型（Telegram 带可点按钮）；`/model local` 切本机，`/model 跟随全局` 恢复跟随全局 |
| 附件只显示文件名 | 聊天里上传的文件在消息气泡里只显示文件名标签，不再把附件全文铺出来；输入框上方的附件条也只显示名字 |

## 1.9.3 更新（AI 能自己用沙箱了）

| 项目 | 说明 |
| --- | --- |
| AI 沙箱工具 | 「手机操控」模式新增 `shell` 工具：AI 可以写 `{"tool":"shell","args":{"cmd":"uname -a"}}`，在内置 PRoot/Alpine 沙箱里跑命令。`cwd` 默认 `/root`，可选 `cwd` / `timeout`（5–600 秒） |
| 执行前确认 | 每次跑命令前都会弹窗「可以在沙箱里执行这条命令吗？」，确认后执行；拒绝后 AI 不得重复同一命令。非操控模式不跑工具 |
| 输出回传 | 回传退出码 + stdout/stderr，最多 6000 字；超出会注明截断并提示用 `head/tail/grep` 缩小范围。`/host` 就是应用工作区，AI 可用 cat/sed 读写，也可 `apk add` 装工具（需联网） |
| 怎么用 | 聊天页打开「操控」开关，说「用沙箱看看系统版本 / 装个 gcc / 统计工作区里有多少个 json」即可 |

## 1.9.2 更新（真 Linux 沙箱 + 云端多模型）

| 项目 | 说明 |
| --- | --- |
| Linux 沙箱 | 不再依赖 Termux。APK 内打包 **PRoot 5.1.107** + **Alpine 3.20 minirootfs**（4 MB）`uname -a`、`apk add --no-cache gcc`、`python3` 都能直接跑；`/host` 映射到应用私有目录。原理：proot 从 `nativeLibraryDir` 运行，用 ptrace 在用户态拦截 guest 的 `execve`，所以 rootfs 所在的 `filesDir`（noexec）不影响 |
| 沙箱实现细节 | `libproot.so` 即 Termux 的 proot（DT_NEEDED 里 `libtalloc.so.2` → `libtalloc.so`，改的是 `.dynstr` 里 `.2` 那两字节，长度不变）；loader 用 `PROOT_LOADER` 指到 `libproot_loader.so`；rootfs 解包是自写的 gzip+tar 解析器（pax/GNU longname、`../` 越界拦截、恢复执行位），首次约 5 秒 |
| 云端多模型 | 云端对话框新增「拉取可用模型」：按 `{base}/models` → `{base}/v1/models` → `{base}/model` 顺序试探，兼容 `{"data":[{"id"}]}` / `{"models":[{"name"}]}` / 裸数组；多选后一次写入 N 条端点（同 baseUrl 不同 model），聊天页与机器人页自动可选 |
| 去重与探活 | `guessId(base, model)` 保证同 base+model 稳定复用；`probeRemotes()` 改成按 `(baseUrl, apiKey)` 分组只探一次 |
| /ping 修复 | 云端机器人过去永远回「无模型」——它只看本机引擎。现在按「机器人绑定的云端端点 → 本机已载入模型」的顺序报，附在线/局域网/未探测状态 |
| model 字段 | `model == "local"` 时不再把 `"local"` 当模型名发出去（部分服务会 400），改成省略该字段 |

⚠ 沙箱的**真机行为未验证**：本机 `adb devices` 为空。最大风险是「从 `nativeLibraryDir` 直接 exec 名为 `lib*.so` 的 ELF」在部分 ROM 上被拒（SELinux 或后缀限制）。若报 EACCES，退路是用 `/system/bin/linker64 libproot.so …` 启动。
## 与 AstrBot 的关系

本项目的机器人功能是**独立实现**，不是 AstrBot 的分支、移植或衍生作品：

- 仓库内不含、也未复用 AstrBot 的任何源代码、资源文件、提示词、文档或插件格式；
- 全部源码为 Kotlin，工程里没有 `.py` 文件；插件系统是本项目自建的 JSON 格式，**装不了 AstrBot 的 Python 插件**；
- 全项目唯一提到 AstrBot 的位置是 `WebChatPlatform.kt` 里的一行注释，用词是“对标”（功能对齐），不是“移植”；
- 功能范围参考了 AstrBot 的公开功能清单，性质等同于读了一份同类产品的用户手册。

名字 `AstrLocal` 是对 AstrBot 的致意，但代码归属是本项目自己的。

## 1.9.0 更新（机器人会看图 + 沙箱 + 文件直达）

| 项目 | 说明 |
| --- | --- |
| 机器人看图 | 平台层新增 BotAttachment（图片/表情包/文件），Telegram 解 photo/sticker/document，QQ 官方解 d.attachments 的 content_type 与 content_type=gif。收到图后两条路并行：**云端多模态模型**直接发 image_url（data URL，最多 2 张）；**本地模型**走 BotVision——ML Kit 中文 OCR 认字 + 图像标签，把「画面标签 / 图中文字」压成一句注记塞进提示词 |
| 表情包 | Telegram 的 sticker 会走 OCR+标签，不转 data URL；纯表情包（无文字）也会触发回复，不再因为 	ext 为空被丢掉 |
| 沙箱 | 新增「沙箱」页：检测 Termux / Termux:API，装了就能 RUN_COMMAND 直接跑 bash（Python、gcc、git 都在里面），没装给 F-Droid 安装引导；命令只从本机发出，AI 侧也有 shell/
un_python 走同一个执行器 |
| 文件直达 | FileJump：打包产物、工作区文件点一下就打开——**装了 MT 管理器优先跳 MT**（in.mt.plus / in.mt.plus.canary），否则走系统文件管理器（FileProvider + ACTION_VIEW），再不行退 ACTION_SEND |
| 工作区列表 | 开发环境页新增文件卡，最近 12 个文件带大小与时间，点一下即打开 |

关于「内置 Linux」：Android 上直接跑 Linux 需要 unshare/chroot，非 root 设备只能靠 Termux 的 proot；应用内塞一个图形 Linux 得再打包 rootfs（数百 MB）且无法越过 W^X/noexec 限制，所以这里做成「外挂 Termux」——它本身就是带图形界面的真实 Linux 环境，用户自己决定装不装，AI 通过 RUN_COMMAND 调用。
## 1.8.0 更新（鲸鲸归位 + 机器人认人 + 开发环境 + 保活）

| 项目 | 说明 |
| --- | --- |
| 鲸鲸人格 | 从「插件」搬到「人格」页，成为内置人格卡片：正文、开关、是否只对云端生效都在那里改。插件页现在只剩 `bili-whale` 这一项，负责「模型名带 deepseek 时自动换人」 |
| /help 列插件 | `/help` 会追加「插件指令」段，把启用中的自定义插件（含内置的 `/天气`）连同用法首行一起列出来 |
| 按钮不再是摆设 | 平台接口新增 `sendWithButtons`：Telegram 发真 inline keyboard（点按钮回传 `btn:刷新`，由 `callback_query` 还原成一条消息）；QQ/OneBot 这类纯文本平台降级成「直接回复「刷新」」，`刷新/［刷新］/[刷新]` 都能识别 |
| 机器人认人 | 每条入站消息在进模型前拼成 `张三: 你好`（群聊用群昵称，私聊用名字），历史记忆里也存带名字的版本，群里终于分得清谁在说话 |
| 后台保活 | `BotService` 持 `PARTIAL_WAKE_LOCK` + `WIFI_MODE_FULL_HIGH_PERF`（不亮屏、随服务释放）；设置页新增「后台保活」卡：电池优化白名单状态实时刷新、一键拉起系统弹窗、直达应用详情页开自启动 |
| 开发环境 | 新页面：`/system/bin/sh` 真执行脚本并回显退出码、工具探测（sh/ls/grep/tar/unzip…）、工作区一键打 zip、按模板生成可在电脑上 `gradle assembleRelease` 的工程骨架、PyInstaller 打 exe 的命令 |

关于「手机里编译 APK / exe」：Android 上没有 JDK、aapt2、d8、apksigner，也没有 PE 链接器，**编译这一步无法在应用内完成**。做的是把工程骨架和命令都备好，拷到电脑上一条命令出包；App 内能真正跑的是 shell 脚本与打包 zip。
## 1.7.1 更新（沙箱机器人 + 每机器人独立模型 + 识图）

| 项目 | 说明 |
| --- | --- |
| 沙箱机器人不可用 | **属实**。原来 `apiBase` 是「开沙箱就用沙箱主机」的硬判断，沙箱主机在部分账号/网络下根本连不通，于是整个机器人报废、界面只显示「未连接」。现在改成实测链：先沙箱、连不通自动回退正式，并把最终落点写进诊断报告 |
| 取凭证域名 | 顺带修了两处：凭证字段是 `clientSecret`（不是 appSecret），并同时试 `bots.qq.com` 与新版文档域名 `api.bot.qq.com`；业务错误现在会读 body 里的 `code`（`100016` 密钥错、`100007` 应用被封、`100001` 限流），不再只报 HTTP 200 就算成功 |
| 每个机器人独立模型 | 消息平台 → 编辑机器人 → 「这个机器人用哪个模型」：跟随全局 / 本机模型 / 任意云端或局域网端点。可以一个机器人挂 Gemma、另一个挂 DeepSeek，互不抢本机模型 |
| 模型自带识图 | 名字命中多模态特征（VL / vision / gpt-4o / gemini / claude / QVQ / Omni / InternVL / LLaVA…）的云端模型，图片改为走 OpenAI 的 `image_url` 直接发给它看，不再先跑本地 OCR —— 本地 OCR 只认字，认不出狗是什么品种 |
| 本地识图增强 | 新增 ML Kit 图像标注（端侧、离线）：识别物品/动物/场景，附中文词表（猫狗鸟鱼、桌椅沙发、车船飞机…），结果和 OCR 文字一起进提示词 |
| 代价 | 新增 `libmlkitcommonpipeline.so` 与 label 模型，APK 从 37.98 MB 涨到 45.09 MB |

## 1.7.0 更新（内置四项能力：力度滑杆 / 鲸鲸人格 / 长上下文压缩 / Blender）

| 项目 | 说明 |
| --- | --- |
| 推理力度 | `core/plugin/Builtins.kt` 的 `Effort`：五档（极简/精简/标准/深入/深挖），**用「倍率 + 偏移」而不是覆盖绝对值**——`maxTokens × [0.40, 0.65, 1.00, 1.45, 2.00]`、`temperature +/- [0.28, 0.14, 0, 0.06, 0.12]`，用户手调的采样参数仍然是基准。聊天页开关条的「力度 标准」chip 可随时改 |
| 鲸鲸人格 | 模型名里含 `deepseek`（忽略大小写）时自动把人格切成「来自 DeepSeek 海域的小蓝鲸🐳」：说话软软的、自带波浪感，开心时蹦 Deep~Deep~Seek~Seek~、结尾常带「哦鲸鲸」、爱配可爱 emoji。提示词里明确写着「可爱是语气，不是内容：回答要保持准确、有用、信息量足」，防止小模型为卖萌省步骤。聊天页标题栏会显示「鲸鲸」胶囊，让你看得见它生效了 |
| 系统提示词不在本地运行 | `settings.whaleCloudOnly` **默认 true**：只在云端/局域网模型上注入鲸鲸人格，**本机模型保持原提示词**。所有提示词都是纯字符串数据，只在请求时拼进 system 消息，手机上没有解释器被调用 |
| 长上下文压缩 | `core/context/ContextPacker.kt`：超出预算时保留最近 60% 的对话，被丢掉的按「首句抽取」压成一段「【早前对话摘要】」插在保留消息之前。**不在本地再跑一遍模型做摘要**（小模型太慢、云端多一次请求又浪费） |
| Blender 脚本 | 输入 `/blender 立方体 2 球 圆环`，生成可直接运行的 bpy 脚本（含材质调色板、AREA 灯、62°/40° 相机、`BLENDER_EEVEE_NEXT` 并留了回退 `BLENDER_EEVEE` 的 except 分支、1280×720）。在聊天页回「刷新」可重生成 |
| 开关位置 | 设置页 →「机器人」→「机器人插件」卡片，四项各有独立开关；关掉的插件不会响应，也不会注入提示词 |

## 1.9.1 更新（内置 Python 3.12，不再需要 Termux）

| 项目 | 说明 |
| --- | --- |
| 内置 CPython | 用 Chaquopy 16.0.0 把 `libpython3.12.so` 打进 APK 的 `lib/arm64-v8a`（6.6 MB），进程内直接跑 —— 不需要 Termux，也不经过 `execve`，因此绕开 targetSdk≥29 的 noexec 限制 |
| 自带包 | 构建期 pip 装进 `assets/chaquopy/requirements-common.imy`（996 KB）：`requests`、`beautifulsoup4`（含 urllib3/certifi/idna/charset_normalizer/soupsieve） |
| 沙箱页 | 新增「运行 Python」卡片：写脚本 → 运行 → 显示 stdout/stderr 与耗时；版本、包列表都在页面上 |
| Termux | 降级为「可选」：只有要 apt/gcc/node 这类系统级工具时才需要装，页面文案同步改掉 |
| 包体积 | 45.14 MB → 56.97 MB（+11.8 MB：libpython 6.6 MB + stdlib 5.8 MB + 打包相关） |

为什么以前不行：AGP 8.x 起 `buildPython` 是 `List<String>`、Chaquopy 的 Kotlin DSL 扩展叫 `chaquopy { }`，
配错时插件会被静默跳过（能编译通过、但 APK 里没有 libpython）。现在这三处都写对了。

## 1.6.1 更新（时间校准 + QQ 群聊诊断）

| 项目 | 说明 |
| --- | --- |
| 时间校准 | 新增 `core/Clock.kt`：原始 SNTP（48 字节包，端口 123）依次问 `ntp.aliyun.com`、`ntp1/2.aliyun.com`、`cn.pool.ntp.org`、`time.windows.com`，按 `((T2-T1)+(T3-T4))/2` 算偏移；全失败退 HTTP `Date` 头（Bing/百度/Cloudflare），再失败才用设备时钟。**注意：`ntp.aliyun.cn` 这个域名不存在（NXDOMAIN），阿里云的真名是 `ntp.aliyun.com`** |
| 时间注入 | 每轮对话、机器人回复、Agent 规划、插件复述的提示词开头都会带「当前时间：2026-12-06 13:50（星期六，北京时间，已网络校时）」，问星期几不再瞎猜；超过 30 分钟未校时会后台补一次 |
| QQ 诊断面板 | 消息平台 → QQ 官方机器人 → 右上「诊断」：诊断报告（平台/沙箱、AppID 掩码、网关状态、Token 剩余、最近发送错误、被动回复缓存条数、**事件到达计数表**）、刷新/一键复制、**发送测试消息**（原样显示 HTTP 状态与响应体） |
| QQ 事件追踪 | 容量 80 → 200 条；未知事件也记原文（`t` + JSON 前 220 字），处理消息时抛的异常不再被静默吞掉 |

## 1.6.0 更新（/天气 换成双源对比）

| 项目 | 说明 |
| --- | --- |
| 来源一 | **UAPI**（`https://uapis.cn/api/v1/misc/weather`，免注册）：实况 + 体感 + 湿度 + 风 + AQI + 7 天预报，支持「舟山市 嵊泗县」这种市区县写法（实测 `嵊泗县` → adcode 330922 命中） |
| 来源二 | **中央气象台**（`www.nmc.cn`，中国气象局直属）：`/rest/province/{省}` 取城市站点表 → `/rest/weather?stationid=` 取实况 + 7 天预报 + 预警。注意 `data.cma.cn` 的接口必须先注册实名账号、申请开通才有 userId/密码，没有匿名入口，所以用同一套数据的对外发布站替代 |
| 对比 | 两源都拿到时，本地先算分歧（温度差、天气现象是否一致），再让模型「以中央气象台为准」用一句话结论 + 2~3 条关键信息复述；温度差 ≥2℃ 或天气不一致会点名说出来。模型不可用时直接输出两源并列 + 分歧行 |
| 兜底 | 两个来源都连不上时，退回原来的 Open-Meteo + 地名拼音解析链路，并在末尾标明「UAPI 与中央气象台都没连上」 |

实测数据（2026-12-06 13:20 左右）：UAPI `舟山` → 晴 26℃ 湿度 73% AQI 36；中央气象台 `舟山`(KElec) → 25.7℃ 湿度 73% 东南风微风；`嵊泗`(hyYAy) → 白天晴 24℃ / 夜间多云 19℃。两源温度差 0.3℃ 以内，属正常观测差。

## 1.5.1 更新（聊天交互修复）

| 反馈 | 核实结果与处理 |
| --- | --- |
| 键盘回车不会发送（`ImeAction.Default`） | **属实**。改成 `ImeAction.Send` + `KeyboardActions(onSend=…)`，回车即发送；发送中/无内容时忽略 |
| 发送过程中按钮竞态 | **不成立但做了加固**。`ChatController.send()` 开头就有 `if (body.isEmpty() \|\| _sending.value) return`，`_sending` 是同步赋值；线上额外在 `send()` 里加了 `if (agentRunning) return`，避免操控任务执行中再发 |
| 发送失败后输入被清空 | **属实**。现在发送前记一份快照，`error` 出现且输入框为空时自动还原文字与附件（只还原一次） |
| 有新内容就强制滚到底，看不了历史 | **属实**。改为「只有已贴底才跟随」；不在底部时右下角出现「回到底部」按钮 |
| 附件正文直接拼接，可能破坏提示格式 | **属实（影响小）**。附件正文现在包进代码围栏，内部的 ``` 会被替换，标题也去掉换行 |
| tok/s 显示的不是实时值 | **部分属实**。它本来就是「上一次生成」的统计，标签改成「上次 X tok/s」 |
| 切到操控模式没有确认 | **属实**。首次开启弹确认框，说明会读屏幕、会点按输入、每写文件都先问、最多 12 步、内容不上传 |
| 思考块展开状态重启后丢失 | **按设计**。展开状态属于会话内的临时视图状态，`rememberSaveable` 只跨配置变更保留，不跨进程；落盘会让历史气泡显示不一致 |
| 「正在联网搜索…」可能卡住 | **不成立，但加了上限**。`finally` 一定会清 note；这次再给搜索套 `withTimeoutOrNull(14_000)`，超时按「没搜到」继续 |
| 切换会话丢失未发送内容 | **部分属实**。切走时按会话保存草稿，切回来自动恢复 |
| 输入框可能遮挡消息列表 | **不成立**。`MainActivity` 外层已经是 `safeDrawingPadding()`，IME inset 已计入；输入框最高 5 行、`weight(1f)` 让列表自适应收缩 |
| 复制后没有反馈 | **属实**。复制时弹「已复制到剪贴板」，并且复制的是正文（不含思考块） |

## 1.5.0 更新（自定义插件 + AI 生成插件）

| 问题 / 需求 | 处理 |
| --- | --- |
| 插件页要能自己写插件 | 插件页底部新增「自定义插件」区：列表 + 开关 + 删除，右上「新建插件」手填，或「让 AI 写」输入一句需求直接生成 |
| 聊天区也要有创作入口 | 聊天页开关条新增「创作插件」按钮，弹出的对话框标题就是「创作属于你的机器人插件！」，生成后可直接保存 |
| 插件要有指令、按钮 | 插件结构：指令（如 `/天气`）、用法提示、数据来源、回答风格、回答下方按钮（`刷新` / `复制`）。输入 `/天气` 会先回用法「请输入 /天气 城市，或 /天气 城市 区县」 |
| 刷新要能撤回重发 | `ChatStore.truncateFrom()` + `replace()`：点「刷新」把上一轮问答撤掉重新执行，历史里不留下重复内容；机器人侧回「刷新」两个字也会重查 |
| `/天气` 要真实天气 | 内置插件走 **Open-Meteo**（免 Key、免注册）：`geocoding-api.open-meteo.com` 查地名，`api.open-meteo.com` 取实况 + 未来三天，再用模型按插件里设定的风格复述；模型不可用时直接展示数据。地名解析做了三级兜底：先用行政区划校验候选（否则「舟山」会命中浙江金华的舟山村），不通过就让模型把地名转成拼音再查（「嵊泗」在中文索引里查不到，`Shengsi` 能命中嵊泗列岛），最后再试 OSM Nominatim |
| 插件不能执行任意代码 | 插件是纯数据，只有四种数据来源：`weather`（内置天气）、`search`（联网搜索）、`model`（直接问模型）、`http`（调用公开接口，`{q}` 占位）。不加载 JS/dex，AI 只能生成这份配置，生成结果会校验（指令必须以 `/` 开头、来源必须在白名单里） |

## 1.4.2 更新（QQ 群聊修复 + 群管理）

| 问题 / 需求 | 处理 |
| --- | --- |
| QQ 群聊完全不回复，私聊正常 | 根因：v2 官方事件是 `GROUP_AT_MESSAGE_CREATE` / `GROUP_MESSAGE_CREATE` / `GROUP_MSG_RECEIVE` 三种，原实现只认第一种，且群里 @ 标记形如 `<qqbot-at-user id="…" />`（openid 是十六进制串），旧的正则 `<@!?\d+>` 匹配不到 → 群消息要么被丢、要么带着 @ 标记进模型。现在三种事件都收，`cleanup()` 先删 `qqbot-at-user` 标签再删 `<@!?…>` 与 `<faceType=…>` |
| 群消息发出去没反应 | 群被动回复必须带 `msg_id` + 递增 `msg_seq`，且 60 分钟内每个 `msg_id` 只能回 5 次。发送逻辑改为四轮：先被动回复，遇 `40034128/304103/40034005/40054005` 自动转主动消息；`401/403` 重新取 token 重试；`40054010`（不允许发 URL）自动去掉链接再试；群消息正文末尾补 `\n`（QQ 对结尾换行更宽容） |
| 踢人 / 禁言 / 撤回 / 黑名单 | 新增 `core/bot/QqGroupAdmin.kt`，按官方 v2 端点实现：`batch_remove_members`（踢人）、`restrict_chat_setting`（禁言 `op=add/update/del`）、`messages/{id}`（撤回）、`member_blacklist`（黑名单）、`groups/{g}/info`（群信息）、`members`（分页成员列表）。错误码都翻成可照做的中文（如 `40103011` 会提示「去 q.qq.com 后台打开『移除群成员』权限」） |
| 群管理要能控制开关 | 设置里五个开关：`qqAdminEnabled`（总开关）、`qqAdminKick`、`qqAdminMute`、`qqAdminRecall`、`qqAdminBlacklist`，关掉后对应按钮置灰不可点 |
| 看不到事件、不知道 QQ 有没有推过来 | 消息平台卡片右侧新增两个入口：**事件追踪**（`QQ 事件追踪` 面板，记录 QQ 推过来的每一个事件原文 + 相关日志，带 `REJECT` 的标红）、**群管理**（群 openid 输入、群信息、成员列表、每行禁言/解禁/拉黑/踢出） |

> 群管理的前置条件：机器人必须是该群管理员，并且在 q.qq.com 后台申请并打开「移除群成员」「禁言成员」权限；openid 不是 QQ 号，只能用「拉取成员」查。

## 1.4.1 更新（代码审查后的稳定性修复）

| 审查意见 | 核实结果与处理 |
| --- | --- |
| 通知权限请求用 `runCatching` 吞异常、无回调 | **属实**。改为完整的 result 回调：被拒绝时写一条引擎日志（「通知权限被拒绝…」），launch 抛 `IllegalStateException` 时也记下原因，不再静默 |
| `autoLoad()` 硬编码 `"<id>.gguf"` | **属实**。改为先按已安装列表匹配、再扫目录、最后才回退默认命名；`remote:` 开头的云端模型不再进本地载入分支；文件丢失时写日志提示重新选择 |
| `stop()` 未同步，可能与 `release()` 竞争导致 native 崩溃 | **属实（最严重的一条）**。句柄改为 `@Volatile`；`stop()` 增加 `phase == GENERATING` 前置判断并在失败时记日志；`releaseLocked()` 改为**先清零句柄再释放**，即使释放中途异常也不会二次释放 |
| `releaseLocked()` 异常后 handle 仍置 0（可能泄漏） | 判断方向对，处理方式相反：真正危险的是「句柄没清零导致二次释放」，所以现在是先清零再 free，失败只记日志 |
| 多处 `runCatching` 吞异常无记录 | 部分属实。API 的 `readBody` 失败、SSE 流中断、`nativeStop` 失败现在都写进引擎日志（控制台页可见） |
| `it.entryId` 可能为 null | **不成立**。`InstalledModel.entryId` 声明为 `String`（非空类型），Kotlin 编译期就排除了 |
| `SupervisorJob` 缺异常处理 | 属实但影响小。已加 `CoroutineExceptionHandler`，后台任务异常会落到日志里 |
| `_state.value` 在后台线程更新有线程安全问题 | **不成立**。`MutableStateFlow` 本身线程安全，`value` 赋值会被收集方按序收到；Compose 的 `collectAsState` 也在主线程重组 |
| 预编译 llama.cpp 可能有 ABI 兼容问题 | 不成立。四个静态库与本工程用同一个 NDK 28.2 / API 26 构建，已核对导出符号与 `NEEDED`（不依赖 `libc++_shared`） |
| 未做资源清理 | 属实。新增 `AppContainer.shutdown()`：停 API、停机器人、停隧道、释放原生上下文、取消协程域；`MainActivity.onDestroy()` 在 `isFinishing` 时调用 |
| C++ 层没有崩溃捕获 | 已知限制。Android 上 JNI 段错误无法在进程内可靠恢复（信号处理器只能记录，不能继续跑），目前靠 `CrashGuard` 落 Java 栈 + 原生层改为 mmap 降低 OOM 被杀概率 |

## 1.4.0 更新（AI 操控手机 + 识图 + 主题）

| 反馈 | 处理 |
| --- | --- |
| AI 直接操控手机 | 内置无障碍服务（`AstrAccessService`）。开权限后，聊天页打开「操控」开关，AI 就能读当前屏幕控件列表、点按、输入、滑动、返回/主页/最近任务、按名字打开 App，最多 12 轮自主执行，每轮把执行结果显示在气泡里 |
| 识图 / 上传文件 | 输入框左边回形针：**图片**走端侧 OCR（ML Kit 中文识别，离线）转成文字再喂给模型；**文件**读取 txt/md/json/csv/代码等文本（>20000 字自动截断，二进制会被拒绝） |
| 写文件前先问用户 | AI 想写文件时弹窗「可以改这个文件吗？」：点「改原文件」直接覆盖；点「另存新文件」自动存成 `名字 (1).扩展名`，并在回复里告诉你最终路径。工作区默认在应用目录，也可以在设置里选手机上的任意文件夹（SAF） |
| 美化界面 / 换默认色 | 全新主题引擎：8 套配色（星海紫默认 / 海洋蓝 / 活力橙 / 森林绿 / 樱花粉 / 青碧 / 热情红 / 靛青）× 深色/浅色，点一下立即生效；背景加了缓慢漂移的光晕与细网点装饰，卡片描边、渐变都跟着配色走 |
| 作者简介 | 设置页底部「关于」：作者：皓影子帝的大肥鱼（关注 → B 站 `3747577897947004`），分隔线下 发布：皓影子帝ovo（关注 → `3546594423080960`），优先拉起 B 站 App，没装则开网页 |

## 1.3.0 更新（QQ 机器人修复 + 五项新功能）

| 反馈 | 处理 |
| --- | --- |
| QQ 官方机器人发消息完全没反应 | 根因：官方 v2 的 C2C/群消息必须**被动回复** —— 请求体要带收到的 `msg_id` 和递增的 `msg_seq`，否则会被判成「主动消息」直接拒绝。现已按 `msg_id` 记被动凭证（4 分钟内有效、seq 递增、401/403 自动换 token 重试），并清理消息里残留的 `<@openid>` |
| QQ 机器人没有上下文能力 | 会话记忆按 `平台:会话` 保存最近 16 轮，且回答前先做 `Think.strip()` 剥掉思考标签；群里 @ 它、单聊直接发都会带上历史 |
| 聊天界面直接切模型 | 顶部模型条可点，弹出选择器：本机模型（含「使用中」标记）+ 云端/局域网模型（带云端/局域网徽章与在线状态），底部提示「云端模型适合只需要 24 小时在线机器人的用户」 |
| 思考开关 + 思考过程折叠 | 输入框上方三个 chip：思考 / 联网 / 展开思考。关掉思考会往 system 里追加 `/no_think`；响应里的 `think` 段渲染成「正在思考（N 秒）」，可展开看完整思考，也可以一直折叠 |
| 联网搜索 | 设置页可开关并选提供方：DuckDuckGo（免 Key，默认）、SearXNG（自建实例）、Tavily（免费 1000 次/月）、Brave（免费 2000 次/月）。搜索命中的 3~4 条会拼进提示词，聊天页与机器人共用同一个开关 |
| 云端模型 | 「模型」页 → 添加云端模型，填 Base URL / API Key / 模型名，列表里带「云端」小框与在线圆点 |
| 配对码 / 局域网 | 「接口」页生成 6 位配对码（10 分钟、一次性），另一台手机在「模型」页输 IP + 码即可接入；也可「搜索局域网模型」自动发现同网段设备（mDNS + /24 扫描） |

## 1.2.0 更新（针对实测反馈）

| 反馈 | 处理 |
| --- | --- |
| 侧边栏在小屏（OPPO A58）显示不全且无法滑动 | 侧栏整体改为单个 `LazyColumn`，导航、会话、状态全部可滚；宽度按屏幕自适应（`BoxWithConstraints`，窄屏 94% 宽，宽屏 320dp） |
| 打开聊天页后再打开模型页会异常关闭 | ① 模型卸载改到后台协程，不再阻塞主线程（原先 `nativeFreeModel` 会等生成锁）；② 模型页“下载完成自动载入”改为一次性触发，避免重复载入；③ 模型改用 mmap 加载，内存压力下可被内核回收而非被 LMK 杀掉；④ 新增崩溃落盘 + 飞行记录，下次启动弹窗可直接复制堆栈 |
| 机器人页面要“完整搬进来”，尤其要能接 QQ 官方机器人 | 平台从 4 个扩到 **15 个**，新增 QQ 官方机器人（QQ 开放平台 v2 官方接口）、KOOK、Satori、Misskey、飞书、Slack、钉钉、企业微信、LINE、Mattermost、内置网页聊天；每个平台都有回调地址提示 |
| 模型支持多一点 | 模型库扩到 **19 个**（Qwen2.5 / Qwen3 / Qwen3-Coder / DeepSeek-R1 蒸馏 / Gemma 3 / Llama 3.2 / Phi-3.5），全部经 ModelScope 接口核实存在，按体量排序 |
| 内置 Cloudflare Tunnel | 已内置 cloudflared（arm64），两种用法：一键临时地址（无需账号）、自己的域名（填 tunnel token）；公网地址自动转发到本机 API 端口 |

## 界面

| 分组 | 页面 | 作用 |
| --- | --- | --- |
| — | 首次引导 | 介绍离线能力，读取本机内存/大核/存储，给出适配推荐，一键进入模型库 |
| 工作区 | 模型 | 设备画像 → 推荐横幅（一键下载）→ 已安装模型（载入/删除）→ **云端 / 局域网**（添加云端模型 / 配对码添加 / 搜索局域网模型）→ 模型库（推荐·可运行·吃力·不支持） |
| 工作区 | 对话 | 流式输出、停止、清空、错误提示；右上角菜单滑出**右侧边栏**（分组导航 + 会话列表 + 引擎状态 + 接口地址） |
| 工作区 | 接口 | HTTP 服务开关、端口、局域网/公网/本机地址、API Key 增删复制、**配对码（6 位/10 分钟/一次性）**、Cloudflare Tunnel、curl 示例 |
| 工作区 | 控制台 | 引擎阶段、上下文/词表/模型描述、生成速度、实时日志 |
| 工作区 | 设置 | 上下文/线程/输出上限、采样参数、系统提示词、本机接口摘要、机器人端口、恢复默认、关于 |
| 机器人 | 消息平台 | 机器人总开关（前台常驻服务）、15 种平台接入、实时消息流、回调地址 |
| 机器人 | 插件 | 11 个内置能力开关（指令、知识库锚定、时间/重复等短语触发） |
| 机器人 | 人格 | 多套人格（system prompt），可设默认、可按平台绑定 |
| 机器人 | 知识库 | 导入 txt/md，切块 + 中文 bigram + BM25 检索，回答时自动引用 |
| 机器人 | 定时任务 | 5 段 cron 表达式，到点主动向指定会话发消息 |
| 机器人 | 子代理 | 多角色配置，聊天里用 `/ask 名字 问题` 直接调用 |

## 消息平台

| 平台 | 方向 | 配置 |
| --- | --- | --- |
| QQ 官方机器人 | 收 + 发 | `appId` / `appSecret`（q.qq.com 创建应用，申请群聊/单聊权限后发布） |
| Telegram | 收 + 发 | `token`（@BotFather） |
| Discord | 收 + 发 | `token`（Bot，需开 Message Content 权限） |
| OneBot v11 | 收 + 发 | `apiBase` + `token`（对接 Lagrange / LLOneBot 等实现） |
| 内置网页聊天 | 收 + 发 | 无需配置，浏览器打开 `http://手机IP:8200/` |
| 飞书 / Slack / 钉钉 / 企业微信 / LINE / Mattermost / Webhook | 收 + 发 | 事件订阅地址填 `http://IP:8200/<route>` |
| KOOK / Satori / Misskey | 收 + 发 | WebSocket 实现 |

> 注意：QQ 个人号请不要用非官方协议客户端，风险自担；本应用默认推荐走 **QQ 官方机器人** 接口。

## 机器人指令

`/help` `/ping` `/reset` `/persona [名字]` `/kb 关键词` `/stats` `/agents`
`/model` `/time` `/calc 表达式` `/ask 子代理 问题` `/whoami`

## Cloudflare Tunnel

- **临时地址**：接口页 → 公网访问 → 「一键开启临时地址」，几十秒后拿到 `https://xxx.trycloudflare.com`，直接转发到本机 API 端口。关闭应用即失效，适合临时分享。
- **自己的域名**：Cloudflare Zero Trust → Networks → Tunnels 建隧道 → 复制 token 粘进应用 → Public Hostname 的 Service 填 `http://127.0.0.1:8100`（端口以接口页为准）→ 保存并连接。

## HTTP 接口

OpenAI 兼容（端口默认 8100，可设 Bearer Key）：

```bash
curl http://127.0.0.1:8100/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer sk-astr-xxxx' \
  -d '{"model":"local","messages":[{"role":"user","content":"你好"}],"stream":true}'
```

机器人入口（端口默认 8200）：

- `POST /onebot` — OneBot v11 上报
- `POST /hook` — 通用 Webhook
- `POST /webchat/send`、`GET /webchat/poll?conv=` — 内置网页聊天
- 各平台回调：`/lark` `/slack` `/dingtalk` `/wecom` `/line` `/mattermost` `/qq` …

## 构建

```powershell
cd D:\DeepSeekWorker\AstrLocal
$env:TEMP='D:\DeepSeekWorker\_dl\tmp'; $env:TMP=$env:TEMP
& 'D:\DeepSeekWorker\_dl\gradle\gradle-8.11.1\bin\gradle.bat' -g D:\DeepSeekWorker\_dl\gradle-home :app:assembleRelease --console=plain
```

产物：`app/build/outputs/apk/release/app-release.apk`（约 45 MB，其中 cloudflared 隧道库占 36 MB）。

### 预编译库（不在仓库里）

`app/src/main/cpp/prebuilt/arm64-v8a/*.a`（llama.cpp / ggml 静态库，约 113 MB）与
`app/src/main/jniLibs/arm64-v8a/libcloudflared.so`（约 36 MB）合计约 149 MB，超出仓库该有的体积，
所以放在 Release 的 `libs-1.9.0.zip` 里。解压后按原目录结构放回去即可编译；也可以按下一节自己重新编译。

### 重新编译 llama.cpp 静态库

```powershell
cmake -S D:\DeepSeekWorker\_dl\src\llama.cpp-b12921 -B D:\DeepSeekWorker\_dl\build-android -G Ninja `
  -DCMAKE_MAKE_PROGRAM=D:\developmen\android-sdk\cmake\3.22.1\bin\ninja.exe `
  -DCMAKE_TOOLCHAIN_FILE=D:\developmen\android-sdk\ndk\28.2.13676358\build\cmake\android.toolchain.cmake `
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DCMAKE_BUILD_TYPE=Release `
  -DBUILD_SHARED_LIBS=OFF -DLLAMA_BUILD_COMMON=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_TOOLS=OFF `
  -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF -DGGML_OPENMP=OFF -DGGML_NATIVE=OFF
cmake --build D:\DeepSeekWorker\_dl\build-android --target llama -j 8
```

产物复制到 `app/src/main/cpp/prebuilt/arm64-v8a/`（`libllama.a`/`libggml*.a`），头文件放 `app/src/main/cpp/prebuilt/include/`。

## 已知限制

- 仅 arm64-v8a，未做 x86 模拟器支持
- 推理是 CPU 单进程，4B 以上模型在 8GB 机器上会明显慢；7B/8B 建议只在 12GB+ 设备尝试
- 知识库用 BM25 关键词检索，不是向量检索
- 插件为内置能力开关，不支持加载 Python 插件包
- 微信公众号、企业微信智能机器人（主动拉取型）暂未接入
- 未在本仓库环境做真机自动化测试（无 adb 设备），验证到编译/签名/结构层面

## 许可证

本项目以 **Apache License 2.0** 发布，全文见 [LICENSE](LICENSE)。

选它有两条实际考虑：内含专利授权条款（本项目静态链接了 llama.cpp / ggml 一整套），以及商标条款
（别人可以基于本项目做分发版，但不能用 `AstrLocal` 这个名字冒充官方）。

### 第三方组件

| 组件 | 用途 | 许可证 |
| --- | --- | --- |
| [llama.cpp](https://github.com/ggml-org/llama.cpp)（含 ggml） | 进程内推理，静态链接 | MIT |
| [cloudflared](https://github.com/cloudflare/cloudflared) | 公网隧道 | Apache-2.0 |
| AndroidX / Jetpack Compose / ML Kit | UI 与端侧 OCR | Apache-2.0 |

`libllama.a` / `libggml*.a` / `libcloudflared.so` 为上游预编译产物，许可证随上游，本项目未修改其代码。
