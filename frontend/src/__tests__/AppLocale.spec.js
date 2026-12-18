import { mount, flushPromises } from '@vue/test-utils'
import { ElMessageBox, ElPopconfirm } from 'element-plus'
import { expect, it } from 'vitest'
import App from '../App.vue'

it('uses Chinese defaults for inline and programmatic confirmations', async () => {
  const wrapper = mount(App, {
    global: { stubs: { RouterView: {
      components: { ElPopconfirm },
      template: '<el-popconfirm title="确认？" :teleported="false"><template #reference><button>打开</button></template></el-popconfirm>'
    } } }
  })
  try {
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.get('.el-popconfirm__action').text()).toBe('取消确定')
    const confirmation = ElMessageBox.confirm('继续？')
    await flushPromises()
    const buttons = document.querySelectorAll('.el-message-box__btns button')
    expect([...buttons].map(b => b.textContent.trim())).toEqual(['取消', '确定'])
    buttons[1].click()
    await confirmation
  } finally {
    ElMessageBox.close()
    wrapper.unmount()
  }
})
