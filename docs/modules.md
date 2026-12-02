# 模块详细设计

本文用于实现、评审和回归验收。需求编号及优先级见 [需求设计](requirements.md)，系统边界见 [架构设计](architecture.md)，字段、索引和迁移见 [数据库设计](database.md)，请求与响应见 [接口设计](api.md)，交付顺序见 [迭代计划](delivery-plan.md)。

## 1. 设计基线与调用约束

本轮以当前 UUID 仓储工作台和已完成的领域改造为基线。基本单位数量使用整数，单据整单释放和收发，库存维度为库位与批次，批次归属商品，商品归属仓库。多货主、箱级、部分收发、真实身份授权和现场设备网关属于后续交付范围。

| 层 | 实现责任 | 本轮边界 |
| --- | --- | --- |
| interfaces | WarehouseController 接收 JSON、字段校验、调用应用服务、返回响应 | 通过业务动作 API 接收状态变化 |
| application | MasterService、DocumentService、InventoryService、ExecutionService、WaveService 编排用例 | 事务、锁内加载、领域调用、保存及审计 |
| domain | WarehouseModel 中的 Master、Lot、Document、Line、Stock、Task、Command、Wave 和 StockMovement | 业务约束、状态转换、数量计算、框架无关异常 |
| infrastructure | 各 RepositoryImpl、Converter、Mapper 和持久化行对象 | SQL、旧值比较更新、数据恢复及关联查询 |
| query | ReadService 与 Views | 只读事务内查询并显式组装返回字段 |

业务写入采用 READ_COMMITTED。已有实体的写入口可先按 ID 查询所属仓，再取得 warehouse 行锁，随后重新加载可变对象。取得仓锁后完成领域校验、任务、余额、流水、回执和审计写入，任何异常使整个用例回滚。按旧状态、旧轮次或旧余额比较的更新必须检查受影响行数。

ReadService 使用只读 REPEATABLE_READ。一次请求内的关联结果共享读取快照。分页的多个独立请求各有自己的快照，长时间导出需要后续增加明确的快照或游标协议。

## 2. 基础资料 MD-01

### 输入、输出与领域约束

输入由仓库、商品、库位和设备新增请求，以及设备启停请求组成。输出为 Master 或仓内目录。MasterType 决定允许的字段组合。

| 类型 | 仓库归属 | 专属字段 | 唯一范围 |
| --- | --- | --- | --- |
| WAREHOUSE | 通过自身 ID 表示 | code、name | code 全局唯一 |
| SKU | warehouseId 必填 | code、name | 同仓 code 唯一 |
| LOCATION | warehouseId 必填 | locationType 必填 | 同仓 code 唯一 |
| DEVICE | warehouseId 必填 | deviceMode 必填、默认 ENABLED | 同仓 code 唯一 |

Master.create 规范化编码为大写、裁剪名称首尾空格，校验名称与编码范围和类型字段组合。Master.restore 保留数据库原值，以支持已有数据恢复。Lot.register 规范化批次编码，Lot.validateExpiry 阻止后续入库改写已有日期。无有效期批次有效，有效期当天按 UTC 仍可作业。

### 事务与持久化

1. MasterService.create 创建通过领域校验的对象，仓内资料取得仓锁后写入 WarehouseRepository。
2. Mapper 写对应主表，业务唯一键处理同仓并发重复编码。重复编码返回 DUPLICATE_KEY。
3. MasterService.deviceState 先定位设备所属仓，取得仓锁后重读设备，查询活动指令数量。
4. Master.changeDeviceState 在存在 SENT 或 STARTED 指令时拒绝停用。仓储更新比较旧设备状态，重复设置当前状态直接成功。
5. 启用设备不会自动解决失败指令对应的异常任务，派发仍检查未处理失败。

数据涉及 warehouse、sku、location、lot、device。新增、目录查询和设备启停使用现有 /warehouses、/catalog、/devices/{id}/state 接口。

验收包括同仓编码大小写重复拒绝、跨仓同编码允许、资料字段混用无写入、活动指令期间禁停、重复启停、已有批次有效期冲突整单回滚。

## 3. 库存 INV-01

### 库存对象与记账规则

