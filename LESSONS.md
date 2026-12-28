<!-- reviewed-through: cec8490 (2026-12-13 11:24 +0800) -->
# Lessons from Merged Work

记录返工、漏修兄弟端、集成回退、契约漂移、薄弱验证或踩坑根治暴露的**共性缺陷模式**。改代码与提交前双层自查必对照本文，日常根治同类隐患时同次按契约沉淀（**勿改首行 `reviewed-through` 游标**，仅 lessons 批量复盘推进）；静态架构与协议事实记 `docs/`、`js/README.md`、`native/README.md`，不入本文。

- **条目契约**：`**可证伪规则**` → 根因与具体证据（提交 SHA 或同次修复涉及的文件/符号） → `Seen N× (YYYY-MM-DD, ...)`（按独立自然日计数；命中已有规则则补证据并加日期）。
- **3× 晋升闭环（防膨胀）**：满 **3 个自然日**（或写下后再次重犯）在同次提交晋升——**只允许**把防真实崩溃、数据损坏、打包遗漏或跨端契约断裂的规则下沉进快速确定性守卫（`app/src/test/`、`js/test/`、`js/build-engine.sh` verify）；无法静态/单测拦截的提炼进 `AGENTS.md`，随后收缩进文末 `## 已晋升` 单行归档；活跃区保持 ≤ 200 行。

## App ↔ Engine 契约与上游补丁

**跨 Kotlin ↔ JS 新增或修改 SDK/桥接方法时，必在同次提交补齐能力元数据透传、契约文档对应章节（校验无悬空引用）与真实引擎端到端测试。**
- `#97` 接入 `android/models/list` 初版（`30ce806`）漏透传 `inputModalities` 且未写入 `docs/ENGINE-CONTRACT.md`（代码引用了不存在的 `§A2`），随后在 `cafbb61` 补齐能力透传、契约 §2 与 `js/test/session-model-engine.test.mjs` 真实引擎测试。
- Seen 1× (2026-12-01).

**升级上游 `dsh` 或改动 `js/patches/` 后，必跑通 `js/build-engine.sh`（零 fuzz 检验）及全部受影响的 `DSH_STAGE_NM` 引擎测试，不可仅凭局部单测放行。**
- 升级 `dsh 0.2.2-rc.5`（`37d8b7b`）后接连补修代理直连回退（`c420bcd`）、`dsh-fs-local` 硬链复制回退与补丁零 fuzz 对齐（`6af53d3`）、过滤 `0.2.2` 新增的 web-search 请求记录（`e490359`），以及禁止对应用外部目录 `fsync`（`ec7571c`，`#99`）。
- 升级 `dsh 0.3.0-rc.5`（`#120`）时会话测试全绿，但 dsh 已把系统提示改为每节一个文本块、分隔符交给适配器，vendored 适配器直接拼接，各节首尾粘连；检查引擎发出的真实请求体才发现（patch 27）。升级后必须比对新旧引擎的实际模型请求，不能只看回复正常。
- Seen 3× (2026-11-24, 2026-12-13, 2026-12-24).

**第三方模型网关兼容改动必按厂商/协议精确限定作用域并以真实响应字节 fixture（`js/test/fixtures/gateways/`）锁定，解析异常绝不可伪装为可重试的 `TRANSPORT` 网络错误。**
- 网关每帧返回 `"usage": null` 曾被 `classifyTransport` 误归为 `TRANSPORT` 重试 ~25s 报断网（patch 16）；OpenAI Responses 推理模型续轮缺 `encrypted_content` 报错（`9df3914`，patch 23）。所有非 Android 专属适配补丁须同步登记 `js/patches/UPSTREAM.md`。
- Seen 1× (2026-11-23).

## Android UI、交互与运行时

