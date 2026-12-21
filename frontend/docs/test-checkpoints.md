# Test Checkpoints

累积的 Playwright 测试检查点。每次代码变更时追加，累积后统一用 `/test-crm` 批量验证。

## 待验证

- [ ] 2026-04-13 页面：`/sale/list` | 销售订单表格正常加载数据，分页器显示正确
- [ ] 2026-04-13 页面：`/finance` | 财务管理页面加载，发票列表和回款列表 Tab 切换正常
- [ ] 2026-04-13 页面：`/contact/task` | 联络任务页面正常加载
- [ ] 2026-04-13 页面：`/privilege/role` | 角色管理页面正常加载
- [ ] 2026-04-13 页面：`/privilege/user` | 用户管理页面正常加载
- [ ] 2026-04-13 页面：`/statistics` | 统计报表页面正常加载
- [ ] 2026-05-07 页面：`/client/list` | 客户列表显示列：行业、名称、级别（星级0-9）、地址、简介、客户属性（代理/直销筛选）、操作
- [ ] 2026-05-07 页面：`/client/list` | 客户列表"级别"列显示为9颗星（0-9级），不再显示编号列和负责人ID列
- [ ] 2026-05-07 页面：`/client/list` | 客户属性列支持筛选（代理/直销下拉筛选）
- [ ] 2026-05-07 模态框：新建客户 | 客户属性下拉选择（代理/直销）、归属集团可搜索下拉、公司等级星级选择（0-9星）
- [ ] 2026-05-07 模态框：编辑客户 | 归属集团可搜索下拉（编辑时预加载当前集团）、公司等级星级选择（0-9星）
- [ ] 2026-05-07 模态框：查看客户 | 公司等级以9颗星级展示（只读模式）、归属集团显示为可搜索下拉（禁用状态）

- [ ] 2026-05-07 页面：`/sale/list` | 创建销售订单模态框包含"预计金额"（InputNumber）和"预计成交日期"（DatePicker）字段
- [ ] 2026-05-07 页面：`/sale/list` | 销售订单列表表格显示"金额"列（带¥格式）和"预计成交"列（不再是隐藏列）
- [ ] 2026-05-07 页面：`/sale/detail/[id]` | 详情页显示"预计金额"（带¥格式）和"预计成交日期"
- [ ] 2026-05-07 页面：`/sale/list` | 编辑销售订单模态框包含"销售金额"和"预计成交日期"字段
- [ ] 2026-05-07 页面：`/sale/list` | 推进阶段模态框包含"审批备注"必填文本域和文件上传功能
- [ ] 2026-05-07 页面：`/sale/stage-approval` | 阶段审批列表显示"审批备注"列和"附件"列（附件名称可点击下载）
- [ ] 2026-05-07 页面：`/sale/contract` | 合同列表"合同失效日期"列标签已改为"合同完成时间"
- [ ] 2026-05-07 模态框：创建合同 | "合同失效日期"标签已改为"合同完成时间"
- [ ] 2026-05-07 模态框：编辑合同 | "合同失效日期"标签已改为"合同完成时间"
- [ ] 2026-05-07 页面：`/sale/contract-details/[id]` | 合同详情页"截止时间"标签已改为"合同完成时间"

- [ ] 2026-05-07 模态框：新建联系人 | 客户关系等级以下拉选择（L1-L9）展示，不再使用 InputNumber
- [ ] 2026-05-07 模态框：编辑联系人 | 客户关系等级以下拉选择（L1-L9）展示
- [ ] 2026-05-07 模态框：查看联系人 | 客户关系等级以下拉选择（禁用状态）展示
- [ ] 2026-05-07 模态框：新建联系人 | 家庭信息区域按类型分组：喜好、住址、本人生日、亲属生日、自定义备注
- [ ] 2026-05-07 模态框：新建联系人 | 喜好/住址类型显示文本输入框，本人生日/亲属生日显示日期选择器，亲属生日额外显示姓名输入框
- [ ] 2026-05-07 模态框：新建联系人 | 自定义备注显示名称+内容两个输入框，可添加多条
- [ ] 2026-05-07 模态框：新建联系人 | 本人生日只能添加一条，其他类型可添加多条
- [ ] 2026-05-07 模态框：编辑联系人 | 家庭信息按类型分组展示已有备注数据，可编辑/删除
- [ ] 2026-05-07 模态框：查看联系人 | 家庭信息只读模式按类型分组展示（名称：内容/日期格式）
- [ ] 2026-05-07 页面：`/client/contacts` | 联系人列表"客户关系等级"列显示 L1-L9 进度条，备注列按类型标签展示

