/// <reference types="vitest/config" />
import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';
import { fileURLToPath, URL } from 'node:url';
import { devBff } from './dev/bff-plugin';

// Admin web + ESS web share one codebase (ADR-0013). In production the SPA sits behind hrm-bff
// (ADR-0014): cookies only, never a token in JavaScript. The dev server emulates that BFF
// (dev/bff-plugin.ts) so the SPA code is identical in both environments.
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  return {
    plugins: [
      react(),
      devBff({
        apiTarget: env.YHRM_API_URL ?? 'http://localhost:8080',
        keycloak: {
          issuer: env.YHRM_KEYCLOAK_ISSUER ?? 'http://localhost:8180/realms/yourhrm',
          clientId: env.YHRM_KEYCLOAK_CLIENT_ID ?? 'yourhrm-web',
          clientSecret: env.YHRM_KEYCLOAK_CLIENT_SECRET,
        },
        staticToken: env.YHRM_DEV_TOKEN,
        // Public career site (/careers): the tenant's career-site service account (rec.career_site.serve).
        careerSiteToken: env.YHRM_DEV_CAREER_SITE_TOKEN,
        // Operator console (/platform/**): its own realm, cookie and session; /api/v1/platform/** gets this token only.
        platform: {
          keycloak: {
            issuer: env.YHRM_PLATFORM_KEYCLOAK_ISSUER ?? 'http://localhost:8180/realms/yourhrm-ops',
            clientId: env.YHRM_PLATFORM_KEYCLOAK_CLIENT_ID ?? 'yourhrm-ops-web',
            clientSecret: env.YHRM_PLATFORM_KEYCLOAK_CLIENT_SECRET,
          },
          staticToken: env.YHRM_DEV_PLATFORM_TOKEN,
        },
      }),
    ],
    resolve: {
      alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
    },
    server: {
      // YHRM_DEV_HOST=0.0.0.0 (in .env) listens on every interface, for a browser on another machine.
      host: env.YHRM_DEV_HOST || 'localhost',
      port: 8081,
      strictPort: true,
      // Transform the whole module graph (~450 files) at start-up, not on the browser's first request.
      warmup: { clientFiles: ['./src/main.tsx'] },
    },
    build: {
      sourcemap: true,
      rollupOptions: {
        output: {
          manualChunks(id: string) {
            if (!id.includes('node_modules')) return undefined;
            if (/[\\/](react|react-dom|scheduler)[\\/]/.test(id)) return 'react';
            if (/[\\/](antd|@ant-design|rc-[a-z-]+)[\\/]/.test(id)) return 'antd';
            if (id.includes('@tanstack')) return 'tanstack';
            return undefined;
          },
        },
      },
    },
    test: {
      environment: 'jsdom',
      globals: false,
      setupFiles: ['./src/test/setup.ts'],
      include: ['src/**/*.test.{ts,tsx}'],
      css: false,
      testTimeout: 15_000,
      // Ant Design + full upload flows starve each other on one worker per core: findBy* then times out at random
      maxWorkers: '50%',
    },
  };
});
