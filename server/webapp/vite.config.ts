import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Plugin } from 'vite';
import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';

// Build lands in the Ktor server's static resources; the Gradle :server build
// runs `npm run ci-build` automatically (see server/build.gradle.kts).
export default defineConfig({
  plugins: [react(), tailwindcss(), offlineShell()],
  test: {
    environment: 'jsdom',
    // Node 26's native storage globals mask jsdom's per-window Storage.
    execArgv: ['--no-experimental-webstorage'],
    setupFiles: './src/test-setup.ts',
  },
  build: {
    outDir: process.env.WEBAPP_OUT ?? '../src/main/resources/web',
    emptyOutDir: true,
  },
  server: {
    // `npm run dev` proxies API calls to a locally running server.
    proxy: { '/api': 'http://127.0.0.1:8080' },
  },
});

/** Only the bootstrap and offline library run offline. Don't pull in other lazy routes or players. */
function offlineShell(): Plugin {
  return {
    name: 'opentv-offline-shell',
    apply: 'build',
    writeBundle({ dir }, bundle) {
      if (!dir) throw new Error('OpenTV requires a web output directory');
      const files = new Set([
        'index.html', 'manifest.json', 'icon.svg', 'icon-192.png', 'icon-512.png', 'apple-touch-icon.png',
      ]);
      function include(name: string) {
        if (files.has(name)) return;
        const entry = bundle[name];
        if (!entry) throw new Error('Missing offline asset ' + name);
        files.add(name);
        if (entry.type === 'chunk') entry.imports.forEach(include);
        entry.viteMetadata?.importedCss.forEach(include);
        entry.viteMetadata?.importedAssets.forEach(include);
      }
      let offlineFound = false;
      for (const entry of Object.values(bundle)) {
        if (entry.type === 'chunk' && (entry.isEntry || entry.name === 'OfflineLibrary')) {
          include(entry.fileName);
          if (entry.name === 'OfflineLibrary') offlineFound = true;
        }
      }

      if (!offlineFound) throw new Error('Missing OfflineLibrary entry in the OpenTV web build');

      // Hash the final bytes, including unversioned public assets. A login page from
      // an upstream proxy or a partially updated deployment must fail installation.
      const shell: Record<string, string> = {};
      for (const name of [...files].sort()) {
        const bytes = readFileSync(join(dir, name));
        shell['/' + name] = 'sha256-' + createHash('sha256').update(bytes).digest('base64');
      }
      const manifest = JSON.stringify(shell);
      const revision = createHash('sha256').update(manifest).digest('hex');
      const worker = readFileSync('src/pwa/worker.js', 'utf8');
      writeFileSync(join(dir, 'sw.js'),
        'const SHELL = ' + manifest + ';\nconst REVISION = "' + revision + '";\n' + worker);
    },
  };
}
