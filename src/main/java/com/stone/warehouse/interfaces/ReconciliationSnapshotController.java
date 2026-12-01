package com.stone.warehouse.interfaces;

import com.stone.warehouse.application.ReconciliationSnapshotService;
import com.stone.warehouse.application.Views;
import com.stone.warehouse.domain.ReconciliationSnapshot;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import javax.validation.Valid;
import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.stone.warehouse.application.Inputs.ReconciliationSnapshotInput;

@RestController
@RequestMapping("/api/warehouses/{warehouseId}/inventory-reconciliation-snapshots")
@Validated
public class ReconciliationSnapshotController {
    private final ReconciliationSnapshotService snapshots;

    public ReconciliationSnapshotController(ReconciliationSnapshotService snapshots) {
        this.snapshots = snapshots;
    }

    @InitBinder
    void fieldValidation(WebDataBinder binder) {
        binder.initDirectFieldAccess();
    }

    @PostMapping
    Map<String, Object> create(@PathVariable String warehouseId,
                               @Valid @RequestBody ReconciliationSnapshotInput input) {
        return Views.reconciliationSnapshot(snapshots.create(warehouseId, input.requestKey));
    }

    @GetMapping
    List<Map<String, Object>> list(@PathVariable String warehouseId,
                                   @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit,
                                   @RequestParam(defaultValue = "0") @Min(0) int offset) {
        return snapshots.list(warehouseId, limit, offset).stream()
                .map(Views::reconciliationSnapshot).collect(Collectors.toList());
    }

    @GetMapping("/{id}")
    Map<String, Object> get(@PathVariable String warehouseId, @PathVariable String id) {
        return Views.reconciliationSnapshot(snapshots.get(warehouseId, id));
    }

    @GetMapping("/{id}/lines")
    List<Map<String, Object>> lines(@PathVariable String warehouseId, @PathVariable String id,
                                    @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit,
                                    @RequestParam(defaultValue = "0") @Min(0) int offset,
                                    @RequestParam(defaultValue = "false") boolean differencesOnly) {
        return snapshots.lines(warehouseId, id, limit, offset, differencesOnly).stream()
                .map(Views::reconciliationSnapshotLine).collect(Collectors.toList());
    }

    @GetMapping(value = "/{id}/export.csv", produces = "text/csv")
    ResponseEntity<StreamingResponseBody> export(@PathVariable String warehouseId, @PathVariable String id,
                                                @RequestParam(defaultValue = "false") boolean differencesOnly) {
        ReconciliationSnapshot snapshot = snapshots.get(warehouseId, id);
        StreamingResponseBody body = output ->
                ReconciliationSnapshotCsv.write(snapshots, warehouseId, id, differencesOnly, output);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"stone-reconciliation-" + snapshot.id
                                + (differencesOnly ? "-differences" : "") + ".csv\"")
                .body(body);
    }
}
