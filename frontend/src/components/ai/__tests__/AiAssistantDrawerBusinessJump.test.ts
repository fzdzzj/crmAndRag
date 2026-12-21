// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, h, nextTick, ref, type Ref } from 'vue';

const state = vi.hoisted(() => ({
  messages: undefined as Ref<Array<Record<string, unknown>>> | undefined,
  push: undefined as ReturnType<typeof vi.fn> | undefined,
  currentRoute: { value: { path: '/contact/task', hash: '' } } as { value: { path: string; hash: string } },
}));

vi.mock('vue-router', () => {
  const push = vi.fn();
  state.push = push;
  return {
    useRoute: () => ({ query: {} }),
    useRouter: () => ({ push, currentRoute: state.currentRoute }),
  };
});

vi.mock('@/hooks/useAiChat', async () => {
  const { ref: vueRef } = await import('vue');
  const messages = vueRef<Array<Record<string, unknown>>>([]);
  state.messages = messages;
  return {
    useAiChat: () => ({
      messages,
      isStreaming: vueRef(false),
      error: vueRef(null),
      errorCode: vueRef(null),
      sendMessage: vi.fn(),
      loadHistory: vi.fn(),
      reset: vi.fn(),
      stop: vi.fn(),
    }),
  };
});

vi.mock('@/hooks/useAiSession', () => ({
  useAiSessions: () => ({ sessions: ref([]), refetch: vi.fn() }),
  useCreateAiSession: () => ({ mutateAsync: vi.fn() }),
  useDeleteAiSession: () => ({ mutateAsync: vi.fn() }),
  useAiSessionMessages: () => ({ data: ref(undefined), refetch: vi.fn() }),
}));

vi.mock('@/hooks/useAiAction', () => ({
  useAiAction: () => ({ loading: ref(false), statuses: ref({}), confirm: vi.fn(), cancelAction: vi.fn(), edit: vi.fn() }),
}));

vi.mock('@/components/ai/ErrorFeedbackButton.vue', async () => {
  const { defineComponent } = await import('vue');
  return { default: defineComponent({ name: 'ErrorFeedbackButtonStub', setup: () => () => null }) };
});
vi.mock('@/components/ai/KnowledgeDocumentDrawer.vue', async () => {
  const { defineComponent } = await import('vue');
  return { default: defineComponent({ name: 'KnowledgeDocumentDrawerStub', setup: () => () => null }) };
});
vi.mock('@/components/ai/CustomerInsightPanel.vue', async () => {
  const { defineComponent } = await import('vue');
  return { default: defineComponent({ name: 'CustomerInsightPanelStub', setup: () => () => null }) };
});

vi.mock('ant-design-vue', async () => {
  const { defineComponent, h: hyp } = await import('vue');
  const passthrough = (name: string, tag = 'div') =>
    defineComponent({ name, setup: (_p, { slots }) => () => hyp(tag, { class: name }, slots.default?.()) });
  const Drawer = defineComponent({
    name: 'Drawer',
    props: { open: { type: Boolean, default: false } },
    emits: ['update:open', 'close'],
    setup: (_p, { slots }) => () => hyp('div', { class: 'drawer' }, slots.default?.()),
  });
  const Button = defineComponent({
    name: 'Button',
    emits: ['click'],
    setup: (_p, { slots, emit, attrs }) => () =>
      hyp('button', { class: attrs.class, onClick: (e: Event) => emit('click', e) }, slots.default?.()),
  });
  const Input = passthrough('Input', 'input');
  const Tag = defineComponent({
    name: 'Tag',
    emits: ['click'],
    setup: (_p, { slots, emit, attrs }) => () =>
      hyp(
        'span',
        { class: attrs.class ? ['Tag', attrs.class] : 'Tag', onClick: (e: Event) => emit('click', e) },
        slots.default?.(),
      ),
  });
  const message = { success: vi.fn(), info: vi.fn(), warning: vi.fn(), error: vi.fn() };
  return { Drawer, Button, Input, Tag, message };
});

vi.mock('@/utils/error-toast', () => ({ showErrorToast: vi.fn() }));
vi.mock('@/api/apiClient', () => ({ axiosInstance: { get: vi.fn(), post: vi.fn(), put: vi.fn() } }));

import AiAssistantDrawer from '@/components/ai/AiAssistantDrawer.vue';

function mountDrawer() {
  const host = document.createElement('div');
  document.body.appendChild(host);
  const app = createApp({ render: () => h(AiAssistantDrawer, { open: true }) });
  app.mount(host);
  return { host, unmount: () => app.unmount() };
}

describe('AiAssistantDrawer CONTACT_TASK 回执引用跳转 ', () => {
  beforeEach(() => {
    state.push!.mockClear();
    state.currentRoute.value = { path: '/contact/task', hash: '' };
  });

  it('回执引用 CONTACT_TASK 走 #assist-task-<id> 深链接', async () => {
    state.messages!.value = [
      {
        role: 'assistant',
        msgType: 'text',
        content: '已完成',
        references: [{ type: 'CONTACT_TASK', id: 950012, name: 'PW合成回执任务' }],
      },
    ];
    const { host, unmount } = mountDrawer();
    await nextTick();
    const tag = host.querySelector<HTMLElement>('.refs .Tag');
    expect(tag?.textContent).toContain('PW合成回执任务');
    tag?.click();
    expect(state.push).toHaveBeenCalledWith({ path: '/contact/task', hash: '#assist-task-950012' });
    unmount();
  });

  it('业务来源标签 CONTACT_TASK 同样走 hash 深链接', async () => {
    state.messages!.value = [
      {
        role: 'assistant',
        msgType: 'text',
        content: '来源',
        sources: [{ sourceType: 'CONTACT_TASK', id: 950013, name: 'PW来源任务' }],
      },
    ];
    const { host, unmount } = mountDrawer();
    await nextTick();
    const tags = host.querySelectorAll<HTMLElement>('.sources-tags .Tag');
    expect(tags.length).toBeGreaterThan(0);
    tags[0].click();
    expect(state.push).toHaveBeenCalledWith({ path: '/contact/task', hash: '#assist-task-950013' });
    unmount();
  });

  it('已在任务页且 hash 相同再次点击同一任务：发送重新打开信号而非依赖路由变化', async () => {
    state.currentRoute.value = { path: '/contact/task', hash: '#assist-task-950012' };
    state.messages!.value = [
      {
        role: 'assistant',
        msgType: 'text',
        content: '已完成',
        references: [{ type: 'CONTACT_TASK', id: 950012, name: 'PW合成回执任务' }],
      },
    ];
    const { host, unmount } = mountDrawer();
    await nextTick();
    host.querySelector<HTMLElement>('.refs .Tag')?.click();
    expect(state.push).not.toHaveBeenCalled();
    const { assistTaskOpenRequest } = await import('@/utils/contactTaskDeepLink');
    expect(assistTaskOpenRequest.value?.id).toBe(950012);
    assistTaskOpenRequest.value = null;
    unmount();
  });
});
