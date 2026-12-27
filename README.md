<div align="center">

<img src="docs/screenshots/hero.webp" width="100%" alt="DSH-Android：在安卓手机上运行 DeepSeek Harness">

<br />

在安卓手机上运行 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)（dsh），不 root、不用电脑。

[![Release](https://img.shields.io/github/v/release/damemod/SolverGo?style=flat-square&color=4D6BFE&label=release)](../../releases/latest)
![Android](https://img.shields.io/badge/Android-10%2B-34A853?style=flat-square&logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a-555?style=flat-square)
![Engine](https://img.shields.io/badge/engine-dsh%200.3.0%20%C2%B7%20Node%2024-4D6BFE?style=flat-square)
![Root](https://img.shields.io/badge/root-不需要-34A853?style=flat-square)
![License](https://img.shields.io/badge/license-Apache--2.0-blue?style=flat-square)

**[下载 APK](../../releases/latest)** · **[快速开始](#快速开始)** · **[架构](#架构)** · **[从源码构建](#开发者)**

</div>

---

## 亮点

- **对话优先**：正文只写结论，思考与工具过程折叠成一行。

- **看得见、管得住**：审批对账、按 callId 的审计链、权限能力矩阵、记忆回执。

- **随时呼起**：悬浮球、快捷面板与长按快捷方式；后台屏运行时悬浮球旁显示实时小画面。

- **逐级用权**：系统 API → Shizuku / 自连 ADB → 无障碍；Android 14+ 支持后台虚拟屏。

- **原样引擎**：dsh 不做 fork，`:engine` 进程内运行 Node 24，通过 SDK JSON-RPC 通信。

- **远程主机**：SSH 驱动电脑上的 dsh，共用同一套对话、轨迹与审批界面。

## 界面一览

<img src="docs/screenshots/showcase.webp" width="100%" alt="对话优先界面：首页、折叠过程与结果条、夜间结果卡、审批固定层">

<img src="docs/screenshots/drawer.webp" width="100%" alt="侧边栏三档渐进：Closed 细手柄、Rail 图标轨、Full 浮层侧栏">

导航、主题包、后台屏遥控器、总览与自动化的详细行为见 [交互与体验细节](docs/EXPERIENCE.md)。

## 快速开始

1. 从 [Releases](../../releases/latest) 下载 APK 并安装（arm64，Android 10+）。

2. 登录 DeepSeek 账号，或填入 [API key](https://platform.deepseek.com/api_keys)；也可在 设置 → 模型服务 添加其他服务商。

3. 直接说要做什么，例如“列出下载目录里最大的 5 个文件”。用到权限时 App 会引导开启；首次访问共享存储需在系统选择器中授权一个文件夹（SAF）。

4. 可选：在 设置 → 手机权限 一键安装 Shizuku 并开启「开机启动（无线调试）」；装不上时可用「直接 ADB 授权」配对一次。

## 能做什么

- **文件**：查找、整理、移动、重命名、压缩解压；读 PDF / Word / Excel / PPT 文字；SAF 目录内 JSON / CSV / 文本查询与有界 AST 变换。

- **屏幕和 App**：读屏、点击、滑动、输入；打开 App 或跳转指定页面。

- **系统设置**：亮度、音量、勿扰、闹钟、Wi‑Fi、蓝牙、定位；IM 通知按会话汇总与逐条回复，控制媒体播放。

- **自动化**：定时执行，或在连上 Wi‑Fi / 蓝牙、开始充电、到达某地、收到通知时触发。

- **完整 dsh 与其他模型**：技能、MCP、子 agent、网页搜索都能用；除 DeepSeek 外可添加 OpenAI、Claude、Gemini、Kimi、GLM、通义千问等 OpenAI 兼容服务。

- **隐私与来源标注**：屏幕隐私按应用禁用、正则脱敏；外部内容入模前带不可信来源标记。

不需要 root 或 Termux；Shizuku 或自连 ADB 可选。完整的权限边界与信任域见 [SECURITY.md](SECURITY.md)。

## 连接电脑（远程模式）

1. 电脑（Linux / macOS）开启 sshd，安装 dsh 0.2.2+：`npm i -g @deepseek-ai/dsh`。

2. 手机打开 设置 → 远程主机 → 添加远程主机，填地址、端口、用户名与密码 / 私钥。

3. 点「测试连接」，核对主机指纹后信任、保存。

4. 在侧栏顶部把工作区从「本机」切到这台主机，新会话即在电脑上运行。

远程会话使用电脑上的 dsh 工具与配置；手机能力只在本机会话可用。密码与私钥用 Android Keystore 加密，主机指纹变化会拒绝连接。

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

- Node 24 编译为安卓原生共享库，通过 JNI 在 `:engine` 前台服务启动，不用 proot 或 Termux。

- App 只通过 dsh SDK 协议与引擎对话；安卓适配放在插件与少量补丁里。

- 设备工具由 Kotlin 实现，经私有 socket 通道暴露给 dsh（见 [引擎契约](docs/ENGINE-CONTRACT.md)）。

Android 10+，arm64-v8a；安装包约 110 MB，建议预留 500 MB 可用空间；需能访问 DeepSeek API。

## 常见问题

<details>
<summary><b>安装失败怎么办</b></summary>

- **「没有签名文件」/「未签名」**：v0.3.5 起同时带 v1、v2、v3 签名，请换用新版本。
- **「解析失败」**：多为下载不完整，或被微信 / QQ 转发改名为 `.apk.1`；重新下载并核对 SHA-256。
- **「签名不一致」**：手机上装的是自编译或别处来的版本，先卸载再装（会清除数据）。
- **「与设备不兼容」**：仅支持 Android 10+ 的 arm64-v8a 手机。
- **「已屏蔽有害应用」**：见下一问。

</details>

<details>
<summary><b>安装时提示「已屏蔽有害应用」</b></summary>

DSH-Android 不在 Google Play 分发，又用到无障碍、通知读取等能力，可能被 Play 保护机制误判。核对 APK 与发布说明的 SHA-256 一致后：

- **手机安装**：弹窗点「更多详情」→「仍要安装」。不要点「知道了」。
- **`adb install`**：命令无输出是因手机在等弹窗，看一眼屏幕即可；也可先执行 `adb shell settings put global verifier_verify_adb_installs 0`，装完改回 `1`。

</details>

<details>
<summary><b>当前限制</b></summary>

- **锁屏后不能操作其他 App**：有安全锁屏时此类任务会暂停，提示解锁后继续；文件、设置、通知等系统 API 任务照常执行。
- **Shizuku 重启后需重新启动**：建议开启「开机启动（无线调试）」（Shizuku 13.6+、Android 11+）。
- **国产 ROM**：部分机型需手动允许「后台弹出界面」和「自启动」；体检页会提示。
- **第三方模型**：仅 OpenAI 兼容 Chat Completions（HTTPS）；上下文按 128K 计；自定义模型需在 设置 → 模型服务 → 模型设置 声明「推理控制」；联网搜索需另配 DeepSeek API key。
- **冷启动**：已做启动缓存与按需加载（js patches 30–34），耗时以设备实测为准。
- **远程模式**：需电脑 dsh 0.2.2+（Linux / macOS）；断网会打断当前轮，重连后自动续上；不能附加手机文件（图片可以）。
- **引擎按需运行**：任务结束 5 分钟后引擎默认停止。需要常驻插件时，在 设置 → 引擎 → 后台保活 打开「引擎常驻」。

</details>

## 开发者

<details>
<summary><b>从源码构建</b></summary>

需要 JDK 21、Android SDK（compileSdk 37.2）、NDK r29。arm64 Linux 主机需额外传入 `-Pandroid.aapt2FromMavenOverride=<arm64 版 aapt2 的路径>`。

```bash
# 1. 原生库（libnode 等）：下载预编译产物并校验哈希
native/prebuilt.sh fetch            # → toolchains/out/jniLibs/arm64-v8a/

# 2. 引擎包：dsh + 插件 + 补丁 → engine.zip
OUT_DIR=<engineOut> js/build-engine.sh

# 3. APK
./gradlew :app:assembleDebug -Pdsh.engineOut=<engineOut>
```

- 预编译产物标签由 Node 版本加原生补丁哈希生成（如 `native-node24.22.1-caacecde44`）；只有升级 Node 或改原生补丁时才需重编：`native/build.sh` → `native/prebuilt.sh publish`。
- 主机端到端测试：`node js/test/host-e2e.mjs`，API key 路径由 `DSH_E2E_KEY_FILE` 指定（默认 `~/.config/dsh/deepseek_api_key`）。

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
tools/      字符串、图标、README 首图（tools/ui/hero.py）、App 内更新清单等脚本
update/     latest.json：App 内更新读取的最新版本清单（docs/RELEASE.md）
docs/       架构说明、引擎契约、交互细节、设计 token、截图
```

</details>

<details>
<summary><b>翻译 / 添加界面语言</b></summary>

`app/src/main/res/values/` 是中文（默认），`values-en/` 是英文：

1. 新建 `app/src/main/res/values-<语言代码>/`，复制 `values-en/` 的 `strings*.xml` 并翻译。
2. 在 `app/src/main/res/xml/locales_config.xml` 加一行 `<locale android:name="<语言代码>" />`。

设置页与 Android 13+ 应用语言都读这份列表，单元测试 `LocalesConfigTest` 校验一致；引擎语言（`DSH_ANDROID_LOCALE`）跟随 App 语言。

</details>

<details>
<summary><b>设计文档</b></summary>

- [安全与风险声明](SECURITY.md) · [架构](docs/ARCHITECTURE.md) · [交互与体验细节](docs/EXPERIENCE.md)
- [引擎契约](docs/ENGINE-CONTRACT.md) · [设计 token](docs/design-tokens.md) · [发布流程](docs/RELEASE.md)

</details>

## 致谢

- [jackwener/DSH-Android](https://github.com/jackwener/DSH-Android)（Apache-2.0）：Android 载体与初始实现
- [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)：agent 引擎
- [Node.js](https://nodejs.org)、[Termux](https://github.com/termux/termux-packages)、[nodejs-mobile](https://github.com/nodejs-mobile/nodejs-mobile)
- [Shizuku](https://github.com/RikkaApps/Shizuku)（Apache-2.0）、[ripgrep](https://github.com/BurntSushi/ripgrep)
- [Apache MINA SSHD](https://mina.apache.org/sshd-project/)（Apache-2.0）、[EdDSA-Java](https://github.com/str4d/ed25519-java)（CC0）：SSH 客户端
- [dsh-llm-service-lite](https://github.com/snnh/dsh-llm-service-lite)（MIT）：第三方模型适配器
- [magpie](https://github.com/yetone/magpie)（MIT）：服务商预设与接入经验

## 声明与许可证

本项目是社区项目，与 DeepSeek 官方无关联，也未获其背书。“DeepSeek”及相关商标归其各自所有者所有。

[Apache License 2.0](LICENSE)。内置第三方组件遵循各自许可证。
