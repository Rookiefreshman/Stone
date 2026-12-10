package com.stone.warehouse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stone.warehouse.domain.ReconciliationSnapshotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.stone.warehouse.domain.WarehouseModel.MAX_STOCK_QUANTITY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${STONE_TEST_DB_URL:jdbc:h2:mem:stone-tests;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1}",
        "spring.datasource.username=${STONE_TEST_DB_USER:sa}",
        "spring.datasource.password=${STONE_TEST_DB_PASSWORD:}"
})
@AutoConfigureMockMvc
class WarehouseFlowTest {
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @SpyBean ReconciliationSnapshotRepository snapshotRepository;

    private String warehouse;
    private String sku;
    private String storage;
    private String picking;
    private String quarantine;
    private String device;

    @BeforeEach
    void createWarehouse() throws Exception {
        warehouse = id(postJson("/api/warehouses", body("code", "W-" + java.util.UUID.randomUUID(), "name", "验收仓")));
        sku = master("skus", "SKU", "样品", null, null);
        storage = master("locations", "A01", "存储位", "locationType", "STORAGE");
        picking = master("locations", "P01", "拣选位", "locationType", "PICK_FACE");
        quarantine = master("locations", "Q01", "隔离位", "locationType", "QUARANTINE");
        device = master("devices", "SIM1", "模拟站", "deviceMode", "SIMULATOR");
    }

    @Test
    void rejectsFractionalDocumentQuantitiesAndWavePriorities() throws Exception {
        String outbound = create("OUTBOUND", "SO-INTEGER-PRIORITY", null, line(null, null, null, 1));
        action(outbound, "APPROVE");
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();

        request(scoped("documents"), doc("INBOUND", "PO-FRACTIONAL", null,
                body("skuId", sku, "batchCode", "B-FRACTIONAL", "destinationId", storage, "quantity", 1.9)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        request(scoped("waves"), body("code", "WAVE-FRACTIONAL", "priority", 1.9,
                "documentIds", new String[] {outbound}))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));

        assertThat(allTableSnapshot()).isEqualTo(before);
    }

