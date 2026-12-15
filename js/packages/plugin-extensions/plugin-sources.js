// 本地安装源的稳定性与生命周期。
//
// 背景（pnpm file: 契约，已实测）：pnpm 把 `file:` 写进 lockfile，node_modules 重建时
// 必须重新读原 tgz；即使 store 里已有内容也不能替代。Android 侧曾把 SAF 选中的文件放到
// context.cacheDir/ext-staging（易失），一旦 cache 被清，整 profile 的 pnpm install 失败，
// 连累所有 npm 源插件且 remove 也走 pnpm 同样失败 —— 只能重装 App。
//
// 本模块提供：
//  - stableSourcePath：把 tgz 以 内容hash 命名放到稳定目录（DSH_HOME/plugin-sources）；
//  - pruneSources：删除不再被任何 profile lockfile 引用的 tgz（避免稳定目录无限堆积）；
//  - stripBrokenFileRefs：启动时剔除 file: 源已消失的依赖，让存量卡死的 profile 自愈。

import { createHash } from 'node:crypto'
import { readdirSync, readFileSync, writeFileSync, existsSync, unlinkSync } from 'node:fs'
import { basename, isAbsolute, join, resolve } from 'node:path'

const safe = s => String(s ?? 'plugin').replace(/[^A-Za-z0-9._-]+/g, '-').replace(/^[-.]+|[-.]+$/g, '') || 'plugin'

/** 稳定源路径：`--.tgz`，内容寻址，同名不同内容不互相覆盖。 */
export function stableSourcePath(sourceDir, name, version, bytes) {
  const digest = createHash('sha256').update(bytes).digest('hex').slice(0, 12)
  return join(sourceDir, `${safe(name)}-${safe(version)}-${digest}.tgz`)
}