**修复单处输入/焦点/返回栈控件缺陷时，必核对全仓兄弟控件（如 `Composer` 与共享 `DInput`、WebView 弹窗与主页面）并一次性收敛。**
- `#90` 修复硬件键盘方向键误切焦点时，`924a1ed` 仅改了 `Composer`，同日又在 `8cc43ef` 把设置/搜索/弹窗共用的 `DInput`（57 处调用点）同步迁至 `TextFieldState`；`#49` 登录页弹窗与网页历史返回栈亦分两轮才收口为单处理器（`333e73b` → `7c094e9`）。
- Seen 2× (2026-11-03, 2026-11-28).

**引擎兼容模式与崩溃恢复策略改动必须覆盖所有真实崩溃记录来源，且不得误伤附件处理等 Wasm 必需能力。**
- `#66` 初版兼容模式（`a85df2b`）在禁用 JIT 时影响了 Wasm 附件路径且漏计部分崩溃记录，随后在 `e69ff1a` 修正为保留 WebAssembly 并计入全部崩溃记录，由 `EngineNodeOptionsTest` 锁定；发版前复查再补齐启动阶段崩溃收集、重试前等待 `collectExits()` 及单短横/下划线 V8 别名（`-jitless`/`--no_expose_wasm`）拦截。
- Seen 2× (2026-12-13, 2026-12-14).

**在 `compileSdk 37` / `minSdk 29` 下严禁裸用 Android API 33+ 才加入的 JDK 10/11 标准库 API（`BigInteger.TWO`、`ByteArrayOutputStream.toString(Charset)`、`InputStream.readNBytes(Int)`），必用 API 29 安全替代。**
- 发版前全仓复查同批检出 3 处会在 Android 10–12 运行时抛 `NoSuchFieldError`/`NoSuchMethodError` 的高 API 误用：`Spake2.kt`（`BigInteger.TWO`）、`RemoteLaunch.kt`（`ByteArrayOutputStream.toString(Charsets.UTF_8)`）、`RemoteUi.kt`（`InputStream.readNBytes(65536)`）。
- Seen 1× (2026-12-14).

**凡拼接 Shell 命令、处理外部 URI/Intent、或对外暴露本地目录（SAF / 技能目录）时，必先做严格白名单/规范路径校验且禁用跟随符号链接的递归文件操作。**
- 发版前复查在 4 个跨边界入口检出同类隐患：`SystemTools.kt` `setting_get`/`setting_put` 未校验 namespace/key 且未引用 value（`uid 2000` 命令注入）、`SignInRouting.kt` 未拦截 `file:`/`content:`/`android-app:` 及非法 `package`、`WorkspaceProvider.kt` 递归删除/复制跟随目录内符号链接、`plugin-extensions/index.js` `agentsSkillDir` 未做 `path.resolve` 越界校验。
- Seen 1× (2026-12-14).

**高频流式增量必须与持久日志状态隔离，且贴底不得与手势/回弹争抢；`js/packages/*` 新增文件必须登记 `package.json#files` 并由 CI 守卫拦截。**
- 流式预览曾挂在 `SessionLive.liveDraft`，每个增量触发整份 `SessionLive` 发射与全量对话重组；改为独立 `StateFlow` 并在 `LiveAssistantPreview` 内局部收集，`MutableSharedFlow` 内容修订信号驱动贴底，不触发列表重组。
- `TailFollow` 曾反复尝试回弹时钟与手指/滚动状态反馈环（36b86bf、9a06bac），f6888f7 收敛为单一 `following` + 内容驱动 `requestScrollToItem`；再次加回 `interacting`/`settleUntil` 属于重复修复并已撤回。真机对照显示卡顿只发生在滑过头后的固定时长内、与内容无关，根因是平台 `AndroidEdgeEffectOverscrollEffect` 的 `onAbsorb` 回弹动画接管手势；选择以 `LocalOverscrollFactory provides null` 关闭两处列表的 q弹，消除手势锁且保持 TailFollow 单一状态与代码整洁，不在 TailFollow 或预览层叠守卫。
- 指针按下只应暂停贴底（`held`），不能直接 `stopFollowing`：点开工具/思考行或在底部上滑都会被误判成用户接管；只有真正向旧消息方向拖离（`dy > touchSlop && canScrollBackward`）才停止跟随。折叠/展开会改变项高度，尺寸修订必须覆盖所有轮次项（而不只是最后一项），否则流式底部会因旧项折叠被甩走。实时预览的思考固定为一行（结算后折叠思考行等高），避免正文开始时整段思考消失造成回缩；增量合批选 40 ms（约 25 fps）而非 20/80 ms，减少重排但不跳跃。
- Q-27 新增 `quarantine.js` 漏登记 `plugin-guard/package.json#files`，engine.zip 缺文件导致 `android-guard` 加载失败、`android/session/permission` 必现失败；`js/test/package-files.test.mjs` 已晋升为 CI 门禁。2026-12-27 再次命中：`plugin-extensions/inventory.js` 被 `index.js:29` 导入却漏登记 `package.json#files`/`exports`，会让 `android/ext/pluginInventory/list` 在打包引擎里必现失败；提交前必须跑全套 `node --test js/test/*.test.mjs`，不能只跑单个测试文件。
- Seen 2× (2026-12-23, 2026-12-27).

