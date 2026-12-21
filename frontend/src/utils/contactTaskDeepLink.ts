import { ref } from 'vue';

export interface AssistTaskOpenRequest {
  id: number;
  seq: number;
}

/**
 * 同一任务回执在任务页内再次点击时，路由目标与当前 `#assist-task-<id>` 完全相同，
 * Vue Router 不会产生新的 hash 变化；用递增请求信号通知任务页重新打开详情弹窗。
 */
export const assistTaskOpenRequest = ref<AssistTaskOpenRequest | null>(null);

let requestSeq = 0;

export function requestContactTaskOpen(rawId: string | number): boolean {
  const id = typeof rawId === 'number' ? rawId : Number(rawId);
  if (!Number.isSafeInteger(id) || id <= 0) return false;
  requestSeq += 1;
  assistTaskOpenRequest.value = { id, seq: requestSeq };
  return true;
}

export function clearContactTaskOpenRequest(seq: number): void {
  if (assistTaskOpenRequest.value?.seq === seq) {
    assistTaskOpenRequest.value = null;
  }
}