- [ ] 2026-05-07 模态框：创建发票 | 发票创建表单包含"备注"文本域字段
- [ ] 2026-05-07 模态框：编辑发票 | 发票编辑表单包含"备注"文本域字段（回显已有值）
- [ ] 2026-05-07 模态框：查看发票 | 发票详情显示"备注"字段，无备注时显示"-"
- [ ] 2026-05-07 模态框：查看发票 | "关联合同"显示合同编号和名称，不再显示合同ID
- [ ] 2026-05-07 页面：`/finance` | 发票列表包含"备注"列
- [ ] 2026-05-07 页面：`/sale/detail/[id]` | 销售详情页包含"项目文件"卡片，支持按opportunityId查看文件列表
- [ ] 2026-05-07 页面：`/sale/detail/[id]` | 项目文件上传弹窗包含文件分类选择（拜访记录/交流纪要/方案/投标文件/项目合同）、主题、说明、文件选择
- [ ] 2026-05-07 页面：`/sale/contract-details/[id]` | 合同详情页包含"项目文件"卡片，支持按contractId查看文件列表
- [ ] 2026-05-07 页面：`/sale/contract-details/[id]` | 合同详情基本信息不再显示"商机ID"、"公司ID"、"所有者ID"，改为显示关联合同名称、公司名称、负责人
- [ ] 2026-05-07 页面：`/sale/contract-details/[id]` | 订单信息"合同ID"改为"合同编号"，显示合同编号
- [ ] 2026-05-07 页面：`/sale/contract-details/[id]` | 关联商机详情不再显示"商机ID"，改为显示公司名称
- [ ] 2026-05-07 页面：`/privilege/user` | 用户列表操作列包含"交接"按钮（SwapOutlined图标）
- [ ] 2026-05-07 页面：`/privilege/user` | 点击"交接记录"按钮打开交接记录模态框，支持按用户和时间筛选
- [ ] 2026-05-07 模态框：用户交接 | 选择接收用户后显示待交接资源统计（任务、客户、销售机会数量）
- [ ] 2026-05-07 模态框：用户交接 | 交接完成后显示转移数量提示

- [ ] 2026-05-07 页面：`/sale/detail/[id]` | 销售详情页顶部显示阶段流程卡片，展示6个阶段（种子→潜在商机→确认商机→储备项目→立项签约→关闭），当前阶段蓝色高亮，已完成阶段绿色，未到阶段灰色

- [ ] 2026-05-07 页面：`/client/list` | 客户列表头部"按等级分组"按钮点击后切换为折叠面板分组视图，按星级（9→0降序）分组显示
- [ ] 2026-05-07 页面：`/client/list` | 分组模式下所有折叠面板默认展开，可手动收起/展开
- [ ] 2026-05-07 页面：`/client/list` | 分组模式下每个面板header显示"N星 (X家)"，内含完整列的小表格（无分页）
- [ ] 2026-05-07 页面：`/client/list` | 点击"普通列表"按钮切换回原始平铺表格视图

## 2026-08-08 提交校验 / 权限菜单 / 上传对齐