**引擎启动后的首个模型目录回答可能早于插件适配器注册：首个回答必须保留已知 provider/model，菜单打开的刷新才权威；模型目录/推理档位刷新要串行。**
- `EngineCatalog.merge` + `EngineManager.refreshCatalog` 首答 `keepMissing`；否则首次启动时插件模型会短暂消失，`SessionModels.resolve` 回退并显示 composer 的模型不可用提示，随后又恢复，整块界面上下抖动。`deepseekProvider()` / `quarantineRoute` 修复双模型隔离显式选择 DeepSeek（`provider == ""`）时把空 provider 发给引擎必失败，以及默认跟随 DeepSeek 账号路由。
- Q-27② 隔离调用还会因 `withTimeout` 的 `TimeoutCancellationException` 被通用 `CancellationException` 重新抛出而变成“cancelled”而非 `quarantine_failed`；单独捕获并按 `quarantine_failed` 返回。
- Seen 1× (2026-12-23).

## 打包、发布与多会话集成

**构建正式发布 APK 与 `update/latest.json` 时，`-Pdsh.engineOut` 必指向纯净输出目录，严禁夹带 `engine-build` 等构建中间产物，且必经 `make-update-manifest.py --expect-signer` 校验。**
- `v0.3.9` 首次发布（`503ed3e`、`e070891`）误把构建中间目录打进 APK，被迫重编并重推 `update/latest.json`（`2161b5f`）。
- Seen 1× (2026-11-03).

## 已晋升（门禁 / AGENTS.md）

## 审批、污化与设备读屏

**新增或改名工具时必同批更新 `ToolSources.UNTRUSTED_TOOLS` 与 `ToolSourcesClassificationTest` 冻结清单，禁止把静态清单降格为纯展示元数据。**
- `ToolSources.kt:57` 的 `if (!isUntrusted(tool)) return false` 让静态白名单成为结果驱动污化判定的前置闸门，漏标即 fail-open；`Slots.kt:576` 曾无参调用含 `%1$s` 的 `why_untrusted` 导致运行期 `MissingFormatArgumentException`；`22e04cb` 补齐原因参数与冻结 73 工具分类守卫。
- Seen 1× (2026-12-28).

**审批与状态提醒路径禁止抢占前台 Activity 或打断输入；非交互提醒走通知栏/悬浮窗内嵌，交互前必须保留当前输入焦点。**
- `DshUi.kt` 的 `startActivity` 会把用户从前台应用拉出并打断输入，是「弹卡顶掉输入」「点悬浮窗被弹回 App」的共同根因；`22e04cb` 在 `NotificationApproval.allowsQuickAnswer`、`QuickActivity.kt` 与 `FloatingBallService.showQuickPanel` 收敛，并由 `TypingOcclusionTest` 锁定。
- Seen 1× (2026-12-28).

