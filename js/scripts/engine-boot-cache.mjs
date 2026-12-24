#!/usr/bin/env node
// Build the boot caches of an engine stage (js patches 30-34):
//   android-installation-scope.json  the installation package scope the runtime resolver would
//                                    otherwise walk (every package.json + realpath) on each boot;
//   android-patch-cache.json + files parsed bundle patch lists, keyed by the SHA-256 of the YAML
//                                    text, so a boot need not parse the shipped bundle patches.
// Both are plain engine-tree files (covered by the engine digest), read only when present and
// always validated by the engine before use; a missing or stale cache falls back to the full walk
// or the YAML parse. Usage: node engine-boot-cache.mjs <engine stage directory>
import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, realpathSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { dirname, isAbsolute, join, relative, resolve, sep } from 'node:path'
import { pathToFileURL } from 'node:url'
import { isDeepStrictEqual } from 'node:util'

const stage = resolve(process.argv[2] ?? '')
if (!existsSync(join(stage, 'node_modules/@deepseek-ai/dsh-app-boot/lib/index.js')) || !existsSync(join(stage, 'node_modules/@deepseek-ai/dsh-official-bundles/lib/index.js'))) {
  console.error('usage: node engine-boot-cache.mjs <engine stage directory>')
  process.exit(1)
}
// The caches describe the checked-in tree, never a previous run's environment.
delete process.env.DSH_ANDROID_INSTALLATION_SCOPE
delete process.env.DSH_ANDROID_PATCH_CACHE

const root = realpathSync(stage)
const installAnchor = join(stage, 'node_modules/@deepseek-ai/dsh/package.json')
const appBoot = await import(pathToFileURL(join(stage, 'node_modules/@deepseek-ai/dsh-app-boot/lib/index.js')).href)
const { PROFILE_TEMPLATES } = await import(pathToFileURL(join(stage, 'node_modules/@deepseek-ai/dsh-official-bundles/lib/index.js')).href)

const rel = (path) => {
  const value = relative(root, realpathSync(path)).split(sep).join('/')
  if (value === '' || (value !== '..' && !value.startsWith('../') && !isAbsolute(value))) return value
  throw new Error(`path outside the engine tree: ${path}`)
}

// 1. installation scope
const resolution = await appBoot.createRuntimeResolution({ installAnchor, home: stage })
const packages = resolution.entries.filter(entry => entry.scope === 'installation').map(entry => ({
  name: entry.name,
  dir: rel(entry.packageDir),
  version: String(entry.version ?? ''),
  declarer: rel(entry.declarer),
}))
writeFileSync(join(stage, 'android-installation-scope.json'), JSON.stringify({ version: 1, packages }) + '\n')

// 2. parsed patch lists of the bundles the android profile stacks
const template = PROFILE_TEMPLATES.android
if (!Array.isArray(template?.bundles) || template.bundles.length === 0) throw new Error('official bundles carry no android profile template (js patch 07 missing?)')
function packageDir(name) {
  const direct = join(stage, 'node_modules', name)
  if (existsSync(join(direct, 'package.json'))) return direct
  for (const search of createRequire(installAnchor).resolve.paths(name) ?? []) {
    const candidate = join(search, name)
    if (existsSync(join(candidate, 'package.json'))) return candidate
  }
  throw new Error(`bundle ${name} is not installed in the engine tree`)
}
function assertAbsoluteInsertedNames(patches, file) {
  const names = []
  const visit = (entry) => {
    if (typeof entry?.name === 'string') names.push(entry.name)
    if (entry?.group && Array.isArray(entry.config)) entry.config.forEach(visit)
  }
  for (const patch of patches) patch.insert?.forEach(visit)
  for (const name of names) {
    if (isAbsolute(name) || name.startsWith('./') || name.startsWith('../')) {
      throw new Error(`relative plugin name ${JSON.stringify(name)} in ${file} is anchored at runtime, not build time`)
    }
  }
}
const cacheDir = join(stage, 'android-patch-cache')
mkdirSync(cacheDir, { recursive: true })
const files = {}
let cached = 0
for (const name of template.bundles) {
  const dir = packageDir(name)
  const manifest = JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8'))
  if (manifest.dsh?.bundle === undefined) throw new Error(`bundle ${name} declares no dsh.bundle`)
  for (const file of appBoot.bundlePatchPaths(dir, manifest.dsh.bundle)) {
    try {
      const content = readFileSync(file, 'utf8')
      const digest = createHash('sha256').update(content).digest('hex')
      if (files[digest] !== undefined) continue
      const parsed = appBoot.loadOverlayPatches('build', file)
      assertAbsoluteInsertedNames(parsed, file)
      // JSON must round-trip exactly, or a boot would see a different patch tree than the YAML parse.
      const roundTrip = JSON.parse(JSON.stringify(parsed))
      if (!isDeepStrictEqual(roundTrip, parsed)) throw new Error('patch list is not JSON-representable')
      const cacheFile = join(cacheDir, digest + '.json')
      writeFileSync(cacheFile, JSON.stringify(roundTrip) + '\n')
      files[digest] = rel(cacheFile)
      cached += 1
    } catch (error) {
      // The cache is optional: a patch the cache cannot represent is parsed from YAML at boot.
      console.warn(`[engine-boot-cache] not caching ${file}: ${error?.message ?? error}`)
    }
  }
}
writeFileSync(join(stage, 'android-patch-cache.json'), JSON.stringify({ version: 1, files }) + '\n')
console.log(`wrote installation scope (${packages.length} packages) and ${cached} parsed patch lists`)