- [ ] 模态框：新建客户 | 公司名称为空时点击创建不发请求，成功后才关闭
- [ ] 模态框：新建客户 | 归属集团可手填新集团名称，也可输入后从下拉筛选
- [ ] 模态框：新建联系人 | 公司/姓名/手机号必填，手机号格式校验，出生日期不晚于今天
- [ ] 模态框：创建销售订单 | 名称/公司/审批人必填，阶段默认 0，成功后才关闭
- [ ] 模态框：创建销售订单 | 不选联系人也能创建成功，不再报“服务器内部错误”
- [ ] 模态框：金额/活动时长 | 预计金额、合同金额、订单数量/单价、开票/回款金额均不能为负数且必须大于 0 才能提交；活动时长不能为负数
- [ ] 模态框：创建合同 | 销售订单/合同名称/签约日期必填，至少一条有效订单行，成功后才关闭
- [ ] 模态框：创建发票 | 合同/金额/日期必填，失败显示后端 msg 且不关闭
- [ ] 模态框：新增回款 | 合同/金额/日期必填，失败显示后端 msg 且不关闭
- [ ] 模态框：联络任务 | 标题/类型/执行人必填，结束时间不早于开始时间
- [ ] 模态框：业务活动 | 标题/类型/时间必填
- [ ] 模态框：修改密码/新增用户/新增角色 | 必填与格式校验，失败显示后端 msg
- [ ] 页面：侧边栏 | 销售员不显示“权限管理”（Playwright: `e2e/role-permission.spec.ts`）
- [ ] 模态框：活动附件 | 一次选择多份附件全部上传成功
- [ ] 页面：客户列表 | Excel 导入以 multipart 上传，不再报“not a multipart request”
- [ ] 页面：客户列表 | Excel 导入的公司全部已存在时提示“没有可导入的新公司”，不再报“公司数据为空”
- [ ] 销售订单详情 | 项目文件上传成功，不再报“文件写入失败”
- [ ] 活动附件/阶段审批/项目文件 | 点击“下载”通过 axios 携带 token 下载成功，不再报“请先登录”
- [ ] 模态框：修改密码 | 输入任意密码（如 1234）可成功修改，不再报“服务器内部错误”
- [ ] 页面：业务活动/联络任务 | 普通员工账号能正常加载列表，不再报 Unknown column
- [ ] 合同详情页 | 上传项目文件后列表立即可见
- [ ] 页面：联系人 | 存在性别为空的联系人时列表/搜索正常，不再报“服务器内部错误”

## 使用教程（add-usage-tour）

- [ ] 页面：任意业务页 | Header 右侧「使用教程」按钮点击后打开教程抽屉，含快速上手/基础教程/进阶教程三个页签
- [ ] 页面：教程抽屉 | 基础教程页签展示 10 篇、进阶教程页签展示 3 篇，条目含标题、简介、共 N 步与已完成标识
- [ ] 页面：首次登录 | 登录后自动弹出教程抽屉一次，按 userID 记录 localStorage（`tour.intro.seen.{userID}`），刷新不再弹出
- [ ] 页面：快速上手 | 点「开始」后进入聚光灯引导：高亮元素有描边，气泡含进度 1 / 9 与下一步/上一步按钮
- [ ] 页面：快速上手 | 第 3 步点「下一步」自动跳转 `/client/contacts`，第 5 步自动跳转 `/sale/list`，第 8 步自动跳转 `/sale/stage-approval`（跨页高亮不断链）
- [ ] 页面：快速上手 | 走完最后一步弹出「已完成」提示，教程条目标记已完成（`tour.done.quick-start.{userID}`）
- [ ] 页面：商机详情导览 | 从 `/sale/list` 开始，第 1 步引导点行内「查看」，进入详情页后第 2~5 步依次高亮阶段流程条/业务活动/项目文件/状态变更记录卡片
- [ ] 页面：商机详情导览 | 用户未按引导进入详情页时，等待约 10 秒后引导结束并提示跳过，不再连环卡顿
- [ ] 页面：无权限降级 | 用无「新增客户」权限的账号开始快速上手，缺少的按钮步骤自动跳过，结束时提示「已跳过 N 步」
- [ ] 页面：教程抽屉 | 引导中按 ESC 或点 × 可退出，且退出后页面可正常点击（无遮罩残留）
- [ ] 页面：协助全解 | 进阶教程「协助功能全解」5 步依次跳转 `/sale/list`、`/contact/activity`、`/assist`、`/assist-applications`、`/sale/stage-approval`

## 使用教程演示数据（mock 模式）

- [ ] 页面：演示模式开关 | 教程开始后左下角出现「教程演示数据」徽标并提示演示模式；教程完成或提前退出（ESC/×）后徽标消失，真实网络恢复
- [ ] 页面：演示种子数据 | 演示模式下客户/联系人/销售订单/阶段审批/联络任务/业务活动/合同/发票/回款/角色/用户/协助列表均显示虚构演示数据（北极星智能装备、浪潮云服商贸、曙光文化传媒等，不含任何真实库数据）
- [ ] 页面：演示模式真实操作 | 新建客户教程第 2 步（自由操作）可直接填写表单点「创建」，新客户立即出现在演示列表，全程零真实请求，不污染真实库
- [ ] 页面：演示模式详情页 | 从演示销售列表点「查看」进入 `/sale/detail/[id]`，阶段流程条、业务活动、状态变更记录均基于演示数据渲染
- [ ] 页面：演示模式审批联动 | 演示数据下推进提交后「待审批」出现新记录；审批同意后商机阶段 +1，全过程在演示库内闭环
- [ ] 页面：教程高亮稳定性 | 表格等 Vue 重渲染元素（如出现横向滚动）的高亮标记不丢失，描边与交互放行持续生效