**来自外部内容或自由文本审批理由的摘要只能内存渲染，禁止落盘、写入审计或参与放行判定；结构化决策只用受控枚举与工具结果驱动信号。**
- `MemoryLogic.kt:242-267` 的 `denialEpisode` 丢弃引擎/模型自由文本 `reason`，只存受控枚举；`SessionStore.kt:393-423` 的 `untrustedSummaries` 仅内存级，随本轮与 `clearUntrusted` 清零；`22e04cb` 由 `ApprovalExplanation.kt:55` 渲染摘要。
- Seen 1× (2026-12-28).

**涉及多 display 的 shell 输出解析禁止依赖压缩格式；必显式按 display id 选定唯一窗口，并在点击前校验节点身份与界面未变更。**
- `ShellUiReader.kt:211-212` 的 `--compressed` 把多 display 压为单行，导致设备侧 line-address sed 无法唯一选定 display（报 `multiple displays; refusing to use the dump`）；`22e04cb` 移除该参数并在 `AgentScreen.kt:159-181`、`ScreenTools.kt:650-653` 绑定 display 与点击前身份校验（`screen_changed`）。
- Seen 1× (2026-12-28).

**授权按钮的签发谓词、会话授权的消费谓词与风险分级必须同源；分级只进展示不进决策等于没有分级。**
- `SessionStore.kt:1771` 曾仅按 `ApprovalEligibility.canDelegate` 显示「始终允许」并写 `allow-session` 审计，而 `PermissionGate.kt:58` 消费时另要求 `!outward && !needsExplicitCard`，造成外发/自动化写出现永无效的幽灵授权；`ScreenTargetPolicy.Level.DANGEROUS` 同样只进卡片展示、不进 `ApprovalPolicy.presetAutoAllows`，Full 档点击 send/delete 类节点 0 卡。收敛为 `ApprovalContext.canGrantSession` 单一谓词并让 `DANGEROUS` 进入 `presetOnce` 与授权门，由 `ApprovalContextTest` 锁定。
- Seen 1× (2026-12-28).

**fail-closed 前置探针只能约束有副作用的调用；通知栏快答必须绑定前台应用与时效，且审批提示须避让输入。**
- `ApprovalContext.kt:89` 原把 `preflightVerifiable=false` 一律判 `unverifiable`，无探针的只读 `adb_op` 因此退化为逐次弹卡；`SessionStore.awaitCard` 立即弹通知、快答无前台/TTL 绑定，用户打字或在其他 App 时仍被拉回审批。收敛为 `risk == read && !outward` 不适用 `unverifiable`、800ms 防抖且 `DshUi.isUserTyping` 时不发通知、快答绑定前台包 + 10 分钟 TTL 消费即销毁 + `setAuthenticationRequired(true)`；由 `ApprovalContextTest` 锁定。
- Seen 1× (2026-12-28).

- **所有页面返回交由 `NavHost` 接管，`BackHandler` 仅允许用于白名单内的瞬态浮层** → `BackHandlerAllowlistTest`（`app/src/test/java/io/github/jackwener/dsh/nav/BackHandlerAllowlistTest.kt`）。
- **已发布 Room 版本升级必提供原地 `Migration`，禁止静默清空用户会话** → `MigrationTest`（`app/src/test/java/io/github/jackwener/dsh/core/data/MigrationTest.kt`）+ `AGENTS.md` #3。
- **所有已发语言必在 `locales_config.xml` 登记且与默认 `values/strings*.xml` 保持 key 与占位符完全一致，非中文语种禁残留中文**（`e6a4e9d`、`ae15320`）→ `LocalesConfigTest` + `StringsParityTest`（`app/src/test/java/io/github/jackwener/dsh/core/platform/`）。
- **`js/packages/*` 的全部源码文件、入口导出与包目录必与 `package.json#files`、`engines.dsh` 及 `js/build-engine.sh` 的 `OUR_PKGS` 完全同步**（`6107d79` 漏打包 `engine-models.js`）→ `js/test/package-files.test.mjs`。
