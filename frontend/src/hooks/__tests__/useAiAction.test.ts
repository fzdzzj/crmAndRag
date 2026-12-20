import { beforeEach, describe, expect, it, vi } from 'vitest';

const api = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn() }));
const toast = vi.hoisted(() => ({ success: vi.fn(), info: vi.fn(), error: vi.fn() }));

vi.mock('@/api/apiClient', () => ({ axiosInstance: api }));
vi.mock('ant-design-vue', () => ({ message: toast }));

import { useAiAction } from '../useAiAction';

describe('跟进动作回执', () => {
  beforeEach(() => {
    vi.resetAllMocks();
  });

  it('取消后的确认显示真实状态', async () => {
    api.post.mockResolvedValue({ data: { data: { status: 'CANCELLED' } } });
    const action = useAiAction();

    await action.confirm('PA1');

    expect(toast.info).toHaveBeenCalledWith('该操作已取消');
    expect(toast.success).not.toHaveBeenCalled();
    expect(action.statuses.value.PA1?.status).toBe('CANCELLED');
  });

  it('确认应答丢失时从 CRM 读回已提交任务，避免重复提交', async () => {
    api.post.mockRejectedValue(new Error('连接中断'));
    const references = [{ type: 'CONTACT_TASK', id: '103', name: '跟进客户' }];
    api.get.mockResolvedValue({ data: { data: { pendingId: 'PA1', status: 'CONFIRMED', references } } });
    const action = useAiAction();

    await action.confirm('PA1');

    expect(api.post).toHaveBeenCalledTimes(1);
    expect(api.get).toHaveBeenCalledWith('/ai/actions/PA1');
    expect(toast.success).toHaveBeenCalledWith('已提交到 CRM');
    expect(action.statuses.value.PA1?.references).toEqual(references);
  });
});