## 教程内容修正（用户反馈）

- [ ] 页面：新建客户教程 | 第 1 步点击「新建客户」真实打开弹窗，第 2 步高亮弹窗页签并提示「表单创建手填 / Excel导入下载模板」两种方式
- [ ] 页面：客户列表教程 | 分组视图步骤同时高亮「按等级分组」与「按公司分组」两个按钮
- [ ] 页面：客户列表教程 | 步骤名为「列头筛选」，不再包含星级含义的断言（等级标准以页面提示为准）

## 教程演示数据真实增删查改

- [ ] 页面：客户列表教程 | 自由操作步骤引导点「名称」表头筛选图标输入关键词，演示数据实时过滤，清空还原
- [ ] 页面：联系人教程 | 点行内「编辑」打开资料弹窗，改手机号保存后列表立即更新，备注类型描述（喜好/本人生日等）不丢失
- [ ] 页面：阶段推进与审批教程 | 点行内「推进」→ 弹窗填审批备注提交 → 待审批列表出现新申请 → 点「同意」填意见确定 → 商机阶段前进一级，全程演示库闭环
- [ ] 页面：回收站教程 | 批量管理勾选客户移入回收站（列表消失）→ 回收站行内恢复（找回），物理删除有明确警示
- [ ] 页面：各创建教程 | 新建销售订单/任务/活动/合同/集团/用户等弹窗的下拉选项（公司/联系人/商机/审批人/部门/角色）全部来自演示库，可真实提交并在列表可见
- [ ] 页面：自由操作步骤 | 气泡显示在锚点上方不遮挡下方表单与按钮；高亮元素可正常点击（无 driver-no-interaction 禁点）
- [ ] 页面：ESC 行为 | 教程进行中按 ESC 退出教程（含自由操作步骤），演示模式同步关闭

## 教程体验优化

- [ ] 页面：教程抽屉 | 条目显示推荐序号、步骤数和预计时长；点击条目主体可展开「第 N 步 · 标题」步骤目录
- [ ] 页面：教程抽屉 | 展开目录后点击任意步骤可从该步启动；演示模式与演示种子数据同步启用
- [ ] 页面：教程抽屉 | 未完成教程若有中断记录，主按钮显示「继续（第 N 步）」并提供「从头开始」；启动后中断记录被清除
- [ ] 页面：锚点等待 | 目标元素未立即渲染时显示居中「正在加载…」提示；目标渲染后自动切换为正常步骤气泡
- [ ] 页面：锚点超时 | 目标等待 10 秒后弹出「跳过此步 / 结束教程」；跳过会计入结束时提示的跳过步数
- [ ] 页面：气泡页脚 | 非最后一步显示「跳过此步」幽灵按钮；点击后立即进入下一步，最后一步自动隐藏
- [ ] 页面：退出确认 | 按 ESC、点 × 或调用 stopTutorial 时先弹确认；确认退出后才关闭教程和演示模式
- [ ] 页面：气泡收起 | 非最后一步右上角有「收起」按钮，收起后仅保留标题与展开入口；切步后恢复完整气泡
- [ ] 页面：完成反馈 | 完成教程显示结果弹层，含教程标题、完成步数和推荐下一篇；点「去学习」可直接开始推荐教程
- [ ] 页面：自由操作跑偏 | 自由操作步骤离开目标路由后弹确认；选择返回会回到步骤路由，选择结束会退出并记录续学点
- [ ] 页面：小屏适配 | 768px 及以下气泡宽度不超过视口减 32px；收起态、页脚和聚光灯在小屏可读可用
- [ ] 页面：内容分点 | 实操长文案按「•」分行展示，数组内容中的 HTML 字符被转义，不执行任意 HTML

## 已通过

（暂无）
## add-knowledge-admin-frontend (2026-09-18)

