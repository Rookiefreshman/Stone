# HTTP 接口设计

所有路径以 `/api` 开头，写请求使用 JSON。ID 为服务端生成的 UUID，枚举使用大写英文，日期为 ISO 8601 日期。成功返回 HTTP 200 和资源／查询对象。失败返回 `{"code":"INSUFFICIENT_STOCK","message":"第 1 行的合格可用库存不足"}`。作业台与 API 同源，默认仅本机访问。上线服务需要企业身份、仓库数据域、设备身份和接口授权。

分页列表支持 `limit`（默认 50，1–200）及 `offset`（默认 0）。列表返回数组，少于 limit 表示到末页。实时列表在写入同时发生时允许翻页漂移，RPT-02 的同一快照明细提供稳定分页和导出。基础目录直接返回数组。

## 接口清单

| 方法 | 路径（省略 /api） | 请求 | 响应或行为 |
| --- | --- | --- | --- |
| GET / POST | /warehouses | 新增填 code、name | 仓库列表 / Master |
| GET | /warehouses/{warehouseId}/catalog | — | {skus, locations, devices} 三个 Master 列表 |
| POST | /warehouses/{warehouseId}/skus | code、name | Master |
| POST | /warehouses/{warehouseId}/locations | code、name、locationType | Master |
| POST | /warehouses/{warehouseId}/devices | code、name、deviceMode | Master |
| PUT | /devices/{deviceId}/state | {state} | Master；运行中的设备不能停用 |
| GET / POST | /warehouses/{warehouseId}/documents | 分页 / DocumentInput | Document 列表 / Document |
| GET | /documents/{documentId} | — | {document, lines, tasks, audit} |
| POST | /documents/{documentId}/actions/{action} | {reason} | Document |
| GET / POST | /warehouses/{warehouseId}/waves | 分页 / {code, priority, documentIds} | Wave 列表 / Wave |
| GET | /waves/{waveId} | — | {wave, documents}，按波次成员顺序 |
| POST | /waves/{waveId}/actions/{action} | {reason} | Wave；action 为 RELEASE 或 CANCEL |
| GET | /warehouses/{warehouseId}/tasks | 分页 | READY、RUNNING、EXCEPTION 的 Task 列表 |
| GET | /tasks/{taskId} | — | {task, document, commands, events}，events 属于最新轮次 |
| POST | /tasks/{taskId}/dispatch | {deviceId} | Command，新建执行轮次 |
| POST | /tasks/{taskId}/reconcile | {completed, observedQuantity?, reason} | Task |
| GET | /tasks/{taskId}/commands | — | 全部轮次的 Command 列表 |
| GET | /commands/{commandId} | — | {command, task, events} |
| POST | /commands/{commandId}/events | EventInput | Command |
| GET | /warehouses/{warehouseId}/inventory | 分页 | 库存余额数组 |
| GET | /warehouses/{warehouseId}/ledger | 分页 | 库存流水数组 |
| GET | /warehouses/{warehouseId}/inventory-reconciliation | 分页 | 余额与全量流水对账数组，契约见下文 |
| GET / POST | /warehouses/{warehouseId}/inventory-reconciliation-snapshots | 分页 / {requestKey} | 快照元数据列表 / 创建或返回已有快照 |
| GET | /warehouses/{warehouseId}/inventory-reconciliation-snapshots/{snapshotId} | — | 快照元数据 |
| GET | /warehouses/{warehouseId}/inventory-reconciliation-snapshots/{snapshotId}/lines | 分页 | 冻结明细数组，数量使用十进制字符串 |
| GET | /warehouses/{warehouseId}/inventory-reconciliation-snapshots/{snapshotId}/export.csv | — | UTF-8 CSV 下载 |

## 写请求、约束和示例

- Master 新增使用 1–40 位字母、数字、点、下划线或连字符编码及 1–100 位名称。locationType 为 STORAGE、PICK_FACE、QUARANTINE。deviceMode 为 SIMULATOR、MANUAL。设备默认为 ENABLED，启停使用 ENABLED、DISABLED。
- 单据外部编号 1–64 位，可额外含冒号与斜杠。相同仓库、类型和规范化外部编号，且原始请求字段的反序列化值一致，返回当前单据；改变内容报 409。明细 1–100 行，顺序参与去重。数量每行 1–1,000,000,000，盘点请求省略数量。
- 波次 1–50 张不同、同仓且已审核的出库单，priority 为 0–100。按 documentIds 顺序分配，释放任一单失败即全部回滚。
- 审核、收货、取消、释放、确认差异、复核和异常核对要求 reason，1–240 字符，用于记录现场证据。退拣取消须写明已返原位及核对依据。
- 回执编号 1–64 位，字符集与外部编号相同。STARTED 后才能 SUCCEEDED；FAILED 允许从 SENT/STARTED 提交且 detail 必填。盘点成功或核对确认已盘必须填 observedQuantity，整数 0–1,000,000,000,000。其他回执省略此字段。

