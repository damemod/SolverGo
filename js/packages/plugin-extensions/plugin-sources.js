// 本地安装源的稳定性与生命周期。
//
// 背景（pnpm file: 契约，已实测）：pnpm 把 `file:<tgz>` 写进 lockfile，node_modules 重建时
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
import { basename, join } from 'node:path'

const safe = s => String(s ?? 'plugin').replace(/[^A-Za-z0-9._-]+/g, '-').replace(/^[-.]+|[-.]+$/g, '') || 'plugin'

/** 稳定源路径：`<safe name>-<version>-<sha12>.tgz`，内容寻址，同名不同内容不互相覆盖。 */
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
        const p = m[1].replace(/^(?:file:)+/, '')
        if (!p.endsWith('.tgz') && !p.endsWith('.tar.gz') && !p.endsWith('.tar')) continue
        refs.add(p)
        // lockfile 里的相对路径以 profile 为基准
        if (!p.startsWith('/')) refs.add(join(dir, p))
        else refs.add(p)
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
    if (refs.has(full) || refs.has(f)) continue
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
  const deps = manifest.dependencies ?? {}
  const stripped = []
  for (const [name, spec] of Object.entries(deps)) {
    if (typeof spec !== 'string' || !spec.startsWith('file:')) continue
    const path = spec.slice(5)
    if (path.startsWith('/') ? existsSync(path) : existsSync(join(profileDir, path))) continue
    delete deps[name]
    stripped.push(name)
  }
  if (stripped.length === 0) return []
  try { writeFileSync(join(profileDir, 'package.json'), JSON.stringify(manifest, null, 2) + '\n') } catch { return [] }
  // lockfile 里删掉对应的依赖块（尽力而为；删不干净时 pnpm 下次 install 会重写）。
  try {
    const lf = join(profileDir, 'pnpm-lock.yaml')
    let text = readFileSync(lf, 'utf8')
    for (const name of stripped) {
      // 删除 importers 下的 specifier/version 两行（缩进 4/6 空格的 YAML 块）
      const esc = name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
      text = text.replace(new RegExp(`(^\\s{4}${esc}:\\n(?:\\s{6}.*\\n)*)`, 'gm'), '')
      text = text.replace(new RegExp(`(^\\s{2}${esc}@[^\\n]*:\\n(?:\\s{4}.*\\n)*)`, 'gm'), '')
    }
    writeFileSync(lf, text)
  } catch { /* lockfile 处理失败不阻断 package.json 的修复 */ }
  return stripped
}