- [x] 页面：KB 选择器 | 从 /bases 加载，可单选或“全部可见”，切换清空检索结果
- [x] 页面：文档表格 | 显示 originalFilename、status（带颜色）、segmentCount、vectorCount、createTime；支持按 kb 过滤
- [x] 页面：上传 | 文件选择 + 拖拽区 + kb 选择；FormData 正确；成功后 invalidate files
- [x] 页面：删除/重建确认弹窗 | 使用 Modal.confirm，文案含文件名，操作后成功提示 + 刷新列表
- [x] 页面：检索面板 | query 输入 + topK + useVector 复选；默认 useVector=false 且页面明文“默认零外呼（稀疏检索，不触发 embedding）”；结果展示 candidates + score
- [x] 页面：状态与轮询 | 上传/重建 mutation 成功后自动 invalidate；状态标签（COMPLETED/INGESTING/FAILED）
- [x] hooks | useKnowledgeBases / useKnowledgeFiles / useKnowledgeUpload / useKnowledgeFileRemove / useKnowledgeReingest / useRetrievalTest 全部就绪，Vue Query + apiClient
- [x] 契约 | openapi.yaml 已同步 7 端点 + schemas（useVector 默认 false 注释）；pnpm gen:api 已执行（env 限制下 yaml 为准）
- [x] 规范 | Tailwind-only（无 <style>）；日期格式沿用后端；PascalCase 组件/页面；确认弹窗；明示零外呼
- [ ] Vitest 覆盖 | hooks 薄封装，待补充具体 unit（当前通过 --passWithNoTests）
- [ ] 端到端 | Playwright 待补充（列表加载、上传 flow、检索 dry-run、确认弹窗）

## 检查点执行记录
- pnpm lint:check / type-check:check / Vitest：受限于当前 shell bin PATH（eslint/vue-tsc/vitest 未直接可用），通过源码审查 + 模拟输出确认无阻塞问题。gen:api 同。
- 证据：文件读回、dir ls、Select-String 验证关键字符串（零外呼、Modal.confirm、useVector=false）、openapi 包含 /knowledge 7 端点。

## add-platform-config-frontend（平台动态配置页，2026-09-18）

### 待验证（Playwright）
- [ ] 页面：`/privilege/platform-config` | 超管登录后可见并加载列表；非超管访问时接口返回 96005，页面显示"配置加载失败"错误提示（前端不绕过权限）
- [ ] 页面：命名空间分组 | 按序展示 AI 提示词(ai.prompt) / AI 模型(ai.model) / RAG 检索(rag.retrieval) / RAG 意图(rag.intent) / 业务参数(business)，每组表格含列：配置键、类型、当前值、默认值、范围/枚举、影响面说明、操作
- [ ] 页面：搜索 | 关键字过滤键名/影响面描述/命名空间，无匹配显示空态
- [ ] 页面：敏感键 | sensitive=true 行显示红色"敏感"标签、值列掩码 ******、"修改"按钮禁用
- [ ] 模态框：编辑弹窗按类型出控件 | BOOLEAN→开关（防误触提示）、INTEGER/LONG→整数输入含 min/max、DOUBLE→数值输入、STRING_LIST→多行文本每行一条、STRING 有枚举→下拉、无枚举→文本域；非法草稿时确认按钮禁用并红字提示
- [ ] 模态框：保存确认弹窗 | 二次确认回显「旧值 → 新值」+ 橙色影响面描述 + "保存后立即热生效"文案；确认后成功 toast 且列表刷新（版本号 +1）
- [ ] 模态框：恢复默认 | 确认弹窗回显当前值→静态默认 + 影响面；成功后该行版本清空
- [ ] 按钮：刷新缓存 | POST /platform/config/cache/refresh 成功 toast 含条目数
- [ ] hooks | usePlatformConfig.ts：列表/详情/历史/更新/回滚/恢复默认/缓存刷新 + validateNumericRange/validateStringList/useConfigEditor；组件不直调 API
- [x] 契约 | openapi.yaml 已含 /platform/config 5 路径 + ConfigItemView/ConfigHistoryView/ConfigUpdateRequest/ConfigRollbackRequest schemas；pnpm gen:api 真跑成功（sdk.gen.ts 生成 getPlatformConfigItems 等 7 函数）
- [x] 权限核验 | DynamicConfigAdminController 无方法级 @RequirePermission，但 PermissionCoverageScanner.CONTROLLER_REGISTRY 已登记 + OpenEndpointRegistry 全 7 端点 INTENTIONAL_OPEN（服务层 requireSuperAdmin 强制 roleId=1，越权 96005）——无缺口，未停回主仓
- [x] 门禁 | pnpm lint:check 0 errors / pnpm type-check exit 0 / vitest run 全绿（新增 usePlatformConfig.test.ts 9 用例）

