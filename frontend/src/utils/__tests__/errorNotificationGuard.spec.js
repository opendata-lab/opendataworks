import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { Linter } from 'eslint'
import { parse as parseSfc } from 'vue/compiler-sfc'
import { describe, expect, it } from 'vitest'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const FRONTEND_SRC_DIR = path.resolve(__dirname, '../..')
const SHARED_MODULE_REL_PATH = 'utils/errorNotification.js'

const getStaticString = (node) => {
  if (!node) return null
  if (node.type === 'Literal' && typeof node.value === 'string') {
    return node.value
  }
  if (node.type === 'TemplateLiteral' && node.expressions.length === 0) {
    return node.quasis[0]?.value?.cooked ?? null
  }
  return null
}

const getPropertyName = (prop) => {
  if (!prop) return null
  if (!prop.computed && prop.key?.type === 'Identifier') {
    return prop.key.name
  }
  return getStaticString(prop.key)
}

const getMemberPropertyName = (node) => {
  if (!node || node.type !== 'MemberExpression') return null
  if (!node.computed && node.property?.type === 'Identifier') {
    return node.property.name
  }
  return getStaticString(node.property)
}

const createGuardRule = ({ allowErrorToast }) => ({
  meta: {
    type: 'problem',
    schema: [],
  },
  create(context) {
    const elMessageNames = new Set(['ElMessage'])
    const elPlusNamespaces = new Set()
    const errorToastFns = new Set()
    const requestNames = new Set()

    const isElMessageExpr = (node) => {
      if (!node) return false
      if (node.type === 'Identifier') {
        return elMessageNames.has(node.name)
      }
      if (node.type === 'MemberExpression') {
        const prop = getMemberPropertyName(node)
        return (
          prop === 'ElMessage' &&
          node.object?.type === 'Identifier' &&
          elPlusNamespaces.has(node.object.name)
        )
      }
      return false
    }

    const isRequestCall = (callNode) => {
      const callee = callNode.callee
      if (callee?.type === 'Identifier') {
        return requestNames.has(callee.name)
      }
      if (callee?.type === 'MemberExpression' && callee.object?.type === 'Identifier') {
        return requestNames.has(callee.object.name)
      }
      return false
    }

    const checkLegacyRequestConfigObject = (objNode) => {
      if (!objNode || objNode.type !== 'ObjectExpression') return
      for (const prop of objNode.properties) {
        if (prop.type !== 'Property') continue
        const name = getPropertyName(prop)
        if (name === 'silent') {
          context.report({
            node: prop,
            message: 'Legacy request config flag "silent" is forbidden; use errorNotification: "silent" instead.',
          })
        }
      }
    }

    return {
      ImportDeclaration(node) {
        const source = node.source?.value
        if (source === 'element-plus') {
          for (const spec of node.specifiers) {
            if (spec.type === 'ImportSpecifier' && spec.imported?.name === 'ElMessage') {
              elMessageNames.add(spec.local.name)
            } else if (spec.type === 'ImportNamespaceSpecifier') {
              elPlusNamespaces.add(spec.local.name)
            }
          }
        }
        if (typeof source === 'string' && /(?:^|\/)utils\/request(?:\.js)?$/.test(source)) {
          for (const spec of node.specifiers) {
            if (spec.type === 'ImportDefaultSpecifier') {
              requestNames.add(spec.local.name)
            }
          }
        }
      },

      VariableDeclarator(node) {
        if (!node.init) return
        if (isElMessageExpr(node.init)) {
          if (node.id.type === 'Identifier') {
            elMessageNames.add(node.id.name)
          } else if (node.id.type === 'ObjectPattern') {
            for (const prop of node.id.properties) {
              if (prop.type === 'Property' && getPropertyName(prop) === 'error' && prop.value?.type === 'Identifier') {
                errorToastFns.add(prop.value.name)
              }
            }
          }
        } else if (
          node.init.type === 'Identifier' &&
          elPlusNamespaces.has(node.init.name) &&
          node.id.type === 'ObjectPattern'
        ) {
          for (const prop of node.id.properties) {
            if (prop.type === 'Property' && getPropertyName(prop) === 'ElMessage' && prop.value?.type === 'Identifier') {
              elMessageNames.add(prop.value.name)
            }
          }
        } else if (
          node.init.type === 'MemberExpression' &&
          isElMessageExpr(node.init.object) &&
          getMemberPropertyName(node.init) === 'error' &&
          node.id.type === 'Identifier'
        ) {
          errorToastFns.add(node.id.name)
        }
      },

      Property(node) {
        if (getPropertyName(node) === 'skipErrorMessage') {
          context.report({
            node,
            message: 'Legacy request config flag "skipErrorMessage" is forbidden; use errorNotification instead.',
          })
        }
      },

      MemberExpression(node) {
        const propName = getMemberPropertyName(node)
        if (propName === 'skipErrorMessage') {
          context.report({
            node,
            message: 'Legacy request config flag "skipErrorMessage" is forbidden; use errorNotification instead.',
          })
        }
        if (
          propName === 'silent' &&
          node.object?.type === 'Identifier' &&
          node.object.name === 'config'
        ) {
          context.report({
            node,
            message: 'Legacy request config alias "config.silent" is forbidden; use config.errorNotification instead.',
          })
        }
      },

      CallExpression(node) {
        if (isRequestCall(node)) {
          for (const arg of node.arguments) {
            checkLegacyRequestConfigObject(arg)
          }
        }

        if (allowErrorToast) return

        const callee = node.callee
        if (callee?.type === 'MemberExpression') {
          if (isElMessageExpr(callee.object) && getMemberPropertyName(callee) === 'error') {
            context.report({
              node,
              message: 'Direct ElMessage.error call is forbidden; use notifyError from @/utils/errorNotification.',
            })
            return
          }
        }

        if (callee?.type === 'Identifier' && errorToastFns.has(callee.name)) {
          context.report({
            node,
            message: 'Direct ElMessage.error alias call is forbidden; use notifyError from @/utils/errorNotification.',
          })
          return
        }

        if (isElMessageExpr(callee)) {
          const firstArg = node.arguments[0]
          if (firstArg?.type === 'ObjectExpression') {
            const typeProp = firstArg.properties.find(
              (prop) => prop.type === 'Property' && getPropertyName(prop) === 'type'
            )
            if (typeProp && getStaticString(typeProp.value) === 'error') {
              context.report({
                node,
                message: 'ElMessage({ type: "error" }) is forbidden; use notifyError from @/utils/errorNotification.',
              })
            }
          }
        }
      },
    }
  },
})

