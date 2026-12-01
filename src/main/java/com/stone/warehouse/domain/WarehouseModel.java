package com.stone.warehouse.domain;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static com.stone.warehouse.domain.WarehouseProblem.require;

public final class WarehouseModel {
    private WarehouseModel() {}

    public enum Kind {
        INBOUND, OUTBOUND, RETURN, TRANSFER, REPLENISH, COUNT;

        public boolean receipt() { return this == INBOUND || this == RETURN; }
        public boolean movement() { return this == TRANSFER || this == REPLENISH; }
    }

    public enum DocumentState {
        DRAFT, APPROVED, EXECUTING, PICKED, PACKED, COUNTED, COMPLETED, CANCELLED
    }

    public enum WaveState { DRAFT, RELEASED, CANCELLED }

    public static final class Wave {
        public final String id;
        public final String warehouseId;
        public final String code;
        public final int priority;
        public final LocalDateTime createdAt;
        private WaveState state;
        private String reason;

        private Wave(String id, String warehouseId, String code, int priority, WaveState state,
                     String reason, LocalDateTime createdAt) {
            this.id = id;
            this.warehouseId = warehouseId;
            this.code = code;
            this.priority = priority;
            this.state = state;
            this.reason = reason;
            this.createdAt = createdAt;
        }

        public static Wave draft(String id, String warehouseId, String code, int priority, List<String> documentIds) {
            require(!documentIds.isEmpty() && documentIds.size() <= 50
                            && new HashSet<>(documentIds).size() == documentIds.size(),
                    "INVALID_WAVE", "波次须包含 1 至 50 张不重复的出库单");
            require(priority >= 0 && priority <= 100, "INVALID_WAVE", "波次优先级须为 0 至 100");
            return new Wave(id, warehouseId, code, priority, WaveState.DRAFT, null, null);
        }

        public static Wave restore(String id, String warehouseId, String code, int priority, WaveState state,
                                   String reason, LocalDateTime createdAt) {
            return new Wave(id, warehouseId, code, priority, state, reason, createdAt);
        }

        public WaveState getState() { return state; }
        public String getReason() { return reason; }

        public void validateMember(Document document, boolean assigned) {
            require(warehouseId.equals(document.warehouseId) && document.kind == Kind.OUTBOUND,
                    "INVALID_WAVE", "波次只能选择同仓出库单");
            require(document.getState() == DocumentState.APPROVED && !assigned,
                    "WAVE_ASSIGNED", "只能选择已审核、且未加入其他有效波次的单据");
        }

        public void release(String reason) {
            expectDraft();
            state = WaveState.RELEASED;
            this.reason = reason;
        }

        public void cancel(String reason) {
            expectDraft();
            state = WaveState.CANCELLED;
            this.reason = reason;
        }

        private void expectDraft() {
            require(state == WaveState.DRAFT, "INVALID_STATE", "只有草稿波次可释放或取消");
        }
    }

    public enum TaskState { READY, RUNNING, DONE, EXCEPTION, CANCELLED }

    public enum LocationType { STORAGE, PICK_FACE, QUARANTINE }

    public enum DeviceMode { SIMULATOR, MANUAL }

    public enum DeviceState { ENABLED, DISABLED }

    public enum MasterType { WAREHOUSE, SKU, LOCATION, DEVICE }

    public enum CommandState { SENT, STARTED, SUCCEEDED, FAILED }

    public static final class Master {
        public final String id;
        public final String warehouseId;
        public final MasterType type;
        public final String code;
        public final String name;
        public final LocationType locationType;
        public final DeviceMode deviceMode;
        private DeviceState state;

        private Master(String id, String warehouseId, MasterType type, String code, String name,
                       LocationType locationType, DeviceMode deviceMode, DeviceState state) {
            this.id = id;
            this.warehouseId = warehouseId;
            this.type = type;
            this.code = code;
            this.name = name;
            this.locationType = locationType;
            this.deviceMode = deviceMode;
            this.state = state;
        }

