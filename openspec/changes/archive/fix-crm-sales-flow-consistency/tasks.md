# 任务清单 · 修复销售线索转化与商机审批一致性

<!-- id: fix-crm-sales-flow-consistency -->
<!-- verify: bash scripts/merge-gate.sh -->

- [x] 1. 串行化线索状态写入，保留首笔转化结果，验证回滚和重试。
      补勾依据：代码取样树 0bb2e1848bc90370a02e7112b16abd0f44d93355 的 68 项定向实跑包含 SalesLeadServiceTest 和 SalesLeadConversionH2Test，SHA-256 487d9054c87f0729b1ab9d17ce1245026b1e691ef8eb56e2511920a3eb918856。
- [x] 2. 审批使用已保存的申请和商机阶段，验证冲突拒绝及事务后向量刷新。
      补勾依据：复跑 mvn -o -B -ntp '-Dtest=SalesStageApprovalServiceTest,SalesOpportunitySemanticHookSupportTest,SemanticHookSupportTest' test 可独立验证。同一代码取样树 0bb2e1848bc90370a02e7112b16abd0f44d93355，定向实跑日志 SHA-256 487d9054c87f0729b1ab9d17ce1245026b1e691ef8eb56e2511920a3eb918856。
- [x] 3. 对齐线索编辑页的状态选项，补录前端检查点。
      补勾依据：pnpm -C frontend precommit:check 已通过。用 git diff cbe634a4 0bb2e1848bc90370a02e7112b16abd0f44d93355 -- frontend 可查页面和检查点。
- [x] 4. 验证定向回归、静态门禁与接近生产的并发行为，记录执行范围和结果。
      补勾依据：初跑聚合门禁识别两处继承自 master 的 MatchAny 旧断言及三条新增 PMD 违规。修正后以 "mvn -o -B -ntp -Dtest=SalesLeadServiceTest,SalesLeadConversionH2Test,SalesLeadWriteEndpointValidationTest,SalesStageApprovalServiceTest,SalesOpportunitySemanticHookSupportTest,SemanticHookSupportTest,SalesOpportunityServiceTest,RequestHotpathBaselineTest -Dit.test=KnowledgeBaseMemberVisibilityBoundaryIT test pmd:check spotbugs:check failsafe:integration-test failsafe:verify" 运行 70 条定向单测与 7 条 MySQL IT，全部通过，日志 SHA-256 5b08654aa15e8d43052155a5b82368ea860408139917df1950899d85e6bb268a。bash scripts/check-test-baseline.sh 用保留的全量报告与本次替换报告裁决通过。H2 覆盖本卡线索并发和回滚。
- [x] 5. 完成 A 档复核与合并授权环节。
      补勾依据：协作树 `work/handoff-enterprise-crm-agent-a-review.md` §4.1 对候选 `9a384cd4` 裁决 GO，报告 SHA-256 `bde174d7cb7f03652b643ae5f6f4edd80be8cf12fd84d8597aaf12966f6927fa`。独立复跑 `bash scripts/merge-gate.sh --with-verify` 退出码 0，日志 `work/tmp/enterprise-crm-agent-a-review/rerun-full-gate-clean.log` SHA-256 `4dba1c267c161904d8d2e6e9aae069d956c9afb6d0cd48ec8eb2c805f81ac5e1`。Owner 回复「ok」授权本地合入。运行 `git show -s --format=%P 95027138` 可核对合入节点 `95027138b21c25851be811bb9d37ffeaa7641669` 的双亲 `cbe634a456da5b5ed089498a62fbd6afdb1a5b82` 和 `c9548215879355717085c66102fe0f352cfc1ecc`。