| document.kind | batchCode | sourceId | destinationId | 其他 |
| --- | --- | --- | --- | --- |
| INBOUND | 必填 | 省略 | 必填 | 可填 expiresOn；首次入库定义批次 |
| OUTBOUND | 可选 | 可选 | 省略 | 留空自动 FEFO 分配 |
| RETURN | 必填 | 省略 | 必填，必须隔离位 | sourceDocumentId 为同仓已发运出库单 |
| TRANSFER | 必填 | 必填 | 必填 | 同仓，不同库位 |
| REPLENISH | 必填 | 存储位 | 拣选位 | 同仓，不同库位 |
| COUNT | 必填 | 必填 | 省略 | quantity 省略；释放时系统记快照 |

入库建单示例使用目录接口返回的 UUID。

```json
{
  "kind": "INBOUND",
  "externalRef": "ERP:PO-24001",
  "lines": [
    {
      "skuId": "b9ffc357-275a-42f1-a174-f55f30d9ad9e",
      "batchCode": "L202611",
      "expiresOn": "2027-11-01",
      "destinationId": "daefdd03-2b23-4ec6-aae4-225059467510",
      "quantity": 24
    }
  ]
}
```

先提交 `{"eventKey":"station-01:1","eventType":"STARTED"}`，随后提交盘点成功回执。

```json
{"eventKey":"station-01:2","eventType":"SUCCEEDED","observedQuantity":23}
```

异常核对确认未作业后，任务重新进入 READY。

```json
{"completed":false,"reason":"班组长核对源位与工作站，料箱未移动"}
```

## 读响应和错误

| 对象 | 响应字段（举要） |
| --- | --- |
| Master | id、warehouseId、code、name、locationType、deviceMode、state |
| Document | id、warehouseId、kind、externalRef、sourceDocumentId、state、createdAt |
| Line | id、lineNo、skuId、lotId、batchCode、sourceId、destinationId、quantity |
| Wave | id、warehouseId、code、priority、state、reason、createdAt |
| Task | id、documentId、lineId、lotId、batchCode、sourceId、destinationId、quantity、observedQuantity、state、attempt |
| Command | id、taskId、deviceId、attempt、state、createdAt |
| Event | eventKey、eventType、observedQuantity、detail |
| Stock | locationId、locationCode、locationType、skuId、skuCode、lotId、batchCode、expiresOn、onHand、reserved、available |
| Ledger | id、taskId、locationId、lotId、batchCode、reason、deltaOnHand、deltaReserved、createdAt |
| Audit | id、taskId、action、detail、createdAt |

- 400：字段格式、库位类型不符、跨仓引用、实盘数量形态或未知枚举。
- 404：目标业务实体或所引用的主数据不存在。
- 409：状态冲突、数量不足、设备忙、盘点冻结、波次占用、退货超过原发运、重复键或旧轮次。
- 断线后查询业务对象。设备回执以相同 eventKey、eventType、数量和原因安全重放。业务动作重复通常返回 409，客户端以读取到的目标状态判断第一次处理结果。

## 外部集成契约设计

上线由 ERP/OMS 适配层将原单、货主、仓、行号和批次规范化，调用建单接口；对外回传完成事件带 eventId、bizType、externalRef、仓库、行/批次数量、发生时间和业务关联键。WES 与现场边缘网关使用命令 ID 和轮次关联，通过 Inbox 去重，通过 Outbox 保证提交后发布。网关回执带设备身份、指令 ID、回执编号、状态、现场时间和故障码。现场心跳与告警独立于业务成功回执；设备的能力、模式、实时位置及互锁按现场协议接入。

## RPT-01 库存只读对账

`GET /api/warehouses/{warehouseId}/inventory-reconciliation?limit=50&offset=0` 按库位和批次返回对账结果。已存在的余额维度与已存在的流水维度取并集，随后关联该仓的完整流水合计，最后分页。排序固定为 locationId、lotId 升序。

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| locationId、lotId | UUID 字符串 | 对账维度，用于关联库位目录、单据和任务 |
| balancePresent、ledgerPresent | boolean | 是否真实存在余额行、是否存在至少一条流水 |
| onHand、reserved | 整数 | 当前余额，余额行缺失时展示 0 |
| ledgerOnHand、ledgerReserved | 整数 | 全量流水各类增减的合计，流水缺失时展示 0 |
| differenceOnHand、differenceReserved | 整数 | 余额减对应流水合计 |
| consistent | boolean | 双方均存在且两种差额均为 0 时为 true |

