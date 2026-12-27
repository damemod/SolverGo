<div align="center">

<img src="docs/screenshots/hero.webp" width="100%" alt="DSH-Android：在安卓手机上运行 DeepSeek Harness">

<br />

在安卓手机上运行 DeepSeek Harness（dsh），不 root、不用电脑。

在安卓手机上运行 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)（dsh）：让它操作 App、整理文件、修改系统设置，或者自动执行任务。

[![Release](https://img.shields.io/github/v/release/damemod/SolverGo?style=flat-square&color=4D6BFE&label=release)](../../releases/latest)
![Android](https://img.shields.io/badge/Android-10%2B-34A853?style=flat-square&logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a-555?style=flat-square)
![Engine](https://img.shields.io/badge/engine-dsh%200.3.0%20%C2%B7%20Node%2024-4D6BFE?style=flat-square)
![Root](https://img.shields.io/badge/root-不需要-34A853?style=flat-square)
![License](https://img.shields.io/badge/license-Apache--2.0-blue?style=flat-square)

**[下载 APK](../../releases/latest)** • **[快速开始](#快速开始)** • **[架构](#架构)** • **[从源码构建](#开发者)**

</div>

---

## 能力

- **设备能力**：系统 API、Shizuku / 自连 ADB、无障碍，按权限逐级使用；Android 14+ 可在后台虚拟屏操作，不占用主屏。
- **文件与数据**：SAF 授权目录内读写，PDF / Office 文本提取，JSON / CSV 结构化查询与有界 AST 变换。
- **双进程引擎**：`:main`（Kotlin / Compose）与 `:engine`（JNI `libnode.so`，Node 24）通过 SDK JSON-RPC 通信，dsh 原样运行、不 fork。
- **远程主机**：通过 SSH 驱动电脑上安装的 dsh，共用同一套对话、轨迹与审批界面。
- **界面**：正文只写结论，思考与工具过程默认折叠成一行，结果按「条 / 卡」展开；浅色与夜间同结构。主题包支持 6 套昼 / 夜配色与自定义配色（含导轨线 / 光点色）。
- **随时呼起**：悬浮球、快捷面板与长按快捷方式；当前屏幕可作为上下文附加。后台屏运行时，悬浮球旁直接显示实时小画面，不用打开 App 也能看到智能体在做什么。

## 界面一览

<img src="docs/screenshots/showcase.webp" width="100%" alt="对话优先界面一览：首页、折叠过程与结果条、夜间结果卡、审批固定层">

## 设计与体验

- **对话优先**：一屏一主角，不堆工具栏和状态条。思考与工具默认折叠成一行（可在设置里改成始终展开），结果按“条 / 卡”呈现：状态变更先是一条可展开的条，文件、图片、列表这类内容型产物直接是卡。折叠支持点击头部、展开块内一下、底部“收起”三种方式，并支持思考 / 工具 / 步骤组 / 聚合层逐层嵌套：点思考块内只折叠思考块，点聚合层块内收起整组；运行中头部常驻以便随时折叠，结束后按设置平滑收起。左缘只有一条从顶栏侧边栏按钮下方开始、直到底部的轮次细线（每轮一个中性光点贴在用户消息旁，当前轮高亮，静止时不显状态色，仅滑动 / 预览时显示）：上下滑 / 点按跳轮次，长按进入预览（此时上下滑只预览并显示轮次卡，点屏幕别处退出）；从屏幕任意处横滑即可拉出侧栏，收回一次左滑即到底；点击回答本身可查看本轮耗时与 token。
- **主题包**：Minimal（默认，柔和中性）、Ink 水墨、Dusk 暮色、Warm 暖纸、Borderless 无界、Classic 经典 DSH；每套都同时定义白天与夜间，切换只换配色不换布局。自定义主题可编辑强调色、导轨线色、导轨光点色、背景、面板 / 侧栏、输入框、正文、气泡、边框与成功 / 警告 / 错误色，可从相册选择图片作为界面背景（仅保存在应用私有目录，可调遮罩深浅）；留空沿用默认，前景色自动校正到可读对比度。主题包支持 JSON 导入 / 导出（含背景图片），可在设备间迁移而不覆盖已有主题。字体大小、悬浮球大小 / 状态点与轮次导轨样式统一收在 设置 → 通用 的外观区。
- **顺手的布局与导航**：左侧侧边栏可从屏幕任意处横滑拉出、继续拖满或轻扫收回；松手按拖动位置吸附到关闭 / 图标轨 / 完整三档，向左轻扫则直接完全收起。拖出时对话按剩余宽度重新排版，不会被推出屏幕。图标轨档不再组合隐藏的完整侧栏层或遮罩，底部输入框可正常点击；轮次进度与侧栏入口共用左侧细线（每轮光点贴在用户消息旁，静止不显状态色，仅滑动 / 预览时显示）；输入框静止时是单行紧凑胶囊（显示草稿首行，超出以省略号截断；宽度取舒适区间），点击展开编辑区与更多设置并平滑展宽，点击输入框外（如对话文字）失焦并恢复细版，草稿保留；窄屏展开时模型胶囊收敛为图标，宽屏才显示文字标签，避免按钮图标被挤压，上下文用量环紧邻发送键左侧。
- **看得见的后台屏遥控器**：悬浮球不是快捷菜单，而是后台屏的实时小窗（贴边 96×176dp、2fps 去重回读，点击直达面板；打开 DSH 时同一画面无缝接到对话页顶部）。运行态长按画环停止并持有，空闲态长按语音，甩动换边，闲时可调不透明度；点开快捷面板输入即停止并持有当前任务，续输继续。悬浮球、后台屏画面与前台预览共用同一套 `AgentScreen` 与审计账本。
- **使用总览与可审计自动化**：侧栏「使用总览」一屏看 14 日活跃曲线（点击或横向拖动日期筛选，支持 tokens / 缓存 / 审批 / 会话四指标切换）、可点击扇区与图例的审批圆环、工具摩擦排行（点击按工具筛选）、四张 KPI 卡片（切换对应活动指标或直达自动化）、规则快捷入口与按 callId 对账的审计链（点击直达对应会话）；审计链先在完整记录上对账，再按结果 / 风险 / 外发 / 来源 / 缺口筛选，标出审批-执行缺口，切换默认权限预设前可用最近审计元数据预演新增放行/拦截；审批卡展示可撤销性、拒绝原因与经验提示，剪贴板内容在卡片与复制动作中先脱敏，可精确固化单次调用到当前前台 App，批准时同时绑定引擎参数摘要与本机参数摘要；自动化支持人工编辑与预设模板、白名单/限额/冲突/命令静态预检、影响面报告、观察模式（只记录不执行）、影子模式与全局暂停，暂停或达到日限的跳过事件写入执行记录（不计入日限）；安全相关设置变更写入本地变更记录；插件元数据含不可见字符时在列表/详情提示，启用前需要确认；设置页支持本地搜索、一屏权限能力矩阵（最近使用 / 一键收紧至「每次询问」）与经验开关，设备本地记忆可查看、置顶、清除，同名冲突由用户选择保留或替换，过期条目标出并显示注入回执（键名、计数与估算 token，不存原文）。
- **实时而不打扰**：生成中的文字走独立草稿流，只局部重绘回答尾部，不重跑整段会话投影；草稿按约 20fps 合帧取最新值、长回复只保留末尾一段，减轻整屏抖动；运行中聚合头常驻以便随时折叠，结束后一次性换成 Markdown 正文并平滑收起，完整内容以结算后的消息为准。
- **速度与省电**：引擎启动使用构建期缓存（安装包作用域、已解析的 bundle 配置）并只按需加载重模块；设置只在后台解码一次供全 App 共享，密钥解密与头像解码不占用首帧；引擎、Shizuku、悬浮球、通知监听、无障碍等能力按需启用，没有登录账号或不需要时不会为它们额外启动服务。


<img src="docs/screenshots/drawer.webp" width="100%" alt="侧边栏三档渐进：Closed 细手柄、Rail 图标轨、Full 浮层侧栏">


## 快速开始

1. 从 [Releases](../../releases/latest) 下载 APK 并安装（arm64，Android 10 及以上）。
2. 登录 DeepSeek 账号，或者填入 [API key](https://platform.deepseek.com/api_keys)；也可以在 设置 → 模型服务 里添加其他服务商。
3. 直接说要做什么，比如“列出下载目录里最大的 5 个文件”。用到某项权限时，App 会再引导你开启；首次访问共享存储时需在系统选择器中选择并授权一个文件夹（SAF），未授权时不会枚举或预索引共享存储。
4. 可选：在 设置 → 手机权限 里一键安装 Shizuku，并在 Shizuku 里打开“开机启动（无线调试）”；装不上 Shizuku 的手机（Android 11+）可以用同一页的「直接 ADB 授权」，用无线调试配对码配对一次即可。

## 连接电脑（远程模式）

1. 电脑（Linux / macOS）开着 sshd，并装好 dsh 0.2.2 及以上：`npm i -g @deepseek-ai/dsh`。
2. 手机上打开 设置 → 远程主机 → 添加远程主机：填主机地址（IPv4 / IPv6 / 域名）、端口（默认 22）、用户名，选密码或私钥（可带私钥密码）；可选填工作目录、dsh 命令路径、模型和环境变量。
3. 点「测试连接」，核对弹出的主机指纹（电脑上 `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`）后信任，保存。
4. 在侧栏顶部把工作区从「本机」切到这台主机，新会话就在电脑上运行。不在同一局域网时，需要公网地址、端口转发或 Tailscale 之类的组网。

远程会话用的是电脑上 dsh 自己的工具和配置；手机能力（读屏、通知、短信等）和会话模式只在本机会话里有。密码和私钥用 Android Keystore 加密保存；主机指纹变化时会拒绝连接并提醒。

## 能做什么

- **文件**：查找、整理、移动、重命名、压缩解压；能读 PDF / Word / Excel / PPT 里的文字；支持 SAF 授权目录内的 JSON/CSV/文本结构化查询，以及免脚本的纯有界 AST 变换（读结果或写回文件）。
- **屏幕和 App**：读屏、点击、滑动、输入（基于无障碍服务）；打开 App 或直接跳到指定页面。
- **系统设置**：亮度、音量、勿扰、闹钟、Wi‑Fi、蓝牙、定位；读取和回复通知，控制媒体播放。
- **自动化**：定时执行，或在连上 Wi‑Fi/蓝牙、开始充电、到达某地、收到通知等条件下触发。
- **其他模型服务**：除 DeepSeek 外，可添加 OpenAI、Claude、Gemini、Grok、OpenRouter、Kimi、智谱 GLM、通义千问、火山方舟、MiniMax、硅基流动、阶跃星辰，或任意 OpenAI 兼容接口；填 key、拉取模型列表即可在模型选择器里切换，推理强度按模型记住，只列出该模型支持的档位。
- **完整的 dsh**：dsh 原样运行（没有 fork），技能、MCP、子 agent、网页搜索都能用。
- **隐私与来源标注**：设置 → 隐私与访问中可统一管理屏幕隐私（按应用禁用、自定义正则脱敏）、通知读取范围和应用经验；外部工具内容入模前带不可信来源标记，审批卡会提示本轮已读取外部内容。
- **安全与风险声明**：完整权限边界、SAF 文件访问、远程模式信任域和脱敏限制见 [SECURITY.md](SECURITY.md)。
- **不需要 root 或 Termux**：装一个 APK 就能用；Shizuku 或自连 ADB（无线调试配对，无需 Shizuku）可选，能解锁更多系统开关。已经装了 Termux 的话，授权一次后 Agent 也能把命令交给你自己的 Termux 去跑（`termux_run`，和内置环境并列）。

## 架构

```mermaid
flowchart LR
  subgraph main[":main 进程（Kotlin · Compose）"]
    UI["对话 · 轨迹 · 审批<br/>唤起层 · 设置"]
    CAP["CapabilityHub<br/>设备工具"]
    TRG["TriggerHub<br/>自动化"]
    SVC["无障碍 · 通知监听<br/>系统助手 · 输入法"]
  end
  subgraph engine[":engine 进程（前台服务）"]
    NODE["libnode.so<br/>Node 24 · bionic"]
    DSH["dsh --profile android<br/>+ device / guard / account 插件"]
  end
  SHZ["Shizuku（可选）"]
  API["DeepSeek API"]

  UI <-- "dsh SDK JSON-RPC（stdio）" --> DSH
  DSH <-- "能力桥 JSON-RPC（socketpair）" --> CAP
  TRG --> DSH
  CAP --- SVC
  CAP -. shell 权限 .-> SHZ
  NODE --- DSH
  DSH -- HTTPS --> API
```

- **引擎嵌在 App 进程里**：Node 24 编译成安卓原生的共享库，通过 JNI 在 `:engine` 前台服务中启动。不用 proot、不用 Termux，也不会碰到安卓 12 以后的“幽灵进程”限制。
- **dsh 不做 fork**：App 只通过 dsh 的 SDK 协议和它对话；安卓相关的适配都放在插件和少量补丁里。
- **手机能力在 App 侧**：所有设备工具都由 Kotlin 实现，通过一条私有的 socket 通道暴露给 dsh（见 [引擎契约](docs/ENGINE-CONTRACT.md)）。

## 系统要求

Android 10 及以上，arm64-v8a；安装包约 110 MB，建议预留 500 MB 可用空间；需要能访问 DeepSeek API。

## 安装失败怎么办

- **提示“安装包没有签名文件”或“未签名”**：v0.3.5 起安装包同时带 v1、v2、v3 三种签名，请换用 v0.3.5 及以后的版本。之前的版本只有 v2 签名，部分国内手机的安装器、文件管理器和应用商店不认。
- **“解析失败”“解析包出现问题”**：多半是安装包没下完整，或者经过微信、QQ 转发后被改了名（比如变成 `.apk.1`）。从 Releases 重新下载，核对 SHA-256 与发布说明一致后再装。
- **“与已安装应用签名不一致”**：手机上装的是自己编译的或别处来的版本，签名和正式版不同。先卸载再装（会清除 App 数据）。
- **“不兼容”“与设备不兼容”**：本 App 只支持 Android 10 及以上的 arm64-v8a 手机。
- **提示“已屏蔽有害应用”**：见下一节。

## 安装时提示“已屏蔽有害应用”

DSH-Android 不在 Google Play 上分发，又用到了无障碍、通知读取、短信等能力，Google Play 保护机制可能把它误判为有害应用。核对过下载的 APK 和发布说明里的 SHA-256 一致后，可以这样安装：

- **在手机上安装**：弹窗里点“更多详情”，再点“仍要安装”。不要点“知道了”，那会取消安装。
- **用 `adb install`**：命令会一直没有输出，因为手机上在等你处理上面这个弹窗，看一眼手机屏幕就行。也可以先执行 `adb shell settings put global verifier_verify_adb_installs 0` 跳过对 adb 安装的检查，装完再改回 `1`。

## 当前限制

- **锁屏后不能操作其他 App**：在有安全锁屏的情况下，系统不允许操作其他 App 的界面。这类任务会暂停，提示你解锁后继续。系统 API 类的任务（文件、设置、通知等）锁屏时照常执行。
- **Shizuku 重启后要重新启动**：建议打开 Shizuku 的“开机启动（无线调试）”（需要 Shizuku 13.6 及以上、Android 11 及以上）。
- **国产 ROM**：部分机型需要手动允许“后台弹出界面”和“自启动”，悬浮球和后台自动化才能稳定工作。App 的体检页会提示你。
- **第三方模型**：只支持 OpenAI 兼容的 Chat Completions 接口（HTTPS）；上下文统一按 128K 计；推理强度只对引擎认得的模型家族（Kimi、GLM、Qwen、GPT、Claude、豆包等）列出它们支持的档位，自定义或改名的模型要在 设置 → 模型服务 → 模型设置 里手动声明「推理控制」，否则不显示推理强度、按接口自己的默认来；联网搜索由 DeepSeek 提供，使用第三方模型时需要另外配置 DeepSeek API key。工具调用的效果取决于所选模型。
- **冷启动**：引擎冷启动已做启动缓存与按需加载重依赖的优化（js patches 30–34），仍在继续优化；具体耗时以设备实测为准。
- **远程模式**：需要电脑上的 dsh 0.2.2 及以上（Linux / macOS，Windows 的 OpenSSH 暂不支持）。网络断开或切换时，电脑上正在跑的那一轮会被打断，重连后自动续上；远程会话不能附加手机上的文件（图片可以）。
- **引擎按需运行**：默认任务结束 5 分钟后引擎就停止，App 退到后台后插件的定时器、机器人连接也会随之停止，这是有意的省电设计。用心跳、QQ 机器人这类需要一直在线的插件时，请在 设置 → 引擎 → 后台保活 打开「引擎常驻」（会有一条常驻通知），并按同一页的提示允许自启动和后台运行。

## 开发者

<details>
<summary><b>从源码构建</b></summary>

需要 JDK 21、Android SDK（compileSdk 37.2）、NDK r29。在 arm64 Linux 主机上构建时，需要额外传入 `-Pandroid.aapt2FromMavenOverride=<arm64 版 aapt2 的路径>`。

```bash
# 1. 原生库（libnode 等）：下载预编译产物并校验哈希，不用自己编 Node
native/prebuilt.sh fetch            # → toolchains/out/jniLibs/arm64-v8a/

# 2. 引擎包：dsh + 插件 + 补丁 → engine.zip
OUT_DIR=<engineOut> js/build-engine.sh

# 3. APK
./gradlew :app:assembleDebug -Pdsh.engineOut=<engineOut>
```

- 预编译产物的标签由 Node 版本加上全部原生补丁的哈希生成（比如 `native-node24.22.1-caacecde44`）。只有升级 Node 或改动原生补丁时才需要重编：先运行 `native/build.sh`，再用 `native/prebuilt.sh publish` 发布。
- 主机端到端测试（真实调用 DeepSeek API）：`node js/test/host-e2e.mjs`，API key 放在一个文件里，用环境变量 `DSH_E2E_KEY_FILE` 指定路径（默认是 `~/.config/dsh/deepseek_api_key`）。

</details>

<details>
<summary><b>目录结构</b></summary>

```text
app/        Android App（Kotlin · Compose · Hilt · Room）
  core/engine/       引擎进程、JNI 启动、崩溃恢复
  core/capability/   设备工具（文件、屏幕、系统、通知、媒体……）
  core/trigger/      自动化规则和事件源
  feature/           界面：对话、轨迹、快捷面板、自动化、设置、登录
js/         dsh 的 android profile、插件、补丁，build-engine.sh → engine.zip
native/     Node 24 安卓构建、JNI 包装、原生插件、预编译产物脚本
tools/      字符串、图标、README 首图（tools/ui/hero.py）、App 内更新清单（make-update-manifest.py）等生成脚本
update/     latest.json：App 内更新读取的最新版本清单（docs/RELEASE.md）
docs/       架构说明、引擎契约、设计 token、截图
```

</details>

<details>
<summary><b>翻译 / 添加界面语言</b></summary>

`app/src/main/res/values/` 是中文（默认），`values-en/` 是英文。添加一种语言只需两步：

1. 新建 `app/src/main/res/values-<语言代码>/`，复制 `values-en/` 下的全部 `strings*.xml` 并翻译（lint 的 MissingTranslation 会报漏翻的条目）；
2. 在 `app/src/main/res/xml/locales_config.xml` 里加一行 `<locale android:name="<语言代码>" />`。

设置 → 通用 → 语言 的选项和 Android 13+ 系统设置里的“应用语言”都读这份列表，不用改代码；单元测试 `LocalesConfigTest` 会检查两者一致。引擎拿到的语言（`DSH_ANDROID_LOCALE`）跟随 App 语言。

</details>

<details>
<summary><b>设计文档</b></summary>

- [安全与风险声明](SECURITY.md)
- [架构](docs/ARCHITECTURE.md)
- [引擎契约（App ↔ dsh）](docs/ENGINE-CONTRACT.md)
- [设计 token](docs/design-tokens.md)
- [发布流程（含 App 内更新的 update.json）](docs/RELEASE.md)

</details>

## 致谢

- 上游起点：[jackwener/DSH-Android](https://github.com/jackwener/DSH-Android)（Apache-2.0）：本项目的 Android 载体与初始实现
- [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)：agent 引擎
- [Node.js](https://nodejs.org)；安卓构建参考了 [Termux](https://github.com/termux/termux-packages) 和 [nodejs-mobile](https://github.com/nodejs-mobile/nodejs-mobile) 的做法
- [Shizuku](https://github.com/RikkaApps/Shizuku)（Apache-2.0）：App 内置了官方安装包
- [ripgrep](https://github.com/BurntSushi/ripgrep)
- [Apache MINA SSHD](https://mina.apache.org/sshd-project/)（Apache-2.0）和 [EdDSA-Java](https://github.com/str4d/ed25519-java)（CC0）：远程模式的 SSH 客户端
- [dsh-llm-service-lite](https://github.com/snnh/dsh-llm-service-lite)（MIT，snnh）：第三方模型适配器，原样内置于 `js/packages/llm-service-lite/`
- [magpie](https://github.com/yetone/magpie)（MIT）：服务商预设地址和接入 dsh 的经验（按协议分组、maxTokens 与压缩阈值）

## 声明

本项目是社区项目，与 DeepSeek 官方无关联，也未获其背书。“DeepSeek”及相关商标归其各自所有者所有。

## 许可证

[Apache License 2.0](LICENSE)。内置的第三方组件（Node.js、dsh、dsh-llm-service-lite、Shizuku、ripgrep 等）遵循各自的许可证。
