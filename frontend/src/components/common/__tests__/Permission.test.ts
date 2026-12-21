// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, h, nextTick, type Ref } from 'vue';
import type { EndpointKey } from '@/types/endpointPermission.gen';
import type { PermissionGrouped } from '@/types/permission';

const hookState = vi.hoisted(() => ({
  data: undefined as Ref<PermissionGrouped | undefined> | undefined,
  endpointOverride: undefined as ((key: string) => string | null | undefined) | undefined,
}));

vi.mock('@/hooks/usePremission', async () => {
  const { ref: vueRef } = await import('vue');
  hookState.data = vueRef<PermissionGrouped | undefined>(undefined);
  return { useQueryMyPermissions: () => ({ data: hookState.data }) };
});

vi.mock('@/utils/endpointPermission', async (importOriginal) => {
  const actual = await importOriginal();
  return {
    ...actual,
    permissionOfEndpoint: (key: EndpointKey) =>
      hookState.endpointOverride ? hookState.endpointOverride(key) : actual.permissionOfEndpoint(key),
  };
});

import Permission from '@/components/common/Permission.vue';

function grouped(...names: string[]): PermissionGrouped {
  return { mainPermissions: names.map((permissionsName, i) => ({ id: i + 1, permissionsName })) };
}

function render(props: { endpoint?: EndpointKey; allow?: string[] }) {
  const host = document.createElement('div');
  document.body.appendChild(host);
  const app = createApp({
    render: () => h(Permission, props as never, () => h('button', { class: 'probe' }, 'visible')),
  });
  app.mount(host);
  return {
    host,
    unmount: () => {
      app.unmount();
      host.remove();
    },
  };
}

describe('Permission.vue 权限名等价匹配', () => {
  beforeEach(() => {
    hookState.endpointOverride = undefined;
    if (hookState.data) hookState.data.value = undefined;
  });

  it('端点小表：真实裸枚举名授权可见（POST /sales/lead/convert，历史小表值带 customer:）', async () => {
    hookState.data!.value = grouped('CUSTOMER_ADD_COMPANY');
    const { host, unmount } = render({ endpoint: 'POST /sales/lead/convert' });
    await nextTick();
    expect(host.querySelector('.probe')).not.toBeNull();
    unmount();
  });

  it('端点小表：历史模块前缀响应仍可匹配（PUT /sales/lead）', async () => {
    hookState.data!.value = grouped('customer:CUSTOMER_UPDATE_CUSTOMER_COMPANY');
    const { host, unmount } = render({ endpoint: 'PUT /sales/lead' });
    await nextTick();
    expect(host.querySelector('.probe')).not.toBeNull();
    unmount();
  });

  it('端点小表：未授权、错误权限名、空列表/未加载均隐藏', async () => {
    const endpoint = 'PUT /sales/lead' as EndpointKey;
    hookState.data!.value = grouped('CUSTOMER_QUERY_COMPANY', 'CUSTOMER_UPDATE_CUSTOMER_COMPANY_ONLY_MY');
    let mounted = render({ endpoint });
    await nextTick();
    expect(mounted.host.querySelector('.probe')).toBeNull();
    mounted.unmount();

    hookState.data!.value = grouped('unknown:CUSTOMER_UPDATE_CUSTOMER_COMPANY');
    mounted = render({ endpoint });
    await nextTick();
    expect(mounted.host.querySelector('.probe')).toBeNull();
    mounted.unmount();

    hookState.data!.value = grouped();
    mounted = render({ endpoint });
    await nextTick();
    expect(mounted.host.querySelector('.probe')).toBeNull();
    mounted.unmount();

    hookState.data!.value = undefined;
    mounted = render({ endpoint });
    await nextTick();
    expect(mounted.host.querySelector('.probe')).toBeNull();
    mounted.unmount();
  });

  it('allow：裸枚举名与历史模块前缀一致，未授权/错误名/空 allow/空列表隐藏', async () => {
    const allow = ['CUSTOMER_ADD_COMPANY'];
    hookState.data!.value = grouped('CUSTOMER_ADD_COMPANY');
    let mounted = render({ allow });
    await nextTick();
    expect(mounted.host.querySelector('.probe')).not.toBeNull();
    mounted.unmount();

    hookState.data!.value = grouped('customer:CUSTOMER_ADD_COMPANY');
    mounted = render({ allow });
    await nextTick();
    expect(mounted.host.querySelector('.probe')).not.toBeNull();
    mounted.unmount();

    hookState.data!.value = grouped('CUSTOMER_ADD_COMPANY_FAKE', 'unknown:CUSTOMER_ADD_COMPANY');
    mounted = render({ allow });
    await nextTick();
    expect(mounted.host.querySelector('.probe')).toBeNull();
    mounted.unmount();

    hookState.data!.value = grouped();
    mounted = render({ allow });
    await nextTick();
    expect(mounted.host.querySelector('.probe')).toBeNull();
    mounted.unmount();

    hookState.data!.value = grouped('CUSTOMER_ADD_COMPANY');
    mounted = render({ allow: [] });
    await nextTick();
    expect(mounted.host.querySelector('.probe')).toBeNull();
    mounted.unmount();
  });

  it('未登记端点 fail-closed（即使账号有权限），并只告警一次', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    try {
      hookState.data!.value = grouped('CUSTOMER_ADD_COMPANY');
      const endpoint = 'GET /assist/my' as EndpointKey;
      const first = render({ endpoint });
      await nextTick();
      expect(first.host.querySelector('.probe')).toBeNull();
      const second = render({ endpoint });
      await nextTick();
      expect(second.host.querySelector('.probe')).toBeNull();
      expect(warn).toHaveBeenCalledTimes(1);
      first.unmount();
      second.unmount();
    } finally {
      warn.mockRestore();
    }
  });

  it('OPEN 端点（表值 null）放行，与权限列表无关', async () => {
    hookState.data!.value = undefined;
    hookState.endpointOverride = () => null;
    const { host, unmount } = render({ endpoint: 'GET /company/custom' as EndpointKey });
    await nextTick();
    expect(host.querySelector('.probe')).not.toBeNull();
    unmount();
  });
});
