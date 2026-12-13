import { defineConfig, type Plugin } from 'vite'
import react from '@vitejs/plugin-react'
import { spawn, execFileSync, type ChildProcess } from 'node:child_process'
import { existsSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'

// In dev, /api/* is forwarded to the Spring backend (default http://127.0.0.1:8080).
// Override with: BACKEND_URL=http://127.0.0.1:9000 npm run dev
const BACKEND_URL = process.env.BACKEND_URL ?? 'http://127.0.0.1:8080'

/**
 * `npm run dev` also starts the Spring backend (../backend, ./mvnw spring-boot:run) when
 * nothing answers at BACKEND_URL/health, so one command runs the whole app.
 * Its output is prefixed with [backend]; it stops when Vite stops.
 * Opt out with SKIP_BACKEND=1 (e.g. when you run the backend yourself).
 */
function startBackend(): Plugin {
  let child: ChildProcess | undefined
  const stop = () => {
    if (child && child.exitCode === null) child.kill('SIGTERM')
  }
  return {
    name: 'start-backend',
    apply: 'serve',
    async configureServer() {
      if (process.env.SKIP_BACKEND) return
      const up = await fetch(`${BACKEND_URL}/health`).then((r) => r.ok, () => false)
      if (up) {
        console.log(`[backend] already running at ${BACKEND_URL}`)
        return
      }
      const dir = resolve(__dirname, '../backend')
      const env: NodeJS.ProcessEnv = { ...process.env, ...readDotEnv(resolve(dir, '.env')) }
      // The backend needs Java 23+. On a Mac, pick one even if `java` on PATH is older.
      if (process.platform === 'darwin' && !process.env.JAVA_HOME) {
        try {
          env.JAVA_HOME = execFileSync('/usr/libexec/java_home', ['-v', '23+'], { encoding: 'utf8' }).trim()
        } catch {
          console.warn('[backend] no Java 23+ found: install one with `brew install openjdk`')
        }
      }
      const cmd = process.env.BACKEND_CMD ?? (process.platform === 'win32' ? 'mvnw.cmd' : './mvnw')
      console.log(`[backend] starting (${cmd} spring-boot:run in ../backend). First run downloads Maven, give it a minute…`)
      child = spawn(cmd, ['-q', 'spring-boot:run'], { cwd: dir, env, shell: process.platform === 'win32' })
      const pipe = (data: Buffer) =>
        data.toString().split('\n').filter(Boolean).forEach((line) => console.log(`[backend] ${line}`))
      child.stdout?.on('data', pipe)
      child.stderr?.on('data', pipe)
      child.on('exit', (code) => code && console.error(`[backend] exited with code ${code}; see the lines above`))
      child.on('error', (err) => console.error(`[backend] could not start: ${err.message}`))
      process.once('exit', stop)
      process.once('SIGINT', () => { stop(); process.exit(0) })
      process.once('SIGTERM', () => { stop(); process.exit(0) })
    },
    buildEnd: stop,
  }
}

/** Minimal KEY=value reader for backend/.env, so secrets reach the backend without exporting them. */
function readDotEnv(file: string): Record<string, string> {
  if (!existsSync(file)) return {}
  const out: Record<string, string> = {}
  for (const line of readFileSync(file, 'utf8').split('\n')) {
    const m = line.match(/^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*?)\s*$/)
    if (m && m[2] !== '') out[m[1]] = m[2].replace(/^(['"])(.*)\1$/, '$2')
  }
  return out
}

export default defineConfig({
  plugins: [react(), startBackend()],
  build: {
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (id.endsWith("/three/build/three.core.js")) return "three-core"
        },
      },
    },
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: BACKEND_URL,
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api/, ''),
      },
    },
  },
})