Stock 维护在库和预留，available = onHand - reserved。领域约束为 0 ≤ reserved ≤ onHand ≤ 1,000,000,000,000。实际可分配量还受库位类型、批次有效期和活动盘点影响。

StockMovement 定义每种账务原因的增减方向。Stock.apply 先计算候选余额并校验，再同时改变余额和返回对应 Ledger。算术溢出或非法余额返回 STOCK_CONFLICT，领域对象保留原数量。

| 动作 | 在库变化 | 预留变化 | 业务时点 |
| --- | --- | --- | --- |
| PUTAWAY | +q | 0 | 上架实物完成 |
| RESERVE | 0 | +q | 出库、移库或补货释放 |
| RELEASE | 0 | -q | 可取消作业或确认退拣后取消 |
| MOVE_OUT | -q | -q | 移库源位结算 |
| MOVE_IN | +q | 0 | 移库目标位结算 |
| SHIP | -q | -q | 出库发运 |
| COUNT_ADJUST | 实盘减快照 | 0 | 盘点差异确认 |

### 应用与事务步骤

InventoryService 是写用例内部的记账协作者，使用外层应用服务已经建立的仓锁及事务。

1. 读取库存余额，缺失余额按零构造领域对象。
2. 领域模型产生余额变化与流水，应用层补充流水 UUID、仓库和任务 ID。
3. 新维度插入余额，已有维度比较原 on_hand 和 reserved 更新。SQL 同时约束目标余额范围。
4. 追加 inventory_ledger。唯一键 task_id + location_id + reason 防止同一账务动作重复写入。
5. 同事务提交相关单据、任务及回执。移库两侧全部成功才提交。

InventoryRepository 负责余额、候选库存、流水及对账读取。领域和应用层通过该接口访问库存数据。查询库存及流水的响应分别由 Views.stock 和 Views.ledger 组装。

验收包括并发预留不超可用量、禁止负库存、目标位超限导致源位与流水回滚、回执重放只记一笔账，以及库存余额与流水合计的只读核对。

## 4. 入库 IN-01

### 输入、输出与前置条件

建单输入包含 kind=INBOUND、外部编号和 1–100 行明细。每行指定同仓商品、批次、目标库位和 1–1,000,000,000 的实收量，可在首次登记批次时给出 expiresOn。每行对应一个上架任务，输出为单据头、明细和执行进度。

当前收货量在建单明细中确定。ASN 预计量、质检检验单、超收阈值和部分收货需要独立的后续需求及单据模型。

### 建单与执行

1. DocumentService.create 取得仓锁，按仓库、类型和大写外部编号查找已有单据。
2. 已存在单据使用 Document.requireSameRequest 校验原请求摘要，内容一致返回当前单据，内容冲突返回 REQUEST_CONFLICT。
3. Document.draft 创建草稿，应用层加载商品及库位，领域模型检查仓库归属与源目标组合。
4. Document.validateLineInput 检查数量、批次和有效期形态。应用层查询或首次创建批次，Lot.validateExpiry 检查已有日期。
5. Document.createLine 生成不可变明细，逐行保存。后行失败时回滚此前单据、明细和新建批次。
6. APPROVE 使草稿变为已审核，RECEIVE 使单据进入执行中。每行检查目标库位批次未被盘点冻结，再创建 READY 上架任务。
7. ExecutionService 接收成功回执或现场核对已完成，在目标位记 PUTAWAY。最后任务 DONE 后单据完成。

~~~mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> APPROVED: APPROVE
    APPROVED --> EXECUTING: RECEIVE
    EXECUTING --> COMPLETED: 全部上架任务完成
    DRAFT --> CANCELLED: CANCEL
    APPROVED --> CANCELLED: CANCEL
    EXECUTING --> CANCELLED: 全部任务仍为READY
~~~

失败和结果待核对时保留任务及现场证据，按第 9 节处理。单据动作重复通常返回 INVALID_STATE，调用方应查询当前单据确认上次结果。取消执行中入库仅允许全部任务仍为 READY。

数据涉及 document、document_line、lot、task、stock、inventory_ledger、operation_audit。主要接口为建单、APPROVE、RECEIVE、任务派发和指令回执。

