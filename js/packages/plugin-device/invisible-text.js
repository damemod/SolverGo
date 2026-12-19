/**
 * A3: deterministic removal of invisible Unicode control characters.
 *
 * Same code-point set as the Kotlin side (`core/session/InvisibleText.kt`): zero-width characters,
 * bidi overrides, variation selectors and the tag block. Applied before device tool text is fed
 * back into the model (toDshContent), so text a remote app or page produced cannot smuggle
 * direction controls into the model context.
 */
const INVISIBLE = /[\u200B-\u200F\u202A-\u202E\u2060-\u2064\u2066-\u2069\uFEFF\uFE00-\uFE0F\u{E0000}-\u{E007F}\u{E0100}-\u{E01EF}]/gu

export function stripInvisible(text) {
  return typeof text === 'string' ? text.replace(INVISIBLE, '') : text
}
