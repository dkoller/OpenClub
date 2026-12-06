import { defineConfig, type Plugin } from 'vite'
import react from '@vitejs/plugin-react'

// One ID per build: compiled into the app and written to /version.json, so an open tab can see that a newer version
// was deployed and offer a reload (src/network.ts). The development server has none ('dev').
// An empty OPENCLUB_BUILD_ID (Compose passes one when none is set) counts as unset.
const build = process.env.OPENCLUB_BUILD_ID || new Date().toISOString()
const versionFile: Plugin = {
  name: 'openclub-version',
  apply: 'build',
  generateBundle() {
    this.emitFile({ type: 'asset', fileName: 'version.json', source: JSON.stringify({ build }) })
  },
}

export default defineConfig(({ command }) => ({
  plugins: [react(), versionFile],
  define: { __BUILD_ID__: JSON.stringify(command === 'build' ? build : 'dev') },
  build: {
    // Fonts stay files: Vite would inline the two small digit fonts as data: URLs, which the page's CSP (font-src 'self')
    // blocks, so the digits fell back to Atkinson's slashed zero on the live site. undefined keeps Vite's default.
    assetsInlineLimit: (file) => (file.endsWith('.woff2') ? false : undefined),
  },
  server: {
    proxy: {
      '/api': {
        target: process.env.API_PROXY_TARGET ?? 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
}))