验收包括同外部号原请求重放、内容冲突、未审核收货拒绝、盘点目标冻结拒绝、多行后行有效期冲突整单回滚，以及成功重放只增加一次库存。

## 5. 出库 OUT-01、OUT-02

### 分配、拣货与发运

建单允许指定批次及源位，也可由系统分配。InventoryRepository.candidates 排除隔离位与过期批次，同时限定库位和商品仓属，按有效期、批次编码、库位编码及稳定 ID 排序，无日期批次排在有日期批次后。应用层跳过活动盘点冻结的候选范围。

1. 草稿经 Document.approve 审核。
2. 单单 RELEASE 或整波释放调用 InventoryService.reserve。按明细顺序逐候选分配，单行跨批次或库位时拆任务。
3. 每个任务保存实际分配的库位、批次和数量，并在源位记 RESERVE。任一行不足使整单或整波回滚。
4. 派发时再次检查批次有效期。拣货任务成功只进入 DONE，最后一个任务完成使单据进入 PICKED。
5. Document.pack 使 PICKED 进入 PACKED，表示操作人已经线下完成数量、批次和包装核对。
6. SHIP 再检查任务批次有效期，按任务同时扣减源位在库和预留并记 SHIP，单据完成。

拣出实物在线下暂存，发运前账面仍挂源库位且保持预留。当前接口以 reason 记录复核与交接依据，箱号、逐箱核对、承运商面单及部分发运属于后续模型。

~~~mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> APPROVED: APPROVE
    APPROVED --> EXECUTING: RELEASE
    EXECUTING --> PICKED: 全部拣货任务DONE
    PICKED --> PACKED: PACK
    PACKED --> COMPLETED: SHIP
    DRAFT --> CANCELLED: CANCEL
    APPROVED --> CANCELLED: CANCEL
    EXECUTING --> CANCELLED: 全部任务READY
    EXECUTING --> CANCELLED: 确认退拣且任务仅READY或DONE
    PICKED --> CANCELLED: UNPICK_CANCEL
    PACKED --> CANCELLED: UNPICK_CANCEL
~~~

### 取消与异常

Document.cancel 在写库存前检查全部任务状态。普通取消要求任务全部 READY，退拣取消要求至少有一个 DONE，且所有任务只能为 READY 或 DONE。调用方提供实物全部回原位的依据，应用层逐任务记 RELEASE 后将任务与单据取消。RUNNING 或 EXCEPTION 任务必须先核对现场。

单据加入草稿波次后先取消波次才可取消单据，单单释放也须由所属有效波次统一发起。重复发运在状态校验处拒绝，流水保持原值。

验收包括 FEFO 拆任务、并发释放防超额、部分拣完不能 PACK、发运前再次过期检查、退拣释放预留及重复 SHIP 无二次扣账。

### OUT-02 释放前库存预检

OutboundAllocationService 在只读 REPEATABLE_READ 事务内加载同仓出库单、明细、候选余额、源盘点冻结及有效波次。领域 OutboundAllocationPreview 校验 OUTBOUND 与 DRAFT/APPROVED 组合并判定阻断，StockAllocator 负责纯内存分配。Controller 只接收路径和调用应用服务，Views 显式组装响应。

| 对象 | 责任 |
| --- | --- |
| StockAllocator | 按输入候选顺序分配，按库位批次键记录已模拟占用，返回不可变建议和缺口，保持 Stock 原值 |
| OutboundAllocationPreview | 支持类型和状态、行结果、库存充足与可单单释放、未审核及波次和缺货阻断 |
| OutboundAllocationService | 单次 UTC 日期、只读事务、仓域及读取编排，按行顺序复用分配会话 |
| InventoryService | 提供实际释放和预检共用的合格候选，真实 reserve 使用领域分配结果生成任务和记预留 |
| 工作台 | 显示逐行需求、可分配、缺口及库位批次建议，区分库存状态和动作阻断，处理失败及过期响应 |

预检按 line_no 递增处理，共享一个会话。对于每个候选，剩余可用量为该次读取的 available 减去前行已模拟占用，再取该行未覆盖需求与剩余可用量的较小值。候选跨库位或批次时形成多条建议，无法覆盖部分作为 shortageQuantity，先前行建议保留以解释需求分布。

