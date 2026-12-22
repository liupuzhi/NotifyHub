#!/usr/bin/env node
/**
 * NotifyHub 工作台一键卸载入口
 *
 * 用法：npm run workbench:uninstall -- <instance-id>
 * 例如：npm run workbench:uninstall -- message-send
 *
 * 安全与可恢复保证：
 * 1. 必须显式传入单个实例标识，禁止默认全删；
 * 2. 严格校验路径边界与符号链接逃逸，拒绝越界操作；
 * 3. 删除实例文件前校验 SHA-256，遇到人工修改自动保留并报告冲突；
 * 4. 仅精确移除共享宿主文件中的 @workbench:<id>:start..end 标记块；
 * 5. 不触碰业务数据库、Redis、用户导出文件与其他工作台实例；
 * 6. 重复执行安全幂等。
 */

import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const CONSOLE_ROOT = fs.realpathSync(path.resolve(__dirname, '../..'))

function usageAndExit(msg) {
  if (msg) console.error(`[workbench:uninstall] 错误：${msg}`)
  console.error('用法: npm run workbench:uninstall -- <instance-id>')
  console.error('示例: npm run workbench:uninstall -- message-send')
  process.exit(1)
}

function sha256File(absPath) {
  const buf = fs.readFileSync(absPath)
  return crypto.createHash('sha256').update(buf).digest('hex')
}

function assertInsideRoot(relPath) {
  if (typeof relPath !== 'string' || relPath.trim() === '' || path.isAbsolute(relPath)) {
    throw new Error(`非法相对路径：${String(relPath)}`)
  }
  const resolved = path.resolve(CONSOLE_ROOT, relPath)
  const relCheck = path.relative(CONSOLE_ROOT, resolved)
  if (relCheck.startsWith('..') || path.isAbsolute(relCheck)) {
    throw new Error(`路径越界，已拒绝：${relPath}`)
  }

  // 检查路径每一层是否存在符号链接逃逸
  const segments = relCheck.split(path.sep).filter(Boolean)
  let current = CONSOLE_ROOT
  for (const seg of segments) {
    current = path.join(current, seg)
    if (!fs.existsSync(current)) break
    const stat = fs.lstatSync(current)
    if (stat.isSymbolicLink()) {
      const targetReal = fs.realpathSync(current)
      const targetRel = path.relative(CONSOLE_ROOT, targetReal)
      if (targetRel.startsWith('..') || path.isAbsolute(targetRel)) {
        throw new Error(`检测到指向项目根外的符号链接，已拒绝：${relPath}`)
      }
    }
  }
  return resolved
}

function stripMarkedBlocks(content, instanceId) {
  const escaped = instanceId.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  const jsLineBlockRe = new RegExp(
    `^[ \\t]*// @workbench:${escaped}:start\\r?\\n[\\s\\S]*?^[ \\t]*// @workbench:${escaped}:end\\r?\\n?`,
    'gm'
  )
  const jsxBlockRe = new RegExp(
    `^[ \\t]*\\{/\\* @workbench:${escaped}:start \\*/\\}\\r?\\n[\\s\\S]*?^[ \\t]*\\{/\\* @workbench:${escaped}:end \\*/\\}\\r?\\n?`,
    'gm'
  )
  let updated = content.replace(jsLineBlockRe, '')
  updated = updated.replace(jsxBlockRe, '')
  return updated
}

function removeEmptyDirsUpward(startDir, stopDir) {
  let current = startDir
  while (current !== stopDir && current.startsWith(stopDir + path.sep)) {
    if (!fs.existsSync(current)) {
      current = path.dirname(current)
      continue
    }
    const entries = fs.readdirSync(current)
    if (entries.length === 0) {
      fs.rmdirSync(current)
      current = path.dirname(current)
    } else {
      break
    }
  }
}

