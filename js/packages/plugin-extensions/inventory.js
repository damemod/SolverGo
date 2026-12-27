// Single aggregation source for the built-in plugin pages: read the Loader tree once, exactly the
// shape upstream `pluginInventory/list` uses. The engine does not mount that service on Android,
// so `android/ext/inventory` is the one aggregate surface and reads through this helper.

/** Mirrors upstream FiberState -> fiberPhase (FiberState is a cross-package const enum). */
export const FIBER_PHASE = {
  0: 'pending',
  1: 'loading',
  2: 'active',
  3: 'failed',
  4: null,
  5: 'unloading',
}

/**
 * @param {Iterable<any>} entries Loader entries.
 * @param {(specifier: string, parentURL: string) => any} [metaOf] Display metadata lookup (pluginPackages.metaOf).
 * @param {(entry: any) => boolean} [configurableOf] Whether the entry's config can be edited as a form.
 * @returns {Promise<Array<{entryId: string, moduleName: string, enabled: boolean, fiberPhase: string|null, configurable?: boolean, diagnostic?: string, meta?: any}>>}
 */
export async function readPluginInventory(entries, metaOf, configurableOf) {
  const out = []
  for (const entry of entries) {
    if (entry?.options?.group) continue
    let meta
    try {
      const base = entry?.parent?.tree?.ctx?.baseUrl
      meta = base === undefined ? undefined : metaOf?.(entry.options.name, base)
    } catch {}
    const fiber = entry?.fiber
    const fiberPhase = fiber === undefined ? null : (FIBER_PHASE[fiber.state] ?? null)
    let diagnostic
    if (fiber !== undefined && fiberPhase === 'failed') {
      try { await fiber.await() } catch (error) { diagnostic = error instanceof Error ? error.message : String(error) }
    }
    out.push({
      entryId: entry.id,
      moduleName: entry.options?.name,
      enabled: !entry.disabled,
      fiberPhase,
      ...configurableOf === undefined ? {} : { configurable: configurableOf(entry) },
      ...diagnostic === undefined ? {} : { diagnostic },
      ...meta === undefined ? {} : { meta },
    })
  }
  return out
}
