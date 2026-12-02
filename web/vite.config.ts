import { readFileSync } from 'node:fs'
import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// Builds into dist/, which the Krewd server serves at / (dist/index.html for every page, dist/assets/* cached for
// good). `npm run dev` proxies the API to the Krewd server on loopback (pairing needs the real origin, so use the
// built app at the Caddy address for that).
const version = readFileSync(new URL('../VERSION', import.meta.url), 'utf8').trim()
export default defineConfig({
  plugins: [react()],
  define: { __KREWD_VERSION__: JSON.stringify(version) },
  build: { outDir: 'dist', emptyOutDir: true, sourcemap: false, chunkSizeWarningLimit: 2000, target: 'es2023' },
  server: { proxy: { '/api': { target: 'http://127.0.0.1:8800', changeOrigin: false } } },
})