function main() {
  const args = process.argv.slice(2).filter((a) => a !== '--')
  if (args.length !== 1) {
    usageAndExit('请显式指定单个工作台实例 ID（不支持默认全删）')
  }
  const instanceId = args[0].trim()
  if (!/^[a-z0-9][a-z0-9-]{0,47}$/.test(instanceId)) {
    usageAndExit(`无效的实例标识 "${instanceId}"（仅允许小写字母、数字和短横线）`)
  }

  const instanceRelDir = path.join('src', 'workbench', instanceId)
  const instanceAbsDir = assertInsideRoot(instanceRelDir)
  const manifestRelPath = path.join(instanceRelDir, 'manifest.json')
  const manifestAbsPath = assertInsideRoot(manifestRelPath)

  const report = {
    instanceId,
    removedFiles: [],
    skippedAlreadyMissing: [],
    preservedConflicts: [],
    cleanedHostFiles: [],
    removedScripts: [],
  }

  let manifest = null
  if (fs.existsSync(manifestAbsPath)) {
    const raw = fs.readFileSync(manifestAbsPath, 'utf8')
    try {
      manifest = JSON.parse(raw)
    } catch {
      console.error(`[workbench:uninstall] 无法解析清单 ${manifestRelPath}，已中止卸载以保护文件。`)
      process.exit(2)
    }
    if (manifest.instanceId !== instanceId) {
      console.error(
        `[workbench:uninstall] 清单实例标识不匹配（期望 ${instanceId}，实际 ${manifest.instanceId}），已中止。`
      )
      process.exit(2)
    }
  } else if (!fs.existsSync(instanceAbsDir)) {
    // 幂等检查：即使目录和清单已移除，仍清理可能残余的宿主标记
    const fallbackHostFiles = [
      'src/App.tsx',
      'src/components/layout/AppShell.tsx',
      'src/pages/MessageRecordsPage.tsx',
    ]
    for (const rel of fallbackHostFiles) {
      const abs = assertInsideRoot(rel)
      if (!fs.existsSync(abs)) continue
      const orig = fs.readFileSync(abs, 'utf8')
      const cleaned = stripMarkedBlocks(orig, instanceId)
      if (cleaned !== orig) {
        fs.writeFileSync(abs, cleaned, 'utf8')
        report.cleanedHostFiles.push(rel)
      }
    }
    console.log(
      `[workbench:uninstall] 实例 "${instanceId}" 已卸载（清单与目录不存在，宿主清理 ${report.cleanedHostFiles.length} 项），安全跳过。`
    )
    return
  } else {
    console.error(
      `[workbench:uninstall] 实例目录存在但缺少 manifest.json（${manifestRelPath}），归属不明，拒绝删除。`
    )
    process.exit(2)
  }

  // 1. 撤销共享宿主文件中的精确注册块（保留人工周围改动）
  for (const hostRel of manifest.hostRegistrations || []) {
    const abs = assertInsideRoot(hostRel)
    if (!fs.existsSync(abs)) {
      report.skippedAlreadyMissing.push(hostRel)
      continue
    }
    const orig = fs.readFileSync(abs, 'utf8')
    const cleaned = stripMarkedBlocks(orig, instanceId)
    if (cleaned !== orig) {
      fs.writeFileSync(abs, cleaned, 'utf8')
      report.cleanedHostFiles.push(hostRel)
    }
  }

  // 2. 从 package.json 移除仅属于本实例的脚本（保留 workbench:uninstall 支持重复执行）
  const pkgAbs = assertInsideRoot('package.json')
  if (fs.existsSync(pkgAbs) && Array.isArray(manifest.packageScripts) && manifest.packageScripts.length > 0) {
    const pkgRaw = fs.readFileSync(pkgAbs, 'utf8')
    const pkg = JSON.parse(pkgRaw)
    let pkgChanged = false
    if (pkg.scripts && typeof pkg.scripts === 'object') {
      for (const scriptName of manifest.packageScripts) {
        if (scriptName === 'workbench:uninstall') continue
        if (Object.prototype.hasOwnProperty.call(pkg.scripts, scriptName)) {
          delete pkg.scripts[scriptName]
          report.removedScripts.push(scriptName)
          pkgChanged = true
        }
      }
    }
    if (pkgChanged) {
      fs.writeFileSync(pkgAbs, JSON.stringify(pkg, null, 2) + '\n', 'utf8')
    }
  }

  // 3. 按清单与 SHA-256 逐一移除未人工改动的专有文件
  for (const entry of manifest.ownedFiles || []) {
    const abs = assertInsideRoot(entry.path)
    if (!fs.existsSync(abs)) {
      report.skippedAlreadyMissing.push(entry.path)
      continue
    }
    const stat = fs.lstatSync(abs)
    if (stat.isSymbolicLink() || stat.isDirectory()) {
      report.preservedConflicts.push({
        path: entry.path,
        reason: '文件类型异常（目录或符号链接），已保留',
      })
      continue
    }
    const actualSha = sha256File(abs)
    if (entry.sha256 && actualSha !== entry.sha256) {
      report.preservedConflicts.push({
        path: entry.path,
        reason: '检测到人工修改（SHA-256 与安装清单不一致），已保留未删除',
      })
      continue
    }
    fs.unlinkSync(abs)
    report.removedFiles.push(entry.path)
    removeEmptyDirsUpward(path.dirname(abs), CONSOLE_ROOT)
  }

  // 4. 若无冲突，移除 manifest.json 并清理空目录；若有冲突，保留 manifest 便于重试与核查
  if (report.preservedConflicts.length === 0) {
    if (fs.existsSync(manifestAbsPath)) {
      fs.unlinkSync(manifestAbsPath)
      report.removedFiles.push(manifestRelPath)
    }
    removeEmptyDirsUpward(instanceAbsDir, CONSOLE_ROOT)
  }

  console.log(`[workbench:uninstall] 实例 "${instanceId}" 卸载执行完成：`)
  console.log(`  - 已清理宿主注册文件: ${report.cleanedHostFiles.length} 个 ${report.cleanedHostFiles.length ? '(' + report.cleanedHostFiles.join(', ') + ')' : ''}`)
  console.log(`  - 已移除实例脚本: ${report.removedScripts.length} 个 ${report.removedScripts.length ? '(' + report.removedScripts.join(', ') + ')' : ''}`)
  console.log(`  - 已删除未修改专有文件: ${report.removedFiles.length} 个`)
  console.log(`  - 已跳过不存在项: ${report.skippedAlreadyMissing.length} 个`)
  if (report.preservedConflicts.length > 0) {
    console.warn(`  - [冲突保护] 保留了 ${report.preservedConflicts.length} 个已人工编辑的文件：`)
    for (const c of report.preservedConflicts) {
      console.warn(`      * ${c.path}: ${c.reason}`)
    }
    console.warn('  - 宿主入口已撤销；请人工核查上述保留文件后按需自行删除。')
  } else {
    console.log('  - 无冲突残留；宿主重新构建或重启 dev server 后生效。')
  }
}

main()
