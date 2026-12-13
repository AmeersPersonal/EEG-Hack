import { defineConfig } from '@playwright/test'

const baseURL = 'http://127.0.0.1:15173'
export default defineConfig({
  testDir: './tests',
  use: {
    baseURL,
    reducedMotion: 'reduce',
    launchOptions: { executablePath: process.env.CHROMIUM_PATH },
  },
  webServer: {
    command: 'npm run dev -- --host 127.0.0.1 --port 15173 --strictPort',
    env: { SKIP_BACKEND: '1' },
    url: baseURL,
  },
})
