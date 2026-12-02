# Stone 数据库详细设计

本设计保留原有 15 张仓储业务表，并由 RPT-02 新增 2 张固定对账快照表，当前结构共 17 张物理表。现有字段名、字符串 UUID 和业务索引继续使用，领域对象与数据库行通过基础设施层 Converter 转换。建表文件与各 Mapper 共同决定实际结构和访问行为。MySQL 是目标数据库，H2 文件库和 MySQL 兼容模式用于本地开发验证。[物理建表文件](../src/main/resources/db/schema.sql) · [基础资料映射](../src/main/java/com/stone/warehouse/infrastructure/WarehouseMapper.java) · [单据映射](../src/main/java/com/stone/warehouse/infrastructure/DocumentMapper.java) · [执行映射](../src/main/java/com/stone/warehouse/infrastructure/ExecutionMapper.java) · [库存映射](../src/main/java/com/stone/warehouse/infrastructure/InventoryMapper.java)

## 1. 模型边界与通用约定

| 主题 | 当前物理模型和应用约束 |
| --- | --- |
| 主键 | 应用生成字符串 UUID，存为 VARCHAR(36)，复合主键表复用业务对象 ID |
| 仓库边界 | 商品、库位、设备、单据、任务和波次归属一个仓库，余额通过库位定位仓库 |
| 库存维度 | location_id + lot_id，批次关联 SKU，当前未引入货主、容器和序列号维度 |
| 计量 | 商品采用单一基本单位，数量为整数 BIGINT，业务单据每行数量为 1 至 10 亿 |
| 库存约束 | 0 ≤ reserved ≤ on_hand ≤ 1 万亿，可用量由 on_hand − reserved 计算 |
| 盘点 | 明细 quantity 为 0，task.quantity 存释放时账面快照，允许快照和实盘为 0 |
| 时间 | expires_on 为 DATE，批次有效期按 UTC 日期判断，到期当天可用。created_at 为数据库生成的 TIMESTAMP，部署时统一连接与数据库会话时区 |
| 状态 | 数据库存字符串，领域枚举控制状态转移，数据库未定义状态枚举或 CHECK |
| 删除 | 当前应用保留历史资料和作业记录，未设置逻辑删除字段或级联删除规则 |
| 方言 | MySQL 5.7 兼容，不依赖窗口函数、CTE、FULL OUTER JOIN 或 CHECK 生效 |
| 持久化版本 | schema.sql 用于新库初建，已有库通过人工执行版本化增量脚本升级，当前没有自动迁移执行器 |
| RPT-01 | 实时只读对账沿用原有 15 张业务表，不生成报表持久数据 |
| RPT-02 | 新增快照头与冻结明细，保存一次对账结果供稳定翻页和 CSV 导出 |
| OUT-02 | 出库释放前库存预检只读现有业务数据，按行模拟分配，本轮无 DDL |

表中“无”表示建表文件没有显式默认值。“NULL”表示可空列未赋值时按数据库空值处理。主键列均不可空。应用对新请求执行领域校验，恢复已有行时保留原始值，发现异常数据后由业务校验和对账揭示。

## 2. 实体关系