const lintScriptBlock = (code, relPath, lineOffset = 0) => {
  const linter = new Linter()
  const allowErrorToast = relPath === SHARED_MODULE_REL_PATH
  const messages = linter.verify(code, [
    {
      languageOptions: {
        ecmaVersion: 'latest',
        sourceType: 'module',
      },
      plugins: {
        'error-notification': {
          rules: {
            guard: createGuardRule({ allowErrorToast }),
          },
        },
      },
      rules: {
        'error-notification/guard': 'error',
      },
    },
  ])

  return messages.map((msg) => ({
    file: relPath,
    line: msg.line + lineOffset,
    message: msg.message,
  }))
}

const checkSourceContent = (content, relPath) => {
  const normalizedRelPath = relPath.split(path.sep).join('/')
  if (normalizedRelPath.endsWith('.vue')) {
    const { descriptor, errors } = parseSfc(content, { filename: normalizedRelPath })
    if (errors.length > 0) {
      return errors.map((err) => ({
        file: normalizedRelPath,
        line: err.loc?.start?.line ?? 1,
        message: `SFC parse error: ${err.message}`,
      }))
    }
    const violations = []
    for (const block of [descriptor.script, descriptor.scriptSetup]) {
      if (!block?.content) continue
      const lineOffset = (block.loc?.start?.line ?? 1) - 1
      violations.push(...lintScriptBlock(block.content, normalizedRelPath, lineOffset))
    }
    return violations
  }

  return lintScriptBlock(content, normalizedRelPath, 0)
}

