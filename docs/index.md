# 当前功能与文档入口

最近已发布的功能归档为 `wms-rpt03-20261201`，发布分支为 `release/wms-rpt03-20261201`。后续 OUT-02 已集成到 `master`，只读预检完成，三库各 57 项及真实、模拟浏览器验证通过。旧归档只覆盖 RPT-03 及此前功能，当前功能状态以需求和交付计划为准。

2026-12-10 的真实页面验收已完成主流程 16 个检查点、异常流程 8 个阶段、四类整数输入拒绝及数据库直接核对。整数截断和长名称窄屏布局修复已闭环，未覆盖范围和现场待确认规则见[验收记录](acceptance/2026-12-10.md)。

| 文档 | 内容 | 适合何时阅读 |
| --- | --- | --- |
| [启动与运行](startup.md) | 获取归档、本地 H2、MySQL 初始化与升级、启动、验证和停止 | 首次运行或部署 |
| [版本功能清单](releases/wms-rpt03-20261201.md) | 本版本已完成能力、数据结构、验证记录与未交付范围 | 接收版本或核对功能 |
| [OUT-02 设计合同](iterations/out-02-allocation-preview.md) | 出库库存预检、跨行模拟、动作阻断、只读边界及验收 | 核对本轮新增能力 |
| [真实页面验收](acceptance/2026-12-10.md) | 主流程、异常分支、输入及布局缺陷、复验状态与现场待确认项 | 判断已验证范围和未闭环边界 |
| [验收脚本说明](../scripts/acceptance/README.md) | 独立数据库、浏览器与录像依赖、运行方式及证据文件 | 重复执行页面和 API 边界验收 |
| [需求设计](requirements.md) | 业务范围、角色、约束、验收场景与追踪矩阵 | 确认需求及验收依据 |
| [架构设计](architecture.md) | DDD 分层、事务、并发、模块边界及集成方向 | 理解整体实现 |
| [模块详设](modules.md) | 入出库、退货、移库、补货、盘点、波次、执行与对账算法 | 后续编码和业务评审 |
| [数据库详设](database.md) | 17 表、108 字段、ER、索引、记账时点与升级恢复 | 数据库部署和核查 |
| [接口契约](api.md) | UUID、输入输出、分页、错误、快照及差异 CSV | 接口调用及联调 |
| [交付计划与历轮证据](delivery-plan.md) | RPT-01 至 RPT-03 历史验收、OUT-02 本轮状态及后续进入条件 | 追踪迭代状态 |
| [执行约束](../Codex.md) | Java 8、MySQL 5.7、DDD、转换及测试规则 | 修改项目之前 |

可执行结构为 [schema.sql](../src/main/resources/db/schema.sql)，现有原 15 表库的快照增量为 [V2 脚本](../src/main/resources/db/migration/V2__reconciliation_snapshots.sql)。主要业务回归见 [WarehouseFlowTest](../src/test/java/com/stone/warehouse/WarehouseFlowTest.java)，纯领域测试位于 [domain 测试目录](../src/test/java/com/stone/warehouse/domain)。

当前可独立启动的是 Stone。选定的 `stone-agent/main` 只有初始化说明，尚不包含可运行的完整 Agent。本版本无需启动 Agent、模型服务或真实设备网关即可验证本地仓储流程。
