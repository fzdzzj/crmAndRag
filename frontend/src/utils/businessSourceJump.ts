import type { RouteLocationRaw } from 'vue-router';

/** 任务页既有深链接：`#assist-task-<id>`。 */
export function assistTaskHash(id: string | number): string {
  return `#assist-task-${id}`;
}

/** 解析任务页既有深链接；非正整数或格式不符返回 undefined（不打开详情）。 */
export function parseAssistTaskHash(hash: string): number | undefined {
  const matched = /^#assist-task-(\d+)$/.exec(hash);
  if (!matched) return undefined;
  const id = Number(matched[1]);
  return Number.isSafeInteger(id) && id > 0 ? id : undefined;
}

/**
 * 共享业务来源跳转目标（回执引用、行内引文、来源标签共用）。
 * `CONTACT_TASK` 对齐任务页既有 `#assist-task-<id>` 深链接；其余分支保持原有目标。
 */
export function businessSourceJumpTarget(type: string, id: string): RouteLocationRaw | undefined {
  if (type === 'CUSTOMER') {
    return { path: '/client/list', query: { 'filters.id': id } };
  }
  if (type === 'SALES_OPPORTUNITY') {
    return `/sale/detail/${id}`;
  }
  if (type === 'CONTRACT') {
    return `/sale/contract-details/${id}`;
  }
  if (type === 'BUSINESS_ACTIVITY') {
    return `/contact/activity?query=${encodeURIComponent(id)}`;
  }
  if (type === 'CONTACT_TASK') {
    return { path: '/contact/task', hash: assistTaskHash(id) };
  }
  return undefined;
}