/** 收集 profile 目录中所有被引用的 file: 源绝对路径（package.json + pnpm-lock.yaml）。 */
function referencedSources(profileDirs) {
  const refs = new Set()
  for (const dir of profileDirs) {
    for (const file of ['package.json', 'pnpm-lock.yaml']) {
      let text
      try { text = readFileSync(join(dir, file), 'utf8') } catch { continue }
      // 匹配 file:/abs/path/xxx.tgz（package.json）与 tarball: file:../relative（lockfile 中相对 profile）
      for (const m of text.matchAll(/file:([^\s"'`]+)/g)) {
        let p = m[1].replace(/^(?:file:)+/, '')
        // package.json 是 JSON 文本，Windows 路径的反斜杠会被写成 \\，需还原成单个 \；
        // pnpm 也会把路径中的空格等编码成 %xx，一并还原；还原失败就按字面保留。
        try { p = decodeURIComponent(p) } catch { /* 保留字面 */ }
        p = p.replace(/\\\\/g, '\\')
        if (!p.endsWith('.tgz') && !p.endsWith('.tar.gz') && !p.endsWith('.tar')) continue
        // 统一归一为绝对路径（resolve 按平台处理分隔符），与 pruneSources 的比对口径一致
        refs.add(resolve(p))
        // lockfile 里的相对路径以 profile 为基准；Windows 盘符路径 isAbsolute 已为真，不再拼接
        if (!isAbsolute(p)) refs.add(resolve(dir, p))
      }
    }
  }
  return refs
}

/**
 * 删除 sourceDir 中不再被任何 profile 引用的 tgz。返回被删文件名数组。
 * 只处理 .tgz/.tar.gz/.tar，绝不碰其它文件。
 */
export function pruneSources(sourceDir, profileDirs) {
  let files = []
  try { files = readdirSync(sourceDir) } catch { return [] }
  const refs = referencedSources(profileDirs)
  const removed = []
  for (const f of files) {
    if (!/\.(tgz|tar\.gz|tar)$/i.test(f)) continue
    const full = join(sourceDir, f)
    // 用 resolve 归一后再比，避免 Windows 上分隔符（\ vs /）不一致导致的误删
    if (refs.has(resolve(full))) continue
    try { unlinkSync(full); removed.push(f) } catch { /* 删除失败不影响主流程 */ }
  }
  return removed
}

/**
 * 剔除 profile 中 file: 源已消失的依赖（package.json + pnpm-lock.yaml）。
 * 只动 file: 且文件不存在的依赖，npm/URL 依赖一概不碰。返回被剔除的依赖名数组。
 * 注意：不删除 node_modules 里的文件——插件本体仍在，只是不再被坏 file: 依赖拖累。
 */
export function stripBrokenFileRefs(profileDir) {
  let manifest
  try { manifest = JSON.parse(readFileSync(join(profileDir, 'package.json'), 'utf8')) } catch { return [] }
  const stripped = []
  // 三个字段里都可能带 file: 依赖（devDependencies/optionalDependencies 同样会卡 install）；
  // 与 referencedSources 一致，路径先做 URL 解码再判存在，避免 %20 等被误判为死引用
  for (const field of ['dependencies', 'optionalDependencies', 'devDependencies']) {
    const deps = manifest[field]
    if (deps === undefined || typeof deps !== 'object') continue
    for (const [name, spec] of Object.entries(deps)) {
      if (typeof spec !== 'string' || !spec.startsWith('file:')) continue
      let raw = spec.slice(5)
      try { raw = decodeURIComponent(raw) } catch { /* 保留字面 */ }
      const abs = isAbsolute(raw) ? resolve(raw) : resolve(profileDir, raw)
      if (existsSync(abs)) continue
      delete deps[name]
      stripped.push(name)
    }
  }
  if (stripped.length === 0) return []
  try { writeFileSync(join(profileDir, 'package.json'), JSON.stringify(manifest, null, 2) + '\n') } catch { return [] }
  // lockfile 里删掉对应的依赖块（尽力而为；删不干净时 pnpm 下次 install 会重写）。
  // 原实现在 packages/snapshots 里只匹配 `名字@版本:` 键，而 file: 依赖的键是
  // `file:路径:`（没有 @ 版本段），导致死 file: 块残留，pnpm 重装依然失败、自愈失效；
  // 改为按 YAML 块整体删除所有"文件已消失"的 file: 键（importers / packages / snapshots）。
  try {
    const lf = join(profileDir, 'pnpm-lock.yaml')
    let text = readFileSync(lf, 'utf8')
    // 收集 lock 中所有文件已消失的 file: 路径（importers 条目、packages keys、snapshots keys 都要删）
    const dead = new Set()
    for (const m of text.matchAll(/file:([^\s"'`]+)/g)) {
      let p = m[1].replace(/^(?:file:)+/, '')
      try { p = decodeURIComponent(p) } catch { /* 保留字面 */ }
      if (!/\.(tgz|tar\.gz|tar)$/i.test(p)) continue
      const abs = isAbsolute(p) ? resolve(p) : resolve(profileDir, p)
      if (!existsSync(abs)) dead.add(m[1])
    }
    const keys = new Set([...stripped, ...dead, ...[...dead].map(d => `file:${d}`)])
    text = dropLockBlocks(text, keys)
    writeFileSync(lf, text)
  } catch { /* lockfile 处理失败不阻断 package.json 的修复 */ }
  return stripped
}

/** 删除 pnpm-lock 中 key 在 [keys] 里的 YAML 块：key 行 + 其后所有缩进更深的行；块内空行一并吞掉。 */
function lockKey(body) {
  // Pnpm 会把空 map 写成 `key: {}`（packages/snapshots 常见），先剥掉再比对。
  let s = body.replace(/\s*\{\s*\}\s*$/, '').trim()
  if (s.endsWith(':')) s = s.slice(0, -1)
  return s
}

function dropLockBlocks(text, keys) {
  if (keys.size === 0) return text
  const lines = text.split('\n')
  const out = []
  let skipIndent = -1
  for (const line of lines) {
    const indent = (/^\s*/.exec(line)?.[0] ?? '').replace(/\t/g, '  ').length
    const body = line.trim()
    const depth = body === '' ? Infinity : indent
    if (skipIndent >= 0) {
      if (depth > skipIndent) continue
      skipIndent = -1
    }
    if (body !== '' && keys.has(lockKey(body))) {
      skipIndent = indent
      continue
    }
    out.push(line)
  }
  return out.join('\n')
}