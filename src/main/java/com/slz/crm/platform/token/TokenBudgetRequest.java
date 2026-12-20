package com.slz.crm.platform.token;

import com.slz.crm.platform.contract.TokenUsageType;

/**
 * 模型调用前的预算检查请求。
 *
 * @param scope 预算维度
 * @param scopeId USER 使用计量账本的用户引用（如 {@code user:42}），其余使用会话 ID、知识库 ID 或 {@code GLOBAL}
 * @param usageType 即将发生的调用类型；为空表示检查所有类型
 * @param estimatedTokens 调用方给出的预估 token 数；未知可传 0
 */
public record TokenBudgetRequest(
    TokenBudgetScope scope, String scopeId, TokenUsageType usageType, long estimatedTokens) {}