        public static Master create(String id, String warehouseId, MasterType type, String code, String name,
                                    LocationType locationType, DeviceMode deviceMode) {
            require(type != null && (type == MasterType.LOCATION) == (locationType != null)
                            && (type == MasterType.DEVICE) == (deviceMode != null),
                    "INVALID_MASTER", "库位须提供库位类型，设备须提供设备模式");
            require(code != null && code.matches("[A-Za-z0-9._-]{1,40}")
                            && name != null && !name.trim().isEmpty() && name.length() <= 100,
                    "INVALID_MASTER", "档案编码或名称格式不正确");
            require((type == MasterType.WAREHOUSE) == (warehouseId == null),
                    "INVALID_MASTER", "商品、库位和设备须归属仓库");
            return new Master(id, warehouseId, type, code.toUpperCase(Locale.ROOT), name.trim(),
                    locationType, deviceMode, type == MasterType.DEVICE ? DeviceState.ENABLED : null);
        }

        public static Master restore(String id, String warehouseId, MasterType type, String code, String name,
                                     LocationType locationType, DeviceMode deviceMode, DeviceState state) {
            return new Master(id, warehouseId, type, code, name, locationType, deviceMode, state);
        }

        public DeviceState getState() { return state; }

        public void changeDeviceState(DeviceState target, int activeCommands) {
            require(type == MasterType.DEVICE && target != null, "INVALID_MASTER", "须提供设备和目标状态");
            require(target != DeviceState.DISABLED || activeCommands == 0,
                    "DEVICE_BUSY", "设备仍有执行中的指令");
            state = target;
        }

        public void requireWarehouse(String expectedWarehouseId) {
            require(expectedWarehouseId.equals(warehouseId), "WRONG_WAREHOUSE",
                    type == MasterType.SKU ? "商品不属于单据仓库" : "库位不属于单据仓库");
        }
    }

    public static final class Lot {
        public final String id;
        public final String skuId;
        public final String batchCode;
        public final LocalDate expiresOn;

        private Lot(String id, String skuId, String batchCode, LocalDate expiresOn) {
            this.id = id;
            this.skuId = skuId;
            this.batchCode = batchCode;
            this.expiresOn = expiresOn;
        }

        public static Lot register(String id, String skuId, String batchCode, LocalDate expiresOn) {
            require(batchCode != null && batchCode.matches("[A-Za-z0-9._-]{1,40}"),
                    "BATCH_REQUIRED", "须提供合法批次编码");
            return new Lot(id, skuId, batchCode.toUpperCase(Locale.ROOT), expiresOn);
        }

        public static Lot restore(String id, String skuId, String batchCode, LocalDate expiresOn) {
            return new Lot(id, skuId, batchCode, expiresOn);
        }

        public void validateExpiry(LocalDate suppliedExpiry) {
            require(suppliedExpiry == null || Objects.equals(suppliedExpiry, expiresOn),
                    "INVALID_EXPIRY", "批次的有效期与已有档案不一致");
        }

        public void requireEligibleOn(LocalDate today) {
            require(expiresOn == null || !expiresOn.isBefore(today),
                    "BATCH_EXPIRED", "该批次已过期，请核对实物并走退拣或取消流程");
        }
    }

    public static final class Document {
        public final String id;
        public final String warehouseId;
        public final Kind kind;
        public final String externalRef;
        public final String sourceDocumentId;
        public final String requestHash;
        public final LocalDateTime createdAt;
        private DocumentState state;

        private Document(String id, String warehouseId, Kind kind, String externalRef, String sourceDocumentId,
                         String requestHash, DocumentState state, LocalDateTime createdAt) {
            this.id = id;
            this.warehouseId = warehouseId;
            this.kind = kind;
            this.externalRef = externalRef;
            this.sourceDocumentId = sourceDocumentId;
            this.requestHash = requestHash;
            this.state = state;
            this.createdAt = createdAt;
        }

        public static Document draft(String id, String warehouseId, Kind kind, String externalRef,
                                     String sourceDocumentId, String requestHash) {
            require(kind != null && (kind == Kind.RETURN) == (sourceDocumentId != null),
                    "INVALID_DOCUMENT", "只有退货单必须关联已发运的原出库单");
            return new Document(id, warehouseId, kind, externalRef, sourceDocumentId, requestHash,
                    DocumentState.DRAFT, null);
        }

        public static Document restore(String id, String warehouseId, Kind kind, String externalRef,
                                       String sourceDocumentId, String requestHash, DocumentState state,
                                       LocalDateTime createdAt) {
            return new Document(id, warehouseId, kind, externalRef, sourceDocumentId, requestHash, state, createdAt);
        }

        public DocumentState getState() {
            return state;
        }

        public void requireSameRequest(String hash) {
            require(Objects.equals(requestHash, hash), "REQUEST_CONFLICT", "外部单号已用于不同的请求");
        }

