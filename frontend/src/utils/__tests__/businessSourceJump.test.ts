import { describe, expect, it } from 'vitest';
import {
  assistTaskHash,
  businessSourceJumpTarget,
  parseAssistTaskHash,
} from '@/utils/businessSourceJump';
import {
  assistTaskOpenRequest,
  clearContactTaskOpenRequest,
  requestContactTaskOpen,
} from '@/utils/contactTaskDeepLink';

describe('businessSourceJump 共享来源跳转', () => {
  it('CONTACT_TASK 对齐任务页既有 #assist-task-<id> 深链接，不再使用 ?id=', () => {
    expect(businessSourceJumpTarget('CONTACT_TASK', '950012')).toEqual({
      path: '/contact/task',
      hash: '#assist-task-950012',
    });
    expect(assistTaskHash('950012')).toBe('#assist-task-950012');
  });

  it('其他业务来源分支保持原有目标不变', () => {
    expect(businessSourceJumpTarget('CUSTOMER', '301')).toEqual({
      path: '/client/list',
      query: { 'filters.id': '301' },
    });
    expect(businessSourceJumpTarget('SALES_OPPORTUNITY', '502')).toBe('/sale/detail/502');
    expect(businessSourceJumpTarget('CONTRACT', '603')).toBe('/sale/contract-details/603');
    expect(businessSourceJumpTarget('BUSINESS_ACTIVITY', 'a b')).toBe('/contact/activity?query=a%20b');
    expect(businessSourceJumpTarget('UNKNOWN', '1')).toBeUndefined();
  });

  it('解析任务页深链接：仅正整数合法，无效或非正整数忽略', () => {
    expect(parseAssistTaskHash('#assist-task-950012')).toBe(950012);
    expect(parseAssistTaskHash('#assist-task-0')).toBeUndefined();
    expect(parseAssistTaskHash('#assist-task-abc')).toBeUndefined();
    expect(parseAssistTaskHash('#assist-task-12x')).toBeUndefined();
    expect(parseAssistTaskHash('#assist-task-1#extra')).toBeUndefined();
    expect(parseAssistTaskHash('')).toBeUndefined();
  });

  it('同任务重复点击请求信号可再次触发且可清理', () => {
    assistTaskOpenRequest.value = null;
    expect(requestContactTaskOpen('950012')).toBe(true);
    const first = assistTaskOpenRequest.value;
    expect(first?.id).toBe(950012);
    expect(requestContactTaskOpen(950012)).toBe(true);
    const second = assistTaskOpenRequest.value;
    expect(second?.id).toBe(950012);
    expect(second!.seq).toBeGreaterThan(first!.seq);
    clearContactTaskOpenRequest(first!.seq);
    expect(assistTaskOpenRequest.value?.seq).toBe(second!.seq);
    clearContactTaskOpenRequest(second!.seq);
    expect(assistTaskOpenRequest.value).toBeNull();
    expect(requestContactTaskOpen('invalid')).toBe(false);
    expect(requestContactTaskOpen(0)).toBe(false);
    expect(assistTaskOpenRequest.value).toBeNull();
  });
});
