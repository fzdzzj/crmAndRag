// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, nextTick, type ComponentPublicInstance, type Ref } from 'vue';

const state = vi.hoisted(() => ({
  detail: undefined as Ref<Record<string, unknown> | undefined> | undefined,
  refetch: undefined as ReturnType<typeof vi.fn> | undefined,
  permissions: undefined as Ref<Record<string, unknown> | undefined> | undefined,
  push: undefined as ReturnType<typeof vi.fn> | undefined,
}));

vi.mock('vue-router', () => {
  const push = vi.fn();
  state.push = push;
  return { useRouter: () => ({ push }) };
});

vi.mock('@/hooks/useSalesLead', async () => {
  const { ref } = await import('vue');
  const detail = ref<Record<string, unknown> | undefined>(undefined);
  const refetch = vi.fn(() => Promise.resolve());
  state.detail = detail;
  state.refetch = refetch;
  return {
    useQuerySalesLeadDetail: () => ({ data: detail, isLoading: ref(false), refetch }),
  };
});

vi.mock('@/hooks/usePremission', async () => {
  const { ref } = await import('vue');
  const permissions = ref<Record<string, unknown> | undefined>(undefined);
  state.permissions = permissions;
  return { useQueryMyPermissions: () => ({ data: permissions }) };
});

vi.mock('ant-design-vue', async () => {
  const { defineComponent, h: hyp } = await import('vue');
  const AModal = defineComponent({
    name: 'AModal',
    props: { open: { type: Boolean, default: false }, title: { type: String, default: '' } },
    emits: ['update:open'],
    setup: (props, { slots }) => () =>
      props.open
        ? hyp('div', { class: 'modal-stub' }, [
            hyp('div', { class: 'modal-title' }, props.title),
            slots.default?.(),
          ])
        : null,
  });
  const passthrough = (name: string, tag = 'div') =>
    defineComponent({ name, setup: (_p, { slots }) => () => hyp(tag, { class: name }, slots.default?.()) });
  const ADescriptions = passthrough('ADescriptions');
  const ADescriptionsItem = defineComponent({
    name: 'ADescriptionsItem',
    props: { label: { type: String, default: '' } },
    setup: (props, { slots }) => () =>
      hyp('div', { class: 'desc-item' }, [
        hyp('span', { class: 'desc-label' }, props.label),
        hyp('span', { class: 'desc-value' }, slots.default?.()),
      ]),
  });
  const ASpin = passthrough('ASpin');
  const ATag = passthrough('ATag', 'span');
  const AButton = defineComponent({
    name: 'AButton',
    emits: ['click'],
    setup: (_p, { slots, emit, attrs }) => () =>
      hyp('button', { class: attrs.class, onClick: (e: Event) => emit('click', e) }, slots.default?.()),
  });
  return {
    Modal: AModal,
    Descriptions: ADescriptions,
    DescriptionsItem: ADescriptionsItem,
    Spin: ASpin,
    Tag: ATag,
    Button: AButton,
  };
});

import LeadDetailModal from '@/components/sale/LeadDetailModal.vue';

function grouped(...names: string[]) {
  return { mainPermissions: names.map((permissionsName, i) => ({ id: i + 1, permissionsName })) };
}

function mountModal() {
  const host = document.createElement('div');
  document.body.appendChild(host);
  const app = createApp(LeadDetailModal);
  const vm = app.mount(host) as ComponentPublicInstance & {
    open: (record: Record<string, unknown>) => void;
    close: () => void;
  };
  return {
    host,
    vm,
    unmount: () => {
      app.unmount();
      host.remove();
    },
  };
}

const convertedLead = {
  id: 950002,
  name: 'PW合成线索-可转化',
  companyName: 'PW合成转化客户',
  phone: '13800009502',
  source: '其他',
  status: 2,
  ownerName: 'PW线索业务员',
  convertedCompanyId: 1122,
  convertedContactId: 20242,
  convertedOpportunityId: null,
  convertedTime: '2026-12-21 11:44:31',
  remark: 'Playwright合成可转化线索',
};