        public void validateReturnSource(Document original) {
            require(kind == Kind.RETURN && sourceDocumentId.equals(original.id)
                            && warehouseId.equals(original.warehouseId) && original.kind == Kind.OUTBOUND
                            && original.getState() == DocumentState.COMPLETED,
                    "INVALID_RETURN", "原单必须是同仓已发运的出库单");
        }

        public void validateLineInput(Long quantity, String batchCode, LocalDate expiresOn) {
            require(kind == Kind.COUNT ? quantity == null
                            : quantity != null && quantity > 0 && quantity <= MAX_LINE_QUANTITY,
                    "INVALID_QUANTITY", "非盘点单的数量须为 1 至 10 亿，盘点计划不填写数量");
            require(kind == Kind.OUTBOUND || batchCode != null, "BATCH_REQUIRED", "该单据需要指定批次");
            require(kind == Kind.INBOUND || expiresOn == null, "INVALID_EXPIRY", "有效期由首次入库登记");
        }

        public Line createLine(String lineId, int lineNo, Master sku, Lot lot, String sourceId,
                               String destinationId, Long quantity) {
            expect(DocumentState.DRAFT);
            require(lineNo >= 1 && lineNo <= 100, "INVALID_DOCUMENT", "单据明细行号须为 1 至 100");
            require(sku.type == MasterType.SKU, "INVALID_DOCUMENT", "单据明细须引用商品档案");
            sku.requireWarehouse(warehouseId);
            validateLineInput(quantity, lot == null ? null : lot.batchCode, null);
            validateLocationReferences(sourceId, destinationId);
            require(lot == null || sku.id.equals(lot.skuId), "INVALID_DOCUMENT", "批次不属于明细商品");
            return new Line(lineId, id, lineNo, sku.id, lot == null ? null : lot.id,
                    lot == null ? null : lot.batchCode, sourceId, destinationId, quantity == null ? 0 : quantity);
        }

        public void validateReturnAllowance(Line line, long shipped, long returning) {
            require(kind == Kind.RETURN && id.equals(line.documentId),
                    "INVALID_RETURN", "退货明细须归属当前退货单");
            require(returning >= 0 && shipped >= returning && line.quantity <= shipped - returning,
                    "RETURN_EXCEEDS_SHIPMENT", "该批次退货总量超出原出库数量");
        }

        public void validateLocationReferences(String sourceId, String destinationId) {
            boolean sourceRequired = kind.movement() || kind == Kind.COUNT;
            boolean destinationRequired = kind.movement() || kind.receipt();
            require((sourceRequired ? sourceId != null : sourceId == null || kind == Kind.OUTBOUND)
                            && destinationRequired == (destinationId != null),
                    "INVALID_LOCATION", "单据的源库位或目标库位组合不正确");
        }

        public void validateLocations(Master source, Master destination) {
            if (source != null && destination != null) {
                require(!source.id.equals(destination.id), "INVALID_LOCATION", "源库位与目标库位须不同");
            }
            if (source != null && kind != Kind.COUNT) {
                require(source.locationType != LocationType.QUARANTINE,
                        "INVALID_LOCATION", "隔离库存不可直接分配");
            }
            if (kind == Kind.REPLENISH) {
                require(source.locationType == LocationType.STORAGE && destination.locationType == LocationType.PICK_FACE,
                        "INVALID_LOCATION", "补货须从存储位移至拣选位");
            }
            if (kind == Kind.RETURN) {
                require(destination.locationType == LocationType.QUARANTINE, "INVALID_LOCATION", "退货必须进入隔离位");
            }
        }

        public void approve() {
            expect(DocumentState.DRAFT);
            state = DocumentState.APPROVED;
        }

        public void receive() {
            expect(DocumentState.APPROVED);
            require(kind.receipt(), "INVALID_ACTION", "仅入库和退货单可收货");
            state = DocumentState.EXECUTING;
        }

        public void release() {
            expect(DocumentState.APPROVED);
            require(!kind.receipt(), "INVALID_ACTION", "入库和退货单需要先收货");
            state = DocumentState.EXECUTING;
        }

        public boolean finishTasks(List<Task> tasks) {
            if (tasks.isEmpty() || tasks.stream().anyMatch(task -> task.state != TaskState.DONE)) {
                return false;
            }
            expect(DocumentState.EXECUTING);
            switch (kind) {
                case OUTBOUND:
                    state = DocumentState.PICKED;
                    break;
                case COUNT:
                    state = DocumentState.COUNTED;
                    break;
                default:
                    state = DocumentState.COMPLETED;
            }
            return true;
        }

