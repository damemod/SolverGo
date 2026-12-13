# ADR: native 预编译产物的自举边界与 librg.so 种子来源

- 状态：Accepted
- 日期：2026-12-13
- 仓：`damemod/SolverGo`（fork of `jackwener/DSH-Android`），分支 `supply-chain-and-release-hardening`
- 关联：`docs/SUPPLY-CHAIN.md`、`supply-chain.lock`、`.github/workflows/build-native.yml`、`tools/fetch-librg.py`

## 1. 背景

`build-native.yml` 在本仓 CI 上从源码构建 Node 24 / JNI / addons 并发布为 `native-node*` prerelease
tarball，供 `native/prebuilt.sh fetch` 消费。其中 `librg.so` 不由本仓构建（`native/README.md:14`
记为上游 ripgrep 的 aarch64 二进制），必须作为已 pin 的种子引入。

## 2. 需要纠正的既有判断（留痕）

### 2.1 曾判断「fork 的 native 源码已与上游分叉，自举会产出新 tag」

**该判断作废。** 一手证据表明它由 Windows 平台差异造成的假象：

| 验证项 | 结果 | 来源 |
|---|---|---|
| 本地用 Git Bash 跑 `bash native/prebuilt.sh key` | `native-node24.22.1-10a6629561` | 实测 |
| 同一份源码按 Linux/GNU 语义复现 key | `native-node24.22.1-c5b68634a6` | `prebuilt.sh:24` 公式 + python 复现 |
| `supply-chain.lock:7` 的 `native_tag` | `native-node24.22.1-c5b68634a6` | lock |
| 上游 release `native-node24.22.1-c5b68634a6` | 存在，tarball digest `sha256:0296ea61…cde76` | GitHub releases API |

根因：`prebuilt.sh:24` 用 `xargs sha256sum | sha256sum` 对 20 个输入求 hash。MSYS/Git Bash 的
`sha256sum` 对含非 ASCII 字节的文件输出 `空格+星号`（` *`，二进制模式），GNU coreutils 输出两空格。
触发文件为 `native/dshnode/main.cc`（15 个高位字节）与 `native/engine-jni/dshengine.cc`（3 个）。

- 两空格 → `c5b68634a6`（与 lock 和上游 tag 一致）
- 星号 → `10a6629561`（本地假象，不是源码差异）

**结论：`native_tag` 不需要改。**

### 2.2 更强的证据：源码同一性是 blob 级的，不是 hash 推断

`git ls-tree` 比对 `HEAD` 与 `upstream/main` 的 20 个 native 输入，blob SHA 逐个相同，例如：

- `native/build.sh` → `a4274626029d408685cf1fe2d5bc81388d833286`
- `native/dshnode/main.cc` → `103e2866b9c4d9f9076c21bebb6f9e33d088b634`
- `native/engine-jni/dshengine.cc` → `5cf505f53fbaf165d1f5c24cb89d2a3293b7d7d1`
- 17 个 `native/patches/node/*.patch` 全部一致

即「hash 相同故推测源码一致」升级为「文件内容级同一」。

## 3. 决策

### 3.1 `librg.so` 的获取改为两条来源、一个校验点

`tools/fetch-librg.py` 成为唯一落位实现：

| 来源 | 触发条件 | 前置校验 |
|---|---|---|
| 已 pin 的 native tarball（默认） | 未传 `--url` | 外层 `native_tarball_sha256`，再从 `arm64-v8a/librg.so` 取成员 |
| 显式 URL（可选） | 传入 `--url` | 无来源信任，直接对该字节求 sha256 |

两条路径最终都必须满足 `lib.librg.so`（`supply-chain.lock:17` = `c14cdb38…386a`）。
**来源不构成信任依据，字节才是**，因此不需要为两条来源写两套判断。

之所以保留 `--url` 而不删除：tarball 名由 `prebuilt.sh key` 决定，而 key 由 native 输入派生。
一旦改动 `build.sh` / `patches` / `engine-jni` / `dshnode`，key 变化后新 tag 尚无 release，
「从已 pin tarball 提取」会在最需要重建时形成循环依赖。`librg_url` 因此降级为**可选**，而非移除。

### 3.2 为什么从 tarball 提取是成立的

`prebuilt.sh:43` 把 JNI 目录里的 `librg.so` 拷进暂存目录，`prebuilt.sh:44` 再把它并入
`SHA256SUMS`。因此已发布的 tarball 内本来就带一份被 SHA256SUMS 覆盖的副本，
`lib.librg.so` 与 tarball 内该成员一致已实测确认（`ALL_MEMBERS_MATCH_LOCK=True`）。

### 3.3 失败语义

- 缺 pin（`lib.librg.so` / `native_tarball_sha256` / `native_tag`）：报错，不跳过。
- 外层 tarball sha 不符：在读取任何成员前拒绝。
- 成员非普通文件（符号链接/硬链接）：拒绝，不跟随。
- 任何失败：不留下 `librg.so`，暂存文件删除，已有正确文件不被破坏。

## 4. 验证（一手运行，2026-12-13）

命令与结果可重跑：

```
python tools/test_fetch_librg.py          # 20 tests, OK
python tools/fetch-librg.py --out <dir> --tarball <real tarball>
                                          # pin OK c14cdb38…386a，字节与 lock:17 一致
python tools/verify-supply-chain.py       # SUPPLY-CHAIN OK: 23 patches, engine 0.2.2-rc.5
python tools/verify-supply-chain.py --tarball <real tarball>   # SUPPLY-CHAIN OK
```

真实产物探针（`C:\work\.tmp\librg_neg_probe.py`，逐次只改一个变量，7/7 符合预期）：

| 探针 | 期望 | 结果 |
|---|---|---|
| 真实 lock + 真实 tarball | pass | pass |
| 外层 pin 篡改 | fail | fail |
| `lib.librg.so` 篡改 | fail | fail |
| `lib.librg.so` 缺失 | fail | fail |
| 外层 pin 缺失 | fail | fail |
| 真实 lock + 被改一个字节的同结构归档 | fail | fail |
| 真实 lock + 不存在的 tarball | fail | fail |

## 5. 残余风险与未验证项

1. **librg.so 来源级不可一手证实。** 「参考 termux」是转述；ripgrep 官方无 Android 包，
   Termux 索引未核实。当前信任为 TOFU：`lock:17` pin + tarball 内副本 + 静态链接无 `DT_NEEDED`。
   字节级可信，来源级标记为未证实，**不得**写成事实。
2. **自产并非 100% 自产。** 7 个 `.so` 中 `librg.so` 的字节来源仍是 `jackwener/DSH-Android`
   的 release。准确表述是「自托管 release + 一个字节来源外部的已 pin 种子」。
3. **tarball sha 会随重建变化。** `prebuilt.sh:49-52` 明示 tar/gzip 的 mtime 会改变字节流，
   重建后必须走 `bump-supply-chain.yml` 重算 `native_tarball_sha256`，人工审核合并。
4. **`build-native.yml` 的 arm64 runner / clang19 / NDK r29 组合未经 CI 实跑**，
   仍属未验证假设，需首次真实触发确认。
5. **未做远程写。** 本次改动仅在本地工作区，未 commit / 未 push。

## 6. 可重跑命令

```
git -C <repo> status --short
git -C <repo> ls-tree -r upstream/main -- native/build.sh native/patches native/engine-jni native/dshnode
python tools/test_fetch_librg.py
python tools/verify-supply-chain.py
```
