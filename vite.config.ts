import { defineConfig } from 'vitest/config';
import { VitePWA } from 'vite-plugin-pwa';

export default defineConfig(({ mode }) => {
  // Build mode: web, ml5 (old WebView), ml6 (maplibre 6), app (TV APK native)
  const buildMode = mode === 'app' ? 'app' : (mode === 'ml5' ? 'ml5' : 'ml6');

  // When mode is 'app', we use the native MapView via KgsMap bridge;
  // maplibre-gl is NOT included (it's provided by the Android SDK).
  const useNativeMap = buildMode === 'app';

  return {
    base: './',
    resolve: {
      alias: useNativeMap
        ? { 'maplibre-gl': 'maplibre-native-adapter' }
        : (buildMode === 'ml5'
          ? { 'maplibre-gl': 'maplibre-gl5' }
          : { 'maplibre-gl': 'maplibre-gl6' }),
    },
    build: {
      // Android 9 / AOSP WebView — Chromium 66: без этого `??`/`?.` из
      // maplibre и наших чанков роняют страницу с SyntaxError.
      target: useNativeMap ? 'chrome66' : 'es2020',
      cssTarget: useNativeMap ? 'chrome66' : 'es2020',
      outDir: useNativeMap ? 'dist-app' : (buildMode === 'ml5' ? 'dist-ml5' : 'dist'),
      sourcemap: false,
      chunkSizeWarningLimit: 1200,
      rollupOptions: {
        output: {
          manualChunks(id) {
            if (id.includes('node_modules/maplibre-gl')) {
              if (useNativeMap) return 'maplibre-native';
              return buildMode === 'ml5' ? 'maplibre-gl5' : 'maplibre-gl6';
            }
            if (id.includes('node_modules/@turf')) return 'turf';
            if (id.includes('node_modules/qrcode')) return 'qrcode';
          },
        },
      },
    } as any,
    plugins: [
      // Полифилы для WebView < 79 и nomodule-бандл: раньше это делали
      // инлайн-шимы в index.html, теперь — Babel + SystemJS.
      legacy({
        targets: ['chrome >= 55'],
        modernPolyfills: true,
        renderLegacyChunks: true,
      }),
      VitePWA({
        registerType: 'autoUpdate',
        includeAssets: ['og-video.mp4'],
        manifest: {
          name: 'Крутая горка',
          short_name: 'Крутая горка',
          description: 'Интерактивный просмотр лыжных трасс',
          lang: 'ru',
          theme_color: '#102536',
          background_color: '#102536',
          display: 'standalone',
          orientation: 'any',
          start_url: './',
          scope: './',
          categories: ['sports', 'navigation', 'maps'],
          icons: [
            { src: './icons/icon-192.png', sizes: '192x192', type: 'image/png' },
            { src: './icons/icon-512.png', sizes: '512x512', type: 'image/png' },
            { src: './icons/icon-512.png', sizes: '512x512', type: 'image/png', purpose: 'any maskable' },
            { src: './icons/icon-192.png', sizes: '180x180', type: 'image/png', purpose: 'apple touch icon' },
          ],
          screenshots: [
            {
              src: './og-image.png',
              sizes: '1200x630',
              type: 'image/png',
              form_factor: 'wide',
              label: 'Интерактивная карта лыжной трассы «Крутая горка»',
            },
          ],
        },
        workbox: {
          maximumFileSizeToCacheInBytes: 5 * 1024 * 1024,
          globPatterns: ['**/*.{js,css,html,svg,png,woff2,json,kml,gpx,mjs,webmanifest}'],
          globIgnores: ['icons/**', 'manifest.webmanifest', 'assets/maplibre-gl-*.js'],
          runtimeCaching: [
            {
              urlPattern: /\\/assets\\/maplibre-gl-[^/]+\\.js$/,
              handler: 'CacheFirst',
              options: { cacheName: 'maplibre-runtime', expiration: { maxEntries: 2, maxAgeSeconds: 60 * 60 * 24 * 30 } },
            },
            {
              urlPattern: /^https:\\/\\/server\\.arcgisonline\\.com\\/ArcGIS\\/rest\\/services\\/World_Imagery\\/MapServer\\/tile\\/\\d+\\/\\d+\\/\\d+(?:\\/.*)?(?:\\?.*)?$/i,
              handler: 'CacheFirst',
              options: { cacheName: 'esri-imagery-tiles', expiration: { maxEntries: 1000, maxAgeSeconds: 60 * 60 * 24 * 30 } },
            },
            {
              urlPattern: /^https:\\/\\/s3\\.amazonaws\\.com\\/elevation-tiles-prod\\/terrarium\\/\\d+\\/\\d+\\/\\d+\\.png(?:\\?.*)?$/i,
              handler: 'CacheFirst',
              options: { cacheName: 'terrain-tiles', expiration: { maxEntries: 500, maxAgeSeconds: 60 * 60 * 24 * 30 } },
            },
          ],
        },
      }),
    ],
    optimizeDeps: { exclude: useNativeMap ? ['maplibre-gl'] : ['maplibre-gl', 'maplibre-gl5'] },
    test: {
      environment: 'jsdom',
      include: ['src/**/*.test.ts'],
      coverage: {
        provider: 'v8',
        include: ['src/track-utils.ts', 'src/tile-cache.ts'],
      },
    } as any,
  };
});