实际释放的前一行已写任务及预留，后行的候选读取已经减少可用量，所以每次 reserve 使用新的分配会话，避免再扣一次内存模拟占用。实际 reserve 沿候选顺序逐个核查源盘点，通过共享算法计算该候选分配量，满足需求后立即停止后续冻结查询。预检需要先收集当前行完整合格候选，再交共享会话模拟。释放仍处在原仓库锁和写事务中，任意不足回滚整单或整波。移库和补货的目标位盘点冻结校验继续保留，不能随出库算法提取而删除。

候选按一次 UTC checkedOn 排除过期，日期相等仍有效。指定批次和源位保持原约束，隔离位、源位盘点冻结和已预留部分不参与分配。仓域同时校验商品和库位，历史畸形余额不能把外仓库位加入建议或实际任务。

响应 stockSufficient 仅表示当前行集合全部充足。canRelease 还要求已审核且未归属有效波次，blockers 按 NOT_APPROVED、WAVE_ASSIGNED、INSUFFICIENT_STOCK 顺序返回。有效波次的单据需通过波次释放，当前预检不评估整波其他成员。预检后发生新提交时，真实释放可能失败或形成新的建议。

预检逐条查询候选的盘点冻结情况，大候选集和多行重复候选可能增加查询开销，应以代表性数据、查询计划和延迟测量容量。

