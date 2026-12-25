import { readFileSync, readdirSync, writeFileSync } from 'node:fs'
import { gzipSync } from 'node:zlib'
import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// Builds into dist/, which the Krewd server serves at / (dist/index.html for every page, dist/assets/* cached for
// good). `npm run dev` proxies the API to the Krewd server on loopback (pairing needs the real origin, so use the
// built app at the Caddy address for that).
const version = readFileSync(new URL('../VERSION', import.meta.url), 'utf8').trim()
/** A .gz beside each script and style, for the server to send to browsers that take it (api.py, web_app). */
const packed = {
  name: 'krewd-gzip',
  apply: 'build' as const,
  writeBundle(options: { dir?: string }) {
    const dir = `${options.dir}/assets`
    for (const f of readdirSync(dir)) {
      if (!/\.(js|css)$/.test(f)) continue
      const data = readFileSync(`${dir}/${f}`)
      if (data.length > 2048) writeFileSync(`${dir}/${f}.gz`, gzipSync(data, { level: 9 }))
    }
  },
}

export default defineConfig({
  plugins: [react(), packed],
  define: { __KREWD_VERSION__: JSON.stringify(version) },
  build: { outDir: 'dist', emptyOutDir: true, sourcemap: false, chunkSizeWarningLimit: 2000, target: 'es2023' },
  server: { proxy: { '/api': { target: 'http://127.0.0.1:8800', changeOrigin: false } } },
})
