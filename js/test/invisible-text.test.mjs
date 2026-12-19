// A3: invisible Unicode code points are stripped before text reaches the model and on the
// approval card; the same code-point set is shared with the Kotlin side (InvisibleText.kt).
//   node --test js/test/invisible-text.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { stripInvisible } from '../packages/plugin-device/invisible-text.js'

const here = dirname(fileURLToPath(import.meta.url))

test('strips zero width, bidi controls, variation selectors and tag characters', () => {
  const raw = 'u\u200Bser\u202E.ts\u2066x\u2069\u2060\uFEFF\uFE0F\u{E0001}'
  assert.equal(stripInvisible(raw), 'user.tsx')
})

test('keeps ordinary text, whitespace and non-ASCII intact', () => {
  const plain = '收件人：a@b.c\n路径 /sdcard/照片 1.jpg'
  assert.equal(stripInvisible(plain), plain)
  assert.equal(stripInvisible(undefined), undefined)
})

test('surrogate pairs are not corrupted', () => {
  assert.equal(stripInvisible('a\u{1F600}\u{E0100}b'), 'a\u{1F600}b')
})

test('the plugin-device tool result path applies the strip before the text reaches the model', () => {
  // Guard the wiring: toDshContent must call stripInvisible on every text block.
  const src = readFileSync(join(here, '../packages/plugin-device/index.js'), 'utf8')
  assert.match(src, /import \{ stripInvisible \} from '\.\/invisible-text\.js'/)
  assert.match(src, /out\.push\(\{ type: 'text', text: stripInvisible\(block\.text\) \}\)/)
  // and the package manifest ships the module
  const pkg = JSON.parse(readFileSync(join(here, '../packages/plugin-device/package.json'), 'utf8'))
  assert.ok(pkg.files.includes('invisible-text.js'))
})

test('patch 26 strips the same set from engine tool results and the app side shares the set', () => {
  const patch = readFileSync(join(here, '../patches/26-llm-lite-invisible-text.patch'), 'utf8')
  assert.match(patch, /stripInvisibleText/)
  assert.match(patch, /function toolResultPart/)
  // The Kotlin side and the JS side must name the same boundary code points.
  const kotlin = readFileSync(join(here, '../../app/src/main/java/io/github/jackwener/dsh/core/session/InvisibleText.kt'), 'utf8')
  for (const hex of ['0x200B', '0x202E', '0x2066', '0xFEFF', '0xFE00', '0xE0000']) {
    assert.ok(kotlin.includes(hex), `Kotlin InvisibleText must cover ${hex}`)
  }
  for (const cp of ['200B', '202E', '2066', 'FEFF', 'FE00', 'E0000']) {
    assert.ok(patch.includes(`\\u${cp}`) || patch.includes(`\\u{${cp}}`), `patch 26 must cover ${cp}`)
  }
})