~~~mermaid
erDiagram
    WAREHOUSE ||--o{ SKU : owns
    WAREHOUSE ||--o{ LOCATION : owns
    WAREHOUSE ||--o{ DEVICE : owns
    WAREHOUSE ||--o{ DOCUMENT : scopes
    WAREHOUSE ||--o{ TASK : scopes
    WAREHOUSE ||--o{ OUTBOUND_WAVE : scopes
    WAREHOUSE ||--o{ INVENTORY_LEDGER : scopes
    WAREHOUSE ||--o{ OPERATION_AUDIT : scopes
    WAREHOUSE ||--o{ INVENTORY_RECONCILIATION_SNAPSHOT : saves
    INVENTORY_RECONCILIATION_SNAPSHOT ||--o{ INVENTORY_RECONCILIATION_SNAPSHOT_LINE : freezes
    SKU ||--o{ LOT : batches
    LOCATION ||--o{ STOCK : balances
    LOT ||--o{ STOCK : balances
    DOCUMENT o|--o{ DOCUMENT : return_source
    DOCUMENT ||--o{ DOCUMENT_LINE : contains
    SKU ||--o{ DOCUMENT_LINE : requests
    LOT o|--o{ DOCUMENT_LINE : optional_batch
    LOCATION o|--o{ DOCUMENT_LINE : source
    LOCATION o|--o{ DOCUMENT_LINE : destination
    DOCUMENT ||--o{ TASK : executes
    DOCUMENT_LINE ||--o{ TASK : splits
    LOT ||--o{ TASK : batch
    LOCATION o|--o{ TASK : source
    LOCATION o|--o{ TASK : destination
    OUTBOUND_WAVE ||--o{ WAVE_DOCUMENT : members
    DOCUMENT ||--o{ WAVE_DOCUMENT : memberships
    TASK ||--o{ DEVICE_COMMAND : attempts
    DEVICE ||--o{ DEVICE_COMMAND : executes
    DEVICE_COMMAND ||--o{ COMMAND_EVENT : events
    TASK ||--o{ INVENTORY_LEDGER : posts
    LOCATION ||--o{ INVENTORY_LEDGER : dimension
    LOT ||--o{ INVENTORY_LEDGER : dimension
    DOCUMENT ||--o{ OPERATION_AUDIT : audits
    TASK o|--o{ OPERATION_AUDIT : optional_task
~~~

图中关联表示现有外键。单独的 ID 外键保证引用存在，同仓、同商品及状态一致性由应用事务补充验证。

## 3. 完整数据字典

### 3.1 warehouse

仓库档案同时提供仓内业务写事务的串行锁对象。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 仓库 UUID，主键 |
| code | VARCHAR(40) | 否 | 无 | 仓库编码，应用按大写保存，全局唯一 |
| name | VARCHAR(100) | 否 | 无 | 仓库名称，创建时去首尾空白 |

### 3.2 sku

商品以仓库为编码范围，库存数量使用该商品的基本计量单位。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 商品 UUID，主键 |
| warehouse_id | VARCHAR(36) | 否 | 无 | 所属仓库，外键到 warehouse.id |
| code | VARCHAR(40) | 否 | 无 | 同仓唯一商品编码 |
| name | VARCHAR(100) | 否 | 无 | 商品名称 |

### 3.3 location

库位类型控制分配、补货及退货入库规则。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 库位 UUID，主键 |
| warehouse_id | VARCHAR(36) | 否 | 无 | 所属仓库，外键到 warehouse.id |
| code | VARCHAR(40) | 否 | 无 | 同仓唯一库位编码 |
| name | VARCHAR(100) | 否 | 无 | 库位名称 |
| location_type | VARCHAR(16) | 否 | 无 | STORAGE 存储位、PICK_FACE 拣选位、QUARANTINE 隔离位 |

当前盘点冻结由活动盘点任务和单据状态表达，location 表没有冻结开关、容量或混放策略字段。

### 3.4 lot

同商品下的批次编码唯一。有效期在普通入库首次登记，后续传入有效期时须与档案一致。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 批次 UUID，主键 |
| sku_id | VARCHAR(36) | 否 | 无 | 所属商品，外键到 sku.id |
| batch_code | VARCHAR(40) | 否 | 无 | 同商品唯一批次编码 |
| expires_on | DATE | 是 | NULL | 有效期，无日期批次在 FEFO 中排在有日期批次之后 |

### 3.5 stock

一行表示某库位某批次的当前账面余额。available 由应用计算，物理表未存储该列。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| location_id | VARCHAR(36) | 否 | 无 | 库位，复合主键成员，外键到 location.id |
| lot_id | VARCHAR(36) | 否 | 无 | 批次，复合主键成员，外键到 lot.id |
| on_hand | BIGINT | 否 | 无 | 当前在库量，范围为 0 至 1 万亿 |
| reserved | BIGINT | 否 | 无 | 已分配且尚未释放或发运的预留量，范围为 0 至 on_hand |

隔离、过期和盘点冻结会进一步限制可分配量。表内没有 frozen_qty、in_transit_qty 或版本列。更新使用旧 on_hand 与 reserved 比较，检查影响行数，并在 SQL 中验证目标余额非负、预留不超在库和在库上限。

### 3.6 document

入库、出库、退货、移库、补货、盘点共用单据头。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 单据 UUID，主键 |
| warehouse_id | VARCHAR(36) | 否 | 无 | 所属仓库，外键到 warehouse.id |
| kind | VARCHAR(16) | 否 | 无 | INBOUND、OUTBOUND、RETURN、TRANSFER、REPLENISH、COUNT |
| external_ref | VARCHAR(64) | 否 | 无 | 外部业务编号，同仓同单据类型唯一 |
| source_document_id | VARCHAR(36) | 是 | NULL | 退货关联的原出库单，外键到 document.id |
| state | VARCHAR(24) | 否 | 无 | DRAFT、APPROVED、EXECUTING、PICKED、PACKED、COUNTED、COMPLETED、CANCELLED |
| request_hash | CHAR(64) | 否 | 无 | 创建请求的 SHA-256 摘要，同外部编号重放须摘要一致 |
| created_at | TIMESTAMP | 否 | CURRENT_TIMESTAMP | 建单时间，由数据库生成 |

request_hash 按现有请求序列化计算。接口客户端重放应复用原始业务请求，编码大小写规范化和请求摘要属于两个现有步骤，不能据此假定不同表达一定视为同一请求。

### 3.7 document_line

每单包含 1 至 100 行。出库允许未指定批次或源位，分配时拆成有具体批次、库位的任务。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 明细 UUID，主键 |
| document_id | VARCHAR(36) | 否 | 无 | 所属单据，外键到 document.id |
| line_no | INT | 否 | 无 | 单据内从 1 开始的行号，应用最大为 100 |
| sku_id | VARCHAR(36) | 否 | 无 | 商品，外键到 sku.id |
| lot_id | VARCHAR(36) | 是 | NULL | 指定批次，外键到 lot.id，自动分配出库可空 |
| source_id | VARCHAR(36) | 是 | NULL | 指定源库位，外键到 location.id |
| destination_id | VARCHAR(36) | 是 | NULL | 指定目标库位，外键到 location.id |
| quantity | BIGINT | 否 | 无 | 非盘点业务量为 1 至 10 亿，盘点计划存 0 |

盘点明细的 quantity 为 0 只表达计划输入，盘点释放时的实际账面快照写入 task.quantity。

### 3.8 task

单据行可因批次或库位拆分为多个任务。每次设备执行有独立轮次，任务保留贯穿重派的业务身份。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 作业任务 UUID，主键 |
| warehouse_id | VARCHAR(36) | 否 | 无 | 所属仓库，外键到 warehouse.id |
| document_id | VARCHAR(36) | 否 | 无 | 所属单据，外键到 document.id |
| line_id | VARCHAR(36) | 否 | 无 | 原业务明细，外键到 document_line.id |
| lot_id | VARCHAR(36) | 否 | 无 | 本任务的具体批次，外键到 lot.id |
| source_id | VARCHAR(36) | 是 | NULL | 源库位，外键到 location.id |
| destination_id | VARCHAR(36) | 是 | NULL | 目标库位，外键到 location.id |
| quantity | BIGINT | 否 | 无 | 作业量，盘点任务使用释放时的账面快照，可为 0 |
| observed_quantity | BIGINT | 是 | NULL | 盘点成功或确认完成时的实盘量，范围为 0 至 1 万亿 |
| state | VARCHAR(24) | 否 | 无 | READY、RUNNING、DONE、EXCEPTION、CANCELLED |
| attempt | INT | 否 | 0 | 执行轮次，每次派发加 1 |
| created_at | TIMESTAMP | 否 | CURRENT_TIMESTAMP | 创建任务时间，用于队列排序 |

当前 EXCEPTION 表示执行失败或实物结果待核对。表中没有单独的 UNKNOWN 状态。失败回执保持预留，核对无作业后回到 READY，核对已完成后进入 DONE。

### 3.9 device

当前设备抽象为一个工作站槽位，可以是模拟站或人工站。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 设备 UUID，主键 |
| warehouse_id | VARCHAR(36) | 否 | 无 | 所属仓库，外键到 warehouse.id |
| code | VARCHAR(40) | 否 | 无 | 同仓唯一设备编码 |
| name | VARCHAR(100) | 否 | 无 | 设备名称 |
| device_mode | VARCHAR(16) | 否 | 无 | SIMULATOR 或 MANUAL |
| state | VARCHAR(16) | 否 | 无 | ENABLED 或 DISABLED |

停用设备前须确认不存在 SENT 或 STARTED 指令。已失败未处理的当前轮次会阻止再次派发，设备重新启用后仍受该规则约束。

### 3.10 device_command

一条记录对应某任务某次派发，历史轮次和失败记录保留。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 指令 UUID，主键 |
| task_id | VARCHAR(36) | 否 | 无 | 所属任务，外键到 task.id |
| device_id | VARCHAR(36) | 否 | 无 | 执行设备，外键到 device.id |
| attempt | INT | 否 | 无 | 创建指令时的任务轮次 |
| state | VARCHAR(16) | 否 | 无 | SENT、STARTED、SUCCEEDED、FAILED |
| created_at | TIMESTAMP | 否 | CURRENT_TIMESTAMP | 下发记录创建时间 |

任务 ID 与 attempt 唯一，数据库阻止同轮次创建多个指令。数据库中没有实际设备网络发送结果、截止时间或边缘网关消息 ID。

### 3.11 command_event

保存一条指令的幂等回执，相同键和相同内容返回已有结果，内容冲突被拒绝。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| command_id | VARCHAR(36) | 否 | 无 | 指令，复合主键成员，外键到 device_command.id |
| event_key | VARCHAR(64) | 否 | 无 | 调用方提供的回执键，复合主键成员 |
| event_type | VARCHAR(16) | 否 | 无 | STARTED、SUCCEEDED 或 FAILED |
| observed_quantity | BIGINT | 是 | NULL | 盘点成功回执的实盘量 |
| detail | VARCHAR(240) | 是 | NULL | 回执说明，FAILED 必须提供非空原因 |
| created_at | TIMESTAMP | 否 | CURRENT_TIMESTAMP | 数据库接收回执的时间 |

created_at 表示入库时间。当前接口没有设备端事件发生时间字段，因此仅凭该列无法还原设备离线期间的真实发生顺序。

### 3.12 inventory_ledger

数量流水只追加，记录每次余额变化对应的任务、维度及业务原因。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 流水 UUID，主键 |
| warehouse_id | VARCHAR(36) | 否 | 无 | 所属仓库，外键到 warehouse.id |
| task_id | VARCHAR(36) | 否 | 无 | 触发流水的任务，外键到 task.id |
| location_id | VARCHAR(36) | 否 | 无 | 记账库位，外键到 location.id |
| lot_id | VARCHAR(36) | 否 | 无 | 记账批次，外键到 lot.id |
| reason | VARCHAR(24) | 否 | 无 | PUTAWAY、RESERVE、RELEASE、MOVE_OUT、MOVE_IN、SHIP、COUNT_ADJUST |
| delta_on_hand | BIGINT | 否 | 无 | 此次在库增减，可为负数或 0 |
| delta_reserved | BIGINT | 否 | 无 | 此次预留增减，可为负数或 0 |
| created_at | TIMESTAMP | 否 | CURRENT_TIMESTAMP | 流水入库时间 |

(task_id, location_id, reason) 唯一，防止同任务同维度同原因重复记账。该规则与当前全量作业模型配套，未来部分完成或分段结算需先设计独立业务凭证键。

### 3.13 operation_audit

单据业务动作及现场核对依据。当前审计字段没有用户、租户或可信审批身份。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 审计 UUID，主键 |
| warehouse_id | VARCHAR(36) | 否 | 无 | 所属仓库，外键到 warehouse.id |
| document_id | VARCHAR(36) | 否 | 无 | 关联单据，外键到 document.id |
| task_id | VARCHAR(36) | 是 | NULL | 可选关联任务，外键到 task.id |
| action | VARCHAR(24) | 否 | 无 | APPROVE、RECEIVE、RELEASE、PACK、SHIP、ACCEPT_COUNT、CANCEL、UNPICK_CANCEL、WAVE_RELEASE、DISPATCH、CONFIRM_COMPLETED、CONFIRM_NO_MOVEMENT 等现有动作 |
| detail | VARCHAR(240) | 否 | 无 | 操作原因、核对依据或关联指令编号 |
| created_at | TIMESTAMP | 否 | CURRENT_TIMESTAMP | 审计入库时间 |

### 3.14 outbound_wave

同仓出库单的执行编组，创建时成员为已审核且未加入其他有效波次的出库单。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 波次 UUID，主键 |
| warehouse_id | VARCHAR(36) | 否 | 无 | 所属仓库，外键到 warehouse.id |
| code | VARCHAR(40) | 否 | 无 | 同仓唯一波次编码 |
| priority | INT | 否 | 无 | 优先级，应用范围 0 至 100，数值越大越优先 |
| state | VARCHAR(16) | 否 | 无 | DRAFT、RELEASED、CANCELLED |
| reason | VARCHAR(240) | 是 | NULL | 释放或取消原因 |
| created_at | TIMESTAMP | 否 | CURRENT_TIMESTAMP | 波次创建时间 |

### 3.15 wave_document

保存波次成员和分配顺序，取消波次后保留历史关联。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| wave_id | VARCHAR(36) | 否 | 无 | 波次，复合主键成员，外键到 outbound_wave.id |
| document_id | VARCHAR(36) | 否 | 无 | 出库单，复合主键成员，外键到 document.id |
| sequence_no | INT | 否 | 无 | 成员提交顺序，整波释放按此顺序分配 |

一个波次包含 1 至 50 张不同出库单。数据库未约束 sequence_no 唯一，应用按顺序分配。document_id 可在多个历史波次出现，应用保证最多属于一个未取消的有效波次。

### 3.16 inventory_reconciliation_snapshot

RPT-02 的快照头记录一次已提交的仓内对账。创建事务只有在头与全部冻结明细保存成功后才提交，读取到的快照均可直接使用。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| id | VARCHAR(36) | 否 | 无 | 服务端生成的快照 UUID，主键 |
| warehouse_id | VARCHAR(36) | 否 | 无 | 所属仓库，外键到 warehouse.id |
| request_key | VARCHAR(64) | 否 | 无 | 调用方请求幂等键，服务端规范化大写后同仓唯一，重放返回原快照 |
| created_at | TIMESTAMP | 否 | CURRENT_TIMESTAMP | 快照头的记录时间，用于历史列表显示和排序 |

rowCount 和 differenceCount 由该快照冻结明细计算，分别为总维度数，以及缺失一侧或数值不一致的维度数。头表不额外存储这两个计数，避免部分更新形成计数偏差。

created_at 是事务内记录时间。快照反映持有仓库锁期间一次完整汇总的业务视图，时间列不能用来重建任意历史时点的数据库。相同仓库与 request_key 返回原快照，即使后续库存或资料已变化。

### 3.17 inventory_reconciliation_snapshot_line

每行冻结一个库位批次维度的余额、流水合计、存在性和显示标签。此表供报表读取，原有库存及流水继续由原业务流程维护。

| 字段 | 类型 | 可空 | 默认 | 业务含义 |
| --- | --- | --- | --- | --- |
| snapshot_id | VARCHAR(36) | 否 | 无 | 所属快照，复合主键成员，外键到 inventory_reconciliation_snapshot.id |
| location_id | VARCHAR(36) | 否 | 无 | 捕获时的库位 UUID，复合主键成员 |
| lot_id | VARCHAR(36) | 否 | 无 | 捕获时的批次 UUID，复合主键成员 |
| location_code | VARCHAR(40) | 是 | NULL | 捕获时的库位编码，显示标签被冻结 |
| sku_code | VARCHAR(40) | 是 | NULL | 捕获时的商品编码 |
| batch_code | VARCHAR(40) | 是 | NULL | 捕获时的批次编码 |
| balance_present | BOOLEAN | 否 | 无 | 捕获时该维度是否实际存在余额行 |
| ledger_present | BOOLEAN | 否 | 无 | 捕获时该维度是否存在至少一条流水 |
| on_hand | BIGINT | 否 | 无 | 捕获时在库余额，缺失余额按 0 保存 |
| reserved | BIGINT | 否 | 无 | 捕获时预留余额，缺失余额按 0 保存 |
| ledger_on_hand | DECIMAL(65, 0) | 否 | 无 | 捕获时完整流水的在库增减合计，保持精确整数 |
| ledger_reserved | DECIMAL(65, 0) | 否 | 无 | 捕获时完整流水的预留增减合计，保持精确整数 |

主键为 snapshot_id + location_id + lot_id。location_id 和 lot_id 作为冻结证据保存，未对源主数据加外键。读取只使用本表冻结的编码和数值，源余额、流水及显示标签后续变化不会改写旧快照。

历史流水存在异常跨仓引用时，仍保留原 location_id、lot_id 及聚合数量，供后续核对证据。显示标签按各自主数据归属独立判断，location_code 仅在库位属于快照仓库时冻结，sku_code 及 batch_code 仅在批次所属商品属于快照仓库时冻结。外仓或缺失主数据对应的标签保存 NULL，库位与商品两个判断互不替代，避免把其他仓库的标签带入报表。

DECIMAL(65, 0) 承接 MySQL SUM 的精确结果，读取时经 BigDecimal 转为 BigInteger 计算差额。differenceOnHand、differenceReserved 和 consistent 在读取模型中推导，未重复持久化。快照行 JSON 的所有数量字段采用十进制字符串，以供浏览器精确显示，CSV 按相同整数文本输出。

## 4. 主键、业务唯一键与访问路径

主键和外键已逐字段列在数据字典中。现有外键使用默认引用动作，删除或变更被引用对象时受数据库引用完整性限制。MySQL 为外键补充的索引名称可能随实际建库结果不同，下表只把 schema.sql 显式声明的业务索引作为固定契约。

| 表 | 显式业务唯一键与索引 | 当前访问路径及限制 |
| --- | --- | --- |
| warehouse | UNIQUE(code) | 全局查重，按 code 列表。主键定位仓库并 FOR UPDATE 加锁 |
| sku | UNIQUE(warehouse_id, code) | 按仓列商品并按 code 排序，主键定位商品 |
| location | UNIQUE(warehouse_id, code) | 按仓列库位和库位编码排序，主键定位源位与目标位 |
| lot | UNIQUE(sku_id, batch_code) | 按商品和批次定位已有有效期，主键恢复任务商品批次 |
| stock | PRIMARY KEY(location_id, lot_id) | 单维度读取与更新，按库位关联仓库，FEFO 关联 lot 和 sku |
| document | UNIQUE(warehouse_id, kind, external_ref) | 建单幂等定位 |
| document | ix_document_board(warehouse_id, created_at, id) | 仓内单据按 created_at 降序、id 升序分页，混合方向排序在 MySQL 5.7 仍可能 filesort |
| document | ix_document_source(source_document_id, state) | 查原单全部非取消退货并汇总明细 |
| document_line | UNIQUE(document_id, line_no) | 单据明细按行号读取 |
| task | ix_task_queue(warehouse_id, state, id) | 活动作业候选范围，最终队列还按异常状态、波次优先级、创建时间排序，当前索引不能完全消除排序 |
| task | ix_task_document(document_id, id) | 按单据取任务，最终按 line_id、lot_id、source_id、id 排序 |
| task | ix_task_count_lock(warehouse_id, lot_id, source_id, state) | 盘点源维度冻结查询。activeWork 的 source_id 或 destination_id 条件并非该索引完整覆盖 |
| device | UNIQUE(warehouse_id, code) | 按仓列设备，主键读设备及更新启停状态 |
| device_command | UNIQUE(task_id, attempt) | 单任务执行历史按轮次排序，防同轮次重复指令 |
| device_command | ix_command_device(device_id, state) | 设备活动指令计数，结合当前任务轮次查未处理故障 |
| command_event | PRIMARY KEY(command_id, event_key) | 回执幂等定位，指令事件历史另按 created_at、event_key 排序 |
| inventory_ledger | UNIQUE(task_id, location_id, reason) | 同任务同动作防重复落账 |
| inventory_ledger | ix_ledger_board(warehouse_id, created_at, id) | 按仓查流水时间分页，按维度对账仍须读取仓内全部相关流水 |
| operation_audit | ix_audit_document(document_id, created_at, id) | 按单据追踪动作和核对依据 |
| outbound_wave | UNIQUE(warehouse_id, code) | 同仓波次编码查重 |
| outbound_wave | ix_wave_board(warehouse_id, created_at, id) | 仓内波次列表与时间排序 |
| wave_document | PRIMARY KEY(wave_id, document_id) | 定位波次成员，按 sequence_no 排序需额外排序 |
| wave_document | ix_wave_document_reverse(document_id) | 判断有效波次和关联队列优先级 |
| inventory_reconciliation_snapshot | UNIQUE(warehouse_id, request_key) | 同仓创建请求幂等，仓锁内重放返回原快照 |
| inventory_reconciliation_snapshot | ix_reconciliation_snapshot_board(warehouse_id, created_at, id) | 仓内历史快照按 created_at 降序、id 升序分页 |
| inventory_reconciliation_snapshot_line | PRIMARY KEY(snapshot_id, location_id, lot_id) | 按快照读取固定维度，location_id 与 lot_id 升序分页或分批导出 |

候选库存同时限定商品与库位仓属，按有效期、批次编码、库位编码及稳定 ID 进行 FEFO 排序，无日期放最后。指定批次或源位时保持该限制，隔离库位、过期批次和已预留数量不参与，盘点冻结由应用逐维度确认。性能优化须基于真实 MySQL 的 EXPLAIN、数据分布和峰值测试，不把声明索引等同于整条联表 SQL 已走最优路径。

## 5. 库存记账矩阵

q 表示正作业量。所有余额更新与对应流水在同一业务事务提交，拒绝非法目标余额时整个业务操作回滚。

| 原因 | 记账维度 | Δ on_hand | Δ reserved | 记账时点 |
| --- | --- | --- | --- | --- |
| PUTAWAY | 目标位 + 批次 | +q | 0 | 入库或退货上架成功，或现场核对确认已完成 |
| RESERVE | 源位 + 批次 | 0 | +q | 出库、移库、补货释放并创建任务 |
| RELEASE | 源位 + 批次 | 0 | −q | READY 取消，或出库确认全部退拣后取消 |
| MOVE_OUT | 源位 + 批次 | −q | −q | 移库或补货成功，与 MOVE_IN 同事务 |
| MOVE_IN | 目标位 + 批次 | +q | 0 | 与源位 MOVE_OUT 成对提交 |
| SHIP | 源位 + 批次 | −q | −q | 出库完成拣选与复核后确认发运 |
| COUNT_ADJUST | 盘点源位 + 批次 | 实盘 − 快照 | 0 | 已实盘完成的盘点单确认差异 |

拣选成功时单据进入 PICKED，实物线下暂存，库存账仍挂原库位并保留预留。PACK 不记库存流水。发运才扣减在库和预留。退拣取消需先确认已拣实物回原位。

盘点确认前验证任务 DONE、单据 COUNTED、任务归属、观测量范围、当前 on_hand 等于快照及 reserved 为 0。无差异也执行这些校验，通过后完成单据并解除范围冻结。零库存实盘 0 不创建零余额行或无意义流水，多行确认中任一行失败会回滚此前调整。

## 6. 事务、锁和跨表一致性

### 6.1 写事务锁顺序

1. 按业务对象 ID 读取其仓库身份。该次读取只用于确定锁范围。
2. 对 warehouse.id 执行 FOR UPDATE。仓内单据、设备状态、波次及执行写操作共享此锁。
3. 锁后重新读取需要变更的对象和活动任务。应用写事务使用 READ_COMMITTED，MyBatis local-cache-scope 为 STATEMENT。
4. 在锁内执行领域校验，写单据、任务、指令或库存。库存更新比较旧余额，单据和波次比较旧状态，任务比较旧状态与轮次，指令比较旧状态与固定轮次，设备状态比较旧状态。
5. 同事务追加库存流水、设备回执和业务审计。任一步异常导致业务写入回滚。
6. 提交后才对外宣告成功。当前端点使用模拟或人工回执，后续真实设备 I/O 需要独立设计提交后发送与恢复机制。

新建仓库没有既有仓库行可锁，由全局唯一编码防重。其他基础资料新建先锁所属仓库。跨仓调拨尚未实现，后续涉及多个仓库时需定义统一多仓锁顺序和在途业务凭证。

### 6.2 应用补充约束

| 规则 | 实现口径 |
| --- | --- |
| 同仓隔离 | 单据商品、源位、目标位及派发设备须与单据仓库一致 |
| 商品与批次 | lot.sku_id 须等于明细商品，任务批次由分配结果明确 |
| 来源与目标 | 入库和退货提供目标位，移库与补货提供不同源目标，盘点提供源位，出库允许自动选源 |
| 补货方向 | STORAGE 到 PICK_FACE |
| 隔离规则 | QUARANTINE 不参与常规分配，销售退货进入隔离位 |
| 退货额度 | 原单须为同仓已发运出库，按原单和 lot_id 合计所有非取消退货，含草稿，累计不超过原发运量 |
| 多行退货 | 每行校验后立即插入，同事务后续行能读取本单前行占用的额度 |
| 唯一有效波次 | 持仓锁检查历史关系中未取消的波次，新成员只能为已审核出库单 |
| 整波原子性 | 按 sequence_no 逐单分配，任一单缺货时整波任务、预留、单据和波次状态回滚 |
| 设备单槽 | 同设备活动 SENT/STARTED 指令数须为 0，当前失败未核对也阻止新派发 |
| 执行轮次 | 派发增加 attempt，回执必须对应当前 RUNNING 任务及指令轮次 |
| 回执重放 | 先查 command_id + event_key，完全同内容返回已有结果，冲突内容和旧轮次新事件拒绝 |
| 库存防重 | 同任务、库位和 reason 唯一，余额与流水同事务写入 |
| 盘点冻结 | activeWork 包含未完结单据的非取消任务，含已拣未发 DONE。activeCount 在 COUNTED 待确认期间继续冻结 |
| 盘点调整 | 余额维度、任务归属、快照、预留和实盘量全部通过后才能记账 |

外键未覆盖的跨表组合在数据导入、结构升级和恢复演练中也须检查。直接写库可能绕过仓锁和应用校验，所有数据修正应有真实业务依据并保留操作记录。

### 6.3 OUT-02 出库预检与分配复用

OUT-02 使用 document、document_line、stock、lot、sku、location、task、outbound_wave 和 wave_document 等现有数据，当前物理模型保持 17 张表、108 个字段。预检结果仅在本次请求内构建，不新增表、字段或索引，不需要执行新迁移。

OutboundAllocationService 在只读 REPEATABLE_READ 事务内先按单据 ID 加载对象，验证 document.warehouse_id 与路径仓库一致，随后判断 OUTBOUND 及 DRAFT、APPROVED 状态。应用只读取仓储端口，通过行对象、Converter 和领域模型进行转换，接口响应由 Views 显式组装。未知或错仓对象返回 NOT_FOUND，其他类型和状态分别返回 PREVIEW_UNSUPPORTED、INVALID_STATE。

候选库存联表同时约束 location.warehouse_id 和 sku.warehouse_id 等于单据仓库，避免历史异常 stock 把本仓商品与外仓库位组合后被选中。沿用 expires_on 为空或不早于 checkedOn、location_type 非 QUARANTINE、on_hand 大于 reserved，以及明细指定 lot_id、source_id 的条件。有效期按单次 observedAt 对应的 UTC checkedOn 判断，当日到期仍有效。SQL 保持 MySQL 5.7 能力，最终按有效期空值最后、有效期、批次编码、库位编码及稳定 ID 排序，源维度 activeCount 大于零的候选由应用排除。

纯领域 StockAllocator 依据既定候选顺序计算建议，不修改 Stock 对象。预检按 document_line.line_no 升序共享一份分配会话，以 location_id + lot_id 保存本次已模拟占用。每行先扣除前行模拟占用，再计算该行的 allocatedQuantity、shortageQuantity 和各维度建议，避免同一余额在多行中被重复承诺。数量不足仍保留部分建议，并继续核查后续行。

实际释放复用同一分配算法，仍遵守第 6.1 节仓锁、READ_COMMITTED、余额旧值比较和原子记账约束。实际流程逐行持久预留后，下行候选已经反映前行预留，因此每个实际行使用新的会话，避免再次扣除模拟量。实际 reserve 逐候选查询源盘点冻结，并在满足需求后停止后续查询；预检则收集当前行完整合格候选后模拟。移库、补货继续保留目标盘点冻结校验。预检不占用库存，之后发生的其他业务提交可改变实际释放结果，释放时重新查询并校验。

预检按候选逐条核查源维度 activeCount，候选量大或多行重复扫描时有相应读取成本。该迭代不以功能测试宣称容量已验收，代表性数据规模、查询计划和实际延迟需独立测量。

stockSufficient 表示本单全部行无缺口；canRelease 还要求已审核且没有有效波次。未取消波次通过 activeWave 返回，当前预检只核查这一张单据，不代替整波的按成员顺序原子释放。blockers 按 NOT_APPROVED、WAVE_ASSIGNED、INSUFFICIENT_STOCK 组合，波次 ID 仅用于说明当前业务归属。

验收需比较预检前后全部 17 张表保持原值，并覆盖共享余额、FEFO、指定条件、隔离及过期排除、盘点冻结、异常跨仓余额、实际释放建议一致及库存变化后重新校验。本轮最终代码在 H2 MySQL 模式、MySQL 5.7.44 与 MySQL 8.0.46 各通过 57 项回归，失败、错误及跳过均为零，包含全部 17 表只读验证。RPT-01、RPT-02 和 RPT-03 的历史证据继续保留，结果见[本轮交付记录](delivery-plan.md#2026-12-02-out-02-出库库存预检)。接口字段见 [OUT-02 契约](api.md#out-02-出库释放前库存预检)，需求与验收见 [设计合同](iterations/out-02-allocation-preview.md)。

## 7. 库存对账与固定快照设计

### 7.1 输入、隔离与计算

接口为 GET /api/warehouses/{id}/inventory-reconciliation。按仓库读取当前余额与流水，采用只读 REPEATABLE_READ 事务，确保同一次请求看到同一个数据库快照。沿用仓内列表约定，未知仓库或无数据返回空数组，查询不获取仓库写锁。

stock 通过 location.warehouse_id 确定仓范围，inventory_ledger 使用 warehouse_id 确定仓范围。以 locationId + lotId 为聚合维度，保留只有余额、只有流水及两侧均存在的维度。先在数据库对仓内全部流水求和，再合并余额和流水维度并集、排序及分页。分页参数不能提前限制原始余额或流水，否则会产生截断总额和漏维度。

| 响应字段 | 类型 | 计算口径 |
| --- | --- | --- |
| locationId | 字符串 | 库位 UUID |
| lotId | 字符串 | 批次 UUID |
| balancePresent | 布尔 | stock 中存在该维度行 |
| ledgerPresent | 布尔 | inventory_ledger 中至少存在该维度一行 |
| onHand | JSON 整数 | stock.on_hand，缺失余额按 0 |
| reserved | JSON 整数 | stock.reserved，缺失余额按 0 |
| ledgerOnHand | JSON 整数 | 此维度全部 delta_on_hand 合计，缺失流水按 0 |
| ledgerReserved | JSON 整数 | 此维度全部 delta_reserved 合计，缺失流水按 0 |
| differenceOnHand | JSON 整数 | onHand − ledgerOnHand |
| differenceReserved | JSON 整数 | reserved − ledgerReserved |
| consistent | 布尔 | 两侧均存在，且两种差额都为 0 |

单侧维度即使余额或流水合计为 0，也因缺少另一侧而 consistent 为 false。零额维度不能在聚合过程中被丢弃。空仓结果为空集合。

SQL 使用 UNION 得到余额与流水的维度并集，再 LEFT JOIN 余额及按库位批次全量 SUM 的流水子查询，最后按 locationId、lotId 排序并应用 limit、offset。该方式兼容 MySQL 5.7。单次请求在一个 REPEATABLE_READ 事务内完成，跨页请求各自有独立快照，offset 分页不承诺并发写入期间跨请求固定结果集。

### 7.2 数量精度与数据边界

操作余额继续使用 Java long 并受 1 万亿约束。异常历史流水合计可能超出 long，报表使用 MySQL SUM 的精确数值结果，JDBC 映射为 BigDecimal 后调用 toBigIntegerExact，合计值和差额在 Java 中使用 BigInteger，JSON 输出整数，避免静默截断或溢出。

RPT-01 复用 InventoryRepository，在基础设施层查询既有表，领域计算差额，应用层控制只读事务，响应只暴露对账所需字段。该功能不增加物理表，也不在查询中修改余额、任务、流水或审计。

当前库存流水没有期初基线凭证类型。仅导入 stock 而未导入可验证历史流水时，报表会显示余额侧差异。保留该差异并展示给核对人员，依据原始账与盘点证据判断来源。禁止为了消除报表差异回填虚假历史流水，禁止伪造上架任务或设备回执来制造期初证据。

consistent 为 true 表示当前余额与已保存流水合计一致，且两侧记录都存在。跨表归属、实物盘点、丢失历史凭证和实际设备动作仍需结合业务证据核验。

### 7.3 访问成本与验收

现有 ix_ledger_board 可先缩小到仓内流水，维度汇总需扫描相关记录。首版不宣称具备大仓历史全量的容量保证。取得真实执行计划及代表性数据规模结果后，再评估仓库加维度索引、汇总快照或异步导出。RPT-01 本轮不新增索引。

验收覆盖双侧一致、仅余额、仅流水、预留差异、零额单侧维度、跨仓隔离、先聚合后分页、稳定排序、超 long 历史合计及查询前后所有业务表数量不变。MySQL 5.7 和 8.0 均验证实际 SQL 与一致性读取，H2 提供快速功能回归。

### 7.4 RPT-02 捕获事务与稳定读取

创建请求先校验 requestKey 的 1 至 64 位字符范围，字符集与现有外部单号一致，并在服务端规范化为大写。同仓仅字母大小写不同的键引用同一快照，H2 与 MySQL 采用相同应用规则。应用以 READ_COMMITTED 开启事务，锁定所属 warehouse 行，再按 warehouse_id + request_key 查找已有快照。已有记录直接返回其元数据，新请求插入快照头并以单条 INSERT SELECT 捕获完整对账结果及主数据标签。

捕获复用 RPT-01 的维度并集与完整流水聚合，所有冻结行与头记录同事务提交。空仓提交只有头的零维度快照。捕获失败回滚头和全部行，同一 requestKey 可以重试。仓库锁串行化同仓创建与业务写入，相同请求并发提交得到同一份快照。捕获扫描期间持有仓锁，需按仓库实际数据量评估锁等待和业务延迟，再决定异步捕获或其他扩容方案。

保存只写入两张报表表，业务余额、流水、任务和单据不被修正。报告查询按 warehouse_id 约束快照头，再关联冻结明细，错误仓库或未知 snapshotId 返回 404，避免单靠快照 ID 读取其他仓的结果。

列表按 created_at 降序、id 升序排列。一个快照的明细按 location_id、lot_id 升序排列，同一 snapshotId 的每页与 CSV 读取同一组持久行，创建后发生的业务提交不影响该结果。快照只覆盖余额与已保存流水的净额及标签，完整数据库恢复仍按第 9 节执行。

CSV 使用 UTF-8、CRLF 行结束和固定字段顺序，文本中的逗号、双引号及换行按 CSV 规则转义。后台以 snapshotId、locationId、lotId 作为 keyset 游标分批读取同一快照，内存用量受批量大小约束，HTTP 明细分页继续使用 offset。创建事务与后续导出读取的只读事务独立，稳定性由冻结行的不可变性保证。文件名包含 snapshotId，空快照导出字段头。浏览器支持保存当前对账、历史选择、稳定翻页与下载。精确字段契约见接口设计。[RPT-02 接口](api.md#rpt-02-固定对账快照与-csv-导出)

### 7.5 RPT-02 当前实例验证

2026-12-01 完成本轮回归，H2 MySQL 模式、MySQL 5.7.44 和 MySQL 8.0.46 均执行 clean verify 并打包成功，各 46 项测试，失败 0、错误 0、跳过 0。javap 核对 Java 字节码 major version 为 52，node --check 与 git diff --check 通过。实际浏览器及模拟接口的工作台验证已完成。详细交付记录见 [本轮交付证据](delivery-plan.md#2026-12-01-rpt-02-迭代内容)。2026-11-26 的 39 项结果保留为 RPT-01 历史证据。

旧 15 表种子库在 MySQL 5.7.44 和 8.0.46 上的 V2 重复升级演练也已通过，执行结果见第 8.3 节。当前 schema.sql 与数据字典逐表逐字段比对一致，共 17 张表、108 个字段。代表性大仓的捕获锁等待、业务延迟与导出容量现场实测仍按交付计划推进。

### 7.6 RPT-03 差异筛选读取

RPT-03 复用现有 17 张表、108 个字段，没有新增表、字段或索引，不需要新增结构迁移。既有快照可直接使用 differencesOnly=true 查询和导出，metadata 继续统计整份快照。

差异条件为 `(balance_present = FALSE OR ledger_present = FALSE OR on_hand != ledger_on_hand OR reserved != ledger_reserved)`。所有操作数来自冻结明细，缺少任一侧时即使两类差额均为零也纳入。头统计、HTTP 分页和 CSV keyset 共用同一条件，SQL 先限定仓域与快照，再筛选、排序和分页，避免在展示页内筛选造成漏行或短页。

全量 false 不追加差异条件。明细排序继续使用 location_id、lot_id，CSV 的游标推进依据最后一条已返回的差异行，两种读取返回相同的有序差异集合。筛选只执行 SELECT，所有业务表、快照头和明细保持原值。原复合主键限定单份快照范围，差异稀疏时可能扫描更多冻结行，容量优化应先记录实际行数、差异比例及查询计划。

## 8. MySQL 初建与现库升级

### 8.1 新数据库初建

1. 确认目标 MySQL 版本、连接时区、备份位置及仓库数据范围，在独立测试库先执行一次完整初建与流程验证。
2. 使用 DBA 或部署账号创建默认字符集为 utf8mb4 的空数据库，确认默认存储引擎为 InnoDB。schema.sql 未在每表显式指定引擎和字符集，实际表属性继承目标数据库和服务器配置。
3. 在空库按 schema.sql 原顺序执行建表，保留外键检查。对照 SHOW CREATE TABLE 或 information_schema 核实 17 张表、字段、默认值、唯一键、普通索引和外键。记录本次结构文件校验值和部署版本。
4. 用应用账号验证所需数据读写权限和事务能力，业务进程使用 mysql profile，通过 STONE_DB_URL、STONE_DB_USER、STONE_DB_PASSWORD 连接。mysql profile 的 spring.sql.init.mode 为 never，表结构由部署步骤准备。
5. 初始资料与正式业务数据通过可核验来源导入，先父表后子表。先导仓库、商品、库位、批次和设备，再导有完整引用关系的单据、明细、任务、指令、回执、余额、流水和审计，最后导波次及波次成员关系。退货来源单据须先于退货单导入。
6. 在目标库执行完整流程回归、数据校验与 RPT-01 对账。保存版本、执行时间、校验结果和恢复验证记录后交付运行。

### 8.2 现有数据库结构升级

CREATE TABLE IF NOT EXISTS 只处理缺少的表，已存在的表不会因此自动增加字段、修正类型或补齐索引。已有库升级须显式比较结构并生成增量变更。

1. 导出目标库的 SHOW CREATE TABLE、索引、外键、字符集、表规模、MySQL 版本和当前应用版本，与本版本 schema.sql 对比。核对工作区实际来源分支，避免把另一套 WMS 分支的表误当作本模型。
2. 根据差异编写有版本号的独立升级与恢复步骤，明确每个 ALTER、数据回填、唯一键和外键检查。已交付的 RPT-01 没有 DDL 变更。RPT-02 在原有 15 张业务表之外新增两张报表表，已有库需人工执行增量脚本。
3. 从备份恢复到独立演练库，先执行第 9 节数据检查，再应用增量结构和必要的、可追溯的数据转换。记录 DDL 耗时、锁影响和磁盘需求。
4. 对旧 UUID、单据外部号、请求摘要、任务轮次、历史回执与流水保持身份对应。结构升级过程中不重新生成 ID，也不把旧失败命令覆盖成新状态。
5. 执行全量流程回归、旧数据读取、幂等重放、盘点冻结和对账验证。唯一约束冲突、孤立引用或异常余额必须有明确处理结果后再推进。
6. 在变更窗口暂停受影响写入，完成一致性备份并记录恢复点，再执行已演练脚本。MySQL DDL 可能隐式提交，不能依赖应用事务回滚结构变更。
7. 对照结构清单和业务数据复验，确认应用版本与结构匹配。恢复写入后继续观察库存对账、异常队列、锁等待及错误日志。

### 8.3 RPT-02 已有库增量步骤

1. 备份并确认现库为本设计的原有 15 表模型，检查字符集、事务引擎和结构版本。
2. 在独立演练库执行 [V2 快照增量脚本](../src/main/resources/db/migration/V2__reconciliation_snapshots.sql)，再重复执行一次，确认 CREATE TABLE IF NOT EXISTS 的重复建表行为。该脚本只增加两张快照表，应用没有自动执行迁移脚本的 runner。
3. 对照第 3.16、3.17 节及 schema.sql 检查字段、默认值、唯一键和外键。若同名表已存在但结构不同，先形成独立 ALTER 方案，重复执行脚本无法修复现有表结构。
4. 升级应用后创建空仓及有数据快照，验证同 key 重放、跨仓拒绝、冻结分页、精确整数和 CSV。对比迁移前后原有 15 张业务表，确认业务数据未被迁移过程改写。
5. 在正式变更窗口执行已验证脚本与应用升级，保留执行记录。回退应用版本时保留已生成快照证据，表清理需另有经确认的数据保留方案。

2026-12-01 已在 MySQL 5.7.44 和 MySQL 8.0.46 完成存量升级复演。每个版本均从原有 15 张表及在库 3、预留 1 的种子余额开始，V2 连续执行两次后共 17 张表，原余额仍为在库 3、预留 1，快照头和明细均为 0 行，两版结果均为 PASS。当前实例复演日志保存在 `/tmp/stone-snapshot-migration-check.log`。脚本重复执行与原数据保留得到验证，正式现库仍须按上述步骤核对结构、备份和变更窗口。

## 9. 存量数据校验、导入与恢复

### 9.1 数据校验清单

| 数据范围 | 校验内容 |
| --- | --- |
| 基础资料 | 编码唯一性、同仓归属、合法库位类型与设备模式、批次商品关系和有效期 |
| 余额 | 每行 0 ≤ reserved ≤ on_hand ≤ 1 万亿，location 与 lot 对应的商品须同仓 |
| 单据明细 | 行号 1 至 100，同单不重复，商品及库位同仓，批次属于商品，非盘点量 1 至 10 亿，盘点计划量为 0 |
| 来源单据 | 退货来源为同仓已发运出库，累计非取消退货按原单与批次不超实发 |
| 任务 | document_id、line_id、warehouse_id 和批次相互一致，轮次非负，活动任务与单据状态一致 |
| 盘点 | 同范围不重叠，COUNTED 任务全部 DONE 且存在实盘量，待确认余额与快照一致、预留为 0 |
| 指令与事件 | 同任务轮次唯一，指令轮次与当前任务状态可解释，同事件键内容唯一，旧失败记录保留 |
| 设备槽 | 活动 SENT/STARTED 指令不多于一个，失败未处理与任务 EXCEPTION 对应 |
| 波次 | 每波成员 1 至 50，成员同仓出库，最多一个有效波次，顺序完整且可解释 |
| 流水 | 同任务库位原因唯一，维度与任务动作一致，跨仓引用无误，移库两侧成对，RPT-01 展示全部差异 |
| 审计 | 单据、任务和仓库关联一致，原因和核对依据保留 |
| 对账快照 | 头归属仓库、规范化请求键同仓唯一，明细关联快照头且维度唯一，计数和差额从冻结行重新计算，标签与精确数值按捕获值读取 |

发现旧异常行时保存其原始内容与来源。领域 restore 只恢复已有值，相关业务动作会拒绝缺失实盘、快照漂移或非法状态。修复必须先核验原始业务和现场事实，再设计有审计记录的数据修正或补偿流程。

### 9.2 数据导入演练

1. 从原系统获得字段字典、完整引用、历史任务与流水范围，区分真实历史流水和仅有期初余额的来源。
2. 保留原始数据副本，建立源 ID 到现有 UUID 的对应清单，先在演练库导入并执行外键及跨表检查。
3. 用迁移前后的行数、业务总量、维度余额、退货额度、未结预留和任务状态逐项比对。抽样追踪一笔单据从明细到任务、指令、回执、流水与审计的完整链路。
4. 对无完整历史流水的余额维度保留对账差异和来源说明。后续期初凭证方案需单独设计真实导入依据、时点与审计，当前表结构没有可直接套用的期初记账原因。
5. 用实际 MySQL 版本重演创建、升级和恢复过程，记录成功条件与失败恢复步骤。H2 验证结果不能代替此演练。

### 9.3 故障恢复与版本回退

原有业务备份覆盖 15 张仓储业务表，RPT-02 交付后完整环境备份还需包含两张快照表，共 17 张表，并在同一一致性时间点保存。恢复到独立库后先核对结构、外键、库存和未结任务，再连接应用验证。

恢复后查询原单据、任务、指令和 event_key，利用持久化业务结果决定是否重放请求。相同回执键只能重放相同内容。EXCEPTION 或物理结果未知的任务保留预留与设备阻塞，核对实物后才能重新派发，数据库恢复本身不能证明现场未执行。

应用回退须确认旧版本能读取当前结构和数据。遇到不可逆结构变更，使用已验证的数据库恢复点与匹配应用版本，并对恢复点之后的业务与现场结果逐笔对账。涉及真实设备的恢复还需现场核对，避免把尚未重建的数据库记录解释为可以重新执行。

## 10. 目标模型与增量迁移依赖

本节为可进入后续编码评审的最小建议，所有建议表均尚未创建，当前 schema.sql 包含原有 15 张业务表与 RPT-02 的 2 张报表表，共 17 张表。字段长度和保留策略在接入真实平台前确认，实施时增加独立版本化迁移。

### 10.1 IAM 仓域授权

受信 IAM 负责认证和主体生命周期，Stone 保存本地授权映射及业务审计关联。建议表 warehouse_access_grant 的最小结构如下。

| 建议字段 | 类型与可空 | 用途 |
| --- | --- | --- |
| id | VARCHAR(36)，非空 | 授权记录主键 |
| issuer | VARCHAR(100)，非空 | 受信身份签发方的稳定命名空间 |
| subject_id | VARCHAR(128)，非空 | 已认证主体 ID，与 issuer 联合解释 |
| warehouse_id | VARCHAR(36)，非空 | 仓域，外键到 warehouse.id |
| permission_key | VARCHAR(80)，非空 | 被允许的业务权限，如 inventory.read 或 count.accept |
| state | VARCHAR(16)，非空 | ACTIVE 或 REVOKED |
| valid_from | TIMESTAMP，可空 | 可选生效起点 |
| expires_at | TIMESTAMP，可空 | 可选失效时点 |
| revision | BIGINT，非空，初值 0 | 并发更新与授权撤销版本 |
| created_at | TIMESTAMP，非空 | 创建时间 |
| updated_at | TIMESTAMP，非空 | 最近变更时间 |

建议 UNIQUE(issuer, subject_id, warehouse_id, permission_key)，并以 (warehouse_id, state) 支持仓域审查。现有 operation_audit 后续增加可空的 actor_issuer、actor_subject_id、authorization_ref 和 request_id，保留历史记录的身份缺失，不将旧本地信任动作追认为已认证操作。

先确认 IAM 的 issuer 和 subject 稳定性、租户命名空间、服务身份和撤权时效，再实施授权表及验证适配器。权限校验使用服务端认证上下文，模型输出和请求自报身份不能作为授权依据。

### 10.2 Outbox 与 Inbox

外部系统和真实设备接入需要业务提交与消息投递的持久关联。建议 outbox_event 至少包含以下字段。

| 建议字段 | 类型与可空 | 用途 |
| --- | --- | --- |
| id | VARCHAR(36)，非空 | 事件主键及对外稳定消息 ID |
| warehouse_id | VARCHAR(36)，非空 | 所属仓库，外键到 warehouse.id |
| aggregate_type | VARCHAR(40)，非空 | DOCUMENT、TASK 或 COMMAND 等业务对象类型 |
| aggregate_id | VARCHAR(36)，非空 | 业务对象 ID，按类型在应用校验 |
| event_type | VARCHAR(80)，非空 | 对外事件类型 |
| deduplication_key | VARCHAR(128)，非空 | 同一业务事实的防重键 |
| payload | LONGTEXT，非空 | 版本化 JSON 载荷 |
| payload_version | INT，非空 | 载荷版本 |
| state | VARCHAR(16)，非空 | PENDING、IN_FLIGHT、SENT、FAILED |
| attempt | INT，非空，初值 0 | 已尝试次数 |
| next_attempt_at | TIMESTAMP，非空 | 下一次可投递时间 |
| lease_until | TIMESTAMP，可空 | Worker 领取租约到期 |
| created_at | TIMESTAMP，非空 | 与业务提交关联的创建时间 |
| sent_at | TIMESTAMP，可空 | 最后确认发送成功时间 |

建议 UNIQUE(warehouse_id, deduplication_key)，索引 (state, next_attempt_at, id) 支持投递领取，(aggregate_type, aggregate_id, id) 支持业务追踪。写入事件与业务状态变更同事务，Worker 提交领取后发送，按租约和稳定事件 ID 恢复，接收方仍须幂等处理至少一次投递。

建议 inbox_event 使用 (source, event_id) 复合主键，source 为 VARCHAR(100)，event_id 为 VARCHAR(128)。最小附加字段为 payload_hash CHAR(64)、warehouse_id VARCHAR(36)、state VARCHAR(16)、result_ref VARCHAR(128) 可空、received_at TIMESTAMP 和 processed_at TIMESTAMP 可空。索引 (warehouse_id, received_at) 支持仓内追踪。相同来源事件 ID 不同摘要应拒绝，同摘要返回原处理结果。消费记录与业务效果同事务提交。

先定义消息来源身份、事件版本、接收业务以及重放契约，再发布 Outbox/Inbox 迁移和 Worker。新增表不会自动赋予现有模拟指令真实发送能力。

### 10.3 Agent 操作回执

只读诊断可先使用现有查询接口。Agent 写操作接入须先完成仓域授权、可信审批和业务命令契约。建议 agent_operation_receipt 最小结构如下。

| 建议字段 | 类型与可空 | 用途 |
| --- | --- | --- |
| id | VARCHAR(36)，非空 | 操作回执主键 |
| warehouse_id | VARCHAR(36)，非空 | 目标仓库，外键到 warehouse.id |
| client_id | VARCHAR(100)，非空 | 已认证调用方命名空间 |
| operation_id | VARCHAR(128)，非空 | 调用方稳定幂等操作 ID |
| operation_type | VARCHAR(80)，非空 | 受支持的业务命令类型 |
| aggregate_type | VARCHAR(40)，非空 | 目标业务对象类型 |
| aggregate_id | VARCHAR(36)，非空 | 目标业务对象 ID |
| request_hash | CHAR(64)，非空 | 规范化精确请求指纹 |
| actor_issuer | VARCHAR(100)，非空 | 受信执行主体签发方 |
| actor_subject_id | VARCHAR(128)，非空 | 受信执行主体 |
| approval_issuer | VARCHAR(100)，可空 | 需审批命令的可信审批签发方 |
| approval_grant_id | VARCHAR(128)，可空 | 绑定该命令的审批凭证引用 |
| state | VARCHAR(24)，非空 | 首版仅 COMMITTED，表示本地业务效果与回执同事务提交 |
| result_code | VARCHAR(80)，非空 | 稳定业务结果编码 |
| result_payload | LONGTEXT，可空 | 可重放响应，限定为业务结果并控制敏感字段 |
| created_at | TIMESTAMP，非空 | 首次受理时间 |
| committed_at | TIMESTAMP，非空 | 事务内写入的提交凭证记录时间，最终提交由数据库事务结果确定 |

建议 UNIQUE(client_id, operation_id) 防止同一调用操作换仓重用，UNIQUE(approval_issuer, approval_grant_id) 防同一审批重复消费，索引 (warehouse_id, aggregate_type, aggregate_id, created_at) 支持按业务对象查结果。可空审批字段仅适用于业务契约明确无需审批的操作，需审批命令由应用强制非空及精确绑定。

在同库同步命令方案下，业务效果、审批消费与最终回执同事务提交，首版仅保存 COMMITTED 回执，业务失败时回滚回执，失败尝试由独立请求审计记录。跨服务发送方案需另行定义发送意图、超时 UNKNOWN、原服务结果查询与核对 Worker，禁止把超时当作未执行自动重派。审批引用只记录经受信适配器验证的凭证，模型确认和演练数据不能替代真实授权。

旧 operation_audit 保持业务历史，后续增加 receipt_id 可空关联。历史动作没有新回执时保留空关联，禁止伪造已审批回执来补齐历史。目标对象采用多态 ID，外键不能直接表达其所属表，应用须同时校验对象类型、仓域、状态与请求指纹。

### 10.4 仍需业务决策的扩展

| 能力 | 需要确认的业务决策 | 决策后的结构影响 |
| --- | --- | --- |
| 多货主 | 库存所有权、同仓混货、编码范围、计费与历史归属 | owner 资料、库存及单据货主维度、唯一键和原始余额映射 |
| 部分收发 | 超收、短拣、分批复核、分批发运、可取消数量 | 收货与发运明细凭证、已执行量、分段任务和独立记账幂等键 |
| 质量与隔离 | 质检结果、冻结数量、复检和隔离释放审批 | 质量单据、库存处置状态及相应流水动作 |
| 容器与序列号 | LPN/SSCC、拆合箱、序列号唯一范围、追溯粒度 | 新维度资料、库存唯一键、任务载荷和扫描记录 |
| 跨仓调拨 | 发出与接收时点、在途损耗、两仓权限与事务边界 | 调拨凭证、在途记录、两侧单据和补偿事件 |
| 期初凭证 | 真实期初来源、切换时点、审核及对账口径 | 具有来源证据的基线凭证和可追溯导入 |
| 大仓报表 | 历史保留周期、可接受延迟和峰值容量 | 经计划验证的索引、汇总或异步导出 |

这些扩展不能直接套用另一分支的库存表结构。业务决策明确后，逐项形成领域规则、接口、目标表、增量迁移、历史数据映射与真实 MySQL 验收记录。本节建议尚未进入当前物理建表文件。
