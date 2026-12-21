# 任务清单 · CRM 业务召回当前权限

<!-- id: fix-business-retrieval-current-scope -->
<!-- verify: bash scripts/merge-gate.sh --with-verify -->

- [x] 1. 候选按实体隔离，校验合法的独立档位和候选主键。
      补勾依据：`mvn -o -B -ntp '-Dtest=ContactTaskActionExecutorTest,*PendingAction*Test,BusinessRetrievalServiceTest,BusinessRecordAccessServiceTest,DataScopeDeptScopeTest' test pmd:check`，70 条定向测例均通过，日志 `target/action-receipt-java-final.log` SHA-256 `791402a2bb65e840844a61a92c04963c6ff321e316d410ca1906ac4adc08d09b`。
- [x] 2. CRM 当前权限按实体批量复核，验证转交、软删除、当前引用。
      补勾依据：`mvn -o -B -ntp -Dit.test=BusinessRetrievalRowAccessIT failsafe:integration-test failsafe:verify` 可复跑。组合验证中该类真 MySQL 报告为 1 条通过，`target/failsafe-reports/com.slz.crm.server.service.impl.BusinessRetrievalRowAccessIT.txt` 当轮 SHA-256 `135adb19fd92b27581b56b058de70df8fcae66cd0ec17c3e194be68ea9816b34`。
- [x] 3. 记录聚合门禁、A 档独立复核和合入授权。
      补勾依据：协作树 `work/handoff-enterprise-crm-agent-a-review.md` §4.2 对候选 `9a384cd4` 裁决 GO，报告 SHA-256 `bde174d7cb7f03652b643ae5f6f4edd80be8cf12fd84d8597aaf12966f6927fa`。独立复跑 `bash scripts/merge-gate.sh --with-verify` 退出码 0，日志 `work/tmp/enterprise-crm-agent-a-review/rerun-full-gate-clean.log` SHA-256 `4dba1c267c161904d8d2e6e9aae069d956c9afb6d0cd48ec8eb2c805f81ac5e1`。Owner 回复「ok」授权本地合入。运行 `git show -s --format=%P 95027138` 可核对合入节点 `95027138b21c25851be811bb9d37ffeaa7641669` 的双亲 `cbe634a456da5b5ed089498a62fbd6afdb1a5b82` 和 `c9548215879355717085c66102fe0f352cfc1ecc`。
