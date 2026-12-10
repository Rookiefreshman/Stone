# Stone 仓储作业系统

WMS 管业务单据和库存，WES 管波次、作业队列与派发，WCS 管工作站、指令与回执。浏览器工作台可操作入库、移库、补货、盘点、出库复核与发运、原单退货，并追踪库存流水和设备异常。

最近已发布的功能归档为 **`wms-rpt03-20261201`**，发布分支为 `release/wms-rpt03-20261201`，集成目标为 `master`。完整内容见[版本功能清单](docs/releases/wms-rpt03-20261201.md)、[功能文档入口](docs/index.md)及[启动与运行指南](docs/startup.md)。

本轮 OUT-02 在 `feature/outbound-allocation-preview` 推进出库释放前只读库存预检，显示逐行可分配量、缺口、库位批次建议及动作阻断。预检不占库存，真实释放继续在仓库锁中重新核验。2026-12-02 已完成，H2、MySQL 5.7.44 与 8.0.46 的 `clean verify` 各 57 项测试均无失败、错误或跳过，真实与模拟浏览器验证通过，详见[本轮设计合同](docs/iterations/out-02-allocation-preview.md)和[交付记录](docs/delivery-plan.md#2026-12-02-out-02-出库库存预检)。旧标签的 RPT-01 至 RPT-03 功能范围保持原值。

2026-12-10 已完成真实 MySQL 8.0.46 服务的页面验收闭环，主流程 16 个检查点和异常流程 8 个阶段通过，四类小数输入被服务端拒绝，长仓库名称下 360、390、768px 的选仓和下载通过。今日 H2 `clean verify` 60 项无失败、错误或跳过，独立 SQL 核对两 UI 仓的余额、预留、流水及状态一致。完整范围见[验收矩阵和证据](docs/acceptance/2026-12-10.md)，复现方式见[页面与接口验收脚本](scripts/acceptance/README.md)。设备仍使用模拟回执，现场业务假设和上线专项单独列出。

## 运行

需要 JDK 8 或以上和 Maven。项目编译目标为 Java 8 字节码。

```bash
mvn -B -C -ntp clean verify
java -jar target/stone-warehouse-0.1.0-SNAPSHOT.jar
```

启动后从本机浏览器打开 `http://127.0.0.1:8080/`。默认使用 H2 文件库，数据保存在工作目录下的 `data/`。这是本地信任模式，设备动作由模拟站或人工报工完成。

Cloud 环境请使用空闲应用端口，例如启动时追加 `--server.port=18090`，本机对应访问 `http://127.0.0.1:18090/`。MySQL 初建、旧库 V2 升级、环境变量及验证步骤见[启动指南](docs/startup.md)。

## 走一遍闭环

1. 点「载入演示数据」。在入库单 `DEMO-IN-001` 依次提交审核、收货；打开任务派发到模拟站，提交「已开始」「成功」。`A-01` 上架 24 件。
2. 建补货单，商品 `SKU-100`、批次 `BATCH-001`，从 `A-01` 向 `P-01` 转 8 件。审核、释放，再派发并回执。
3. 向 `P-01` 建同批次盘点单，审核并释放。派发后回执实盘 7 件，在单据中确认差异。库存流水记录盘亏 1 件。
4. 建同批次出库单，指定 `P-01` 出 4 件。审核后单单释放，或在「出库波次」中创建波次并整波释放。任务完成后复核打包并确认发运。
5. 复制已完成的出库单 ID 建退货单，退 2 件至隔离位 `Q-01`，审核收货、上架。库存页应显示 `A-01` 16 件、`P-01` 3 件、`Q-01` 2 件，均无预留。
6. 可另建作业提交失败回执，查看队列和设备槽状态。通过现场核对流程确认未作业后重新派发，或确认实物已完成并落账。

## 设计与测试

- [当前功能与文档入口](docs/index.md) · [本版归档清单](docs/releases/wms-rpt03-20261201.md)
- [获取版本、构建和启动](docs/startup.md)
- [真实页面验收矩阵](docs/acceptance/2026-12-10.md) · [脚本与证据生成](scripts/acceptance/README.md)
- [OUT-02 出库释放前库存预检设计](docs/iterations/out-02-allocation-preview.md)
- [需求、角色和验收条件](docs/requirements.md)
- [概要设计与总体流程](docs/architecture.md)
- [各模块详细设计与流程图](docs/modules.md)
- [数据库 ER 图、字段与账务时点](docs/database.md) · [DDL](src/main/resources/db/schema.sql)
- [HTTP 接口、请求示例与错误](docs/api.md)
- [后续交付顺序与完成条件](docs/delivery-plan.md)
- [集成测试](src/test/java/com/stone/warehouse/WarehouseFlowTest.java)

库存只读对账接口 `GET /api/warehouses/{warehouseId}/inventory-reconciliation`，按库位批次核对余额与完整流水合计，包含余额缺失或流水缺失的维度。差异展示和分页口径见接口设计。

库存对账工作台已交付。选择“库存对账”后可保存当前对账、查看历史快照、稳定翻页并下载 CSV。新快照接口为 `/api/warehouses/{warehouseId}/inventory-reconciliation-snapshots`，明细数量以十进制字符串传输，历史读取使用保存的数量与标签。

2026-12-01 已完成 RPT-02。H2、MySQL 5.7.44 和 MySQL 8.0.46 的 `clean verify` 各 46 项测试均无失败、错误或跳过，打包成功。Java 字节码版本为 52，`node --check` 和 `git diff --check` 通过。真实服务的工作台保存、分页、历史和下载以及浏览器失败重试、精度、切仓与移动布局检查通过。双 MySQL 旧 15 表种子库重复执行 V2 两次后均为 17 表，原在库 3 件、预留 1 件保持原值。完整记录见[交付计划](docs/delivery-plan.md)。

已交付的 RPT-03 增加“只看差异”，筛选后分页，并按当前范围下载差异 CSV。缺少任一侧的零净额维度也会显示，整份快照统计保持原值。lines 和 export.csv 的 differencesOnly 默认为 false，既有全量调用兼容。该轮没有新增数据库结构变更。2026-12-01 的 `clean verify` 在 H2、MySQL 5.7.44 与 8.0.46 各通过 49 项测试，真实与模拟接口浏览器检查通过，详见[本轮记录](docs/delivery-plan.md#2026-12-01-rpt-03-迭代设计与验收)。

可使用 `mysql` profile 连接已有数据库。确认数据库的默认字符集为 `utf8mb4` 后执行 DDL，以支持中文仓库名称和作业记录。再设置 `STONE_DB_URL`、`STONE_DB_USER`、`STONE_DB_PASSWORD`，启动时传 `--spring.profiles.active=mysql`。生产部署前需接入身份授权、设备边缘网关，并做现场联调和容量验收。

尚未安装 RPT-02 快照表的已有数据库升级前，在备份和独立演练后手动执行 [V2 快照表脚本](src/main/resources/db/migration/V2__reconciliation_snapshots.sql)。新库使用完整 DDL，当前项目由部署步骤执行结构迁移。

在独立的 `utf8mb4` MySQL 测试数据库中可设置 `STONE_TEST_DB_URL`、`STONE_TEST_DB_USER`、`STONE_TEST_DB_PASSWORD` 后运行同一条 Maven 验证命令。测试会初始化表并创建测试仓与业务数据。
