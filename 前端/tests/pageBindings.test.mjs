import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { compileScript, compileTemplate, parse } from 'vue/compiler-sfc'

// 拆出组合函数后，漏导入的模板方法要到对应分支渲染时才会报错。
for (const page of ['dashboard/pages/Dashboard.vue', 'pixiv/pages/PixivSearch.vue']) {
  test(`${page} 模板中的变量与方法均已绑定`, () => {
    const source = readFileSync(new URL('../src/features/' + page, import.meta.url), 'utf8')
    const { descriptor, errors } = parse(source, { filename: page })
    assert.deepEqual(errors, [])
    const { bindings } = compileScript(descriptor, { id: 'page-test' })
    const template = compileTemplate({
      id: 'page-test',
      filename: page,
      source: descriptor.template.content,
      compilerOptions: { bindingMetadata: bindings }
    })
    assert.deepEqual(template.errors, [])
    // 这两个页面不使用全局实例属性，未绑定的名字会被编译为对 _ctx 的访问。
    const unknown = [...template.code.matchAll(/_ctx\.(\w+)/g)].map(match => match[1])
    assert.deepEqual(unknown, [])
  })
}
