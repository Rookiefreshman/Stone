package com.stone.warehouse.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stone.warehouse.domain.DocumentRepository;
import com.stone.warehouse.domain.ExecutionRepository;
import com.stone.warehouse.domain.WarehouseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static com.stone.warehouse.application.Inputs.*;
import static com.stone.warehouse.domain.StockMovement.RELEASE;
import static com.stone.warehouse.domain.StockMovement.SHIP;
import static com.stone.warehouse.domain.WarehouseModel.*;
import static com.stone.warehouse.domain.WarehouseProblem.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class DocumentService {
    private final WarehouseRepository repository;
    private final ExecutionRepository executionRepository;
    private final DocumentRepository documentRepository;
    private final InventoryService inventory;
    private final ObjectMapper json;

    public DocumentService(WarehouseRepository repository, DocumentRepository documentRepository,
                           ExecutionRepository executionRepository, InventoryService inventory, ObjectMapper json) {
        this.repository = repository;
        this.executionRepository = executionRepository;
        this.documentRepository = documentRepository;
        this.inventory = inventory;
        this.json = json;
    }

    public Document create(String warehouseId, DocumentInput input) {
        found(repository.lockWarehouse(warehouseId), "仓库");
        String ref = input.externalRef.toUpperCase(Locale.ROOT);
        String hash = fingerprint(input);
        Document existing = documentRepository.documentByRef(warehouseId, input.kind, ref);
        if (existing != null) {
            existing.requireSameRequest(hash);
            return existing;
        }
        Document document = Document.draft(UUID.randomUUID().toString(), warehouseId, input.kind, ref,
                input.sourceDocumentId, hash);
        if (input.kind == Kind.RETURN) {
            Document original = found(documentRepository.document(input.sourceDocumentId), "原出库单");
            document.validateReturnSource(original);
        }
        documentRepository.insertDocument(document);
        int number = 0;
        for (LineInput inputLine : input.lines) {
            Line line = line(document, inputLine, ++number);
            if (document.kind == Kind.RETURN) {
                document.validateReturnAllowance(line,
                        documentRepository.shipped(document.sourceDocumentId, line.lotId),
                        documentRepository.returning(document.sourceDocumentId, line.lotId));
            }
            documentRepository.insertLine(line);
        }
        return documentRepository.document(document.id);
    }

    private String fingerprint(DocumentInput input) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(input));
            StringBuilder hex = new StringBuilder();
            for (byte value : bytes) {
                hex.append(Character.forDigit((value & 0xff) >>> 4, 16));
                hex.append(Character.forDigit(value & 0xf, 16));
            }
            return hex.toString();
        } catch (JsonProcessingException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("无法计算请求摘要", exception);
        }
    }

    private Line line(Document document, LineInput input, int index) {
        Kind kind = document.kind;
        Master sku = found(repository.sku(input.skuId), "商品");
        sku.requireWarehouse(document.warehouseId);
        validateLocations(document, input);
        document.validateLineInput(input.quantity, input.batchCode, input.expiresOn);
        Lot lot = resolveLot(kind, sku.id, input);
        return document.createLine(UUID.randomUUID().toString(), index, sku, lot,
                input.sourceId, input.destinationId, input.quantity);
    }

    private Lot resolveLot(Kind kind, String skuId, LineInput input) {
        if (input.batchCode == null) {
            return null;
        }
        String code = input.batchCode.toUpperCase(Locale.ROOT);
        Lot lot = repository.lot(skuId, code);
        if (lot == null && kind == Kind.INBOUND) {
            lot = Lot.register(UUID.randomUUID().toString(), skuId, code, input.expiresOn);
            repository.insertLot(lot);
        }
        found(lot, "商品批次");
        lot.validateExpiry(input.expiresOn);
        return lot;
    }

    private void validateLocations(Document document, LineInput input) {
        document.validateLocationReferences(input.sourceId, input.destinationId);
        Master source = location(document, input.sourceId);
        Master destination = location(document, input.destinationId);
        document.validateLocations(source, destination);
    }

    private Master location(Document document, String id) {
        if (id == null) {
            return null;
        }
        Master location = found(repository.location(id), "库位");
        location.requireWarehouse(document.warehouseId);
        return location;
    }

    public Document act(String documentId, Action action, String reason) {
        Document document = locked(documentId);
        DocumentState previousState = document.getState();
        switch (action) {
            case APPROVE:
                document.approve();
                break;
            case RECEIVE:
                document.receive();
                createTasks(document);
                break;
            case RELEASE:
                document.release();
                require(executionRepository.activeWave(document.id) == null, "WAVE_ASSIGNED", "请通过所属波次释放任务");
                createTasks(document);
                break;
            case PACK:
                document.pack();
                break;
            case SHIP:
                document.ship();
                for (Task task : executionRepository.tasks(document.id)) {
                    inventory.ensureEligibleBatch(task);
                    inventory.post(task, SHIP);
                }
                break;
            case ACCEPT_COUNT:
                List<Task> countTasks = executionRepository.tasks(document.id);
                for (Task task : countTasks) {
                    inventory.acceptCount(document, task);
                }
                document.acceptCount(countTasks);
                break;
            case CANCEL:
                Wave wave = executionRepository.activeWave(document.id);
                require(wave == null || wave.getState() != WaveState.DRAFT, "WAVE_ASSIGNED", "请先取消草稿波次");
                cancel(document, false);
                break;
            case UNPICK_CANCEL:
                cancel(document, true);
                break;
            default: throw new AssertionError(action);
        }
        documentRepository.updateState(document, previousState);
        audit(document, null, action.name(), reason);
        return documentRepository.document(document.id);
    }

    void releaseWaveDocument(Document document, String reason) {
        DocumentState previousState = document.getState();
        document.release();
        createTasks(document);
        documentRepository.updateState(document, previousState);
        audit(document, null, "WAVE_RELEASE", reason);
    }

    void finishTasks(Document document) {
        DocumentState previousState = document.getState();
        if (document.finishTasks(executionRepository.tasks(document.id))) {
            documentRepository.updateState(document, previousState);
        }
    }

    private void createTasks(Document document) {
        for (Line line : documentRepository.lines(document.id)) {
            if (document.kind.receipt()) {
                inventory.ensureUnfrozen(document.warehouseId, line.destinationId, line.lotId);
                inventory.createTask(document, line, line.lotId, null, line.quantity);
            } else if (document.kind == Kind.COUNT) {
                inventory.createCountTask(document, line);
            } else {
                inventory.reserve(document, line);
            }
        }
    }

    private void cancel(Document document, boolean unpicked) {
        List<Task> tasks = executionRepository.tasks(document.id);
        document.cancel(tasks, unpicked);
        for (Task task : tasks) {
            if (document.kind == Kind.OUTBOUND || document.kind.movement()) {
                inventory.post(task, RELEASE);
            }
            TaskState previousState = task.getState();
            task.cancel(unpicked);
            executionRepository.updateTask(task, previousState, task.getAttempt());
        }
    }

    Document locked(String id) {
        Document document = found(documentRepository.document(id), "单据");
        found(repository.lockWarehouse(document.warehouseId), "仓库");
        return found(documentRepository.document(id), "单据");
    }

    void audit(Document document, Task task, String action, String detail) {
        Audit audit = new Audit();
        audit.id = UUID.randomUUID().toString();
        audit.warehouseId = document.warehouseId;
        audit.documentId = document.id;
        audit.taskId = task == null ? null : task.id;
        audit.action = action;
        audit.detail = detail;
        documentRepository.insertAudit(audit);
    }
}