        public void pack() {
            expect(DocumentState.PICKED);
            state = DocumentState.PACKED;
        }

        public void ship() {
            expect(DocumentState.PACKED);
            state = DocumentState.COMPLETED;
        }

        public Task planCountTask(String taskId, Line line, Stock stock, int activeWork) {
            require(kind == Kind.COUNT && getState() == DocumentState.EXECUTING,
                    "INVALID_STATE", "仅已释放的盘点单可生成盘点任务");
            require(id.equals(line.documentId) && line.sourceId != null && line.lotId != null && line.quantity == 0,
                    "INVALID_DOCUMENT", "盘点明细须归属当前单据并指定库位和批次");
            require(activeWork == 0 && (stock == null || stock.getReserved() == 0),
                    "COUNT_SCOPE_BUSY", "盘点范围存在活动任务或库存预留");
            require(stock == null || (line.sourceId.equals(stock.locationId) && line.lotId.equals(stock.lotId)),
                    "STOCK_CONFLICT", "盘点余额与指定库位批次不一致");
            return Task.ready(taskId, this, line, line.lotId, line.sourceId, stock == null ? 0 : stock.getOnHand());
        }

        public void acceptCount(List<Task> tasks) {
            expect(DocumentState.COUNTED);
            require(kind == Kind.COUNT && !tasks.isEmpty(), "INVALID_STATE", "盘点确认须包含已完成的盘点任务");
            tasks.forEach(task -> task.countDifference(this));
            state = DocumentState.COMPLETED;
        }

        public void validateObservation(boolean success, Long quantity) {
            require((kind == Kind.COUNT && success) == (quantity != null),
                    "INVALID_OBSERVATION", "仅盘点成功时必须填写实盘数量");
            require(quantity == null || (quantity >= 0 && quantity <= MAX_STOCK_QUANTITY),
                    "INVALID_OBSERVATION", "实盘数量须在 0 至 1 万亿之间");
        }

        public void cancel(List<Task> tasks, boolean unpicked) {
            require(!unpicked || kind == Kind.OUTBOUND,
                    "INVALID_ACTION", "仅出库单允许确认退拣后取消");
            require(state == DocumentState.DRAFT || state == DocumentState.APPROVED
                            || state == DocumentState.EXECUTING
                            || (unpicked && (state == DocumentState.PICKED || state == DocumentState.PACKED)),
                    "INVALID_STATE", "当前单据状态不可取消");
            require(!unpicked || tasks.stream().anyMatch(task -> task.state == TaskState.DONE),
                    "INVALID_ACTION", "没有已确认完成的拣选可退拣");
            require(tasks.stream().allMatch(task -> task.state == TaskState.READY
                            || (unpicked && task.state == TaskState.DONE)),
                    "ACTIVE_WORK", "已执行或执行结果待确认的单据不可取消");
            state = DocumentState.CANCELLED;
        }

        private void expect(DocumentState expected) {
            require(state == expected, "INVALID_STATE", "此动作要求单据状态为 " + expected);
        }
    }

    public static final class Line {
        public final String id;
        public final String documentId;
        public final int lineNo;
        public final String skuId;
        public final String lotId;
        public final String batchCode;
        public final String sourceId;
        public final String destinationId;
        public final long quantity;

        private Line(String id, String documentId, int lineNo, String skuId, String lotId, String batchCode,
                     String sourceId, String destinationId, long quantity) {
            this.id = id;
            this.documentId = documentId;
            this.lineNo = lineNo;
            this.skuId = skuId;
            this.lotId = lotId;
            this.batchCode = batchCode;
            this.sourceId = sourceId;
            this.destinationId = destinationId;
            this.quantity = quantity;
        }

        public static Line restore(String id, String documentId, int lineNo, String skuId, String lotId,
                                   String batchCode, String sourceId, String destinationId, long quantity) {
            return new Line(id, documentId, lineNo, skuId, lotId, batchCode, sourceId, destinationId, quantity);
        }
    }

    public static final class Task {
        public final String id;
        public final String warehouseId;
        public final String documentId;
        public final String lineId;
        public final String lotId;
        public final String batchCode;
        public final String sourceId;
        public final String destinationId;
        public final long quantity;
        private Long observedQuantity;
        private TaskState state;
        private int attempt;