    @Test
    void rejectsFractionalCountEventsWithoutChangingState() throws Exception {
        receipt("PO-INTEGER-EVENT", "B1", null, 5);
        String count = create("COUNT", "COUNT-INTEGER-EVENT", null, line("B1", storage, null, null));
        action(count, "APPROVE");
        action(count, "RELEASE");
        String countTask = task(count);
        String command = dispatch(countTask, device);
        event(command, "start", "STARTED", null, null);
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();

        request("/api/commands/" + command + "/events",
                body("eventKey", "fractional", "eventType", "SUCCEEDED", "observedQuantity", 1.9))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));

        assertThat(allTableSnapshot()).isEqualTo(before);
        event(command, "integer-zero", "SUCCEEDED", 0, null);
        assertThat(getJson("/api/tasks/" + countTask).at("/task/observedQuantity").asLong()).isZero();
        action(count, "ACCEPT_COUNT");
        assertStock(storage, "B1", 0, 0);
    }

    @Test
    void rejectsFractionalCountReconciliationWithoutChangingState() throws Exception {
        receipt("PO-INTEGER-RECONCILE", "B1", null, 5);
        String count = create("COUNT", "COUNT-INTEGER-RECONCILE", null, line("B1", storage, null, null));
        action(count, "APPROVE");
        action(count, "RELEASE");
        String countTask = task(count);
        String command = dispatch(countTask, device);
        event(command, "start", "STARTED", null, null);
        event(command, "failed", "FAILED", null, "盘点设备结果需要人工核对");
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();

        request("/api/tasks/" + countTask + "/reconcile",
                body("completed", true, "observedQuantity", 1.9, "reason", "小数实盘不应被截断"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));

        assertThat(allTableSnapshot()).isEqualTo(before);
        postJson("/api/tasks/" + countTask + "/reconcile",
                body("completed", true, "observedQuantity", 0, "reason", "实物已核对为空位"));
        assertThat(getJson("/api/tasks/" + countTask).at("/task/observedQuantity").asLong()).isZero();
        action(count, "ACCEPT_COUNT");
        assertStock(storage, "B1", 0, 0);
    }

    @Test
    void changesDeviceAvailabilityOnlyAfterItsActiveCommandCompletes() throws Exception {
        String firstReceipt = create("INBOUND", "PO-DEVICE-STATE-A", null, line("B1", null, storage, 2));
        String secondReceipt = create("INBOUND", "PO-DEVICE-STATE-B", null, line("B1", null, storage, 3));
        action(firstReceipt, "APPROVE");
        action(firstReceipt, "RECEIVE");
        action(secondReceipt, "APPROVE");
        action(secondReceipt, "RECEIVE");
        String command = dispatch(task(firstReceipt), device);

        deviceState("DISABLED").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DEVICE_BUSY"));
        event(command, "start", "STARTED", null, null);
        deviceState("DISABLED").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DEVICE_BUSY"));
        event(command, "finish", "SUCCEEDED", null, null);
        deviceState("DISABLED").andExpect(status().isOk()).andExpect(jsonPath("$.state").value("DISABLED"));
        deviceState("DISABLED").andExpect(status().isOk()).andExpect(jsonPath("$.state").value("DISABLED"));
        String waitingTask = task(secondReceipt);
        request("/api/tasks/" + waitingTask + "/dispatch", body("deviceId", device))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DEVICE_BUSY"));
        JsonNode waiting = getJson("/api/tasks/" + waitingTask);
        assertThat(waiting.at("/task/state").asText()).isEqualTo("READY");
        assertThat(waiting.at("/task/attempt").asInt()).isZero();
        assertThat(waiting.get("commands")).isEmpty();

        deviceState("ENABLED").andExpect(status().isOk()).andExpect(jsonPath("$.state").value("ENABLED"));
        deviceState("ENABLED").andExpect(status().isOk()).andExpect(jsonPath("$.state").value("ENABLED"));
        finish(waitingTask, null);
        assertStock(storage, "B1", 5, 0);
        assertThat(state(secondReceipt)).isEqualTo("COMPLETED");
    }

    @Test
    void scopesNormalizedSkuCodesByWarehouseAndRejectsMixedMasterFields() throws Exception {
        JsonNode catalogBefore = getJson(scoped("catalog"));
        request(scoped("skus"), body("code", "sku", "name", "同仓重复商品"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_KEY"));
        String other = id(postJson("/api/warehouses",
                body("code", "O-" + java.util.UUID.randomUUID(), "name", "其他仓")));
        JsonNode foreignSku = postJson("/api/warehouses/" + other + "/skus", body("code", "sku", "name", "外仓商品"));
        assertThat(foreignSku.get("code").asText()).isEqualTo("SKU");
        assertThat(foreignSku.get("id").asText()).isNotEqualTo(sku);

        request(scoped("skus"), body("code", "BAD-SKU", "name", "类型不匹配", "locationType", "STORAGE"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_MASTER"));
        request(scoped("locations"), body("code", "BAD-LOCATION", "name", "混用字段",
                "locationType", "STORAGE", "deviceMode", "SIMULATOR"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_MASTER"));
        request(scoped("devices"), body("code", "BAD-DEVICE", "name", "混用字段",
                "deviceMode", "SIMULATOR", "locationType", "STORAGE"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_MASTER"));
        assertThat(getJson(scoped("catalog"))).isEqualTo(catalogBefore);
    }

    @Test
    void rejectsChangedBatchExpiryAndRollsBackEarlierLinesInTheSameRequest() throws Exception {
        receipt("PO-EXPIRY-ORIGINAL", "B1", "2099-12-01", 2);
        JsonNode documentsBefore = getJson(scoped("documents"));
        Map<String, Object> newBatch = line("NEW", null, storage, 1);
        newBatch.put("expiresOn", "2099-01-01");
        Map<String, Object> changedBatch = line("B1", null, storage, 1);
        changedBatch.put("expiresOn", "2099-12-02");

        request(scoped("documents"), doc("INBOUND", "PO-EXPIRY-RETRY", null, newBatch, changedBatch))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_EXPIRY"));
        assertThat(getJson(scoped("documents"))).isEqualTo(documentsBefore);
        assertStock(storage, "B1", 2, 0);

        newBatch.put("expiresOn", "2099-01-02");
        changedBatch.put("expiresOn", "2099-12-01");
        String retry = create("INBOUND", "PO-EXPIRY-RETRY", null, newBatch, changedBatch);
        action(retry, "APPROVE");
        action(retry, "RECEIVE");
        for (JsonNode task : detail(retry).get("tasks")) {
            finish(id(task), null);
        }
        assertStock(storage, "B1", 3, 0);
        assertStock(storage, "NEW", 1, 0);
        assertThat(getJson(scoped("inventory")).findValuesAsText("expiresOn"))
                .containsExactlyInAnyOrder("2099-12-01", "2099-01-02");
    }

    @Test
    void serializesConcurrentReturnsAndReleasesCancelledDraftQuota() throws Exception {
        receipt("PO-RETURN-RACE", "B1", null, 6);
        String outbound = create("OUTBOUND", "SO-RETURN-RACE", null, line("B1", storage, null, 6));
        action(outbound, "APPROVE");
        action(outbound, "RELEASE");
        finish(task(outbound), null);
        action(outbound, "PACK");
        action(outbound, "SHIP");
        JsonNode documentsBefore = getJson(scoped("documents"));
        JsonNode ledgerBefore = getJson(scoped("ledger"));
        Map<String, Object> firstPayload = doc("RETURN", "RMA-RACE-A", outbound, line("B1", null, quarantine, 4));
        Map<String, Object> secondPayload = doc("RETURN", "RMA-RACE-B", outbound, line("B1", null, quarantine, 4));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<MvcResult> first = pool.submit(() -> {
                start.await();
                return request(scoped("documents"), firstPayload).andReturn();
            });
            Future<MvcResult> second = pool.submit(() -> {
                start.await();
                return request(scoped("documents"), secondPayload).andReturn();
            });
            start.countDown();
            MvcResult firstResult = first.get(10, TimeUnit.SECONDS);
            MvcResult secondResult = second.get(10, TimeUnit.SECONDS);
            assertThat(new int[] {firstResult.getResponse().getStatus(), secondResult.getResponse().getStatus()})
                    .containsExactlyInAnyOrder(200, 409);
            boolean firstWon = firstResult.getResponse().getStatus() == 200;
            MvcResult accepted = firstWon ? firstResult : secondResult;
            MvcResult rejected = firstWon ? secondResult : firstResult;
            assertThat(json.readTree(rejected.getResponse().getContentAsByteArray()).get("code").asText())
                    .isEqualTo("RETURN_EXCEEDS_SHIPMENT");
            String winner = id(json.readTree(accepted.getResponse().getContentAsByteArray()));
            JsonNode savedDocuments = getJson(scoped("documents"));
            assertThat(savedDocuments).hasSize(documentsBefore.size() + 1);
            assertThat(savedDocuments.findValuesAsText("externalRef"))
                    .contains(firstWon ? "RMA-RACE-A" : "RMA-RACE-B")
                    .doesNotContain(firstWon ? "RMA-RACE-B" : "RMA-RACE-A");
            JsonNode winnerLines = detail(winner).get("lines");
            assertThat(winnerLines).hasSize(1);
            assertThat(winnerLines.get(0).get("quantity").asInt()).isEqualTo(4);

            assertThat(id(postJson(scoped("documents"), firstWon ? firstPayload : secondPayload))).isEqualTo(winner);
            assertThat(getJson(scoped("documents"))).isEqualTo(savedDocuments);
            create("RETURN", "RMA-REMAINDER", outbound, line("B1", null, quarantine, 2));
            action(winner, "CANCEL");
            String replacement = create("RETURN", firstWon ? "RMA-RACE-B" : "RMA-RACE-A", outbound,
                    line("B1", null, quarantine, 4));
            assertThat(state(winner)).isEqualTo("CANCELLED");
            assertThat(detail(replacement).get("lines")).hasSize(1);
            JsonNode fullQuotaDocuments = getJson(scoped("documents"));
            request(scoped("documents"), doc("RETURN", "RMA-OVER-QUOTA", outbound, line("B1", null, quarantine, 1)))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RETURN_EXCEEDS_SHIPMENT"));
            assertThat(getJson(scoped("documents"))).isEqualTo(fullQuotaDocuments);
            assertThat(getJson(scoped("ledger"))).isEqualTo(ledgerBefore);
            assertStock(storage, "B1", 0, 0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rollsBackAnOverQuotaReturnAndAllowsTheSameReferenceToBeRetried() throws Exception {
        receipt("PO-RETURN-LINES", "B1", null, 6);
        String outbound = create("OUTBOUND", "SO-RETURN-LINES", null, line("B1", storage, null, 6));
        action(outbound, "APPROVE");
        action(outbound, "RELEASE");
        finish(task(outbound), null);
        action(outbound, "PACK");
        action(outbound, "SHIP");
        JsonNode documentsBefore = getJson(scoped("documents"));
        JsonNode ledgerBefore = getJson(scoped("ledger"));

        request(scoped("documents"), doc("RETURN", "RMA-LINES", outbound,
                line("B1", null, quarantine, 4), line("B1", null, quarantine, 3)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RETURN_EXCEEDS_SHIPMENT"));
        assertThat(getJson(scoped("documents"))).isEqualTo(documentsBefore);
        Map<String, Object> retryPayload = doc("RETURN", "RMA-LINES", outbound,
                line("B1", null, quarantine, 3), line("B1", null, quarantine, 3));
        String retry = id(postJson(scoped("documents"), retryPayload));
        JsonNode lines = detail(retry).get("lines");
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).get("quantity").asInt()).isEqualTo(3);
        assertThat(lines.get(1).get("quantity").asInt()).isEqualTo(3);
        assertThat(id(postJson(scoped("documents"), retryPayload))).isEqualTo(retry);
        JsonNode savedDocuments = getJson(scoped("documents"));
        assertThat(savedDocuments).hasSize(documentsBefore.size() + 1);
        request(scoped("documents"), doc("RETURN", "RMA-LINES-EXTRA", outbound, line("B1", null, quarantine, 1)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RETURN_EXCEEDS_SHIPMENT"));
        assertThat(getJson(scoped("documents"))).isEqualTo(savedDocuments);
        assertThat(getJson(scoped("ledger"))).isEqualTo(ledgerBefore);
        assertStock(storage, "B1", 0, 0);
    }

    @Test
    void confirmsEmptyCountsWithoutWritingStockAndPostsCountGainOnce() throws Exception {
        receipt("PO-EMPTY-COUNT", "B1", null, 1);
        JsonNode inventoryBefore = getJson(scoped("inventory"));
        JsonNode ledgerBefore = getJson(scoped("ledger"));
        String emptyCount = create("COUNT", "CT-EMPTY", null, line("B1", picking, null, null));
        action(emptyCount, "APPROVE");
        action(emptyCount, "RELEASE");
        assertThat(detail(emptyCount).at("/tasks/0/quantity").asLong()).isZero();
        finish(task(emptyCount), 0);
        action(emptyCount, "ACCEPT_COUNT");
        assertThat(state(emptyCount)).isEqualTo("COMPLETED");
        assertThat(getJson(scoped("inventory"))).isEqualTo(inventoryBefore);
        assertThat(getJson(scoped("ledger"))).isEqualTo(ledgerBefore);

        String gainCount = create("COUNT", "CT-GAIN", null, line("B1", picking, null, null));
        action(gainCount, "APPROVE");
        action(gainCount, "RELEASE");
        finish(task(gainCount), 3);
        assertThat(state(gainCount)).isEqualTo("COUNTED");
        assertThat(getJson(scoped("inventory"))).isEqualTo(inventoryBefore);
        action(gainCount, "ACCEPT_COUNT");
        assertStock(picking, "B1", 3, 0);
        JsonNode postedLedger = getJson(scoped("ledger"));
        assertThat(postedLedger).hasSize(ledgerBefore.size() + 1);
        assertThat(postedLedger.findValuesAsText("reason").stream().filter("COUNT_ADJUST"::equals).count()).isEqualTo(1);
        actionResult(gainCount, "ACCEPT_COUNT").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(getJson(scoped("ledger"))).isEqualTo(postedLedger);
        assertStock(picking, "B1", 3, 0);
    }

    @Test
    void serializesCountScopeAgainstConcurrentOutboundReservation() throws Exception {
        receipt("PO-COUNT-RACE", "B1", null, 6);
        String count = create("COUNT", "CT-RACE", null, line("B1", storage, null, null));
        String outbound = create("OUTBOUND", "SO-COUNT-RACE", null, line("B1", storage, null, 4));
        action(count, "APPROVE");
        action(outbound, "APPROVE");
        JsonNode ledgerBefore = getJson(scoped("ledger"));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<MvcResult> countRelease = pool.submit(() -> {
                start.await();
                return actionResult(count, "RELEASE").andReturn();
            });
            Future<MvcResult> outboundRelease = pool.submit(() -> {
                start.await();
                return actionResult(outbound, "RELEASE").andReturn();
            });
            start.countDown();
            MvcResult countResult = countRelease.get(10, TimeUnit.SECONDS);
            MvcResult outboundResult = outboundRelease.get(10, TimeUnit.SECONDS);
            assertThat(new int[] {countResult.getResponse().getStatus(), outboundResult.getResponse().getStatus()})
                    .containsExactlyInAnyOrder(200, 409);
            if (countResult.getResponse().getStatus() == 200) {
                assertThat(json.readTree(outboundResult.getResponse().getContentAsByteArray()).get("code").asText())
                        .isEqualTo("INSUFFICIENT_STOCK");
                assertThat(state(outbound)).isEqualTo("APPROVED");
                assertThat(detail(outbound).get("tasks")).isEmpty();
                assertStock(storage, "B1", 6, 0);
                assertThat(getJson(scoped("ledger"))).isEqualTo(ledgerBefore);
                finish(task(count), 6);
                action(count, "ACCEPT_COUNT");
                action(outbound, "RELEASE");
                assertStock(storage, "B1", 6, 4);
                action(outbound, "CANCEL");
            } else {
                assertThat(json.readTree(countResult.getResponse().getContentAsByteArray()).get("code").asText())
                        .isEqualTo("COUNT_SCOPE_BUSY");
                assertThat(state(count)).isEqualTo("APPROVED");
                assertThat(detail(count).get("tasks")).isEmpty();
                assertStock(storage, "B1", 6, 4);
                assertThat(getJson(scoped("ledger"))).hasSize(ledgerBefore.size() + 1);
                action(outbound, "CANCEL");
                action(count, "RELEASE");
                finish(task(count), 6);
                action(count, "ACCEPT_COUNT");
            }
            assertThat(state(count)).isEqualTo("COMPLETED");
            assertThat(state(outbound)).isEqualTo("CANCELLED");
            assertStock(storage, "B1", 6, 0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void retainsEveryCountScopeUntilAllObservationsAreAccepted() throws Exception {
        receipt("PO-COUNT-A", "B1", null, 10);
        receipt("PO-COUNT-B", "B2", null, 5);
        String pickingReceipt = create("INBOUND", "PO-PICKING", null, line("B1", null, picking, 4));
        action(pickingReceipt, "APPROVE");
        action(pickingReceipt, "RECEIVE");
        finish(task(pickingReceipt), null);
        String count = create("COUNT", "CT-MULTI", null,
                line("B1", storage, null, null), line("B2", storage, null, null));
        action(count, "APPROVE");
        action(count, "RELEASE");
        JsonNode tasks = detail(count).get("tasks");
        assertThat(tasks).hasSize(2);
        JsonNode first = tasks.get(0);
        finish(id(first), "B1".equals(first.get("batchCode").asText()) ? 9 : 5);
        assertThat(state(count)).isEqualTo("EXECUTING");
        actionResult(count, "ACCEPT_COUNT").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        JsonNode second = tasks.get(1);
        finish(id(second), "B1".equals(second.get("batchCode").asText()) ? 9 : 5);
        assertThat(state(count)).isEqualTo("COUNTED");
        JsonNode inventoryBeforeAcceptance = getJson(scoped("inventory"));
        JsonNode ledgerBeforeAcceptance = getJson(scoped("ledger"));
        assertStock(storage, "B1", 10, 0);
        assertStock(storage, "B2", 5, 0);

        String inbound = create("INBOUND", "PO-COUNT-BLOCKED", null, line("B1", null, storage, 1));
        String move = create("TRANSFER", "MOVE-COUNT-BLOCKED", null, line("B1", picking, storage, 2));
        String outbound = create("OUTBOUND", "SO-COUNT-BLOCKED", null, line("B1", storage, null, 2));
        action(inbound, "APPROVE");
        action(move, "APPROVE");
        action(outbound, "APPROVE");
        actionResult(inbound, "RECEIVE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COUNT_LOCKED"));
        actionResult(move, "RELEASE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COUNT_LOCKED"));
        actionResult(outbound, "RELEASE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        assertThat(state(inbound)).isEqualTo("APPROVED");
        assertThat(state(move)).isEqualTo("APPROVED");
        assertThat(state(outbound)).isEqualTo("APPROVED");
        assertThat(detail(inbound).get("tasks")).isEmpty();
        assertThat(detail(move).get("tasks")).isEmpty();
        assertThat(detail(outbound).get("tasks")).isEmpty();
        assertThat(getJson(scoped("inventory"))).isEqualTo(inventoryBeforeAcceptance);
        assertThat(getJson(scoped("ledger"))).isEqualTo(ledgerBeforeAcceptance);

        action(count, "ACCEPT_COUNT");
        assertThat(state(count)).isEqualTo("COMPLETED");
        assertStock(storage, "B1", 9, 0);
        assertStock(storage, "B2", 5, 0);
        action(inbound, "RECEIVE");
        action(move, "RELEASE");
        action(outbound, "RELEASE");
        assertThat(detail(inbound).get("tasks")).hasSize(1);
        assertThat(detail(move).get("tasks")).hasSize(1);
        assertThat(detail(outbound).get("tasks")).hasSize(1);
        assertStock(picking, "B1", 4, 2);
        assertStock(storage, "B1", 9, 2);
    }

    @Test
    void rollsBackEveryCountAdjustmentWhenALaterSnapshotHasChanged() throws Exception {
        receipt("PO-SNAPSHOT-A", "B1", null, 6);
        receipt("PO-SNAPSHOT-B", "B2", null, 8);
        String count = create("COUNT", "CT-SNAPSHOT", null,
                line("B1", storage, null, null), line("B2", storage, null, null));
        action(count, "APPROVE");
        action(count, "RELEASE");
        JsonNode tasks = detail(count).get("tasks");
        assertThat(tasks).hasSize(2);
        JsonNode first = tasks.get(0);
        JsonNode second = tasks.get(1);
        int firstSnapshot = first.get("quantity").asInt();
        int secondSnapshot = second.get("quantity").asInt();
        finish(id(first), firstSnapshot - 1);
        finish(id(second), secondSnapshot - 1);
        JsonNode ledgerBefore = getJson(scoped("ledger"));
        String secondLot = second.get("lotId").asText();
        assertThat(jdbc.update("UPDATE stock SET on_hand = on_hand + 1 WHERE location_id = ? AND lot_id = ?",
                storage, secondLot)).isEqualTo(1);

        actionResult(count, "ACCEPT_COUNT").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COUNT_SNAPSHOT_CHANGED"));

        assertThat(state(count)).isEqualTo("COUNTED");
        assertStock(storage, first.get("batchCode").asText(), firstSnapshot, 0);
        assertStock(storage, second.get("batchCode").asText(), secondSnapshot + 1, 0);
        assertThat(getJson(scoped("ledger"))).isEqualTo(ledgerBefore);
        String outbound = create("OUTBOUND", "SO-SNAPSHOT-FROZEN", null,
                line(first.get("batchCode").asText(), storage, null, 1));
        action(outbound, "APPROVE");
        actionResult(outbound, "RELEASE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        assertThat(detail(outbound).get("tasks")).isEmpty();
        assertThat(state(outbound)).isEqualTo("APPROVED");

        assertThat(jdbc.update("UPDATE stock SET on_hand = ? WHERE location_id = ? AND lot_id = ?",
                secondSnapshot, storage, secondLot)).isEqualTo(1);
        action(count, "ACCEPT_COUNT");
        assertThat(state(count)).isEqualTo("COMPLETED");
        assertStock(storage, first.get("batchCode").asText(), firstSnapshot - 1, 0);
        assertStock(storage, second.get("batchCode").asText(), secondSnapshot - 1, 0);
        assertThat(getJson(scoped("ledger"))).hasSize(ledgerBefore.size() + 2);
    }

    @Test
    void reconcilesAllLedgerEntriesBeforePagingAndIsolatesWarehouses() throws Exception {
        receipt("PO-REPORT-A", "B1", null, 3);
        receipt("PO-REPORT-B", "B1", null, 2);
        receipt("PO-REPORT-C", "B2", null, 7);
        String outbound = create("OUTBOUND", "SO-REPORT", null, line("B1", storage, null, 2));
        action(outbound, "APPROVE");
        action(outbound, "RELEASE");
        String firstLot = detail(outbound).at("/tasks/0/lotId").asText();
        JsonNode reserved = reconciliationRow(getJson(scoped("inventory-reconciliation")), storage, firstLot);
        assertThat(reserved.get("onHand").asLong()).isEqualTo(5);
        assertThat(reserved.get("reserved").asLong()).isEqualTo(2);
        assertThat(reserved.get("ledgerOnHand").asLong()).isEqualTo(5);
        assertThat(reserved.get("ledgerReserved").asLong()).isEqualTo(2);
        assertThat(reserved.get("consistent").asBoolean()).isTrue();
        action(outbound, "CANCEL");

        String other = id(postJson("/api/warehouses",
                body("code", "R-" + java.util.UUID.randomUUID(), "name", "对账外仓")));
        assertThat(getJson("/api/warehouses/" + other + "/inventory-reconciliation")).isEmpty();
        String otherSku = id(postJson("/api/warehouses/" + other + "/skus", body("code", "SKU", "name", "外仓商品")));
        String otherLocation = id(postJson("/api/warehouses/" + other + "/locations",
                body("code", "A01", "name", "外仓库位", "locationType", "STORAGE")));
        String otherDevice = id(postJson("/api/warehouses/" + other + "/devices",
                body("code", "SIM1", "name", "外仓模拟站", "deviceMode", "SIMULATOR")));
        Map<String, Object> otherLine = body("skuId", otherSku, "batchCode", "B1",
                "destinationId", otherLocation, "quantity", 1000);
        String otherInbound = id(postJson("/api/warehouses/" + other + "/documents",
                doc("INBOUND", "PO-FOREIGN", null, otherLine)));
        action(otherInbound, "APPROVE");
        action(otherInbound, "RECEIVE");
        String otherCommand = dispatch(task(otherInbound), otherDevice);
        event(otherCommand, "start", "STARTED", null, null);
        event(otherCommand, "finish", "SUCCEEDED", null, null);

        JsonNode report = getJson(scoped("inventory-reconciliation"));
        assertThat(report).hasSize(2);
        JsonNode cancelled = reconciliationRow(report, storage, firstLot);
        assertThat(cancelled.get("onHand").asLong()).isEqualTo(5);
        assertThat(cancelled.get("reserved").asLong()).isZero();
        assertThat(cancelled.get("ledgerOnHand").asLong()).isEqualTo(5);
        assertThat(cancelled.get("ledgerReserved").asLong()).isZero();
        assertThat(cancelled.get("ledgerOnHand").isIntegralNumber()).isTrue();
        for (JsonNode row : report) {
            assertThat(row.get("balancePresent").asBoolean()).isTrue();
            assertThat(row.get("ledgerPresent").asBoolean()).isTrue();
            assertThat(row.get("differenceOnHand").asLong()).isZero();
            assertThat(row.get("differenceReserved").asLong()).isZero();
            assertThat(row.get("consistent").asBoolean()).isTrue();
            assertThat(row.get("locationId").asText()).isEqualTo(storage);
        }
        JsonNode firstPage = getJson(scoped("inventory-reconciliation") + "?limit=1&offset=0");
        JsonNode secondPage = getJson(scoped("inventory-reconciliation") + "?limit=1&offset=1");
        assertThat(firstPage).hasSize(1);
        assertThat(secondPage).hasSize(1);
        assertThat(firstPage.get(0)).isEqualTo(report.get(0));
        assertThat(secondPage.get(0)).isEqualTo(report.get(1));
        assertThat(getJson(scoped("inventory-reconciliation") + "?limit=1&offset=2")).isEmpty();
        JsonNode foreignReport = getJson("/api/warehouses/" + other + "/inventory-reconciliation");
        assertThat(foreignReport).hasSize(1);
        assertThat(foreignReport.get(0).get("locationId").asText()).isEqualTo(otherLocation);
        assertThat(foreignReport.get(0).get("ledgerOnHand").asLong()).isEqualTo(1000);
        assertThat(getJson("/api/warehouses/" + java.util.UUID.randomUUID() + "/inventory-reconciliation")).isEmpty();
        http.perform(get(scoped("inventory-reconciliation")).param("limit", "0")).andExpect(status().isBadRequest());
        http.perform(get(scoped("inventory-reconciliation")).param("offset", "-1")).andExpect(status().isBadRequest());
    }

    @Test
    void reconcilesLedgerTotalsBeyondLongWithoutTruncation() throws Exception {
        receipt("PO-PRECISION-A", "B1", null, 1);
        receipt("PO-PRECISION-B", "B1", null, 1);
        List<String> entries = jdbc.queryForList(
                "SELECT id FROM inventory_ledger WHERE warehouse_id = ? ORDER BY id", String.class, warehouse);
        assertThat(entries).hasSize(2);
        assertThat(jdbc.update("UPDATE inventory_ledger SET delta_on_hand = ? WHERE id = ?",
                Long.MAX_VALUE, entries.get(0))).isEqualTo(1);
        Map<String, List<Map<String, Object>>> before = businessTableSnapshot();

        JsonNode report = getJson(scoped("inventory-reconciliation"));

        BigInteger ledgerTotal = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE);
        assertThat(report).hasSize(1);
        assertThat(report.get(0).get("ledgerOnHand").bigIntegerValue()).isEqualTo(ledgerTotal);
        assertThat(report.get(0).get("differenceOnHand").bigIntegerValue())
                .isEqualTo(BigInteger.valueOf(2).subtract(ledgerTotal));
        assertThat(report.get(0).get("consistent").asBoolean()).isFalse();
        assertThat(businessTableSnapshot()).isEqualTo(before);
    }

    @Test
    void reportsDriftAndBothMissingSidesWithoutRepairingBusinessData() throws Exception {
        receipt("PO-DRIFT-A", "B1", null, 5);
        receipt("PO-DRIFT-B", "B2", null, 3);
        String firstLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = ?",
                String.class, sku, "B1");
        String secondLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = ?",
                String.class, sku, "B2");
        assertThat(jdbc.update("UPDATE stock SET on_hand = 7, reserved = 1 WHERE location_id = ? AND lot_id = ?",
                storage, firstLot)).isEqualTo(1);
        assertThat(jdbc.update("DELETE FROM stock WHERE location_id = ? AND lot_id = ?", storage, secondLot)).isEqualTo(1);
        assertThat(jdbc.update("INSERT INTO stock (location_id, lot_id, on_hand, reserved) VALUES (?, ?, 0, 0)",
                picking, firstLot)).isEqualTo(1);
        Map<String, List<Map<String, Object>>> before = businessTableSnapshot();

        JsonNode report = getJson(scoped("inventory-reconciliation"));

        assertThat(report).hasSize(3);
        JsonNode drift = reconciliationRow(report, storage, firstLot);
        assertThat(drift.get("balancePresent").asBoolean()).isTrue();
        assertThat(drift.get("ledgerPresent").asBoolean()).isTrue();
        assertThat(drift.get("onHand").asLong()).isEqualTo(7);
        assertThat(drift.get("reserved").asLong()).isEqualTo(1);
        assertThat(drift.get("ledgerOnHand").asLong()).isEqualTo(5);
        assertThat(drift.get("ledgerReserved").asLong()).isZero();
        assertThat(drift.get("differenceOnHand").asLong()).isEqualTo(2);
        assertThat(drift.get("differenceReserved").asLong()).isEqualTo(1);
        assertThat(drift.get("consistent").asBoolean()).isFalse();
        JsonNode ledgerOnly = reconciliationRow(report, storage, secondLot);
        assertThat(ledgerOnly.get("balancePresent").asBoolean()).isFalse();
        assertThat(ledgerOnly.get("ledgerPresent").asBoolean()).isTrue();
        assertThat(ledgerOnly.get("onHand").asLong()).isZero();
        assertThat(ledgerOnly.get("ledgerOnHand").asLong()).isEqualTo(3);
        assertThat(ledgerOnly.get("differenceOnHand").asLong()).isEqualTo(-3);
        assertThat(ledgerOnly.get("consistent").asBoolean()).isFalse();
        JsonNode balanceOnly = reconciliationRow(report, picking, firstLot);
        assertThat(balanceOnly.get("balancePresent").asBoolean()).isTrue();
        assertThat(balanceOnly.get("ledgerPresent").asBoolean()).isFalse();
        assertThat(balanceOnly.get("onHand").asLong()).isZero();
        assertThat(balanceOnly.get("ledgerOnHand").asLong()).isZero();
        assertThat(balanceOnly.get("differenceOnHand").asLong()).isZero();
        assertThat(balanceOnly.get("differenceReserved").asLong()).isZero();
        assertThat(balanceOnly.get("consistent").asBoolean()).isFalse();
        assertThat(getJson(scoped("inventory-reconciliation"))).isEqualTo(report);
        assertThat(businessTableSnapshot()).isEqualTo(before);
    }

    @Test
    void freezesReconciliationPagesAndCsvWhileNewBusinessChangesInventory() throws Exception {
        receipt("PO-SNAPSHOT-A", "B1", null, 3);
        receipt("PO-SNAPSHOT-B", "B2", null, 7);
        String resource = scoped("inventory-reconciliation-snapshots");
        JsonNode captured = postJson(resource, body("requestKey", "snapshot-stable"));
        String snapshotId = id(captured);
        assertThat(captured.get("warehouseId").asText()).isEqualTo(warehouse);
        assertThat(captured.get("requestKey").asText()).isEqualTo("SNAPSHOT-STABLE");
        assertThat(captured.get("rowCount").asLong()).isEqualTo(2);
        assertThat(captured.get("differenceCount").asLong()).isZero();
        assertThat(captured.get("createdAt").isTextual()).isTrue();
        JsonNode originalRows = snapshotLines(snapshotId);
        JsonNode firstPage = getJson(resource + "/" + snapshotId + "/lines?limit=1&offset=0");
        JsonNode secondPage = getJson(resource + "/" + snapshotId + "/lines?limit=1&offset=1");
        assertThat(firstPage).hasSize(1);
        assertThat(secondPage).hasSize(1);
        assertThat(firstPage.get(0)).isEqualTo(originalRows.get(0));
        assertThat(secondPage.get(0)).isEqualTo(originalRows.get(1));
        assertThat(getJson(resource + "/" + snapshotId + "/lines?limit=1&offset=2")).isEmpty();
        String originalCsv = snapshotCsv(snapshotId);

        receipt("PO-SNAPSHOT-LATER", "B1", null, 5);

        assertThat(getJson(resource + "/" + snapshotId)).isEqualTo(captured);
        assertThat(snapshotLines(snapshotId)).isEqualTo(originalRows);
        assertThat(snapshotCsv(snapshotId)).isEqualTo(originalCsv);
        JsonNode replay = postJson(resource, body("requestKey", "SNAPSHOT-STABLE"));
        assertThat(replay).isEqualTo(captured);
        String firstLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = ?",
                String.class, sku, "B1");
        JsonNode oldLine = reconciliationRow(originalRows, storage, firstLot);
        assertThat(oldLine.get("onHand").asText()).isEqualTo("3");
        assertThat(oldLine.get("locationCode").asText()).isEqualTo("A01");
        assertThat(oldLine.get("skuCode").asText()).isEqualTo("SKU");
        assertThat(oldLine.get("batchCode").asText()).isEqualTo("B1");
        JsonNode latest = postJson(resource, body("requestKey", "SNAPSHOT-NEW"));
        JsonNode changed = reconciliationRow(snapshotLines(id(latest)), storage, firstLot);
        assertThat(changed.get("onHand").asText()).isEqualTo("8");
        assertThat(changed.get("ledgerOnHand").asText()).isEqualTo("8");
        assertThat(changed.get("consistent").asBoolean()).isTrue();
        JsonNode snapshots = getJson(resource);
        assertThat(snapshots).hasSize(2);
        assertThat(getJson(resource + "?limit=1&offset=0").get(0)).isEqualTo(snapshots.get(0));
        assertThat(getJson(resource + "?limit=1&offset=1").get(0)).isEqualTo(snapshots.get(1));
    }

    @Test
    void createsOnlyOneSnapshotForConcurrentReplaysWithoutChangingBusinessTables() throws Exception {
        receipt("PO-SNAPSHOT-RACE-A", "B1", null, 4);
        receipt("PO-SNAPSHOT-RACE-B", "B2", null, 6);
        String resource = scoped("inventory-reconciliation-snapshots");
        Map<String, List<Map<String, Object>>> businessBefore = businessTableSnapshot();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        String snapshotId;
        try {
            Future<MvcResult> first = pool.submit(() -> {
                start.await();
                return request(resource, body("requestKey", "SNAPSHOT-RACE")).andReturn();
            });
            Future<MvcResult> second = pool.submit(() -> {
                start.await();
                return request(resource, body("requestKey", "SNAPSHOT-RACE")).andReturn();
            });
            start.countDown();
            MvcResult firstResult = first.get(10, TimeUnit.SECONDS);
            MvcResult secondResult = second.get(10, TimeUnit.SECONDS);
            assertThat(firstResult.getResponse().getStatus()).isEqualTo(200);
            assertThat(secondResult.getResponse().getStatus()).isEqualTo(200);
            JsonNode firstSnapshot = json.readTree(firstResult.getResponse().getContentAsByteArray());
            JsonNode secondSnapshot = json.readTree(secondResult.getResponse().getContentAsByteArray());
            assertThat(secondSnapshot).isEqualTo(firstSnapshot);
            snapshotId = id(firstSnapshot);
        } finally {
            pool.shutdownNow();
        }
        assertThat(getJson(resource)).hasSize(1);
        assertThat(snapshotLines(snapshotId)).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inventory_reconciliation_snapshot WHERE warehouse_id = ?",
                Long.class, warehouse)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inventory_reconciliation_snapshot_line WHERE snapshot_id = ?",
                Long.class, snapshotId)).isEqualTo(2);
        assertThat(id(postJson(resource, body("requestKey", "SNAPSHOT-RACE")))).isEqualTo(snapshotId);
        assertThat(businessTableSnapshot()).isEqualTo(businessBefore);

        String otherWarehouse = id(postJson("/api/warehouses",
                body("code", "S-" + java.util.UUID.randomUUID(), "name", "快照外仓")));
        String foreignPath = "/api/warehouses/" + otherWarehouse + "/inventory-reconciliation-snapshots/" + snapshotId;
        http.perform(get(foreignPath)).andExpect(status().isNotFound());
        http.perform(get(foreignPath + "/lines")).andExpect(status().isNotFound());
        http.perform(get(foreignPath + "/export.csv")).andExpect(status().isNotFound());
        JsonNode foreignSnapshot = postJson("/api/warehouses/" + otherWarehouse + "/inventory-reconciliation-snapshots",
                body("requestKey", "SNAPSHOT-RACE"));
        assertThat(id(foreignSnapshot)).isNotEqualTo(snapshotId);
    }

    @Test
    void capturesEmptyReconciliationAndRejectsInvalidSnapshotRequests() throws Exception {
        String resource = scoped("inventory-reconciliation-snapshots");
        JsonNode captured = postJson(resource, body("requestKey", "SNAPSHOT-EMPTY"));
        String snapshotId = id(captured);
        assertThat(captured.get("rowCount").asLong()).isZero();
        assertThat(captured.get("differenceCount").asLong()).isZero();
        assertThat(snapshotLines(snapshotId)).isEmpty();
        String csv = snapshotCsv(snapshotId);
        String header = "locationId,lotId,locationCode,skuCode,batchCode,balancePresent,ledgerPresent,"
                + "onHand,reserved,ledgerOnHand,ledgerReserved,differenceOnHand,differenceReserved,consistent";
        assertThat(csv).isEqualTo(header + "\r\n");
        request(resource, body()).andExpect(status().isBadRequest());
        request(resource, body("requestKey", "bad key")).andExpect(status().isBadRequest());
        http.perform(get(resource).param("limit", "0")).andExpect(status().isBadRequest());
        http.perform(get(resource + "/" + snapshotId + "/lines").param("offset", "-1"))
                .andExpect(status().isBadRequest());
        http.perform(get(resource + "/" + java.util.UUID.randomUUID())).andExpect(status().isNotFound());
        request("/api/warehouses/" + java.util.UUID.randomUUID() + "/inventory-reconciliation-snapshots",
                body("requestKey", "SNAPSHOT-MISSING-WAREHOUSE")).andExpect(status().isNotFound());
    }

    @Test
    void preservesMissingSidesAndLargeIntegerPrecisionInSnapshotJsonAndCsv() throws Exception {
        receipt("PO-SNAPSHOT-PRECISION-A", "B1", null, 1);
        receipt("PO-SNAPSHOT-PRECISION-B", "B1", null, 1);
        receipt("PO-SNAPSHOT-MISSING", "B2", null, 3);
        String firstLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = ?",
                String.class, sku, "B1");
        String secondLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = ?",
                String.class, sku, "B2");
        List<String> entries = jdbc.queryForList("SELECT id FROM inventory_ledger WHERE warehouse_id = ? AND lot_id = ? ORDER BY id",
                String.class, warehouse, firstLot);
        assertThat(jdbc.update("UPDATE inventory_ledger SET delta_on_hand = ? WHERE id = ?",
                Long.MAX_VALUE, entries.get(0))).isEqualTo(1);
        assertThat(jdbc.update("DELETE FROM stock WHERE location_id = ? AND lot_id = ?", storage, secondLot)).isEqualTo(1);
        assertThat(jdbc.update("INSERT INTO stock (location_id, lot_id, on_hand, reserved) VALUES (?, ?, 0, 0)",
                picking, firstLot)).isEqualTo(1);
        Map<String, List<Map<String, Object>>> businessBefore = businessTableSnapshot();

        JsonNode snapshot = postJson(scoped("inventory-reconciliation-snapshots"), body("requestKey", "SNAPSHOT-PRECISION"));
        String snapshotId = id(snapshot);
        JsonNode rows = snapshotLines(snapshotId);
        BigInteger total = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE);
        BigInteger difference = BigInteger.valueOf(2).subtract(total);
        assertThat(snapshot.get("rowCount").asLong()).isEqualTo(3);
        assertThat(snapshot.get("differenceCount").asLong()).isEqualTo(3);
        JsonNode precise = reconciliationRow(rows, storage, firstLot);
        assertThat(precise.get("onHand").isTextual()).isTrue();
        assertThat(precise.get("ledgerOnHand").isTextual()).isTrue();
        assertThat(precise.get("ledgerOnHand").asText()).isEqualTo(total.toString());
        assertThat(precise.get("differenceOnHand").asText()).isEqualTo(difference.toString());
        JsonNode ledgerOnly = reconciliationRow(rows, storage, secondLot);
        assertThat(ledgerOnly.get("balancePresent").asBoolean()).isFalse();
        assertThat(ledgerOnly.get("ledgerPresent").asBoolean()).isTrue();
        assertThat(ledgerOnly.get("onHand").asText()).isEqualTo("0");
        JsonNode balanceOnly = reconciliationRow(rows, picking, firstLot);
        assertThat(balanceOnly.get("balancePresent").asBoolean()).isTrue();
        assertThat(balanceOnly.get("ledgerPresent").asBoolean()).isFalse();
        assertThat(balanceOnly.get("differenceOnHand").asText()).isEqualTo("0");
        assertThat(balanceOnly.get("consistent").asBoolean()).isFalse();
        assertThat(snapshotCsv(snapshotId)).contains(total.toString(), difference.toString(), "A01", "SKU", "B1");
        assertThat(businessTableSnapshot()).isEqualTo(businessBefore);
    }

    @Test
    void keepsMalformedLedgerEvidenceWithoutExposingAnotherWarehousesLabels() throws Exception {
        receipt("PO-SNAPSHOT-SCOPE", "B1", null, 5);
        String localTask = jdbc.queryForObject("SELECT id FROM task WHERE warehouse_id = ?", String.class, warehouse);
        String localLot = jdbc.queryForObject("SELECT lot_id FROM task WHERE id = ?", String.class, localTask);
        String otherWarehouse = id(postJson("/api/warehouses",
                body("code", "X-" + java.util.UUID.randomUUID(), "name", "快照隔离外仓")));
        String otherBase = "/api/warehouses/" + otherWarehouse;
        String otherSku = id(postJson(otherBase + "/skus", body("code", "PRIVATE-SKU", "name", "外仓商品")));
        String otherLocation = id(postJson(otherBase + "/locations",
                body("code", "PRIVATE-LOCATION", "name", "外仓库位", "locationType", "STORAGE")));
        postJson(otherBase + "/documents", doc("INBOUND", "PO-PRIVATE-BATCH", null,
                body("skuId", otherSku, "batchCode", "PRIVATE-BATCH", "destinationId", otherLocation, "quantity", 1)));
        String otherLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = ?",
                String.class, otherSku, "PRIVATE-BATCH");
        assertThat(jdbc.update("INSERT INTO inventory_ledger"
                        + " (id, warehouse_id, task_id, location_id, lot_id, reason, delta_on_hand, delta_reserved)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                java.util.UUID.randomUUID().toString(), warehouse, localTask, otherLocation, otherLot,
                "TEST_SCOPE_MISMATCH", 0, 1)).isEqualTo(1);

        JsonNode snapshot = postJson(scoped("inventory-reconciliation-snapshots"), body("requestKey", "SNAPSHOT-SCOPE"));
        JsonNode rows = snapshotLines(id(snapshot));

        assertThat(snapshot.get("rowCount").asLong()).isEqualTo(2);
        assertThat(snapshot.get("differenceCount").asLong()).isEqualTo(1);
        JsonNode malformed = reconciliationRow(rows, otherLocation, otherLot);
        assertThat(malformed.get("balancePresent").asBoolean()).isFalse();
        assertThat(malformed.get("ledgerPresent").asBoolean()).isTrue();
        assertThat(malformed.get("ledgerReserved").asText()).isEqualTo("1");
        assertThat(malformed.get("differenceReserved").asText()).isEqualTo("-1");
        assertThat(malformed.get("locationCode").isNull()).isTrue();
        assertThat(malformed.get("skuCode").isNull()).isTrue();
        assertThat(malformed.get("batchCode").isNull()).isTrue();
        assertThat(malformed.get("consistent").asBoolean()).isFalse();
        JsonNode normal = reconciliationRow(rows, storage, localLot);
        assertThat(normal.get("locationCode").asText()).isEqualTo("A01");
        assertThat(normal.get("skuCode").asText()).isEqualTo("SKU");
        assertThat(normal.get("batchCode").asText()).isEqualTo("B1");
        assertThat(normal.get("consistent").asBoolean()).isTrue();
    }

    @Test
    void streamsEverySnapshotDimensionAcrossTheCsvBatchBoundary() throws Exception {
        receipt("PO-SNAPSHOT-EXPORT-BATCH", "B1", null, 1);
        String lot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = ?",
                String.class, sku, "B1");
        List<Object[]> locations = new ArrayList<>();
        List<Object[]> balances = new ArrayList<>();
        List<String> expectedLocations = new ArrayList<>();
        expectedLocations.add(storage);
        for (int index = 0; index < 201; index++) {
            String locationId = java.util.UUID.randomUUID().toString();
            locations.add(new Object[] {locationId, warehouse, "CSV-" + index, "导出库位", "STORAGE"});
            balances.add(new Object[] {locationId, lot, 0, 0});
            expectedLocations.add(locationId);
        }
        jdbc.batchUpdate("INSERT INTO location (id, warehouse_id, code, name, location_type) VALUES (?, ?, ?, ?, ?)", locations);
        jdbc.batchUpdate("INSERT INTO stock (location_id, lot_id, on_hand, reserved) VALUES (?, ?, ?, ?)", balances);
        JsonNode captured = postJson(scoped("inventory-reconciliation-snapshots"), body("requestKey", "SNAPSHOT-CSV-BATCH"));
        assertThat(captured.get("rowCount").asLong()).isEqualTo(202);
        assertThat(captured.get("differenceCount").asLong()).isEqualTo(201);

        String[] csvLines = snapshotCsv(id(captured)).split("\r\n");

        assertThat(csvLines).hasSize(203);
        List<String> exportedLocations = new ArrayList<>();
        for (int index = 1; index < csvLines.length; index++) {
            exportedLocations.add(csvLines[index].split(",", -1)[0].replace("\"", ""));
        }
        assertThat(exportedLocations).containsExactlyInAnyOrderElementsOf(expectedLocations).doesNotHaveDuplicates();
    }

    @Test
    void rollsBackSnapshotHeaderAndLinesWhenCaptureFailsAndAllowsRetry() throws Exception {
        receipt("PO-SNAPSHOT-ROLLBACK", "B1", null, 5);
        String resource = scoped("inventory-reconciliation-snapshots");
        Long lineCountBefore = jdbc.queryForObject("SELECT COUNT(*) FROM inventory_reconciliation_snapshot_line", Long.class);
        Map<String, List<Map<String, Object>>> businessBefore = businessTableSnapshot();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("snapshot-capture-failure");
        }).when(snapshotRepository).capture(anyString(), eq(warehouse));
        try {
            Exception failure = assertThrows(Exception.class,
                    () -> request(resource, body("requestKey", "SNAPSHOT-RETRY")).andReturn());
            assertThat(failure).hasRootCauseMessage("snapshot-capture-failure");
        } finally {
            doCallRealMethod().when(snapshotRepository).capture(anyString(), eq(warehouse));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inventory_reconciliation_snapshot WHERE warehouse_id = ?",
                Long.class, warehouse)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inventory_reconciliation_snapshot_line", Long.class))
                .isEqualTo(lineCountBefore);
        assertThat(businessTableSnapshot()).isEqualTo(businessBefore);

        JsonNode captured = postJson(resource, body("requestKey", "SNAPSHOT-RETRY"));
        assertThat(captured.get("rowCount").asLong()).isEqualTo(1);
        assertThat(snapshotLines(id(captured))).hasSize(1);
        assertThat(getJson(resource)).hasSize(1);
    }

    @Test
    void filtersFrozenDifferencesBeforePagingAndPreservesExactReadOnlyEvidence() throws Exception {
        receipt("PO-FILTER-GOOD", "GOOD", null, 2);
        receipt("PO-FILTER-AMOUNT", "AMOUNT", null, 3);
        receipt("PO-FILTER-RESERVED", "RESERVED", null, 4);
        receipt("PO-FILTER-MISSING", "ZERO", null, 1);
        receipt("PO-FILTER-HUGE-A", "HUGE", null, 1);
        receipt("PO-FILTER-HUGE-B", "HUGE", null, 1);
        String goodLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = 'GOOD'", String.class, sku);
        String amountLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = 'AMOUNT'", String.class, sku);
        String reservedLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = 'RESERVED'", String.class, sku);
        String zeroLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = 'ZERO'", String.class, sku);
        String hugeLot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = 'HUGE'", String.class, sku);
        jdbc.update("UPDATE stock SET on_hand = 4 WHERE location_id = ? AND lot_id = ?", storage, amountLot);
        jdbc.update("UPDATE stock SET reserved = 1 WHERE location_id = ? AND lot_id = ?", storage, reservedLot);
        jdbc.update("DELETE FROM stock WHERE location_id = ? AND lot_id = ?", storage, zeroLot);
        jdbc.update("UPDATE inventory_ledger SET delta_on_hand = 0 WHERE warehouse_id = ? AND lot_id = ?", warehouse, zeroLot);
        jdbc.update("INSERT INTO stock (location_id, lot_id, on_hand, reserved) VALUES (?, ?, 0, 0)", picking, goodLot);
        String hugeEntry = jdbc.queryForList("SELECT id FROM inventory_ledger WHERE warehouse_id = ? AND lot_id = ? ORDER BY id",
                String.class, warehouse, hugeLot).get(0);
        jdbc.update("UPDATE inventory_ledger SET delta_on_hand = ? WHERE id = ?", Long.MAX_VALUE, hugeEntry);
        String resource = scoped("inventory-reconciliation-snapshots");
        JsonNode metadata = postJson(resource, body("requestKey", "FILTER-MIXED"));
        String snapshotId = id(metadata);
        String path = resource + "/" + snapshotId;
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();

        JsonNode all = getJson(path + "/lines");
        JsonNode differences = getJson(path + "/lines?differencesOnly=true");
        assertThat(metadata.get("rowCount").asLong()).isEqualTo(6);
        assertThat(metadata.get("differenceCount").asLong()).isEqualTo(5);
        assertThat(all).hasSize(6);
        assertThat(differences).hasSize(5);
        assertThat(getJson(path + "/lines?differencesOnly=false")).isEqualTo(all);
        assertThat(reconciliationRow(differences, picking, goodLot).get("ledgerPresent").asBoolean()).isFalse();
        JsonNode missingBalance = reconciliationRow(differences, storage, zeroLot);
        assertThat(missingBalance.get("balancePresent").asBoolean()).isFalse();
        assertThat(missingBalance.get("differenceOnHand").asText()).isEqualTo("0");
        assertThat(reconciliationRow(differences, storage, reservedLot).get("differenceReserved").asText()).isEqualTo("1");
        assertThat(reconciliationRow(differences, storage, hugeLot).get("ledgerOnHand").asText())
                .isEqualTo(BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE).toString());
        int offset = 0;
        for (JsonNode row : differences) {
            assertThat(row.get("consistent").asBoolean()).isFalse();
            JsonNode page = getJson(path + "/lines?differencesOnly=true&limit=1&offset=" + offset++);
            assertThat(page).hasSize(1);
            assertThat(page.get(0)).isEqualTo(row);
        }
        assertThat(getJson(path + "/lines?differencesOnly=true&limit=1&offset=5")).isEmpty();
        String csv = snapshotCsv(snapshotId, true);
        assertThat(csv.split("\r\n")).hasSize(6);
        assertThat(csv).contains(BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE).toString());
        assertThat(snapshotCsv(snapshotId, false)).isEqualTo(snapshotCsv(snapshotId));
        assertThat(getJson(path)).isEqualTo(metadata);
        assertThat(allTableSnapshot()).isEqualTo(before);

        receipt("PO-FILTER-LATER", "AMOUNT", null, 5);
        assertThat(getJson(path + "/lines?differencesOnly=true")).isEqualTo(differences);
        assertThat(snapshotCsv(snapshotId, true)).isEqualTo(csv);
    }

    @Test
    void returnsHeaderOnlyForEmptyDifferenceViewsAndRejectsInvalidOrForeignQueries() throws Exception {
        String resource = scoped("inventory-reconciliation-snapshots");
        String empty = id(postJson(resource, body("requestKey", "FILTER-EMPTY")));
        receipt("PO-FILTER-CONSISTENT", "GOOD", null, 2);
        String consistent = id(postJson(resource, body("requestKey", "FILTER-CONSISTENT")));
        String headerOnly = snapshotCsv(empty);
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();
        for (String snapshotId : new String[] {empty, consistent}) {
            String path = resource + "/" + snapshotId;
            assertThat(getJson(path + "/lines?differencesOnly=true")).isEmpty();
            assertThat(snapshotCsv(snapshotId, true)).isEqualTo(headerOnly);
            http.perform(get(path + "/lines").param("differencesOnly", "invalid")).andExpect(status().isBadRequest());
            http.perform(get(path + "/export.csv").param("differencesOnly", "invalid")).andExpect(status().isBadRequest());
            http.perform(get(path + "/lines").param("differencesOnly", "true").param("limit", "0"))
                    .andExpect(status().isBadRequest());
        }
        assertThat(allTableSnapshot()).isEqualTo(before);
        String other = id(postJson("/api/warehouses", body("code", "F-" + java.util.UUID.randomUUID(), "name", "其他仓")));
        String foreign = "/api/warehouses/" + other + "/inventory-reconciliation-snapshots/" + consistent;
        http.perform(get(foreign + "/lines").param("differencesOnly", "true")).andExpect(status().isNotFound());
        http.perform(get(foreign + "/export.csv").param("differencesOnly", "true")).andExpect(status().isNotFound());
    }

    @Test
    void streamsAllFilteredDifferencesAcrossBatchBoundariesWithoutConsistentRows() throws Exception {
        receipt("PO-FILTER-BATCH", "B1", null, 1);
        String lot = jdbc.queryForObject("SELECT lot_id FROM task WHERE warehouse_id = ?", String.class, warehouse);
        String taskId = jdbc.queryForObject("SELECT id FROM task WHERE warehouse_id = ?", String.class, warehouse);
        List<Object[]> locations = new ArrayList<>();
        List<Object[]> balances = new ArrayList<>();
        List<Object[]> ledger = new ArrayList<>();
        List<String> expected = new ArrayList<>();
        for (int index = 0; index < 404; index++) {
            String locationId = java.util.UUID.randomUUID().toString();
            locations.add(new Object[] {locationId, warehouse, "FILTER-" + index, "筛选库位", "STORAGE"});
            balances.add(new Object[] {locationId, lot, 0, 0});
            if (index % 2 == 0) {
                expected.add(locationId);
            } else {
                ledger.add(new Object[] {java.util.UUID.randomUUID().toString(), warehouse, taskId, locationId, lot, "TEST_FILTER", 0, 0});
            }
        }
        jdbc.batchUpdate("INSERT INTO location (id, warehouse_id, code, name, location_type) VALUES (?, ?, ?, ?, ?)", locations);
        jdbc.batchUpdate("INSERT INTO stock (location_id, lot_id, on_hand, reserved) VALUES (?, ?, ?, ?)", balances);
        jdbc.batchUpdate("INSERT INTO inventory_ledger (id, warehouse_id, task_id, location_id, lot_id, reason, delta_on_hand, delta_reserved)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)", ledger);
        String resource = scoped("inventory-reconciliation-snapshots");
        JsonNode metadata = postJson(resource, body("requestKey", "FILTER-BATCH"));
        assertThat(metadata.get("rowCount").asLong()).isEqualTo(405);
        assertThat(metadata.get("differenceCount").asLong()).isEqualTo(202);
        String path = resource + "/" + id(metadata);
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();
        JsonNode first = getJson(path + "/lines?differencesOnly=true&limit=200");
        JsonNode last = getJson(path + "/lines?differencesOnly=true&limit=200&offset=200");
        assertThat(first).hasSize(200);
        assertThat(last).hasSize(2);
        List<String> pagedIds = new ArrayList<>();
        for (JsonNode page : new JsonNode[] {first, last}) {
            for (JsonNode row : page) pagedIds.add(row.get("locationId").asText());
        }
        String[] rows = snapshotCsv(id(metadata), true).split("\r\n");
        assertThat(rows).hasSize(203);
        List<String> exportedIds = new ArrayList<>();
        for (int index = 1; index < rows.length; index++) {
            exportedIds.add(rows[index].split(",", -1)[0].replace("\"", ""));
            assertThat(rows[index]).endsWith(",\"false\"");
        }
        assertThat(exportedIds).containsExactlyElementsOf(pagedIds).doesNotHaveDuplicates();
        assertThat(exportedIds).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(snapshotCsv(id(metadata)).split("\r\n")).hasSize(406);
        assertThat(allTableSnapshot()).isEqualTo(before);
    }

    @Test
    void receiptReplenishCountShipAndReturnReconcileStock() throws Exception {
        receipt("PO-1", "LOT-A", null, 20);
        String replenish = create("REPLENISH", "RP-1", null, line("LOT-A", storage, picking, 8));
        action(replenish, "APPROVE");
        action(replenish, "RELEASE");
        assertStock(storage, "LOT-A", 20, 8);
        finish(task(replenish), null);
        assertStock(storage, "LOT-A", 12, 0);
        assertStock(picking, "LOT-A", 8, 0);

        String count = create("COUNT", "CT-1", null, line("LOT-A", picking, null, null));
        action(count, "APPROVE");
        action(count, "RELEASE");
        String move = create("TRANSFER", "MOVE-1", null, line("LOT-A", storage, picking, 1));
        action(move, "APPROVE");
        actionResult(move, "RELEASE").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUNT_LOCKED"));
        String manual = master("devices", "MAN1", "人工站", "deviceMode", "MANUAL");
        String command = dispatch(task(count), manual);
        event(command, "start", "STARTED", null, null);
        event(command, "finish", "SUCCEEDED", 7, null);
        assertStock(picking, "LOT-A", 8, 0);
        action(count, "ACCEPT_COUNT");
        assertStock(picking, "LOT-A", 7, 0);
        action(move, "RELEASE");
        finish(task(move), null);
        assertStock(storage, "LOT-A", 11, 0);
        assertStock(picking, "LOT-A", 8, 0);

        String outbound = create("OUTBOUND", "SO-1", null, line("LOT-A", picking, null, 4));
        action(outbound, "APPROVE");
        action(outbound, "RELEASE");
        assertStock(picking, "LOT-A", 8, 4);
        finish(task(outbound), null);
        assertThat(state(outbound)).isEqualTo("PICKED");
        action(outbound, "PACK");
        action(outbound, "SHIP");
        assertStock(picking, "LOT-A", 4, 0);
        JsonNode shipmentLedger = getJson(scoped("ledger"));
        actionResult(outbound, "SHIP").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(getJson(scoped("ledger"))).isEqualTo(shipmentLedger);

        String returns = create("RETURN", "RMA-1", outbound, line("LOT-A", null, quarantine, 3));
        request(scoped("documents"), doc("RETURN", "RMA-2", outbound, line("LOT-A", null, quarantine, 2)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RETURN_EXCEEDS_SHIPMENT"));
        action(returns, "APPROVE");
        action(returns, "RECEIVE");
        finish(task(returns), null);
        assertStock(quarantine, "LOT-A", 3, 0);
        String blocked = create("OUTBOUND", "SO-Q", null, line("LOT-A", null, null, 16));
        action(blocked, "APPROVE");
        actionResult(blocked, "RELEASE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        assertThat(detail(blocked).get("tasks").isEmpty()).isTrue();
        assertThat(getJson(scoped("ledger")).findValuesAsText("reason"))
                .contains("PUTAWAY", "RESERVE", "MOVE_OUT", "MOVE_IN", "SHIP", "COUNT_ADJUST");
        JsonNode report = getJson(scoped("inventory-reconciliation"));
        assertThat(report).hasSize(3);
        for (JsonNode row : report) {
            assertThat(row.get("consistent").asBoolean()).isTrue();
        }
    }

    @Test
    void waitsForAllPicksAndRequiresUnpickBeforeReleasingReservations() throws Exception {
        receipt("UNPICK-A", "LOT-A", null, 5);
        receipt("UNPICK-B", "LOT-B", null, 7);
        String outbound = create("OUTBOUND", "SO-UNPICK", null,
                line("LOT-A", storage, null, 2), line("LOT-B", storage, null, 3));
        action(outbound, "APPROVE");
        actionResult(outbound, "RECEIVE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_ACTION"));
        action(outbound, "RELEASE");
        JsonNode tasks = detail(outbound).get("tasks");
        assertThat(tasks).hasSize(2);

        finish(tasks.get(0).get("id").asText(), null);
        assertThat(state(outbound)).isEqualTo("EXECUTING");
        actionResult(outbound, "PACK").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        actionResult(outbound, "CANCEL").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACTIVE_WORK"));
        assertStock(storage, "LOT-A", 5, 2);
        assertStock(storage, "LOT-B", 7, 3);

        finish(tasks.get(1).get("id").asText(), null);
        assertThat(state(outbound)).isEqualTo("PICKED");
        action(outbound, "PACK");
        actionResult(outbound, "CANCEL").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        action(outbound, "UNPICK_CANCEL");
        JsonNode cancelled = detail(outbound);
        assertThat(cancelled.at("/document/state").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.get("tasks").findValuesAsText("state")).containsExactly("CANCELLED", "CANCELLED");
        assertStock(storage, "LOT-A", 5, 0);
        assertStock(storage, "LOT-B", 7, 0);
        JsonNode releases = getJson(scoped("ledger"));
        assertThat(releases.findValuesAsText("reason").stream().filter("RELEASE"::equals).count()).isEqualTo(2);
        actionResult(outbound, "UNPICK_CANCEL").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(getJson(scoped("ledger"))).isEqualTo(releases);
    }

    @Test
    void rollsBackBothSidesOfMovementWhenDestinationCannotAcceptStock() throws Exception {
        receipt("PO-MOVE", "LOT-MOVE", null, 1);
        String count = create("COUNT", "CT-MAX", null, line("LOT-MOVE", picking, null, null));
        action(count, "APPROVE");
        action(count, "RELEASE");
        String countCommand = dispatch(task(count), device);
        event(countCommand, "start", "STARTED", null, null);
        request("/api/commands/" + countCommand + "/events",
                body("eventKey", "finish", "eventType", "SUCCEEDED", "observedQuantity", MAX_STOCK_QUANTITY))
                .andExpect(status().isOk());
        action(count, "ACCEPT_COUNT");

        String move = create("TRANSFER", "MOVE-FULL", null, line("LOT-MOVE", storage, picking, 1));
        action(move, "APPROVE");
        action(move, "RELEASE");
        String command = dispatch(task(move), device);
        event(command, "start", "STARTED", null, null);
        JsonNode ledgerBefore = getJson(scoped("ledger"));

        eventResult(command, "finish", "SUCCEEDED", null, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STOCK_CONFLICT"));

        assertStock(storage, "LOT-MOVE", 1, 1);
        assertStock(picking, "LOT-MOVE", MAX_STOCK_QUANTITY, 0);
        assertThat(getJson(scoped("ledger"))).isEqualTo(ledgerBefore);
        JsonNode commandDetail = getJson("/api/commands/" + command);
        assertThat(commandDetail.at("/command/state").asText()).isEqualTo("STARTED");
        assertThat(commandDetail.get("events").findValuesAsText("eventKey")).containsExactly("start");
        assertThat(detail(move).at("/tasks/0/state").asText()).isEqualTo("RUNNING");
    }

    @Test
    void preservesReservationsUntilFailedMovementIsReconciled() throws Exception {
        receipt("PO-UNCERTAIN", "B1", null, 5);
        String move = create("TRANSFER", "MOVE-UNCERTAIN", null, line("B1", storage, picking, 2));
        action(move, "APPROVE");
        action(move, "RELEASE");
        String task = task(move);
        String first = dispatch(task, device);
        event(first, "start", "STARTED", null, null);
        event(first, "timeout", "FAILED", null, "设备回执超时，实物位置待核对");
        JsonNode reservedLedger = getJson(scoped("ledger"));

        request("/api/tasks/" + task + "/dispatch", body("deviceId", device))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        actionResult(move, "CANCEL").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACTIVE_WORK"));
        assertStock(storage, "B1", 5, 2);
        assertThat(detail(move).at("/tasks/0/state").asText()).isEqualTo("EXCEPTION");
        assertThat(getJson(scoped("ledger"))).isEqualTo(reservedLedger);

        reconcile(task, false);
        assertStock(storage, "B1", 5, 2);
        String second = dispatch(task, device);
        event(second, "timeout", "FAILED", null, "设备断线，现场核对");
        reconcile(task, true);
        assertStock(storage, "B1", 3, 0);
        assertStock(picking, "B1", 2, 0);
        assertThat(state(move)).isEqualTo("COMPLETED");
        assertThat(getJson("/api/tasks/" + task).get("commands").findValuesAsText("state"))
                .containsExactly("FAILED", "FAILED");
        JsonNode settledLedger = getJson(scoped("ledger"));
        assertThat(settledLedger.findValuesAsText("reason"))
                .containsExactlyInAnyOrder("PUTAWAY", "RESERVE", "MOVE_OUT", "MOVE_IN");
        request("/api/tasks/" + task + "/reconcile", body("completed", true, "reason", "重复确认"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(getJson(scoped("ledger"))).isEqualTo(settledLedger);
    }

    @Test
    void allowsOnlyOneTaskToClaimTheSameDeviceConcurrently() throws Exception {
        String firstReceipt = create("INBOUND", "PO-DEVICE-A", null, line("B1", null, storage, 2));
        String secondReceipt = create("INBOUND", "PO-DEVICE-B", null, line("B1", null, storage, 3));
        action(firstReceipt, "APPROVE");
        action(firstReceipt, "RECEIVE");
        action(secondReceipt, "APPROVE");
        action(secondReceipt, "RECEIVE");
        String firstTask = task(firstReceipt);
        String secondTask = task(secondReceipt);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<MvcResult> first = pool.submit(() -> {
                start.await();
                return request("/api/tasks/" + firstTask + "/dispatch", body("deviceId", device)).andReturn();
            });
            Future<MvcResult> second = pool.submit(() -> {
                start.await();
                return request("/api/tasks/" + secondTask + "/dispatch", body("deviceId", device)).andReturn();
            });
            start.countDown();
            MvcResult firstResult = first.get(10, TimeUnit.SECONDS);
            MvcResult secondResult = second.get(10, TimeUnit.SECONDS);
            assertThat(new int[] {firstResult.getResponse().getStatus(), secondResult.getResponse().getStatus()})
                    .containsExactlyInAnyOrder(200, 409);
            boolean firstWon = firstResult.getResponse().getStatus() == 200;
            MvcResult rejected = firstWon ? secondResult : firstResult;
            MvcResult accepted = firstWon ? firstResult : secondResult;
            assertThat(json.readTree(rejected.getResponse().getContentAsByteArray()).get("code").asText())
                    .isEqualTo("DEVICE_BUSY");
            String winnerTask = firstWon ? firstTask : secondTask;
            String waitingTask = firstWon ? secondTask : firstTask;
            JsonNode waiting = getJson("/api/tasks/" + waitingTask);
            assertThat(waiting.at("/task/state").asText()).isEqualTo("READY");
            assertThat(waiting.at("/task/attempt").asInt()).isZero();
            assertThat(waiting.get("commands")).isEmpty();
            assertThat(getJson("/api/tasks/" + winnerTask).get("commands")).hasSize(1);
            assertThat(getJson(scoped("ledger"))).isEmpty();

            String command = id(json.readTree(accepted.getResponse().getContentAsByteArray()));
            event(command, "start", "STARTED", null, null);
            event(command, "finish", "SUCCEEDED", null, null);
            finish(waitingTask, null);
            assertStock(storage, "B1", 5, 0);
            assertThat(state(firstReceipt)).isEqualTo("COMPLETED");
            assertThat(state(secondReceipt)).isEqualTo("COMPLETED");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void recordsConcurrentSuccessReplayOnce() throws Exception {
        String inbound = create("INBOUND", "PO-EVENT-RACE", null, line("B1", null, storage, 5));
        action(inbound, "APPROVE");
        action(inbound, "RECEIVE");
        String task = task(inbound);
        String command = dispatch(task, device);
        event(command, "start", "STARTED", null, null);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> first = pool.submit(() -> {
                start.await();
                return eventResult(command, "finish", "SUCCEEDED", null, null).andReturn().getResponse().getStatus();
            });
            Future<Integer> second = pool.submit(() -> {
                start.await();
                return eventResult(command, "finish", "SUCCEEDED", null, null).andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(new int[] {first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)})
                    .containsExactly(200, 200);
            JsonNode completed = getJson("/api/commands/" + command);
            assertThat(completed.at("/command/state").asText()).isEqualTo("SUCCEEDED");
            assertThat(completed.at("/task/state").asText()).isEqualTo("DONE");
            assertThat(completed.get("events").findValuesAsText("eventKey"))
                    .containsExactlyInAnyOrder("start", "finish");
            JsonNode ledger = getJson(scoped("ledger"));
            assertThat(ledger).hasSize(1);
            assertThat(ledger.get(0).get("reason").asText()).isEqualTo("PUTAWAY");
            assertStock(storage, "B1", 5, 0);
            assertThat(state(inbound)).isEqualTo("COMPLETED");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void handlesDuplicateOutOfOrderAndFailedDeviceEvents() throws Exception {
        Map<String, Object> payload = doc("INBOUND", "PO-RETRY", null, line("B1", null, storage, 2));
        String inbound = id(postJson(scoped("documents"), payload));
        assertThat(id(postJson(scoped("documents"), payload))).isEqualTo(inbound);
        request(scoped("documents"), doc("INBOUND", "PO-RETRY", null, line("B1", null, storage, 9)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REQUEST_CONFLICT"));

        actionResult(inbound, "RECEIVE").andExpect(status().isConflict());
        action(inbound, "APPROVE");
        action(inbound, "RECEIVE");
        String task = task(inbound);
        String first = dispatch(task, device);
        eventResult(first, "early", "SUCCEEDED", null, null).andExpect(status().isConflict());
        event(first, "start", "STARTED", null, null);
        event(first, "break", "FAILED", null, "模拟堵塞");
        assertThat(detail(inbound).at("/tasks/0/state").asText()).isEqualTo("EXCEPTION");

        String secondReceipt = create("INBOUND", "PO-RETRY-2", null, line("B1", null, storage, 1));
        action(secondReceipt, "APPROVE");
        action(secondReceipt, "RECEIVE");
        request("/api/tasks/" + task(secondReceipt) + "/dispatch", body("deviceId", device))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DEVICE_BUSY"));
        reconcile(task, false);
        String second = dispatch(task, device);
        eventResult(first, "late", "SUCCEEDED", null, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_COMMAND"));
        JsonNode currentAttempt = getJson("/api/commands/" + second);
        assertThat(currentAttempt.at("/command/state").asText()).isEqualTo("SENT");
        assertThat(currentAttempt.at("/task/state").asText()).isEqualTo("RUNNING");
        assertThat(currentAttempt.at("/task/attempt").asInt()).isEqualTo(2);
        assertThat(currentAttempt.get("events")).isEmpty();
        event(second, "start", "STARTED", null, null);
        event(second, "finish", "SUCCEEDED", null, null);
        event(second, "finish", "SUCCEEDED", null, null);
        eventResult(second, "finish", "FAILED", null, "不同内容")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EVENT_CONFLICT"));
        assertStock(storage, "B1", 2, 0);
        assertThat(getJson("/api/tasks/" + task).get("commands")).hasSize(2);

        String failedCommand = dispatch(task(secondReceipt), device);
        event(failedCommand, "failure", "FAILED", null, "回执超时");
        reconcile(task(secondReceipt), true);
        assertStock(storage, "B1", 3, 0);
        assertThat(state(secondReceipt)).isEqualTo("COMPLETED");
        assertThat(getJson("/api/commands/" + failedCommand).at("/command/state").asText()).isEqualTo("FAILED");
    }

    @Test
    void splitsByFefoAndProtectsReservationsUnderConcurrentRelease() throws Exception {
        receipt("FIRST", "LATER", "2099-12-01", 8);
        receipt("SECOND", "EARLIER", "2099-10-01", 4);
        receipt("THIRD", "EXPIRED", "2000-01-01", 50);
        String a = create("OUTBOUND", "OUT-A", null, line(null, null, null, 7));
        String b = create("OUTBOUND", "OUT-B", null, line(null, null, null, 7));
        action(a, "APPROVE");
        action(b, "APPROVE");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> statusA = pool.submit(() -> {
                start.await();
                return actionResult(a, "RELEASE").andReturn().getResponse().getStatus();
            });
            Future<Integer> statusB = pool.submit(() -> {
                start.await();
                return actionResult(b, "RELEASE").andReturn().getResponse().getStatus();
            });
            start.countDown();
            int aCode = statusA.get(10, TimeUnit.SECONDS);
            int bCode = statusB.get(10, TimeUnit.SECONDS);
            assertThat(new int[] {aCode, bCode}).containsExactlyInAnyOrder(200, 409);
            String winner = aCode == 200 ? a : b;
            String loser = aCode == 409 ? a : b;
            assertThat(detail(winner).get("tasks")).hasSize(2);
            assertThat(detail(loser).get("tasks")).isEmpty();
            assertStock(storage, "EARLIER", 4, 4);
            assertStock(storage, "LATER", 8, 3);
            assertStock(storage, "EXPIRED", 50, 0);
            action(winner, "CANCEL");
            action(loser, "RELEASE");
            for (JsonNode task : detail(loser).get("tasks")) {
                finish(id(task), null);
            }
            action(loser, "PACK");
            action(loser, "UNPICK_CANCEL");
            assertStock(storage, "EARLIER", 4, 0);
            assertStock(storage, "LATER", 8, 0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rejectsMalformedLinesCrossWarehouseLocationsAndDuplicateCountScopes() throws Exception {
        String other = id(postJson("/api/warehouses", body("code", "O-" + java.util.UUID.randomUUID(), "name", "其他仓")));
        String foreign = id(postJson("/api/warehouses/" + other + "/locations",
                body("code", "B-01", "name", "外仓位", "locationType", "STORAGE")));
        request(scoped("documents"), doc("INBOUND", "BAD", null, line("B1", null, foreign, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("WRONG_WAREHOUSE"));
        request(scoped("documents"), doc("INBOUND", "NULL-LINE", null, (Object) null))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        receipt("COUNT-BATCH", "B1", null, 3);
        String count = create("COUNT", "CT-DUP", null, line("B1", storage, null, null), line("B1", storage, null, null));
        action(count, "APPROVE");
        actionResult(count, "RELEASE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COUNT_SCOPE_BUSY"));
        assertThat(detail(count).get("tasks")).isEmpty();
        assertThat(state(count)).isEqualTo("APPROVED");
        http.perform(get(scoped("inventory")).param("limit", "201")).andExpect(status().isBadRequest());
        http.perform(get("/")).andExpect(status().isOk());
    }

    @Test
    void releasesWaveAtomicallyAndPrioritizesItsQueue() throws Exception {
        receipt("WAVE-STOCK", "B1", null, 10);
        String regular = create("OUTBOUND", "REGULAR", null, line(null, null, null, 2));
        action(regular, "APPROVE");
        action(regular, "RELEASE");
        String first = create("OUTBOUND", "WAVE-A", null, line(null, null, null, 5));
        String second = create("OUTBOUND", "WAVE-B", null, line(null, null, null, 4));
        action(first, "APPROVE");
        action(second, "APPROVE");
        String wave = id(postJson(scoped("waves"), body("code", "WAVE-MORNING", "priority", 60,
                "documentIds", new String[] {first, second})));
        actionResult(first, "RELEASE").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("WAVE_ASSIGNED"));
        request("/api/waves/" + wave + "/actions/RELEASE", body("reason", "早班释放"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        assertThat(state(first)).isEqualTo("APPROVED");
        assertThat(detail(first).get("tasks")).isEmpty();
        assertStock(storage, "B1", 10, 2);
        receipt("WAVE-STOCK-EXTRA", "B1", null, 1);
        postJson("/api/waves/" + wave + "/actions/RELEASE", body("reason", "补足库存后释放"));
        assertThat(getJson("/api/waves/" + wave).at("/wave/state").asText()).isEqualTo("RELEASED");
        JsonNode queue = getJson(scoped("tasks"));
        assertThat(queue.get(2).path("documentId").asText()).isEqualTo(regular);
        assertStock(storage, "B1", 11, 11);
        JsonNode releasedLedger = getJson(scoped("ledger"));
        request("/api/waves/" + wave + "/actions/RELEASE", body("reason", "重复释放"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        request("/api/waves/" + wave + "/actions/CANCEL", body("reason", "释放后取消"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(getJson(scoped("ledger"))).isEqualTo(releasedLedger);
        assertStock(storage, "B1", 11, 11);

        String waiting = create("OUTBOUND", "WAITING", null, line(null, null, null, 1));
        action(waiting, "APPROVE");
        String cancelled = id(postJson(scoped("waves"), body("code", "WAVE-CANCEL", "priority", 1,
                "documentIds", new String[] {waiting})));
        postJson("/api/waves/" + cancelled + "/actions/CANCEL", body("reason", "重排"));
        postJson(scoped("waves"), body("code", "WAVE-REPLAN", "priority", 1, "documentIds", new String[] {waiting}));
    }

    @Test
    void previewsSharedLineAvailabilityWithoutWritingAndRejectsPartialRelease() throws Exception {
        receipt("PO-PREVIEW-SHARED", "B1", null, 5);
        String outbound = create("OUTBOUND", "SO-PREVIEW-SHARED", null,
                line(null, null, null, 4), line(null, null, null, 4));
        action(outbound, "APPROVE");
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();

        JsonNode preview = allocationPreview(outbound);

        assertThat(preview.get("documentId").asText()).isEqualTo(outbound);
        assertThat(preview.get("warehouseId").asText()).isEqualTo(warehouse);
        assertThat(preview.get("documentState").asText()).isEqualTo("APPROVED");
        assertThat(preview.get("stockSufficient").asBoolean()).isFalse();
        assertThat(preview.get("canRelease").asBoolean()).isFalse();
        assertThat(preview.get("blockers")).hasSize(1);
        assertThat(preview.at("/blockers/0").asText()).isEqualTo("INSUFFICIENT_STOCK");
        assertThat(LocalDate.parse(preview.get("checkedOn").asText())).isEqualTo(LocalDate.now(ZoneOffset.UTC));
        assertThat(Instant.parse(preview.get("observedAt").asText())).isNotNull();
        assertThat(preview.get("lines")).hasSize(2);
        assertThat(preview.at("/lines/0/lineNo").asInt()).isEqualTo(1);
        assertThat(preview.at("/lines/0/allocatedQuantity").asLong()).isEqualTo(4);
        assertThat(preview.at("/lines/0/shortageQuantity").asLong()).isZero();
        assertThat(preview.at("/lines/1/lineNo").asInt()).isEqualTo(2);
        assertThat(preview.at("/lines/1/allocatedQuantity").asLong()).isEqualTo(1);
        assertThat(preview.at("/lines/1/shortageQuantity").asLong()).isEqualTo(3);
        assertThat(allTableSnapshot()).isEqualTo(before);

        actionResult(outbound, "RELEASE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        assertThat(allTableSnapshot()).isEqualTo(before);
        assertThat(detail(outbound).get("tasks")).isEmpty();
        assertThat(state(outbound)).isEqualTo("APPROVED");
        assertStock(storage, "B1", 5, 0);
    }

    @Test
    void previewsFefoAndExplicitSourcesExactlyAsActualReleaseAllocates() throws Exception {
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        receipt("PO-PREVIEW-TODAY", "TODAY", today, 3);
        receipt("PO-PREVIEW-LATER", "LATER", "2099-12-01", 4);
        receipt("PO-PREVIEW-NOEXP", "NOEXP", null, 5);
        String atPicking = create("INBOUND", "PO-PREVIEW-PICKING", null, line("NOEXP", null, picking, 2));
        action(atPicking, "APPROVE");
        action(atPicking, "RECEIVE");
        finish(task(atPicking), null);
        String outbound = create("OUTBOUND", "SO-PREVIEW-FEFO", null,
                line(null, null, null, 8), line("NOEXP", storage, null, 3), line("NOEXP", picking, null, 2));
        action(outbound, "APPROVE");
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();

        JsonNode preview = allocationPreview(outbound);

        assertThat(preview.get("stockSufficient").asBoolean()).isTrue();
        assertThat(preview.get("canRelease").asBoolean()).isTrue();
        assertThat(preview.get("blockers")).isEmpty();
        assertThat(preview.at("/lines/0/allocations")).hasSize(3);
        assertThat(preview.at("/lines/0/allocations/0/batchCode").asText()).isEqualTo("TODAY");
        assertThat(preview.at("/lines/0/allocations/0/expiresOn").asText()).isEqualTo(today);
        assertThat(preview.at("/lines/0/allocations/0/quantity").asLong()).isEqualTo(3);
        assertThat(preview.at("/lines/0/allocations/1/batchCode").asText()).isEqualTo("LATER");
        assertThat(preview.at("/lines/0/allocations/1/quantity").asLong()).isEqualTo(4);
        assertThat(preview.at("/lines/0/allocations/2/batchCode").asText()).isEqualTo("NOEXP");
        assertThat(preview.at("/lines/0/allocations/2/expiresOn").isNull()).isTrue();
        assertThat(preview.at("/lines/0/allocations/2/quantity").asLong()).isEqualTo(1);
        assertThat(preview.at("/lines/1/allocations/0/locationId").asText()).isEqualTo(storage);
        assertThat(preview.at("/lines/1/allocations/0/batchCode").asText()).isEqualTo("NOEXP");
        assertThat(preview.at("/lines/2/allocations/0/locationId").asText()).isEqualTo(picking);
        assertThat(preview.at("/lines/2/allocations/0/quantity").asLong()).isEqualTo(2);
        assertThat(allTableSnapshot()).isEqualTo(before);
        List<String> suggested = new ArrayList<>();
        for (JsonNode line : preview.get("lines")) {
            for (JsonNode allocation : line.get("allocations")) {
                suggested.add(line.get("lineId").asText() + "|" + allocation.get("locationId").asText()
                        + "|" + allocation.get("lotId").asText() + "|" + allocation.get("quantity").asLong());
            }
        }

        action(outbound, "RELEASE");

        List<String> released = new ArrayList<>();
        for (JsonNode task : detail(outbound).get("tasks")) {
            released.add(task.get("lineId").asText() + "|" + task.get("sourceId").asText()
                    + "|" + task.get("lotId").asText() + "|" + task.get("quantity").asLong());
        }
        assertThat(released).containsExactlyInAnyOrderElementsOf(suggested);
        assertStock(storage, "TODAY", 3, 3);
        assertStock(storage, "LATER", 4, 4);
        assertStock(storage, "NOEXP", 5, 4);
        assertStock(picking, "NOEXP", 2, 2);
    }

    @Test
    void excludesExpiredQuarantineAndCountFrozenStockFromPreviewAndRelease() throws Exception {
        receipt("PO-PREVIEW-EXPIRED", "EXPIRED", "2000-01-01", 20);
        receipt("PO-PREVIEW-FROZEN", "FROZEN", null, 4);
        receipt("PO-PREVIEW-GOOD", "GOOD", null, 2);
        String isolated = create("INBOUND", "PO-PREVIEW-ISOLATED", null, line("ISOLATED", null, quarantine, 20));
        action(isolated, "APPROVE");
        action(isolated, "RECEIVE");
        finish(task(isolated), null);
        String count = create("COUNT", "CT-PREVIEW-FROZEN", null, line("FROZEN", storage, null, null));
        action(count, "APPROVE");
        action(count, "RELEASE");
        String outbound = create("OUTBOUND", "SO-PREVIEW-ELIGIBLE", null, line(null, null, null, 3));
        action(outbound, "APPROVE");
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();

        JsonNode preview = allocationPreview(outbound);

        assertThat(preview.get("stockSufficient").asBoolean()).isFalse();
        assertThat(preview.at("/lines/0/allocatedQuantity").asLong()).isEqualTo(2);
        assertThat(preview.at("/lines/0/shortageQuantity").asLong()).isEqualTo(1);
        assertThat(preview.at("/lines/0/allocations")).hasSize(1);
        assertThat(preview.at("/lines/0/allocations/0/batchCode").asText()).isEqualTo("GOOD");
        assertThat(preview.at("/lines/0/allocations/0/locationId").asText()).isEqualTo(storage);
        assertThat(allTableSnapshot()).isEqualTo(before);
        actionResult(outbound, "RELEASE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        assertThat(allTableSnapshot()).isEqualTo(before);
    }

    @Test
    void ignoresMalformedBalancesAtAnotherWarehousesLocation() throws Exception {
        receipt("PO-PREVIEW-SCOPE", "B1", null, 1);
        String occupied = create("OUTBOUND", "SO-PREVIEW-OCCUPIED", null, line("B1", storage, null, 1));
        action(occupied, "APPROVE");
        action(occupied, "RELEASE");
        String lot = jdbc.queryForObject("SELECT id FROM lot WHERE sku_id = ? AND batch_code = 'B1'", String.class, sku);
        String other = id(postJson("/api/warehouses", body("code", "P-" + java.util.UUID.randomUUID(), "name", "其他仓")));
        String foreign = id(postJson("/api/warehouses/" + other + "/locations",
                body("code", "PRIVATE", "name", "外仓库位", "locationType", "STORAGE")));
        jdbc.update("INSERT INTO stock (location_id, lot_id, on_hand, reserved) VALUES (?, ?, 99, 0)", foreign, lot);
        String outbound = create("OUTBOUND", "SO-PREVIEW-SCOPE", null, line(null, null, null, 2));
        action(outbound, "APPROVE");
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();

        JsonNode preview = allocationPreview(outbound);

        assertThat(preview.get("stockSufficient").asBoolean()).isFalse();
        assertThat(preview.at("/lines/0/allocatedQuantity").asLong()).isZero();
        assertThat(preview.at("/lines/0/shortageQuantity").asLong()).isEqualTo(2);
        assertThat(preview.at("/lines/0/allocations")).isEmpty();
        assertThat(allTableSnapshot()).isEqualTo(before);
        actionResult(outbound, "RELEASE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
        assertThat(allTableSnapshot()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT reserved FROM stock WHERE location_id = ? AND lot_id = ?",
                Long.class, foreign, lot)).isZero();
    }

    @Test
    void distinguishesStockSufficiencyFromApprovalAndWaveReleaseEligibility() throws Exception {
        receipt("PO-PREVIEW-BLOCKERS", "B1", null, 10);
        String outbound = create("OUTBOUND", "SO-PREVIEW-BLOCKERS", null, line(null, null, null, 2));
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();
        JsonNode draft = allocationPreview(outbound);
        assertThat(draft.get("stockSufficient").asBoolean()).isTrue();
        assertThat(draft.get("canRelease").asBoolean()).isFalse();
        assertThat(draft.get("blockers")).hasSize(1);
        assertThat(draft.at("/blockers/0").asText()).isEqualTo("NOT_APPROVED");
        assertThat(draft.get("waveId").isNull()).isTrue();
        assertThat(allTableSnapshot()).isEqualTo(before);

        action(outbound, "APPROVE");
        assertThat(allocationPreview(outbound).get("canRelease").asBoolean()).isTrue();
        String wave = id(postJson(scoped("waves"), body("code", "PREVIEW-WAVE", "priority", 5,
                "documentIds", new String[] {outbound})));
        JsonNode assigned = allocationPreview(outbound);
        assertThat(assigned.get("stockSufficient").asBoolean()).isTrue();
        assertThat(assigned.get("canRelease").asBoolean()).isFalse();
        assertThat(assigned.get("waveId").asText()).isEqualTo(wave);
        assertThat(assigned.get("blockers")).hasSize(1);
        assertThat(assigned.at("/blockers/0").asText()).isEqualTo("WAVE_ASSIGNED");
        actionResult(outbound, "RELEASE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WAVE_ASSIGNED"));

        String inbound = create("INBOUND", "PO-PREVIEW-UNSUPPORTED", null, line("B1", null, storage, 1));
        http.perform(get(scoped("documents/") + inbound + "/allocation-preview"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PREVIEW_UNSUPPORTED"));
        http.perform(get(scoped("documents/") + java.util.UUID.randomUUID() + "/allocation-preview"))
                .andExpect(status().isNotFound());
        http.perform(get("/api/warehouses/" + java.util.UUID.randomUUID() + "/documents/" + outbound + "/allocation-preview"))
                .andExpect(status().isNotFound());
        postJson("/api/waves/" + wave + "/actions/CANCEL", body("reason", "核验取消波次"));
        action(outbound, "RELEASE");
        http.perform(get(scoped("documents/") + outbound + "/allocation-preview"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }

    @Test
    void revalidatesAvailabilityWhenAnotherOrderReservesAfterPreview() throws Exception {
        receipt("PO-PREVIEW-RECHECK", "B1", null, 8);
        String outbound = create("OUTBOUND", "SO-PREVIEW-RECHECK", null, line(null, null, null, 6));
        action(outbound, "APPROVE");
        assertThat(allocationPreview(outbound).get("canRelease").asBoolean()).isTrue();
        String competing = create("OUTBOUND", "SO-PREVIEW-COMPETING", null, line(null, null, null, 4));
        action(competing, "APPROVE");
        action(competing, "RELEASE");
        Map<String, List<Map<String, Object>>> before = allTableSnapshot();
        JsonNode current = allocationPreview(outbound);
        assertThat(current.get("stockSufficient").asBoolean()).isFalse();
        assertThat(current.at("/lines/0/allocatedQuantity").asLong()).isEqualTo(4);
        assertThat(current.at("/lines/0/shortageQuantity").asLong()).isEqualTo(2);
        assertThat(allTableSnapshot()).isEqualTo(before);

        actionResult(outbound, "RELEASE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));

        assertThat(detail(outbound).get("tasks")).isEmpty();
        assertThat(state(outbound)).isEqualTo("APPROVED");
        assertStock(storage, "B1", 8, 4);
        assertThat(allTableSnapshot()).isEqualTo(before);
    }

    private String master(String path, String code, String name, String type, String value) throws Exception {
        Map<String, Object> data = body("code", code, "name", name);
        if (type != null) data.put(type, value);
        return id(postJson(scoped(path), data));
    }

    private void receipt(String ref, String batch, String expiry, int quantity) throws Exception {
        Map<String, Object> item = line(batch, null, storage, quantity);
        if (expiry != null) item.put("expiresOn", expiry);
        String id = create("INBOUND", ref, null, item);
        action(id, "APPROVE");
        action(id, "RECEIVE");
        finish(task(id), null);
    }

    private Map<String, Object> line(String batch, String source, String destination, Integer quantity) {
        return body("skuId", sku, "batchCode", batch, "sourceId", source, "destinationId", destination, "quantity", quantity);
    }

    private Map<String, Object> doc(String kind, String ref, String source, Object... lines) {
        return body("kind", kind, "externalRef", ref, "sourceDocumentId", source, "lines", lines);
    }

    private String create(String kind, String ref, String source, Object... lines) throws Exception {
        return id(postJson(scoped("documents"), doc(kind, ref, source, lines)));
    }

    private void finish(String task, Integer quantity) throws Exception {
        String command = dispatch(task, device);
        event(command, "start", "STARTED", null, null);
        event(command, "finish", "SUCCEEDED", quantity, null);
    }

    private String dispatch(String task, String deviceId) throws Exception {
        return id(postJson("/api/tasks/" + task + "/dispatch", body("deviceId", deviceId)));
    }

    private void event(String command, String key, String type, Integer quantity, String detail) throws Exception {
        eventResult(command, key, type, quantity, detail).andExpect(status().isOk());
    }

    private ResultActions eventResult(String command, String key, String type, Integer quantity, String detail) throws Exception {
        return request("/api/commands/" + command + "/events",
                body("eventKey", key, "eventType", type, "observedQuantity", quantity, "detail", detail));
    }

    private void reconcile(String task, boolean completed) throws Exception {
        postJson("/api/tasks/" + task + "/reconcile", body("completed", completed, "reason", "已现场核对货物与设备"));
    }

    private void assertStock(String location, String batch, long onHand, long reserved) throws Exception {
        for (JsonNode balance : getJson(scoped("inventory"))) {
            if (location.equals(balance.get("locationId").asText()) && batch.equals(balance.get("batchCode").asText())) {
                assertThat(balance.get("onHand").asLong()).isEqualTo(onHand);
                assertThat(balance.get("reserved").asLong()).isEqualTo(reserved);
                return;
            }
        }
        throw new AssertionError("库存余额不存在 " + batch);
    }

    private JsonNode allocationPreview(String documentId) throws Exception {
        return getJson(scoped("documents/") + documentId + "/allocation-preview");
    }

    private String scoped(String path) { return "/api/warehouses/" + warehouse + "/" + path; }
    private JsonNode detail(String id) throws Exception { return getJson("/api/documents/" + id); }
    private String task(String id) throws Exception { return detail(id).at("/tasks/0/id").asText(); }
    private String state(String id) throws Exception { return detail(id).at("/document/state").asText(); }
    private String id(JsonNode node) { return node.get("id").asText(); }

    private JsonNode snapshotLines(String snapshotId) throws Exception {
        return getJson(scoped("inventory-reconciliation-snapshots") + "/" + snapshotId + "/lines");
    }

    private String snapshotCsv(String snapshotId) throws Exception {
        return snapshotCsv(snapshotId, null);
    }

    private String snapshotCsv(String snapshotId, Boolean differencesOnly) throws Exception {
        MockHttpServletRequestBuilder query = get(scoped("inventory-reconciliation-snapshots") + "/" + snapshotId + "/export.csv");
        if (differencesOnly != null) query.param("differencesOnly", differencesOnly.toString());
        MvcResult pending = http.perform(query)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted())
                .andReturn();
        return http.perform(asyncDispatch(pending)).andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"stone-reconciliation-" + snapshotId
                        + (Boolean.TRUE.equals(differencesOnly) ? "-differences" : "") + ".csv\""))
                .andExpect(content().contentTypeCompatibleWith("text/csv")).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode reconciliationRow(JsonNode rows, String locationId, String lotId) {
        for (JsonNode row : rows) {
            if (locationId.equals(row.get("locationId").asText()) && lotId.equals(row.get("lotId").asText())) {
                return row;
            }
        }
        throw new AssertionError("对账维度不存在 " + locationId + "/" + lotId);
    }

    private Map<String, List<Map<String, Object>>> businessTableSnapshot() {
        String[][] tables = {
                {"warehouse", "id"}, {"sku", "id"}, {"location", "id"}, {"lot", "id"},
                {"stock", "location_id, lot_id"}, {"document", "id"}, {"document_line", "id"},
                {"task", "id"}, {"device", "id"}, {"device_command", "id"},
                {"command_event", "command_id, event_key"}, {"inventory_ledger", "id"},
                {"operation_audit", "id"}, {"outbound_wave", "id"}, {"wave_document", "wave_id, document_id"}
        };
        Map<String, List<Map<String, Object>>> snapshot = new LinkedHashMap<>();
        for (String[] table : tables) {
            snapshot.put(table[0], jdbc.queryForList("SELECT * FROM " + table[0] + " ORDER BY " + table[1]));
        }
        return snapshot;
    }

    private Map<String, List<Map<String, Object>>> allTableSnapshot() {
        Map<String, List<Map<String, Object>>> tables = businessTableSnapshot();
        tables.put("inventory_reconciliation_snapshot", jdbc.queryForList(
                "SELECT * FROM inventory_reconciliation_snapshot ORDER BY id"));
        tables.put("inventory_reconciliation_snapshot_line", jdbc.queryForList(
                "SELECT * FROM inventory_reconciliation_snapshot_line ORDER BY snapshot_id, location_id, lot_id"));
        return tables;
    }

    private void action(String doc, String action) throws Exception {
        actionResult(doc, action).andExpect(status().isOk());
    }

    private ResultActions actionResult(String doc, String action) throws Exception {
        return request("/api/documents/" + doc + "/actions/" + action, body("reason", "验收记录"));
    }

    private ResultActions request(String path, Object payload) throws Exception {
        return http.perform(post(path).contentType("application/json").content(json.writeValueAsBytes(payload)));
    }

    private ResultActions deviceState(String state) throws Exception {
        return http.perform(put("/api/devices/" + device + "/state").contentType("application/json")
                .content(json.writeValueAsBytes(body("state", state))));
    }

    private JsonNode getJson(String path) throws Exception {
        return json.readTree(http.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private JsonNode postJson(String path, Object payload) throws Exception {
        return json.readTree(request(path, payload).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private Map<String, Object> body(Object... pairs) {
        Map<String, Object> data = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            data.put((String) pairs[i], pairs[i + 1]);
        }
        return data;
    }
}