响应中的流水合计和差额使用任意精度整数计算，避免较大异常历史总额导致溢出。接入方应使用精确整数解析，超过 JavaScript 安全整数范围的值需由支持任意精度的客户端处理。

```json
[
  {
    "locationId": "daefdd03-2b23-4ec6-aae4-225059467510",
    "lotId": "693e79c7-ccef-4768-a77d-4590de16896b",
    "balancePresent": true,
    "ledgerPresent": true,
    "onHand": 24,
    "reserved": 4,
    "ledgerOnHand": 23,
    "ledgerReserved": 4,
    "differenceOnHand": 1,
    "differenceReserved": 0,
    "consistent": false
  }
]
```

缺失一侧时，即使数值差额为 0，consistent 也为 false。历史导入只有期初余额时会显示流水缺失，需核实合法期初来源，保留原始证据。查询只展示差异，后续修复需走独立业务补偿和审计流程。

分页参数与其他列表相同，越界返回 400。无数据或未知仓库返回空数组。单次请求在只读 REPEATABLE_READ 事务中查询，跨页多次请求可随业务写入发生漂移。固定结果的翻页和日结资料导出使用下文 RPT-02 快照接口。接口沿用当前本地信任访问模式，仓域授权见 IAM-01 计划，Agent 适配见 AGT-01 计划。


## RPT-02 固定对账快照与 CSV 导出

### 创建和幂等

`POST /api/warehouses/{warehouseId}/inventory-reconciliation-snapshots` 保存一次完整对账结果。requestKey 为必填 1 至 64 位字符串，允许字母、数字、点、下划线、连字符、冒号与斜杠。服务端将请求键规范化为大写，同仓仅字母大小写不同的键返回同一快照，响应 requestKey 使用规范化值。工作台为一次保存动作生成请求键，网络失败重试时继续使用同一个键，成功后下一次保存使用新键。

```json
{"requestKey":"count-review-20261201-001"}
```

创建在仓库锁内完成头与全部冻结行的同事务提交。同仓相同 requestKey 返回原快照和原 ID，即使当前余额或流水已经变化。新键生成新快照。并发相同请求只保留一份完整结果，捕获失败时头与明细全部回滚，原键可重试。空仓创建成功，rowCount 和 differenceCount 为 0。

响应为元数据对象，JSON 中的计数为整数。

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| id | UUID 字符串 | 固定结果的快照 ID |
| warehouseId | UUID 字符串 | 快照所属仓库 |
| requestKey | 字符串 | 创建请求的幂等键 |
| createdAt | 日期时间字符串 | 快照头的数据库记录时间 |
| rowCount | long 整数 | 冻结维度数 |
| differenceCount | long 整数 | consistent 为 false 的冻结维度数 |

createdAt 用于显示和查找保存记录。快照表示捕获事务所保存的余额和历史流水净额，时间字段不提供任意墙钟时刻的数据库回放。

### 历史列表与冻结明细

`GET /api/warehouses/{warehouseId}/inventory-reconciliation-snapshots?limit=50&offset=0` 返回元数据数组，按 createdAt 降序、id 升序排序。`GET .../{snapshotId}` 返回该仓单个快照的元数据。

`GET .../{snapshotId}/lines?limit=50&offset=0` 返回冻结明细数组，按 locationId、lotId 升序排序。相同 snapshotId 的跨页结果保持一致，后续业务写入和资料标签变化不改变这些行。

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| locationId、lotId | UUID 字符串 | 捕获时的对账维度 |
| locationCode、skuCode、batchCode | 字符串或 null | 捕获时冻结的显示标签 |
| balancePresent、ledgerPresent | boolean | 捕获时两侧数据的实际存在性 |
| onHand、reserved | 十进制整数字符串 | 冻结的在库与预留，缺失余额按 "0" |
| ledgerOnHand、ledgerReserved | 十进制整数字符串 | 冻结的完整流水合计，缺失流水按 "0" |
| differenceOnHand、differenceReserved | 十进制整数字符串 | 冻结余额减冻结流水合计 |
| consistent | boolean | 两侧均存在且两种差额均为零 |

RPT-02 的全部数量字段使用字符串，以便浏览器精确处理超过 JavaScript 安全整数范围的值。RPT-01 的数量响应仍使用 JSON 整数。

异常历史流水中的跨仓维度不会被静默丢弃，locationId、lotId 及其聚合数量仍保留。标签按归属分别冻结，外仓或缺失库位的 locationCode 为 null，外仓或缺失商品对应的 skuCode 与 batchCode 为 null。库位归属与商品归属分别判断，同仓一侧的合法标签仍可显示。CSV 对相同空标签输出空字段，避免泄露外仓主数据标签。