describe('LeadDetailModal 转化关联展示', () => {
  beforeEach(() => {
    state.permissions!.value = grouped('CUSTOMER_VIEW_COMPANY', 'CUSTOMER_QUERY_COMPANY', 'CUSTOMER_QUERY_CONTACT');
    state.refetch!.mockClear();
    state.push!.mockClear();
  });

  it('展示真实客户/联系人关联、未创建商机，并可按目标权限跳转既有列表定位', async () => {
    state.detail!.value = convertedLead;
    const { host, vm, unmount } = mountModal();
    vm.open(convertedLead);
    await nextTick();
    await nextTick();
    expect(state.refetch).toHaveBeenCalled();
    const text = host.textContent ?? '';
    expect(text).toContain('查看线索详情');
    expect(text).toContain('关联客户 #1122');
    expect(text).toContain('关联联系人 #20242');
    expect(text).toContain('未创建商机');
    expect(host.querySelector('.lead-company-link')).not.toBeNull();
    expect(host.querySelector('.lead-contact-link')).not.toBeNull();

    host.querySelector<HTMLButtonElement>('.lead-company-link')?.click();
    host.querySelector<HTMLButtonElement>('.lead-contact-link')?.click();
    expect(state.push).toHaveBeenCalledWith({ path: '/client/list', query: { 'filters.id': '1122' } });
    expect(state.push).toHaveBeenCalledWith({ path: '/client/contacts', query: { 'filters.id': '20242' } });
    unmount();
  });

  it('缺少目标对象自身权限时仍展示真实关联 ID，但不渲染目标跳转入口', async () => {
    state.permissions!.value = grouped('CUSTOMER_VIEW_COMPANY');
    state.detail!.value = convertedLead;
    const { host, vm, unmount } = mountModal();
    vm.open(convertedLead);
    await nextTick();
    await nextTick();
    const text = host.textContent ?? '';
    expect(text).toContain('关联客户 #1122');
    expect(text).toContain('关联联系人 #20242');
    expect(host.querySelector('.lead-company-link')).toBeNull();
    expect(host.querySelector('.lead-contact-link')).toBeNull();
    unmount();
  });

  it('兼容历史空关联：已转化但客户/联系人/商机均为空时显示未关联且不生成链接', async () => {
    state.detail!.value = { ...convertedLead, convertedCompanyId: null, convertedContactId: null, convertedOpportunityId: null };
    const { host, vm, unmount } = mountModal();
    vm.open(convertedLead);
    await nextTick();
    await nextTick();
    const text = host.textContent ?? '';
    expect(text).toContain('暂无关联客户');
    expect(text).toContain('暂无关联联系人');
    expect(text).toContain('未创建商机');
    expect(host.querySelector('.lead-company-link')).toBeNull();
    expect(host.querySelector('.lead-contact-link')).toBeNull();
    unmount();
  });

  it('兼容仅有客户关联或仅有联系人关联及已有商机的历史部分关联', async () => {
    state.detail!.value = {
      ...convertedLead,
      convertedCompanyId: 1122,
      convertedContactId: null,
      convertedOpportunityId: 7788,
    };
    let mounted = mountModal();
    mounted.vm.open(convertedLead);
    await nextTick();
    await nextTick();
    let text = mounted.host.textContent ?? '';
    expect(text).toContain('关联客户 #1122');
    expect(text).toContain('暂无关联联系人');
    expect(text).toContain('关联商机 #7788');
    mounted.unmount();

    state.detail!.value = {
      ...convertedLead,
      convertedCompanyId: null,
      convertedContactId: 20242,
      convertedOpportunityId: null,
    };
    mounted = mountModal();
    mounted.vm.open(convertedLead);
    await nextTick();
    await nextTick();
    text = mounted.host.textContent ?? '';
    expect(text).toContain('暂无关联客户');
    expect(text).toContain('关联联系人 #20242');
    expect(text).toContain('未创建商机');
    mounted.unmount();
  });

  it('关闭后重新打开会重新拉取详情以核对最新真实关联', async () => {
    state.detail!.value = convertedLead;
    const { vm, unmount } = mountModal();
    vm.open(convertedLead);
    await nextTick();
    await nextTick();
    expect(state.refetch).toHaveBeenCalledTimes(1);
    vm.close();
    await nextTick();
    state.detail!.value = { ...convertedLead, convertedCompanyId: 2001, convertedContactId: 3002 };
    vm.open(convertedLead);
    await nextTick();
    await nextTick();
    expect(state.refetch).toHaveBeenCalledTimes(2);
    unmount();
  });
});