const collectProductionFiles = (dir, out = []) => {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const fullPath = path.join(dir, entry.name)
    if (entry.isDirectory()) {
      if (entry.name === '__tests__' || entry.name === 'node_modules') continue
      collectProductionFiles(fullPath, out)
      continue
    }
    if (!/\.(?:js|vue)$/.test(entry.name)) continue
    if (/\.(?:spec|test)\.(?:js|vue)$/.test(entry.name)) continue
    out.push(fullPath)
  }
  return out
}

const formatViolations = (violations) =>
  violations.map((v) => `${v.file}:${v.line} ${v.message}`).join('\n')

describe('errorNotification static guard', () => {
  it('flags direct ElMessage.error, import aliases, destructured aliases, object-style error calls, and legacy request flags', () => {
    const badJs = [
      "import { ElMessage, ElMessage as Msg } from 'element-plus'",
      "import * as EP from 'element-plus'",
      "import request from '@/utils/request'",
      "const { error: errFn } = ElMessage",
      "ElMessage.error('direct')",
      "Msg.error('aliased')",
      "ElMessage['error']('bracket')",
      "EP.ElMessage.error('namespace')",
      "errFn('destructured')",
      "ElMessage({ type: 'error', message: 'obj' })",
      "Msg({ type: `error`, message: 'tpl' })",
      "request.get('/v1/a', { skipErrorMessage: true })",
      "request.post('/v1/b', {}, { silent: true })",
    ].join('\n')

    const violations = checkSourceContent(badJs, 'views/sample.js')
    expect(violations.map((v) => v.line)).toEqual([5, 6, 7, 8, 9, 10, 11, 12, 13])
  })

  it('flags violations inside Vue SFC <script setup> with accurate file:line locations', () => {
    const badVue = [
      '<template><div /></template>',
      '',
      '<script setup>',
      "import { ElMessage as Toast } from 'element-plus'",
      "Toast.error('boom')",
      '</script>',
    ].join('\n')

    const violations = checkSourceContent(badVue, 'views/Bad.vue')
    expect(violations).toHaveLength(1)
    expect(formatViolations(violations)).toMatch(/^views\/Bad\.vue:5 /)
  })

  it('allows success/warning/info toasts, ElMessageBox error dialogs, local non-request silent flags, and shared module calls', () => {
    const okVue = [
      '<template><div /></template>',
      '<script setup>',
      "import { ElMessage, ElMessageBox } from 'element-plus'",
      "import { notifyError } from '@/utils/errorNotification'",
      "import request from '@/utils/request'",
      "ElMessage.success('ok')",
      "ElMessage.warning('warn')",
      "ElMessage.info('info')",
      "ElMessage({ type: 'warning', message: 'warn obj' })",
      "ElMessageBox.alert('blocked', 'title', { type: 'error' })",
      "notifyError(new Error('fail'))",
      "applyMatchedSuggestions({ silent: true })",
      "request.get('/v1/demo', { errorNotification: 'silent' })",
      '</script>',
    ].join('\n')

    expect(checkSourceContent(okVue, 'views/Ok.vue')).toEqual([])

    const sharedModule = [
      "import { ElMessage } from 'element-plus'",
      "export const notifyError = (m) => ElMessage.error(m)",
    ].join('\n')
    expect(checkSourceContent(sharedModule, SHARED_MODULE_REL_PATH)).toEqual([])
  })

  it('enforces that no production JS or Vue file bypasses errorNotification or uses legacy request flags', () => {
    const files = collectProductionFiles(FRONTEND_SRC_DIR).sort()
    expect(files.length).toBeGreaterThan(50)

    const violations = []
    for (const filePath of files) {
      const relPath = path.relative(FRONTEND_SRC_DIR, filePath).split(path.sep).join('/')
      const content = fs.readFileSync(filePath, 'utf8')
      violations.push(...checkSourceContent(content, relPath))
    }

    expect(violations, formatViolations(violations)).toEqual([])
  })
})