```json
[
  {
    "locationId": "daefdd03-2b23-4ec6-aae4-225059467510",
    "lotId": "693e79c7-ccef-4768-a77d-4590de16896b",
    "locationCode": "A-01",
    "skuCode": "SKU-100",
    "batchCode": "BATCH-001",
    "balancePresent": true,
    "ledgerPresent": true,
    "onHand": "24",
    "reserved": "4",
    "ledgerOnHand": "23",
    "ledgerReserved": "4",
    "differenceOnHand": "1",
    "differenceReserved": "0",
    "consistent": false
  }
]
```

### CSV 和边界行为

`GET .../{snapshotId}/export.csv` 下载该快照全部冻结明细。编码为 UTF-8，行结束为 CRLF，文件名包含 snapshotId。字段头及顺序固定如下，数量按精确整数文本输出，标签中的逗号、双引号及换行按 CSV 规则转义。

```text
locationId,lotId,locationCode,skuCode,batchCode,balancePresent,ledgerPresent,onHand,reserved,ledgerOnHand,ledgerReserved,differenceOnHand,differenceReserved,consistent
```

导出按同一 snapshotId 使用 locationId、lotId 的 keyset 游标分批读取持久化明细，创建事务与后续导出读取事务独立，源数据变更不会影响已冻结文件内容。空快照导出只有字段头，空值标签输出空字段。下载期间断开连接时可重新下载同一快照，并按 rowCount 核对结果完整性。

请求键或分页参数错误返回 400。创建时仓库不存在返回 404。按错误仓库读取或下载某快照，以及读取未知 snapshotId，均返回 404。快照历史列表在未知仓库或无记录时返回空数组，已存在的零维度快照返回正常元数据和空明细数组。

快照创建只增加报表数据，读取和下载不会修改业务余额、流水、任务或单据，也不会根据差异自动修账。当前工作台提供保存当前对账、选择历史记录、查看摘要、翻页和下载，访问模式继续为本地信任。企业仓域授权、Agent 和真实设备接入仍按对应交付项推进。

### 本轮验证

2026-12-01 在 H2 MySQL 模式、MySQL 5.7.44 和 MySQL 8.0.46 上各完成 46 项回归测试，失败 0、错误 0、跳过 0，clean verify 打包成功。Java 字节码 major version 为 52，node --check 与 git diff --check 通过，实际浏览器及模拟接口验证已完成。双 MySQL 旧 15 表种子库连续执行 V2 两次的升级演练通过，原在库 3、预留 1 保留，两张新增快照表均为空。数据库验证和当前实例日志位置见 [数据库验证](database.md#75-rpt-02-当前实例验证) 与 [现库升级复演](database.md#83-rpt-02-已有库增量步骤)，详细交付记录见 [本轮交付证据](delivery-plan.md#2026-12-01-rpt-02-迭代内容)。


## RPT-03 固定快照差异筛选

以下既有接口新增可选查询参数 differencesOnly，默认为 false。省略或 false 返回全部冻结维度，true 只返回 consistent=false 的冻结维度。

```text
GET /api/warehouses/{warehouseId}/inventory-reconciliation-snapshots/{snapshotId}/lines?differencesOnly=true&limit=50&offset=0
GET /api/warehouses/{warehouseId}/inventory-reconciliation-snapshots/{snapshotId}/export.csv?differencesOnly=true
```

差异包含缺少余额、缺少流水、在库余额与流水合计不等或预留余额与流水合计不等。单侧存在且净额为零也属于差异。明细和 CSV 使用同一筛选条件，先筛选后 offset 分页或 keyset 分批导出，顺序继续为 locationId、lotId 升序。

响应字段、精确整数字符串、CSV 字段头及 UTF-8/CRLF 均保持 RPT-02 契约。metadata、历史和摘要中的 rowCount、differenceCount 仍表示整份快照，客户端根据当前范围分别使用 rowCount 或 differenceCount 作为总量。差异文件的 Content-Disposition 文件名为 `stone-reconciliation-<id>-differences.csv`，全量文件名保持原值。无差异或空快照返回空明细及只有表头的差异 CSV。

不能转换为布尔值的 differencesOnly 返回 400，分页校验继续使用 limit 1 至 200、offset 非负。未知或错仓快照的明细与下载返回 404，导出在启动异步响应前检查对象归属。过滤条件只影响冻结行的读取范围，不修改快照统计、业务余额、原流水或其他业务状态。当前仍为本地信任模式。

工作台勾选“只看差异”后重置明细页码，切快照保留模式并归零，切仓恢复全部。下载链接与当前显示范围同步，筛选模式下文案为“导出差异 CSV”。本轮无 DDL 变更，验证结果见[交付记录](delivery-plan.md#2026-12-01-rpt-03-迭代设计与验收)。
