# Token 预检

## MODIFIED Requirements

### Requirement: 聊天入口查询同一用户的计量账本

#### Scenario: 流式聊天预估未知

- **GIVEN** Token 预算已开启，流式聊天进入请求准入
- **WHEN** 用户 N 请求生成，入口没有可用的 token 预估
- **THEN** 按 `user:N` 与 CHAT 类型查询已落账用量，统计周期分别为自然日和自然月
- **AND** 任一周期达到限额时发送 `TOKEN_BUDGET_EXCEEDED` 并关闭流

### Requirement: 用请求前余量判断预估是否可用

#### Scenario: 正数预估恰好用完尚有余量的周期

- **GIVEN** 日月均有正余额
- **WHEN** 预估 token 等于更紧的余额
- **THEN** 放行，返回该周期的上限、已用和扣除预估后的零余量

#### Scenario: 预估超出任一周期

- **GIVEN** 日或月仅剩 N 个 token
- **WHEN** 本次预估为 N + 1
- **THEN** 拒绝，并返回该周期的使用信息与重试等待时间
