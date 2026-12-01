package com.stone.warehouse.application;

import com.stone.warehouse.domain.DocumentRepository;
import com.stone.warehouse.domain.ExecutionRepository;
import com.stone.warehouse.domain.WarehouseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.UUID;

import static com.stone.warehouse.application.Inputs.*;
import static com.stone.warehouse.domain.WarehouseModel.*;
import static com.stone.warehouse.domain.WarehouseProblem.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WaveService {
    private final WarehouseRepository repository;
    private final ExecutionRepository executionRepository;
    private final DocumentRepository documentRepository;
    private final DocumentService documents;

    public WaveService(WarehouseRepository repository, DocumentRepository documentRepository,
                       ExecutionRepository executionRepository, DocumentService documents) {
        this.repository = repository;
        this.executionRepository = executionRepository;
        this.documentRepository = documentRepository;
        this.documents = documents;
    }

    public Wave create(String warehouseId, WaveInput input) {
        found(repository.lockWarehouse(warehouseId), "仓库");
        Wave wave = Wave.draft(UUID.randomUUID().toString(), warehouseId, input.code.toUpperCase(Locale.ROOT),
                input.priority, input.documentIds);
        executionRepository.insertWave(wave);
        int sequence = 0;
        for (String id : input.documentIds) {
            Document document = found(documentRepository.document(id), "出库单");
            wave.validateMember(document, executionRepository.activeWave(id) != null);
            executionRepository.addWaveDocument(wave.id, document.id, ++sequence);
        }
        return executionRepository.wave(wave.id);
    }

    public Wave act(String waveId, WaveAction action, String reason) {
        Wave wave = found(executionRepository.wave(waveId), "波次");
        found(repository.lockWarehouse(wave.warehouseId), "仓库");
        wave = found(executionRepository.wave(waveId), "波次");
        WaveState previousState = wave.getState();
        if (action == WaveAction.RELEASE) {
            wave.release(reason);
            for (Document document : documentRepository.waveDocuments(wave.id)) {
                documents.releaseWaveDocument(document, reason);
            }
        } else {
            wave.cancel(reason);
        }
        executionRepository.updateWave(wave, previousState);
        return executionRepository.wave(waveId);
    }
}
