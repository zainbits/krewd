/**
 * ```mermaid blocks as pictures (the app's Mermaid.kt): Mermaid itself, loaded the first time a diagram shows, in
 * strict mode with SVG text labels, in the theme's colours. The SVG is shown as an image (a blob URL), so nothing in
 * it can run or reach the page. Newest 100 kept.
 */
let mermaid: Promise<any> | null = null
let ids = 0
const cache = new Map<string, string>()

const css = (name: string) => getComputedStyle(document.documentElement).getPropertyValue(`--${name}`).trim()

export async function renderMermaid(source: string): Promise<string> {
  const colors = ['surface-container-high', 'on-surface', 'primary', 'outline', 'surface', 'secondary-container', 'tertiary-container'].map(css)
  const key = colors.join(',') + '\u0000' + source
  const hit = cache.get(key)
  if (hit) return hit
  mermaid ??= import('mermaid').then((m) => m.default)
  const m = await mermaid
  const [box, ink, accent, line, bg, second, third] = colors
  m.initialize({
    startOnLoad: false,
    securityLevel: 'strict',
    theme: 'base',
    htmlLabels: false,
    flowchart: { htmlLabels: false, curve: 'basis' },
    fontFamily: 'system-ui, -apple-system, "Segoe UI", Roboto, sans-serif',
    themeVariables: {
      background: bg, primaryColor: box, primaryTextColor: ink, primaryBorderColor: accent, lineColor: line, textColor: ink,
      secondaryColor: second, tertiaryColor: third, noteBkgColor: second, noteTextColor: ink, mainBkg: box, nodeBorder: accent,
      clusterBkg: bg, edgeLabelBackground: bg, fontSize: '15px',
    },
  })
  const { svg } = await m.render(`krewd-mermaid-${++ids}`, source)
  const url = URL.createObjectURL(new Blob([sized(svg)], { type: 'image/svg+xml' }))
  cache.set(key, url)
  if (cache.size > 100) {
    const [oldKey, oldUrl] = cache.entries().next().value!
    cache.delete(oldKey)
    URL.revokeObjectURL(oldUrl)
  }
  return url
}

/** Mermaid's SVG says width="100%"; as a picture it needs its real size (from its viewBox). */
function sized(svg: string): string {
  const box = /viewBox="([\d.\-]+)[ ,]+([\d.\-]+)[ ,]+([\d.]+)[ ,]+([\d.]+)"/.exec(svg)
  if (!box) return svg
  const [w, h] = [Math.ceil(Number(box[3])), Math.ceil(Number(box[4]))]
  return svg.replace(/<svg([^>]*?)\swidth="[^"]*"/, '<svg$1').replace(/<svg([^>]*?)\sheight="[^"]*"/, '<svg$1')
    .replace(/<svg([^>]*?)\sstyle="[^"]*max-width[^"]*"/, '<svg$1')
    .replace('<svg', `<svg width="${w}" height="${h}"`)
}
