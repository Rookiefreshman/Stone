package com.stone.warehouse.interfaces;

import com.stone.warehouse.application.OutboundAllocationService;
import com.stone.warehouse.application.Views;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/warehouses/{warehouseId}/documents/{id}/allocation-preview")
public class OutboundAllocationController {
    private final OutboundAllocationService allocations;

    public OutboundAllocationController(OutboundAllocationService allocations) {
        this.allocations = allocations;
    }

    @GetMapping
    Map<String, Object> preview(@PathVariable String warehouseId, @PathVariable String id) {
        return Views.outboundAllocationPreview(allocations.preview(warehouseId, id));
    }
}
