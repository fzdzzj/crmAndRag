/**
 * 历史库/前端运行期小表曾使用的模块前缀。
 *
 * <p>后端 `PermissionOperates` 枚举名本身不带模块前缀（真实 `getMyPermission` 返回裸枚举名）；
 * 仅当权限名使用下列有效历史模块前缀时才剥离前缀，再以实际权限枚举名做精确比较。
 * 未知前缀、空段或包含多个冒号的名称一律不匹配（fail-closed）。
 */
const LEGACY_PERMISSION_MODULE_PREFIXES: ReadonlySet<string> = new Set([
  'customer',
  'sales',
  'finance',
  'task',
  'report',
  'system',
  'project',
  'privacy',
  'ai',
  'knowledge',
]);

/**
 * 取权限名的实际枚举段：裸枚举名原样返回；`模块:枚举名` 仅在模块为有效历史前缀时剥离。
 * 无效名称返回 undefined，不参与匹配。
 */
export function toPermissionOperateName(name: unknown): string | undefined {
  if (typeof name !== 'string' || name.length === 0) return undefined;
  const separator = name.indexOf(':');
  if (separator < 0) return name;
  const prefix = name.slice(0, separator);
  if (!LEGACY_PERMISSION_MODULE_PREFIXES.has(prefix)) return undefined;
  const operateName = name.slice(separator + 1);
  if (!operateName || operateName.includes(':')) return undefined;
  return operateName;
}

/** 两条权限名（裸枚举名或历史 `模块:枚举名`）是否指向同一实际权限枚举。 */
export function isSamePermissionName(granted: unknown, required: unknown): boolean {
  const grantedName = toPermissionOperateName(granted);
  const requiredName = toPermissionOperateName(required);
  return (
    grantedName !== undefined &&
    requiredName !== undefined &&
    grantedName === requiredName
  );
}

/** 用户已有权限名集合是否精确包含所需权限的实际枚举名。 */
export function hasPermissionName(grantedNames: readonly string[], required: unknown): boolean {
  const requiredName = toPermissionOperateName(required);
  if (requiredName === undefined) return false;
  return grantedNames.some((name) => toPermissionOperateName(name) === requiredName);
}
