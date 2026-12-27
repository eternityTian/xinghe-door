import { execFileSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import {
  copyFileSync, cpSync, lstatSync, mkdirSync, mkdtempSync, readFileSync,
  renameSync, rmSync, symlinkSync, writeFileSync,
} from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'

const root = resolve(import.meta.dirname, '..')
const modules = join(root, 'node_modules')
const cli = join(modules, '.bin', 'rapp')
const output = join(root, 'build', 'device')
const name = 'StarDoor.rpk'
const id = randomBytes(16).toString('hex')
const work = mkdtempSync(join(tmpdir(), 'stardoor-'))
const project = join(work, 'StarDoor')

function rapp(...args) {
  execFileSync(process.execPath, [cli, ...args], {
    cwd: project, stdio: ['ignore', 'ignore', 'inherit'],
  })
}

try {
  // Keep generated sources outside the project, including the dev watch tree.
  mkdirSync(project)
  for (const entry of ['manifest.json', 'package.json', 'tsconfig.json', 'src', 'res']) {
    cpSync(join(root, entry), join(project, entry), {
      recursive: true,
      filter(path) {
        if (lstatSync(path).isSymbolicLink()) throw new Error('构建输入不支持符号链接')
        return true
      },
    })
  }
  symlinkSync(modules, join(project, 'node_modules'), 'dir')
  writeFileSync(join(project, 'src', 'build-id.ts'), `export const AUTO_BUILD_ID: string = '${id}'\n`)
  rapp('build')
  const bundle = readFileSync(join(project, 'build', 'intermediate', 'main.js'), 'utf8')
  if (!bundle.includes(id)) throw new Error('构建编号未打入应用，已取消输出')

  // Verify the copy on the destination volume, then publish in one rename.
  mkdirSync(output, { recursive: true })
  const pending = mkdtempSync(join(output, '.pending-'))
  try {
    const file = join(pending, name)
    copyFileSync(join(project, 'build', name), file)
    rapp('verify', file)
    renameSync(file, join(output, name))
  } finally {
    rmSync(pending, { recursive: true, force: true })
  }
  console.log('已构建并验签 build/device/StarDoor.rpk。每次重新构建都需要重新启用自动模式。')
} finally {
  rmSync(work, { recursive: true, force: true })
}