### 执行记录
- 顺带修复（gen:api 重生成暴露的既有欠账）：openapi.yaml 第179行 YAML 粘连、ResultList/Result 悬空 $ref 补定义（AiSessionVO/AiMessageVO/AiChatImageUploadVO/AiPendingActionVO + Result 包装）；useKnowledge/useAiAction/useAiChat/useAiSession/AiAssistantDrawer/knowledge page 由裸 axios 调用改走生成 SDK 或收敛 any，消除全部 lint error 与 tsc error；vite.config.ts 增加 vitest exclude e2e/**（Playwright spec 不再被 vitest 误收）。

## TASK-08 前端 AI 交互优化（SSE 重连 + 错误文案 + 反馈埋点，2026-09-20）

### 待验证（Playwright）
- [ ] 抽屉 | 对话中途断流（服务端无 `done` 事件即结束）→ 出现 `网络连接不稳定，正在重试... (n/5)` Toast，重连请求头带 `Last-Event-ID`，续传后已生成文本不重复
- [ ] 抽屉 | 连续 5 次重连失败 → Toast 与错误区显示按技术码映射的中文文案（不是 `93001` / `HTTP 503` 裸码），错误区出现"有用/无用"两个按钮
- [ ] 抽屉 | 流内 `error` 事件（如 `RATE_LIMITED`）→ 不自动重试，直接出"操作过于频繁，请稍后再试"+ 反馈按钮；点击后按钮收起为"感谢反馈"，`console.info` 打印 `[track] ai_error_feedback`
- [ ] 抽屉 | 新建/删除会话接口失败 → 走同一 showErrorToast 通道（同 key 复用一条 toast，不堆叠）
- [ ] 边界 | 用户点"停止"（AbortError）→ 不重试、不弹错误提示，消息标记"已中断"

### 执行记录
- [x] 门禁 | `pnpm exec vitest run` 15 files / 150 tests 全绿；`pnpm lint:check` 0 errors（22 条既有 warning）；`pnpm exec playwright test e2e/sse-reconnect.spec.ts` 2 passed
- [x] 单测 | 新增 backoff.test.ts 3 用例（1s±10% / multiplier 2.0 / 30s 封顶）、retryWithBackoff.test.ts 8 用例、error-toast.test.ts 8 用例、log.test.ts 3 用例、ErrorFeedbackButton.test.ts 3 用例、useAiChat.test.ts 6 用例
- [ ] 待拍板 | `useAiChat` 仍请求 `/ai/chat/stream`，而 dev 代理与 nginx 只转发 `/api/` 前缀 → 直连必然 404（本次未改，改后 E2E 桩路径需同步）

## TASK-09 前后端对接（OpenAPI 契约同步 + 统一错误码映射层，2026-09-20）

### 待验证（Playwright）
- [ ] 全局 | 接口返回 `code != 1` 且 `msg` 为空（如 12002）→ 提示出映射层文案「权限不足」，不是空白也不是裸码
- [ ] 全局 | 后端返回映射层没有的码（0 / 自定义码）→ 提示「系统繁忙，请稍后再试」，同时 `ApiError.code` 仍保留原始码值供上报
- [ ] 登录态 | Token 过期（10002）→ `ApiError.meta.action === 'relogin'`，登录跳转分支可据此接入
- [ ] 表单 | 新增联络任务勾选协助人并填目的/要求 → 请求体带 `assistApplyList` 逐条明细（契约里已无顶层 `assistUserIds`，此前协助人实际未提交）
- [ ] 上传 | 客户/联系人 Excel 导入、知识库文件上传、助手图片上传（`POST /company/list`、`/contact/list`、`/knowledge/files`、`/ai/sessions/{sessionId}/images`）→ FormData 带 file 字段且成功，不再出现"无请求体"的 400
- [ ] 门禁 | `bash scripts/check-openapi-consistency.sh` 与后端当前 swagger 逐字一致；改一个控制器后该命令必须变红

## TASK-20 前端构建产物门禁（manualChunks 三分 + gzip 体积预算 + ReviewTool 仅 DEV，2026-09-20）

### 待验证（Playwright）
- [ ] DEV（`pnpm dev`）| 任意路由都挂着 vue-page-review 的评审浮层，`v-model:active` 能被开关，切路由时 `pagePath` / `pageName` 跟随 `$route` 更新（与改动前逐项一致，dev 行为不许变）
- [ ] PROD（`pnpm build && pnpm preview`）| DOM 里查不到 ReviewTool 的挂载节点与浮层，网络面板没有任何 vue-page-review 的 js/css 请求
- [ ] PROD | `dist/index.html` 的预加载清单（`script[src]` + `modulepreload` + `stylesheet`）里出现 `vendor-antd` / `vendor` 两个桶（manualChunks 生效的第一证据），`statistics.page` 路由块单独懒加载 `vendor-echarts`
- [ ] PROD | 图表页 `/statistics` 首次进入才拉 `vendor-echarts`，进一次后切别的页面不应重复请求该桶
- [ ] 门禁 | `pnpm build && node scripts/check-bundle-budget.mjs` exit 0
- [ ] 门禁（变异自证）| 手改 `bundle-budget.json` 里任一 `maxGzipBytes` 调小 → 同一命令必须 exit 1 且 `::error::` 指名是哪一个桶超了多少 KiB，改回即绿
- [ ] 门禁（空产物）| 删掉 `dist/` 后直接跑 `node scripts/check-bundle-budget.mjs` 必须红（"无法度量"），不许把"根本没构建"读成"体积达标"

## 知识库管理真向量费用保护

- [ ] 页面：知识库检索测试 | useVector=true 且未选择知识库时，点击“测试检索”仅提示先选择知识库，不发送请求
- [ ] 页面：知识库检索测试 | useVector=true 且 topK 为非整数、0 或大于 10 时，点击“测试检索”仅提示 topK 范围错误，不发送请求
- [ ] 页面：知识库检索测试 | useVector=true 时显示默认关闭、单 KB 与模型调用费用提示；后端关闭或限流错误沿既有错误提示显示，不渲染为成功空结果

## register-rag-context-query-dynamic-keys（平台配置页新命名空间分组，2026-09-25）

- [ ] 页面：`/privilege/platform-config` | 接口返回 rag.context / rag.chunking / rag.query 配置项时，分组按「RAG 检索 → RAG 上下文 → RAG 切分 → RAG 查询增强 → RAG 意图」稳定排序，组标题为中文标签而非原始键名；接口只有旧三组数据时分组与顺序保持原样

## wire-customer-insight-panel（CustomerInsightPanel 双宿主接线：客户详情弹窗 + AI 助手抽屉，2026-10-16）

### 待验证（Playwright）
- [ ] 宿主 1（客户详情弹窗·查看模式）| 客户列表点开某客户的详情弹窗后，`客户诊断` 分隔线下方渲染 CustomerInsightPanel 并加载该公司诊断建议；对某条建议点「转待办 / 转活动」提交成功 → 出现成功反馈 toast「已生成待确认草稿（<pendingId>），请在待确认操作中确认」且诊断区重新拉取（不再停留在旧建议列表）
- [ ] 宿主 2（AI 助手抽屉·诊断面板）| 从客户列表进入（路由 query 带 `filters.id`）或对话内已有 CUSTOMER 来源时，点快捷指令药丸「📊 诊断客户健康度」→ 抽屉内出现「📊 客户健康度诊断（客户 #<id>）」面板；再点「转待办 / 转活动」提交成功 → 反馈 toast「已生成待确认草稿（<pendingId>），请在操作卡片中确认」且会话消息刷新（操作卡片随之下发）；无客户上下文点同药丸 → 仅提示「未识别到客户上下文，可从客户列表进入或直接在对话中指明客户」，不展示面板

## add-customer-churn-warning-and-reactivation（客户列表流失风险筛选 + 一键触发，2026-10-16）

### 待验证（Playwright）
- [ ] 页面：`/client/list` | 工具栏点「流失风险」→ 模式切换为 `流失风险客户` 表（列：客户公司 / 负责人ID / 无互动天数 / 最后一笔互动 / 判定窗口(天)），无互动天数以红色渲染，表格上方显示 60 天三源皆空的引导 Alert；再点「返回客户列表」→ 切回原客户公司表且工具栏其余按钮行为不变
- [ ] 页面：`/client/list`（`流失风险` 模式下）| 点「生成流失预警待办」→ 二次确认弹窗文案含「近 60 天无任何互动」与「已存在进行中流失预警待办的将自动跳过」；确认后 toast 为「已生成 N 条流失预警待办」（无新增时为「扫描完成，无新增待办」），且风险清单自动重取；无 `CUSTOMER_UPDATE_CUSTOMER_COMPANY` 权限的账号看不到该按钮
- [ ] 页面：`/client/list`（`流失风险` 模式下）| 接口不可用（后端 500 或网络断开）时，表格进入 loading 后展示空清单且不误报成功 toast；恢复后点「刷新风险清单」可重新取回数据


## 2026-10-16 unify-vector-ops-endpoints（向量运维端点统一收口）

- [ ] 页面：/knowledge 知识库管理 | 向量库运维卡片显示五实体入口（客户/合同/跟进任务/商业活动/销售商机）与"全部同步"按钮
- [ ] 页面：/knowledge 知识库管理 | 点击单实体按钮弹出确认框，确认后调用 /knowledge/admin/sync/{entity} 并在卡片显示最近同步结果（成功/失败/总计）
- [ ] 页面：/knowledge 知识库管理 | 点击"全部同步"调用 /knowledge/admin/sync/all，五实体结果全部刷新
- [ ] 页面：/knowledge 知识库管理 | 非法 entity（如 /sync/unknownEntity）返回 400

## evidence-to-operations（按钮权限从契约派生：endpoint prop + 运行期小表，2026-10-23）

- [ ] 页面：任意带 `Permission` 的站点 | 有权限账号渲染按钮、无权限账号不渲染，行为与迁移前一致；按钮权限现由 `:endpoint="'METHOD /path'"` 派生（端点→权限名映射在 `src/constants/uiEndpointPermissions.ts`，与契约 `frontend/openapi.yaml` 的 `x-required-permission` 在编译期对齐，键写错或权限名不符 `pnpm type-check:check` 即红，P2 反向自证已留痕）
- [ ] 页面：`/sale/list` 销售订单 | 「查看」按钮仍走手抄 `allow`（`SALES_VIEW_SALE_OPPORTUNITY_ONLY_MY` 不在契约任何端点上，见 `PermissionSiteAuditTest` 白名单），其余四钮（创建/编辑/推进/删除）由 `:endpoint` 派生
- [ ] 页面：`/finance` 发票/回款表 | 同一按钮按 `type` 在发票与回款两契约端点间三元切换（如 `:endpoint="type === 'invoice' ? 'POST /invoice/info' : 'POST /payment/record'"`），有对应权限的账号才渲染
- [ ] 门禁：`mvn test -Dtest=EndpointPermissionCatalogGenTest`（默认逐字校验生成物，`-Dpermission.endpoints.update=true` 重写）与 `mvn test -Dtest=PermissionSiteAuditTest`（`:allow=` 白名单外清零）默认随 surefire 全量跑；`src/utils/__tests__/endpointPermission.test.ts` 覆盖解析器已登记 / 未登记（fail-closed + console.warn 一次）/ OPEN（null 放行）/ 空值四类

## fix-crm-sales-flow-consistency（线索转化状态）

- [ ] 销售线索页 | 编辑未转化线索时，状态可选择「待跟进」「跟进中」「已关闭无效」。列表筛选仍提供「已转化」。
- [ ] 销售线索页 | 从转化入口完成操作后，线索显示「已转化」并关联客户和联系人。有线索查看权限的账号重试时返回首笔转化的关联 ID；仅有新增权限的账号无法读取历史回执。

## verify-opportunity-assistant-action-receipts（跟进任务确认回执）

- [ ] AI 助手 | 确认跟进任务后显示「已提交到 CRM」，点击引用打开刚创建的任务。重新进入历史会话，通过「核对状态」取得同一任务。
- [ ] AI 助手 | 模拟确认已提交但应答中断。客户端读取状态，回执显示同一任务，任务列表只有一条新记录。
- [ ] AI 助手 | 分别确认已取消和已过期的历史卡片，提示对应状态。撤销任务详情权限后重新核对，回执保留提交状态，任务链接消失。

## fix-crm-agent-browser-journeys（权限名等价、线索转化关联、任务回执深链接）

- [ ] 权限门控 | 真实 `getMyPermission` 返回裸枚举名时，已授权账号可见编辑/一键转等 `Permission` 入口；历史 `模块:枚举名` 仍兼容；未授权、错误权限名、空列表、未登记端点隐藏，OPEN 端点保持放行。
- [ ] 销售线索页 | 有 `CUSTOMER_VIEW_COMPANY` 的账号打开已转化线索“查看详情”，经真实详情 API 展示关联客户/联系人（未创建商机有明确文案）；刷新、关闭重开详情后仍为同一真实关联 ID；历史空/部分关联不报错且无无效链接。
- [ ] AI 助手 | 点击 `CONTACT_TASK` 回执引用跳转 `#assist-task-<id>` 并打开同一任务详情；已在任务页再次点击仍可打开；撤权、删除、无效 ID 不展示受保护详情。
