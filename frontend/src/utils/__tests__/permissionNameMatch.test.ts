import { describe, expect, it } from 'vitest';
import { hasPermissionName, isSamePermissionName, toPermissionOperateName } from '@/utils/permissionNameMatch';
import { extractPermissionNames } from '@/types/permission';

describe('permissionNameMatch（真实裸枚举名 + 有效历史模块前缀精确等价）', () => {
  it('裸枚举名保持原样，历史有效模块前缀剥离为实际枚举名', () => {
    expect(toPermissionOperateName('CUSTOMER_ADD_COMPANY')).toBe('CUSTOMER_ADD_COMPANY');
    expect(toPermissionOperateName('customer:CUSTOMER_ADD_COMPANY')).toBe('CUSTOMER_ADD_COMPANY');
    expect(toPermissionOperateName('sales:SALES_UPDATE_CONTRACT')).toBe('SALES_UPDATE_CONTRACT');
    expect(toPermissionOperateName('task:TASK_VIEW_TASK')).toBe('TASK_VIEW_TASK');
    expect(toPermissionOperateName('finance:FINANCE_VIEW_INVOICE')).toBe('FINANCE_VIEW_INVOICE');
    expect(toPermissionOperateName('report:REPORT_VIEW_REPORT')).toBe('REPORT_VIEW_REPORT');
    expect(toPermissionOperateName('system:SYSTEM_CREATE_USER')).toBe('SYSTEM_CREATE_USER');
    expect(toPermissionOperateName('project:PRIVACY_PHONE_VIEW')).toBe('PRIVACY_PHONE_VIEW');
  });

  it('无效/错误权限名不参与匹配（未知前缀、空段、多冒号、空值）', () => {
    for (const invalid of [
      '',
      ':CUSTOMER_ADD_COMPANY',
      'unknown:CUSTOMER_ADD_COMPANY',
      'CUSTOMER_ADD_COMPANY:',
      'customer:',
      'customer:CUSTOMER_ADD_COMPANY:EXTRA',
      undefined,
      null,
    ]) {
      expect(toPermissionOperateName(invalid)).toBeUndefined();
    }
    expect(isSamePermissionName('customer:CUSTOMER_ADD_COMPANY', 'CUSTOMER_ADD_COMPANY')).toBe(true);
    expect(isSamePermissionName('unknown:CUSTOMER_ADD_COMPANY', 'CUSTOMER_ADD_COMPANY')).toBe(false);
    expect(isSamePermissionName('CUSTOMER_UPDATE_CUSTOMER_COMPANY', 'CUSTOMER_ADD_COMPANY')).toBe(false);
  });

  it('hasPermissionName 精确匹配枚举段，未授权/空列表/错误名均 false', () => {
    expect(hasPermissionName(['CUSTOMER_ADD_COMPANY'], 'customer:CUSTOMER_ADD_COMPANY')).toBe(true);
    expect(hasPermissionName(['customer:CUSTOMER_ADD_COMPANY'], 'CUSTOMER_ADD_COMPANY')).toBe(true);
    expect(hasPermissionName(['sales:CUSTOMER_ADD_COMPANY'], 'customer:CUSTOMER_ADD_COMPANY')).toBe(true);
    expect(hasPermissionName([], 'CUSTOMER_ADD_COMPANY')).toBe(false);
    expect(hasPermissionName(['CUSTOMER_QUERY_COMPANY'], 'CUSTOMER_ADD_COMPANY')).toBe(false);
    expect(hasPermissionName(['CUSTOMER_ADD_COMPANY_ONLY_MY'], 'CUSTOMER_ADD_COMPANY')).toBe(false);
    expect(hasPermissionName(['unknown:CUSTOMER_ADD_COMPANY'], 'CUSTOMER_ADD_COMPANY')).toBe(false);
    expect(hasPermissionName(['CUSTOMER_ADD_COMPANY'], 'customer:CUSTOMER_ADD_COMPANY_FAKE')).toBe(false);
  });

  it('extractPermissionNames 保持原始字符串，不剥离模块前缀（侧栏等其他消费者不变）', () => {
    const names = extractPermissionNames({
      mainPermissions: [
        { id: 117, permissionsName: 'customer:CUSTOMER_VIEW_COMPANY' },
        { id: 113, permissionsName: 'CUSTOMER_UPDATE_CUSTOMER_COMPANY' },
      ],
      subPermissions: [{ id: 1171, permissionsName: 'customer:CUSTOMER_VIEW_COMPANY_ONLY_MY' }],
    });
    expect(names).toEqual([
      'customer:CUSTOMER_VIEW_COMPANY',
      'CUSTOMER_UPDATE_CUSTOMER_COMPANY',
      'customer:CUSTOMER_VIEW_COMPANY_ONLY_MY',
    ]);
  });
});
