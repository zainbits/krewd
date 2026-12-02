/**
 * Coloured code like the phone (VS Code's grammars, GitHub's colours): Shiki with its JavaScript regex engine (no
 * WebAssembly, so the page's strict script policy holds), each language loaded the first time a block needs it.
 * Tokens come back as data and are drawn as React spans (no HTML from here). Limits as on the phone: big blocks and
 * unknown languages stay plain.
 */
import type { HighlighterCore, ThemedToken } from 'shiki/core'

const MAX_CHARS = 120_000
const MAX_LINE = 2_000
const ALIASES: Record<string, string> = {
  sh: 'bash', shell: 'bash', zsh: 'bash', console: 'shellsession', js: 'javascript', ts: 'typescript', py: 'python', kt: 'kotlin',
  yml: 'yaml', md: 'markdown', rs: 'rust', 'c++': 'cpp', 'c#': 'csharp', cs: 'csharp', golang: 'go', rb: 'ruby', dockerfile: 'docker',
  jsonc: 'jsonc', html: 'html', htm: 'html', ps1: 'powershell', tf: 'hcl', text: '', plaintext: '', plain: '', txt: '', mermaid: '',
}

let core: Promise<HighlighterCore> | null = null
const cache = new Map<string, ThemedToken[][]>()

function highlighter(): Promise<HighlighterCore> {
  core ??= (async () => {
    const [{ createHighlighterCore }, { createJavaScriptRegexEngine }, light, dark] = await Promise.all([
      import('shiki/core'), import('shiki/engine/javascript'), import('shiki/themes/github-light.mjs'), import('shiki/themes/github-dark.mjs'),
    ])
    return createHighlighterCore({ themes: [light.default, dark.default], langs: [], engine: createJavaScriptRegexEngine({ forgiving: true }) })
  })()
  return core
}

export function languageOf(label?: string | null): string | null {
  const l = (label ?? '').trim().toLowerCase()
  if (!l) return null
  const name = l in ALIASES ? ALIASES[l] : l
  return name || null
}

/** Token lines for [code] in [lang] (null: leave it plain). */
export async function highlight(code: string, lang: string, dark: boolean): Promise<ThemedToken[][] | null> {
  if (code.length > MAX_CHARS || code.split('\n').some((l) => l.length > MAX_LINE)) return null
  const key = `${lang}\u0000${dark}\u0000${code}`
  const hit = cache.get(key)
  if (hit) {
    cache.delete(key)
    cache.set(key, hit)
    return hit
  }
  const { bundledLanguages } = await import('shiki/langs')
  const load = (bundledLanguages as Record<string, () => Promise<any>>)[lang]
  if (!load) return null
  const h = await highlighter()
  if (!h.getLoadedLanguages().includes(lang)) await h.loadLanguage((await load()).default)
  const tokens = h.codeToTokensBase(code, { lang, theme: dark ? 'github-dark' : 'github-light' })
  cache.set(key, tokens)
  if (cache.size > 200) cache.delete(cache.keys().next().value!)
  return tokens
}
