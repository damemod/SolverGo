# 供应链输入完整性

构建依赖几类外部输入：native 预编译库、引擎 npm 包、我方补丁、GitHub Actions。`supply-chain.lock`
集中记录了这些输入的哈希，CI 在构建前校验它们与仓库内记录一致；任一不符即停止构建。

## 锁定的输入

`supply-chain.lock` 由 `tools/gen-supply-chain-lock.py` 生成，记录：

- `native_tag` / `native_tarball_sha256`：native 预编译库的 release 标签与归档哈希
- `lib.*`：归档内每个 `.so` 的哈希（来源为归档内 `SHA256SUMS`，并与本地解包结果交叉核对）
- `engine_dsh_version` / `engine_dsh_integrity`：引擎 dsh 版本与 npm integrity（来自 `js/engine/package-lock.json`）
- `patch.*`：每个 `js/patches/*.patch` 的哈希

## CI 门禁

`build-release.yml` 在构建前执行：

1. `python3 tools/verify-supply-chain.py`：校验树内输入（补丁、引擎锁文件、已解包的 native 库）
2. `native/prebuilt.sh fetch`：下载 native 归档后，先按 `native_tarball_sha256` 校验，再解包
3. 单元测试门禁：`./gradlew testDebugUnitTest`

缓存 key 含 `supply-chain.lock` 等输入文件的哈希；恢复缓存后门禁仍会执行，缓存内容与锁不符会被拦截。

GitHub Actions 均以 commit SHA 固定，避免可变 tag 指向意外变更。

## 一键更新（重算锁）

上游 native / 引擎 / 补丁更新后：

1. 在 Actions 运行 **「一键重算供应链锁」**（`bump-supply-chain.yml`），必要时传入 `native_tag`（留空则由
   `native/prebuilt.sh key` 从当前源码计算）。
2. 该 workflow 下载新归档、重算 `supply-chain.lock`、校验、开一个 PR 展示 diff。它不自动合并。
3. 手动审阅 PR 中的 diff 后合并。合并后门禁按新值执行。

本地等价命令（已下载归档时）：

```bash
python3 tools/gen-supply-chain-lock.py --tarball toolchains/tmp/<native-tag>.tar.gz
python3 tools/verify-supply-chain.py --tarball toolchains/tmp/<native-tag>.tar.gz
```

## 首次取值说明

锁中的 native 归档哈希来自官方 release，并与本地已解包的 `.so` 交叉核对后写入。门禁保证后续构建
与已记录的值一致；首次取值本身的核对过程记录在 `docs/SUPPLY-CHAIN.md` 的更新记录中。

## 逃生口

`native/prebuilt.sh` 支持 `SKIP_PIN=1` 跳过 native 归档校验，仅用于有意更新 pin 的本地操作；CI 不设置它。

## librg.so 的种子来源

`librg.so` 是上游 ripgrep 的 aarch64 二进制，本仓不构建（`native/README.md:14`），作为已 pin
的种子引入。落位与校验统一由 `tools/fetch-librg.py` 实现：

- 默认：从 `native_tag` 指向的归档提取 `arm64-v8a/librg.so`，归档外层先按 `native_tarball_sha256`
  校验。该副本本就在归档内（`prebuilt.sh:43-44` 把它并入 `SHA256SUMS`）。
- 可选：`--url` 指定上游二进制，走同一个 `lib.librg.so` pin 校验。

两条来源共用同一校验点：来源不构成信任依据，字节才是。之所以保留 `--url`，是因为归档名由
`prebuilt.sh key` 从 native 输入派生；改动 native 输入后新 tag 尚无 release，此时只有 URL 能打破
「重建需要已有产物」的循环依赖。决策与未验证项见
`docs/ADR-native-bootstrap-and-librg-seed.md`。

CI 探针：`python tools/test_fetch_librg.py`（不联网，覆盖 fail-closed、缺 pin、被篡改归档、
符号链接成员、成功路径原子性，以及 workflow 接线不重复实现该逻辑）。