        private Task(String id, String warehouseId, String documentId, String lineId, String lotId,
                     String batchCode, String sourceId, String destinationId, long quantity,
                     TaskState state, int attempt, Long observedQuantity) {
            this.id = id;
            this.warehouseId = warehouseId;
            this.documentId = documentId;
            this.lineId = lineId;
            this.lotId = lotId;
            this.batchCode = batchCode;
            this.sourceId = sourceId;
            this.destinationId = destinationId;
            this.quantity = quantity;
            this.state = state;
            this.attempt = attempt;
            this.observedQuantity = observedQuantity;
        }

        public static Task ready(String id, Document document, Line line, String lotId, String sourceId, long quantity) {
            require(quantity >= 0 && quantity <= MAX_STOCK_QUANTITY
                            && (quantity > 0 || document.kind == Kind.COUNT),
                    "INVALID_QUANTITY", "作业数量须为正数，盘点快照可为零");
            return new Task(id, document.warehouseId, document.id, line.id, lotId, null, sourceId,
                    line.destinationId, quantity, TaskState.READY, 0, null);
        }

        public static Task restore(String id, String warehouseId, String documentId, String lineId, String lotId,
                                   String batchCode, String sourceId, String destinationId, long quantity,
                                   TaskState state, int attempt, Long observedQuantity) {
            return new Task(id, warehouseId, documentId, lineId, lotId, batchCode, sourceId, destinationId,
                    quantity, state, attempt, observedQuantity);
        }

        public TaskState getState() { return state; }
        public int getAttempt() { return attempt; }
        public Long getObservedQuantity() { return observedQuantity; }

        public long countDifference(Document document) {
            require(document.kind == Kind.COUNT && document.getState() == DocumentState.COUNTED,
                    "INVALID_STATE", "仅实盘完成的盘点单可确认差异");
            require(document.id.equals(documentId) && document.warehouseId.equals(warehouseId)
                            && sourceId != null && lotId != null && state == TaskState.DONE,
                    "INVALID_STATE", "盘点任务尚未完成或不属于当前盘点范围");
            require(observedQuantity != null && observedQuantity >= 0 && observedQuantity <= MAX_STOCK_QUANTITY
                            && quantity >= 0 && quantity <= MAX_STOCK_QUANTITY,
                    "INVALID_OBSERVATION", "盘点快照与实盘数量须在 0 至 1 万亿之间");
            return observedQuantity - quantity;
        }

        public Command dispatch(Document document, Master device, int activeCommands, int unresolvedFailures,
                                String commandId) {
            require(state == TaskState.READY && document.getState() == DocumentState.EXECUTING,
                    "INVALID_STATE", "仅执行中单据的待派发任务可下发");
            require(warehouseId.equals(device.warehouseId), "WRONG_WAREHOUSE", "设备不属于任务仓库");
            require(device.getState() == DeviceState.ENABLED && activeCommands == 0 && unresolvedFailures == 0,
                    "DEVICE_BUSY", "设备停用、正在执行或存在未处理异常");
            require(attempt < Integer.MAX_VALUE, "INVALID_STATE", "任务执行轮次已达到上限");
            attempt++;
            state = TaskState.RUNNING;
            return new Command(commandId, id, device.id, attempt, CommandState.SENT, null);
        }

        public void applyEvent(Command command, Document document, CommandEvent event) {
            require(state == TaskState.RUNNING && attempt == command.attempt && id.equals(command.taskId),
                    "STALE_COMMAND", "指令已处理或已进入其他执行轮次");
            command.accept(event, document);
            if (event.eventType == CommandState.SUCCEEDED) {
                state = TaskState.DONE;
                observedQuantity = event.observedQuantity;
            } else if (event.eventType == CommandState.FAILED) {
                state = TaskState.EXCEPTION;
            }
        }

        public void reconcile(Document document, boolean completed, Long observation) {
            require(state == TaskState.EXCEPTION, "INVALID_STATE", "仅异常待核对任务可处理");
            document.validateObservation(completed, observation);
            if (completed) {
                state = TaskState.DONE;
                observedQuantity = observation;
            } else {
                state = TaskState.READY;
            }
        }

        public void cancel(boolean unpicked) {
            require(state == TaskState.READY || (unpicked && state == TaskState.DONE),
                    "ACTIVE_WORK", "已执行或执行结果待确认的单据不可取消");
            state = TaskState.CANCELLED;
        }
    }