接口及验收详见[OUT-02 设计合同](iterations/out-02-allocation-preview.md)。本轮无 DDL，6 项新增 HTTP 集成与 2 项纯领域回归纳入三库各 57 项测试，均为零失败、零错误、零跳过，真实及模拟浏览器验证通过。实际结果见[本轮交付记录](delivery-plan.md#2026-12-02-out-02-出库库存预检)。

## 6. 原单退货 RET-01

输入为 kind=RETURN、原出库单 ID、批次、隔离目标位和退回数量。Document.validateReturnSource 要求原单为同仓已完成的 OUTBOUND，Document.validateLocations 要求目标库位为 QUARANTINE。

1. 在仓锁内创建草稿并加载原单。
2. 每行解析到原商品批次，用 DocumentRepository.shipped 读取原单该批次 DONE 任务量。
3. 用 DocumentRepository.returning 读取所有关联退货明细，包含草稿、已审核、执行中和已完成，排除取消单。
4. Document.validateReturnAllowance 检查本行不超过剩余额度，通过后立即插入本行。后续同批次行因此能读到本请求已经占用的额度。
5. 后行超额时整单回滚。并发退货请求由同仓锁串行检查。
6. 审核、收货和隔离上架沿用入库流程，上架完成才增加隔离库存。

退货草稿取消后释放额度，同外部号请求重放返回原单。重放已取消单据仍返回该已取消单据。需要重新申请退货时使用新的业务单号。隔离库存参与账务查询，普通出库和移库候选分配会排除隔离位。

验收包括同批多行合计超额回滚、两张退货单并发争额度只提交合法请求、草稿取消后可重新申请、建单重放不重复占额度，以及退回库存进入隔离位。

## 7. 移库与补货 MOV-01

TRANSFER 和 REPLENISH 均要求指定批次、同仓不同源位与目标位。普通源位不能为隔离位，补货额外要求 STORAGE 到 PICK_FACE。

1. 建单及审核沿用单据公共逻辑。
2. 释放时逐行检查源候选、目标盘点冻结，创建任务并预留源位。
3. 任务成功或现场核对已经完成时，应用层先在源位记 MOVE_OUT，再在目标位记 MOVE_IN。
4. 两侧余额、两笔流水、任务和单据状态属于同事务，后侧失败回滚前侧。
5. 最后任务完成后关单，同仓总在库保持不变。

未下发任务可取消并记 RELEASE。发生失败或现场结果待核对时保留预留，核对未搬运后可重新派发，核对已完成后结算原任务。反向搬运使用新的业务单据。跨仓调拨、目标容量预占、低水位自动补货与补货依赖调度属于后续需求。

验收包括错误源目标组合拒绝、目标盘点冻结、目标余额超限双侧回滚、异常保留预留、核对完成只结算一次及移库仓级在库守恒。

## 8. 盘点与差异确认 CNT-01

盘点范围为单个库位与商品批次，可在一张单据中提交多个范围。计划明细省略数量，持久化明细数量为零。范围内库存可以为零。

### 快照和冻结

1. RELEASE 先让内存中的 Document 进入 EXECUTING。
2. InventoryService.createCountTask 读取范围余额及 ExecutionRepository.activeWork。
3. Document.planCountTask 校验明细归属、范围、活动作业和已有预留。将 Stock.onHand 保存为 Task.quantity，无余额时保存零。
4. 逐行插入任务。重复范围会被前一任务拦截，整单释放回滚。
5. 活动盘点由任务与未终结单据关联查询确定，READY、RUNNING、DONE 和 EXCEPTION 均保留范围冻结，直到单据 COMPLETED 或 CANCELLED。

activeWork 同时检查源位和目标位，覆盖已释放上架、移库与已拣未发出库。盘点成立后，新上架与移入检查目标范围，出库与移出分配跳过源范围。

### 实盘与确认

1. 盘点成功回执或核对已完成必须填写 observedQuantity，允许为零，范围为 0–1,000,000,000,000。
2. 回执只保存观察量并完成任务。全部任务 DONE 后 Document 进入 COUNTED，库存和冻结保持。
3. ACCEPT_COUNT 在仓锁内逐任务调用 Stock.adjustToCount。
4. Task.countDifference 验证单据 COUNTED、任务 DONE、单据和仓库归属、快照与观测量范围。
5. Stock 验证库位批次一致、当前在库等于快照、预留为零。余额漂移返回 COUNT_SNAPSHOT_CHANGED。
6. 差额为实盘减快照。差额非零时更新余额并写 COUNT_ADJUST，差额为零仍完成校验，但省略写入。空余额实盘为零时保持余额行缺失。
7. 全部范围调整成功后 Document.acceptCount 完成单据并解除冻结。后行失败回滚前行调整与流水，单据继续 COUNTED。

~~~mermaid
flowchart TD
    A["审核后的盘点计划"] --> B["检查活动作业和预留"]
    B --> C["保存账面快照并冻结范围"]
    C --> D["提交各范围实盘"]
    D --> E["全部任务完成，单据COUNTED"]
    E --> F["核对当前余额与快照"]
    F -->|一致| G["原子调整全部范围并完成单据"]
    F -->|冲突| H["回滚整单并保持冻结"]
    H --> E
~~~

已有 DONE 任务缺失实盘量返回 INVALID_OBSERVATION。失败任务沿现场核对流程恢复，实盘后取消不开放普通 CANCEL。盲盘、复盘阈值、调整审批分权和原因分类属于后续交付。

验收包括零库存盘点、盘点与出库并发抢范围、COUNTED 期间继续冻结、多行后侧快照漂移整单回滚、修正后重试及重复确认不重复调整。

## 9. 波次与执行 WES-01、WCS-01

### 波次编排

Wave.draft 检查 1–50 张不同单据及 0–100 优先级，Wave.validateMember 检查同仓 OUTBOUND、APPROVED 和有效波次占用。WaveService.create 在仓锁内保存波次与成员顺序。

释放时锁仓并重读波次，Wave.release 只接受 DRAFT。应用层按 wave_document.sequence_no 调用 DocumentService.releaseWaveDocument，任何成员库存不足使整波任务、预留和状态回滚。草稿取消保留历史关联，成员可重新编组。已释放波次由成员各自执行。

队列先排 EXCEPTION，再 RUNNING，再 READY。同类按有效已释放波次优先级降序，随后按任务创建时间和 ID。当前操作人选择设备，设备每次承载一个活动指令。自动能力匹配、截单时间、路径和防饥饿调度需要后续策略。

### 派发、回执与核对

| 对象 | 允许变化 | 领域入口 |
| --- | --- | --- |
| Task | READY 到 RUNNING，并递增 attempt | Task.dispatch |
| Command | SENT 到 STARTED 到 SUCCEEDED | Command.accept 经 Task.applyEvent 调用 |
| Command | SENT 或 STARTED 到 FAILED，detail 必填 | Task.applyEvent |
| Task | RUNNING 到 DONE 或 EXCEPTION | Task.applyEvent |
| Task | EXCEPTION 到 READY 或 DONE | Task.reconcile |
| Wave | DRAFT 到 RELEASED 或 CANCELLED | Wave.release、Wave.cancel |

派发在仓锁内重读任务和设备，要求单据 EXECUTING、任务 READY、同仓设备 ENABLED、无活动指令、无未处理失败。出库和移动任务再次检查批次有效期，然后比较原任务状态与轮次保存任务、新建 SENT 指令和审计。

回执处理先按指令找到所属任务和仓库，锁仓后重读指令。已有 command_id + event_key 使用 CommandEvent.requireSame 比较类型、观察量和详情，内容一致返回当前指令。该重放检查先于终态与轮次检查，使已成功回执能安全重放。

新的回执由 Task.applyEvent 检查 RUNNING 和当前轮次，再校验指令顺序及观察量。保存事件、指令状态和任务状态，成功时结算库存并尝试完成单据。库存失败会回滚回执和指令状态，允许调用方核对后重试。

失败指令对应任务为 EXCEPTION，原预留和设备槽受阻。现场核对未作业时任务回 READY，后续派发创建新的 attempt。现场核对已完成时结算原任务，原失败指令保持 FAILED。旧轮次新事件键返回 STALE_COMMAND，相同事件键内容冲突返回 EVENT_CONFLICT。

当前 FAILED 承载设备明确失败与待核对结果，接口由模拟站或人工报工驱动。后台自动超时检测、网关持久化消息和设备心跳属于后续实现。现场控制承担急停、人员保护和机械互锁。

验收包括整波缺货回滚、同设备并发派发仅成功一方、成功回执并发重放只记一次、旧轮次晚到拒绝、异常预留保持、核对重派轮次递增和失败回执历史保留。

## 10. 库存报表 RPT-01、RPT-02、RPT-03

### 查询用例与数据口径

现有 ReadService 查询目录、单据、队列、余额及流水。RPT-01 已由同一只读查询层提供仓内库存对账，RPT-02 在完整汇总口径上保存固定快照，RPT-03 对冻结结果提供差异筛选与同范围导出。

请求为 GET /api/warehouses/{id}/inventory-reconciliation，分页参数沿用 limit 和 offset。以一个读取快照返回仓内库位批次维度结果，未知仓库或无数据时返回空数组。

| 字段 | 口径 |
| --- | --- |
| locationId、lotId | 对账维度 |
| balancePresent、ledgerPresent | 对应维度是否存在余额行、是否存在任何流水 |
| onHand、reserved | 当前余额，缺少余额时数值按零展示 |
| ledgerOnHand、ledgerReserved | 该仓该维度全部流水的两类增减合计，缺少流水时按零展示 |
| differenceOnHand、differenceReserved | 余额减流水合计 |
| consistent | 双方均存在且两个差额均为零 |

### 查询实现约束

1. ReadService 在只读 REPEATABLE_READ 内发起领域仓储查询。
2. 从仓内余额维度与该仓流水维度取并集。
3. 对该仓完整流水按 location_id + lot_id 汇总，再关联余额和维度并集。
4. 按确定的维度键排序后分页，分页不得截断待汇总流水。
5. Converter 还原查询模型，应用层组装响应。报告查询不执行库存、流水、单据、任务、回执或审计写入。

余额独有与流水独有维度均返回，双方缺失的维度不会凭空生成。单侧数据即使合计为零，consistent 也为 false。没有期初流水的导入余额应显示差异，后续经调查和审计补偿处理。

本次查询核对当前全部历史的净额。历史时点结存与逐时点实物核验需要额外的时间和业务证据模型。跨页期间发生业务写入时，各页可能来自不同快照。固定对账报表由 RPT-02 捕获并持久保存。定时异步报表在后续交付。

### 验收

正常上架、预留、取消、移库、发运和盘点后的余额与流水合计一致。人工准备的余额独有、流水独有、数量不等三类数据可见。只读请求前后业务数据保持一致。分多页读取仍使用完整流水合计，并验证未知仓返回空数组、分页参数越界返回 400、跨仓数据互不混入。

### RPT-02 固定快照用例

库存主管使用库存对账页保存当前结果，随后查看历史、选择快照、翻页核对并导出 CSV。创建命令包含 requestKey，格式为 1 至 64 位字母、数字、点、下划线、连字符、冒号或斜杠。服务端规范化为大写，同仓相同规范化 key 复用同一快照。

| 对象 | 责任 |
| --- | --- |
| ReconciliationSnapshot | 保存快照身份、仓库、请求键、记录时间及冻结行统计 |
| ReconciliationSnapshotLine | 保存一个冻结的对账维度及当时的库位、商品和批次编码 |
| ReconciliationSnapshotRepository | 按仓与请求键查重、原子捕获完整结果、按快照读取明细 |
| 快照应用服务 | 建立仓锁及创建事务，复用已有结果，提供仓内历史和明细读取 |
| 工作台与 CSV 响应层 | 精确数量展示、稳定分页和下载，按固定字段组装 CSV |

### 捕获的事务步骤

1. 验证 requestKey 并转成大写，定位目标仓库，取得 warehouse 行锁。
2. 按 warehouseId 与 requestKey 查询头，存在时直接返回原 metadata。源数据变化不会触发同键重新计算。
3. 首次创建时插入 inventory_reconciliation_snapshot 头。头保存 UUID、warehouseId、requestKey 和数据库生成的 createdAt。
4. 通过一条 INSERT SELECT 执行 RPT-01 的完整维度并集和流水汇总，左关联主数据标签，写入 inventory_reconciliation_snapshot_line。
5. 从冻结行计算 rowCount 与 differenceCount。consistent 的判定继续要求余额、流水都存在且两类差额为零。
6. 提交后返回 metadata。插入头、捕获明细或后续读取发生异常时回滚整个创建事务，原 key 可以重试。
7. 同仓同键并发请求在仓锁处串行，后进入的请求读取已提交的原快照。

创建只写快照头和冻结行。实际库存、原流水、单据、任务、指令和原业务审计都通过既有业务流程维护。快照创建持锁期间会与同仓业务写入互相等待，应以代表数据规模验证耗时与锁等待。

异常跨仓历史流水继续保留原 locationId、lotId、存在标识和聚合数量。库位和商品标签分别按本仓归属关联，外仓 locationCode 为空，外仓 skuCode 及对应 batchCode 为空。各维度独立判断，仍可保留属于本仓的标签。

### 历史读取、精度和导出

- 列表接口按 createdAt 降序、id 升序分页。指定快照的 metadata、lines 和 CSV 查询都带 warehouseId 条件，错仓或不存在返回 NOT_FOUND。未知仓的历史列表返回空数组。
- 明细按 locationId、lotId 升序，复用捕获时保存的数量、存在标识及标签。后续库存变化不参与历史读取。
- 库存余额使用 BIGINT，冻结流水合计使用 DECIMAL(65,0)，还原为 BigInteger 后计算差额。新 lines API 的六个数量字段均为精确十进制字符串，布尔字段保持 boolean。
- CSV 字段顺序固定为 locationId、lotId、locationCode、skuCode、batchCode、balancePresent、ledgerPresent、onHand、reserved、ledgerOnHand、ledgerReserved、differenceOnHand、differenceReserved、consistent。输出 UTF-8 和 CRLF，标签中的引号与分隔符使用标准 CSV 转义。
- CSV 内部以 snapshotId、locationId、lotId 为稳定键分批读取，数据量增加时保持有界读取。客户端可按 metadata.rowCount 核对表头之后的数据行数。
- 空仓创建一份零行快照，metadata 两类计数为零，lines 返回空数组，CSV 只包含表头。

createdAt 表示头记录时间，捕获口径为仓锁保护窗口内的余额与历史流水净额。定时异步任务、任意时刻回放和全库恢复分别采用对应模型和验收。

### 工作台与验收

新增库存对账导航。保存按钮防止并行提交，创建成功后选中返回的快照，失败重试保持原 requestKey。历史选择显示创建时间、维度数和差异数，明细展示缺失标识和精确数量原文，下载链接指向当前 snapshotId。

切换仓库后清理原快照选择及分页，异步返回的旧仓数据不能覆盖当前仓页面。切换快照后重置明细页码，历史列表与明细列表分别保留分页状态。

验收覆盖源数据变化后旧快照跨页及 CSV 稳定、不同 key 捕获新结果、同键重放与并发只产生一份快照、捕获失败整体回滚并重试、错仓读取拒绝、空报告、单侧缺失与大数精度。数据库升级同时验证完整初建和对已有库重复执行 V2 脚本。

2026-12-01 已完成 RPT-02，H2、MySQL 5.7.44、MySQL 8.0.46 各 46 项回归均为零失败、零错误、零跳过，并完成 clean verify 打包。脚本语法、真实服务下的工作台保存与分页导出、移动布局，以及模拟接口下的失败重试、超大数量和异步切仓检查通过。双 MySQL 的旧 15 表种子库重复执行 V2 两次，均升级为 17 表，保留原在库 3、预留 1，新快照表为空。容量现场实测仍按运行计划推进。 [本轮证据](delivery-plan.md)

### RPT-03 差异定位与同范围导出

库存主管在选定快照中勾选“只看差异”，只查看缺少余额、缺少流水或数量不等的维度。单侧实际存在但净额为零仍是差异。取消勾选恢复全部冻结明细，源业务变化不影响筛选结果。

1. HTTP 的 lines 和 export.csv 接收 differencesOnly，缺省 false，参数无法转换为布尔值返回 400。
2. 应用服务按 warehouseId 与 snapshotId 验证对象。不存在或错仓对象返回 404，随后经领域仓储端口读取冻结行。
3. Mapper 的共用 DIFFERENCE 条件同时用于 differenceCount、offset 明细及 keyset CSV，在 LIMIT 之前筛选。默认 false 不增加差异条件，原全量结果与排序继续保留。
4. metadata 的 rowCount、differenceCount 始终表示整份快照。工作台显示当前范围数量并将对应计数用于分页，筛选后页码归零，切换快照保留筛选，切仓恢复全部。
5. CSV 复用固定字段与精确十进制文本，true 的文件名为 `stone-reconciliation-<id>-differences.csv`。无差异时明细显示“此快照没有对账差异。”，下载只有字段头。

验收核对默认兼容、在库及预留差异、单侧零净额、超 long 累计、冻结稳定性、过滤后跨页与跨 200 行导出，以及读取前后全部 17 张表保持原值。工作台需验证筛选与下载范围一致、切换后的页码及过期响应保护。RPT-03 不新增 DDL，不承担自动修账、身份授权或设备集成。实际运行结果见[交付记录](delivery-plan.md#2026-12-01-rpt-03-迭代设计与验收)。

## 11. Stone Agent 适配 AGT-01

本轮工作区的 stone-agent/main 仅有初始化说明，完整运行基线由单独归档提供。Stone 的其他 Agent 分支已有独立演进的接口与数值 ID 模型，后续集成需固定双方版本和契约。

目标适配通过 Stone 的 UUID 查询接口获得业务证据，由 Agent 汇总并解释出库状态、执行异常和库存差异。Agent 不能据自然语言猜测仓库、库位或任务 ID。查询上下文应携带经认证的用户、仓库范围、请求关联 ID，以及用于追溯的单据、任务和指令 ID。

### 交付顺序

1. 固定 Stone 与 Agent 的测试版本，建立 UUID、分页、错误码、状态和空值契约测试。
2. 由实际身份上下文限制可查询仓库，服务端检查每个业务对象归属。
3. 为出库、任务历史及 RPT-01 提供有限的只读工具定义，保留来源对象和观测时间。
4. 对证据不足、跨页快照漂移、缺失历史和执行结果待核对给出明确状态。
5. 后续业务写入另行定义动作、精确参数确认、权限、审批消费、幂等回执和恢复协议，并按交付计划验收。

真实模型调用、企业权限、生产审批与设备写入集成均属于规划。Agent 验收要求实际 HTTP 契约兼容、跨仓访问拒绝、错误与超时可处理，并对只读链路确认业务写请求数为零。
