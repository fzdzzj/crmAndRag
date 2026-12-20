import { ref } from 'vue';
import { axiosInstance } from '@/api/apiClient';
import { message as antdMessage } from 'ant-design-vue';

export interface AiActionStatus {
  pendingId: string;
  status: 'DRAFTING' | 'PENDING' | 'CONFIRMED' | 'CANCELLED' | 'EXPIRED' | 'FAILED';
  actionType?: string;
  payload?: unknown;
  references?: Array<{ type: string; id: string | number; name?: string }>;
}

const terminalStatuses: ReadonlySet<AiActionStatus['status']> =
  new Set(['CONFIRMED', 'CANCELLED', 'EXPIRED']);

/** AI 待确认操作（confirm/cancel/edit）状态与动作封装 */
export function useAiAction() {
  const loading = ref(false);
  const error = ref<string | null>(null);
  const statuses = ref<Record<string, AiActionStatus>>({});

  async function getStatus(pendingId: string): Promise<AiActionStatus | null> {
    try {
      const res = await axiosInstance.get(`/ai/actions/${pendingId}`);
      const data = res.data?.data as AiActionStatus | undefined;
      if (data?.pendingId !== pendingId) {
        delete statuses.value[pendingId];
        return null;
      }
      statuses.value[pendingId] = data;
      return data;
    } catch (e: unknown) {
      delete statuses.value[pendingId];
      error.value = (e as Error).message;
      return null;
    }
  }

  function showConfirmation(data: AiActionStatus) {
    statuses.value[data.pendingId] = data;
    error.value = null;
    if (data.status === 'CONFIRMED') antdMessage.success('已提交到 CRM');
    else if (data.status === 'CANCELLED') antdMessage.info('该操作已取消');
    else if (data.status === 'EXPIRED') antdMessage.info('该操作已过期');
  }

  async function confirm(pendingId: string): Promise<void> {
    loading.value = true;
    error.value = null;
    try {
      const res = await axiosInstance.post(`/ai/actions/${pendingId}/confirm`);
      const data = res.data?.data as Omit<AiActionStatus, 'pendingId'> | undefined;
      if (!data?.status || !terminalStatuses.has(data.status)) {
        throw new Error('未取得操作回执');
      }
      showConfirmation({ ...data, pendingId });
    } catch (e: unknown) {
      const latest = await getStatus(pendingId);
      if (latest && terminalStatuses.has(latest.status)) {
        showConfirmation(latest);
        return;
      }
      error.value = (e as Error)?.message || '确认失败';
      antdMessage.error(error.value);
      throw e;
    } finally {
      loading.value = false;
    }
  }

  async function cancelAction(pendingId: string): Promise<boolean> {
    loading.value = true;
    try {
      await axiosInstance.post(`/ai/actions/${pendingId}/cancel`);
      const latest = await getStatus(pendingId);
      if (latest?.status === 'CANCELLED') {
        antdMessage.success('已取消');
        return true;
      }
      antdMessage.info('取消请求已处理，请查看当前状态');
      return false;
    } catch (e: unknown) {
      error.value = (e as Error).message;
      antdMessage.error('取消失败');
      return false;
    } finally {
      loading.value = false;
    }
  }

  /**
   * 编辑 payload：在既有 payload 上合并字段（不整包替换）
   * 区分不同 actionType 的字段路径由后端处理，前端传完整 payload
   */
  async function edit(pendingId: string, partialPayload: unknown): Promise<unknown> {
    loading.value = true;
    try {
      // 后端 edit 接收 { payload: stringified or object }
      const body = { payload: typeof partialPayload === 'string' ? partialPayload : JSON.stringify(partialPayload) };
      const res = await axiosInstance.put(`/ai/actions/${pendingId}/edit`, body);
      const data = res.data?.data as AiActionStatus | undefined;
      if (data?.pendingId === pendingId) statuses.value[pendingId] = data;
      antdMessage.success('编辑已提交');
      return data;
    } catch (e: unknown) {
      error.value = (e as Error).message;
      antdMessage.error('编辑失败');
      throw e;
    } finally {
      loading.value = false;
    }
  }

  return {
    loading,
    error,
    statuses,
    getStatus,
    confirm,
    cancelAction,
    edit,
  };
}