    public static final long MAX_LINE_QUANTITY = 1_000_000_000L;
    public static final long MAX_STOCK_QUANTITY = 1_000_000_000_000L;

    public static class Stock {
        public final String locationId;
        public String locationCode;
        public LocationType locationType;
        public final String lotId;
        public String skuId;
        public String skuCode;
        public String batchCode;
        public java.time.LocalDate expiresOn;
        private long onHand;
        private long reserved;

        public Stock(String locationId, String lotId, long onHand, long reserved) {
            this.locationId = locationId;
            this.lotId = lotId;
            this.onHand = onHand;
            this.reserved = reserved;
        }

        public long getOnHand() { return onHand; }
        public long getReserved() { return reserved; }
        public long available() { return onHand - reserved; }

        public Ledger adjustToCount(Document document, Task task) {
            long difference = task.countDifference(document);
            require(locationId.equals(task.sourceId) && lotId.equals(task.lotId),
                    "STOCK_CONFLICT", "盘点任务与库存余额范围不一致");
            require(onHand == task.quantity && reserved == 0,
                    "COUNT_SNAPSHOT_CHANGED", "库存余额已偏离盘点快照，请核对后再确认差异");
            return difference == 0 ? null : apply(StockMovement.COUNT_ADJUST, difference);
        }

        public Ledger apply(StockMovement movement, long quantity) {
            Ledger entry = movement.ledger(this, quantity);
            long nextOnHand;
            long nextReserved;
            String rule = "库存变更后必须满足 0 ≤ 已预留 ≤ 在库 ≤ 1 万亿";
            try {
                nextOnHand = Math.addExact(onHand, entry.deltaOnHand);
                nextReserved = Math.addExact(reserved, entry.deltaReserved);
            } catch (ArithmeticException overflow) {
                throw new WarehouseProblem("STOCK_CONFLICT", rule);
            }
            WarehouseProblem.require(0 <= nextReserved && nextReserved <= nextOnHand
                    && nextOnHand <= MAX_STOCK_QUANTITY, "STOCK_CONFLICT", rule);
            onHand = nextOnHand;
            reserved = nextReserved;
            return entry;
        }
    }

    public static final class Command {
        public final String id;
        public final String taskId;
        public final String deviceId;
        public final int attempt;
        public final LocalDateTime createdAt;
        private CommandState state;

        private Command(String id, String taskId, String deviceId, int attempt, CommandState state,
                        LocalDateTime createdAt) {
            this.id = id;
            this.taskId = taskId;
            this.deviceId = deviceId;
            this.attempt = attempt;
            this.state = state;
            this.createdAt = createdAt;
        }

        public static Command restore(String id, String taskId, String deviceId, int attempt, CommandState state,
                                      LocalDateTime createdAt) {
            return new Command(id, taskId, deviceId, attempt, state, createdAt);
        }

        public CommandState getState() { return state; }

        private void accept(CommandEvent event, Document document) {
            boolean valid;
            switch (event.eventType) {
                case STARTED: valid = state == CommandState.SENT; break;
                case SUCCEEDED: valid = state == CommandState.STARTED; break;
                case FAILED:
                    valid = (state == CommandState.SENT || state == CommandState.STARTED)
                            && event.detail != null && !event.detail.trim().isEmpty();
                    break;
                default: valid = false;
            }
            require(valid, "INVALID_EVENT", "回执顺序非法，或失败回执缺少原因");
            document.validateObservation(event.eventType == CommandState.SUCCEEDED, event.observedQuantity);
            state = event.eventType;
        }
    }

    public static class CommandEvent {
        public String commandId;
        public String eventKey;
        public CommandState eventType;
        public Long observedQuantity;
        public String detail;

        public void requireSame(CommandEvent other) {
            require(eventType == other.eventType && Objects.equals(observedQuantity, other.observedQuantity)
                            && Objects.equals(detail, other.detail),
                    "EVENT_CONFLICT", "同一回执编号的内容必须一致");
        }
    }

    public static class Ledger {
        public String id;
        public String warehouseId;
        public String taskId;
        public String locationId;
        public String lotId;
        public String reason;
        public String batchCode;
        public long deltaOnHand;
        public long deltaReserved;
        public java.time.LocalDateTime createdAt;
    }

    public static class Audit {
        public String id;
        public String warehouseId;
        public String documentId;
        public String taskId;
        public String action;
        public String detail;
        public java.time.LocalDateTime createdAt;
    }
}
