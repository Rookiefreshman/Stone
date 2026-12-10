'use strict';

// Supplementary API boundary probe. These writes deliberately bypass the browser
// in a unique synthetic warehouse; they are not evidence of page-click coverage.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const baseURL = process.env.WMS_UAT_BASE_URL || 'http://127.0.0.1:18090';
const artifactDir = process.env.WMS_UAT_ARTIFACT_DIR || '/workspace/artifacts/wms-uat-20261203';
const rejectExpected = process.argv.includes('--expect-reject');
const mode = rejectExpected ? 'fixed' : 'baseline';
const requests = [];

(async () => {
  async function send(route, data, expected = 200) {
    const response = await fetch(baseURL + '/api' + route, data === undefined ? {} : {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data)
    });
    const text = await response.text();
    let body;
    try { body = JSON.parse(text); } catch (_) { body = text; }
    requests.push({ method: data === undefined ? 'GET' : 'POST', route, request: data,
      status: response.status, response: body });
    assert.equal(response.status, expected, route + ': ' + text);
    return body;
  }
  const wh = await send('/warehouses', { code: 'API-INT-' + Date.now(), name: '整数边界接口验收仓' });
  const prefix = '/warehouses/' + wh.id;
  const sku = await send(prefix + '/skus', { code: 'SKU', name: '整数样品' });
  const loc = await send(prefix + '/locations', { code: 'A', name: '存储位', locationType: 'STORAGE' });
  const other = await send(prefix + '/locations', { code: 'P', name: '盘点测试位', locationType: 'PICK_FACE' });
  const device = await send(prefix + '/devices', { code: 'SIM', name: '模拟工作站', deviceMode: 'SIMULATOR' });
  const expected = rejectExpected ? 400 : 200;
  const fractional = await send(prefix + '/documents', { kind: 'INBOUND', externalRef: 'FRACTIONAL-QUANTITY',
    lines: [{ skuId: sku.id, batchCode: 'FRACTIONAL', destinationId: loc.id, quantity: 1.9 }] }, expected);
  if (rejectExpected) assert.equal(fractional.code, 'INVALID_INPUT');
  else assert.equal((await send('/documents/' + fractional.id)).lines[0].quantity, 1);

  async function doc(kind, ref, line) {
    const d = await send(prefix + '/documents', { kind, externalRef: ref, lines: [line] });
    await send('/documents/' + d.id + '/actions/APPROVE', { reason: '整数边界测试准备' });
    await send('/documents/' + d.id + '/actions/' + (kind === 'INBOUND' ? 'RECEIVE' : 'RELEASE'), { reason: '整数边界测试准备' });
    return send('/documents/' + d.id);
  }
  async function dispatch(task) {
    const command = await send('/tasks/' + task.id + '/dispatch', { deviceId: device.id });
    await send('/commands/' + command.id + '/events', { eventKey: 'start', eventType: 'STARTED' });
    return command;
  }
  const receipt = await doc('INBOUND', 'NORMAL-RECEIPT', { skuId: sku.id, batchCode: 'B1', destinationId: loc.id, quantity: 5 });
  const putaway = await dispatch(receipt.tasks[0]);
  await send('/commands/' + putaway.id + '/events', { eventKey: 'done', eventType: 'SUCCEEDED' });
  const outbound = await send(prefix + '/documents', { kind: 'OUTBOUND', externalRef: 'WAVE-PRIORITY', lines: [{ skuId: sku.id, quantity: 1 }] });
  await send('/documents/' + outbound.id + '/actions/APPROVE', { reason: '优先级边界准备' });
  const wave = await send(prefix + '/waves', { code: 'FLOAT-PRIORITY', priority: 1.9, documentIds: [outbound.id] }, expected);
  if (rejectExpected) assert.equal(wave.code, 'INVALID_INPUT');
  else assert.equal(wave.priority, 1);

  const count = await doc('COUNT', 'FLOAT-EVENT', { skuId: sku.id, batchCode: 'B1', sourceId: loc.id });
  const countCommand = await dispatch(count.tasks[0]);
  const event = await send('/commands/' + countCommand.id + '/events', { eventKey: 'fractional', eventType: 'SUCCEEDED', observedQuantity: 1.9 }, expected);
  if (rejectExpected) {
    assert.equal(event.code, 'INVALID_INPUT');
    await send('/commands/' + countCommand.id + '/events', {
      eventKey: 'integer-zero', eventType: 'SUCCEEDED', observedQuantity: 0
    });
    assert.equal((await send('/tasks/' + count.tasks[0].id)).task.observedQuantity, 0);
  } else assert.equal((await send('/tasks/' + count.tasks[0].id)).task.observedQuantity, 1);

  const manual = await doc('COUNT', 'FLOAT-RECONCILE', { skuId: sku.id, batchCode: 'B1', sourceId: other.id });
  const manualCommand = await dispatch(manual.tasks[0]);
  await send('/commands/' + manualCommand.id + '/events', { eventKey: 'failed', eventType: 'FAILED', detail: '仅用于接口小数拒绝边界验收' });
  const reconciled = await send('/tasks/' + manual.tasks[0].id + '/reconcile', { completed: true, observedQuantity: 1.9, reason: '整数边界测试核对' }, expected);
  if (rejectExpected) assert.equal(reconciled.code, 'INVALID_INPUT');
  else assert.equal(reconciled.observedQuantity, 1);
  fs.mkdirSync(artifactDir, { recursive: true });
  fs.writeFileSync(path.join(artifactDir, 'api-integer-' + mode + '.json'), JSON.stringify({
    mode, warehouseId: wh.id, expectedStatus: expected, requests, verdict: rejectExpected
      ? 'All four fractional JSON inputs rejected as INVALID_INPUT'
      : 'Confirmed defect: all four fractional JSON inputs accepted and truncated from 1.9 to 1'
  }, null, 2));
  console.log(rejectExpected ? 'PASS fixed API integer boundaries: quantity, priority, event count, manual count reject 1.9'
    : 'CONFIRMED baseline API defect: quantity, priority, event count, manual count silently truncate 1.9 to 1');
})().catch(error => {
  fs.mkdirSync(artifactDir, { recursive: true });
  fs.writeFileSync(path.join(artifactDir, 'api-integer-' + mode + '-failure.json'), JSON.stringify({ error: error.message, requests }, null, 2));
  console.error(error); process.exitCode = 1;
});
