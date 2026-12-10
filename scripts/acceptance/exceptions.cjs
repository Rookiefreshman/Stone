'use strict';

// Business mutations are performed only through actual page controls.
// The API request context below is deliberately limited to GET observations.
const { chromium, request } = require('playwright');
const { expect } = require('playwright/test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const baseURL = process.env.WMS_UAT_BASE_URL || 'http://127.0.0.1:18090';
const artifactRoot = process.env.WMS_UAT_ARTIFACT_DIR || '/workspace/artifacts/wms-uat-20261203';
const runDir = path.join(artifactRoot, 'edge-' + Date.now());
fs.mkdirSync(runDir, { recursive: true });
const report = { suite: 'real-page-exception-acceptance', baseURL, runDir, startedAt: new Date().toISOString(), steps: [], mutations: [], checkpoints: [], pageErrors: [] };

(async () => {
  const client = await request.newContext({ baseURL });
  let browser, context, page, warehouse, sku, a, p, q, device;
  let receipt, move3, move2, outbound, wave;
  const pendingEvents = new Set();
  try {
    for (let attempt = 0; attempt < 100; attempt++) {
      try { const response = await client.get('/api/warehouses'); if (response.ok()) break; } catch (_) {}
      assert(attempt < 99, 'Application did not become ready');
      await new Promise(resolve => setTimeout(resolve, 200));
    }
    browser = await chromium.launch({ executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE || '/usr/bin/chromium', headless: true, slowMo: 45 });
    context = await browser.newContext({ viewport: { width: 1280, height: 900 }, recordVideo: { dir: runDir, size: { width: 1280, height: 900 } } });
    await context.tracing.start({ screenshots: true, snapshots: true, sources: true });
    page = await context.newPage();
    page.setDefaultTimeout(15000);
    page.on('pageerror', error => report.pageErrors.push(error.message));
    page.on('response', response => {
      if (!response.url().includes('/api/') || response.request().method() === 'GET') return;
      const work = (async () => {
        let body; try { body = await response.json(); } catch (_) { body = await response.text().catch(() => ''); }
        report.mutations.push({ at: new Date().toISOString(), method: response.request().method(), path: new URL(response.url()).pathname,
          request: response.request().postDataJSON(), status: response.status(), response: body });
      })();
      pendingEvents.add(work); work.finally(() => pendingEvents.delete(work));
    });
    async function get(resource) {
      const response = await client.get('/api' + resource);
      assert(response.ok(), 'GET ' + resource + ' returned ' + response.status());
      return response.json();
    }
    const card = name => page.locator('article').filter({ has: page.getByRole('heading', { name, exact: true }) });
    async function nav(name) { await page.locator('nav button[data-page="' + name + '"]').click(); }
    async function mutation(regex, click, expectedStatus = 200, notice) {
      const pending = page.waitForResponse(response => response.request().method() !== 'GET' && regex.test(new URL(response.url()).pathname));
      await click();
      const response = await pending;
      const body = await response.json();
      assert.equal(response.status(), expectedStatus, regex + ' response ' + JSON.stringify(body));
      if (expectedStatus === 200) {
        if (notice) await expect(page.locator('#notice')).toContainText(notice);
      } else {
        await expect(page.locator('#notice.error')).toBeVisible();
        await expect(page.locator('#notice.error')).toHaveText(body.message);
      }
      return body;
    }
    async function master(title, endpoint, code, typeName, typeValue) {
      await nav('settings');
      const form = card(title).locator('form');
      await form.locator('input[name=code]').fill(code);
      await form.locator('input[name=name]').fill(title + '异常验收');
      if (typeName) await form.locator('select[name=' + typeName + ']').selectOption(typeValue);
      return mutation(new RegExp('/' + endpoint + '$'), () => form.getByRole('button', { name: '新增', exact: true }).click(), 200, '已新增 ' + code);
    }
    async function create(kind, ref, lines) {
      await nav('documents');
      const list = card('单据列表');
      const details = list.locator('details');
      if (await details.getAttribute('open') === null) await details.locator('summary').click();
      const form = details.locator('form');
      await form.locator('select[name=kind]').selectOption(kind);
      await form.locator('input[name=externalRef]').fill(ref);
      for (let index = 0; index < lines.length; index++) {
        if (index) await form.getByRole('button', { name: '添加明细', exact: true }).click();
        const group = form.locator('fieldset').nth(index);
        await group.locator('select[name=skuId]').selectOption(sku.id);
        if (lines[index].batchCode !== undefined) await group.locator('input[name=batchCode]').fill(lines[index].batchCode);
        if (lines[index].sourceId !== undefined) await group.locator('select[name=sourceId]').selectOption(lines[index].sourceId);
        if (lines[index].destinationId !== undefined) await group.locator('select[name=destinationId]').selectOption(lines[index].destinationId);
        if (lines[index].quantity !== undefined) await group.locator('input[name=quantity]').fill(String(lines[index].quantity));
      }
      const doc = await mutation(/\/documents$/, () => form.getByRole('button', { name: '创建单据', exact: true }).click(), 200, '已打开单据 ' + ref);
      return { ...doc, ref };
    }
    async function openDoc(doc) {
      await nav('documents');
      const list = card('单据列表');
      await list.locator('tbody tr').filter({ has: page.getByText(doc.ref, { exact: true }) }).getByRole('button', { name: '查看', exact: true }).click();
      await expect(page.locator('article').filter({ has: page.getByRole('heading', { name: new RegExp('^' + doc.ref + ' · ') }) })).toBeVisible();
    }
    function docCard(doc) { return page.locator('article').filter({ has: page.getByRole('heading', { name: new RegExp('^' + doc.ref + ' · ') }) }); }
    async function act(doc, action, expectedStatus = 200) {
      await openDoc(doc);
      const form = docCard(doc).locator('form');
      await form.locator('select[name=action]').selectOption(action);
      await form.locator('input[name=reason]').fill('页面验收，已核对实物与单据依据');
      return mutation(new RegExp('/documents/' + doc.id + '/actions/' + action + '$'), () => form.getByRole('button', { name: '提交', exact: true }).click(), expectedStatus, '单据动作已提交');
    }
    async function detail(doc) { return get('/documents/' + doc.id); }
    async function openTask(doc, taskId) {
      await openDoc(doc);
      await docCard(doc).locator('tbody tr').filter({ hasText: taskId.slice(0, 8) }).getByRole('button', { name: '查看执行', exact: true }).click();
      const task = page.locator('article').filter({ has: page.getByRole('heading', { name: '任务 ' + taskId.slice(0, 8) + ' · ' + doc.ref, exact: true }) });
      await expect(task).toBeVisible();
      return task;
    }
    async function dispatch(doc, taskId, expectedStatus = 200) {
      const task = await openTask(doc, taskId);
      await task.locator('select[name=deviceId]').selectOption(device.id);
      return mutation(new RegExp('/tasks/' + taskId + '/dispatch$'), () => task.getByRole('button', { name: '派发', exact: true }).click(), expectedStatus, '已创建设备指令');
    }
    async function event(doc, taskId, type, note, expectedStatus = 200) {
      const task = await openTask(doc, taskId);
      await task.locator('select[name=eventType]').selectOption(type);
      await task.locator('input[name=detail]').fill(note || '');
      return mutation(/\/commands\/[^/]+\/events$/, () => task.getByRole('button', { name: '提交回执', exact: true }).click(), expectedStatus, '回执已处理');
    }
    async function reconcile(doc, taskId, completed) {
      const task = await openTask(doc, taskId);
      await task.locator('select[name=completed]').selectOption(String(completed));
      await task.locator('input[name=reason]').fill(completed ? '现场确认货物实际已到目标，按原轮次结算' : '现场确认尚未搬动，保留预留并重新排队');
      return mutation(new RegExp('/tasks/' + taskId + '/reconcile$'), () => task.getByRole('button', { name: '确认核对', exact: true }).click(), 200, '已保存现场核对结果');
    }
    async function inventory(expected, label) {
      const stock = await get('/warehouses/' + warehouse.id + '/inventory?limit=200');
      for (const [code, amounts] of Object.entries(expected)) {
        const row = stock.find(item => item.locationCode === code && item.batchCode === 'EDGE-BATCH');
        assert.deepEqual(row ? [row.onHand, row.reserved] : [0, 0], amounts, label + ' at ' + code);
      }
      const reconciliation = await get('/warehouses/' + warehouse.id + '/inventory-reconciliation?limit=200');
      assert(reconciliation.every(row => row.consistent), label + ' reconciliation');
      report.checkpoints.push({ label, at: new Date().toISOString(), stock, reconciliation });
    }
    async function step(name, work) {
      const startedAt = new Date().toISOString();
      await work();
      const number = String(report.steps.length + 1).padStart(2, '0');
      const screenshot = path.join(runDir, number + '.png');
      await page.screenshot({ path: screenshot, fullPage: true });
      report.steps.push({ name, status: 'passed', startedAt, completedAt: new Date().toISOString(), screenshot });
      console.log('PASS ' + name);
    }

    await page.goto(baseURL);
    await step('UI建立独立仓库、商品、库位和模拟设备', async () => {
      warehouse = await master('仓库', 'warehouses', 'UAT-EDGE-' + Date.now());
      sku = await master('商品', 'skus', 'EDGE-SKU');
      a = await master('库位', 'locations', 'A', 'locationType', 'STORAGE');
      p = await master('库位', 'locations', 'P', 'locationType', 'PICK_FACE');
      q = await master('库位', 'locations', 'Q', 'locationType', 'QUARANTINE');
      device = await master('作业设备', 'devices', 'SIM', 'deviceMode', 'SIMULATOR');
      report.warehouse = warehouse; report.catalog = { sku, a, p, q, device };
    });
    await step('入库成功回执前不增在库，成功上架后A在库10', async () => {
      receipt = await create('INBOUND', 'EDGE-IN', [{ batchCode: 'EDGE-BATCH', destinationId: a.id, quantity: 10 }]);
      await act(receipt, 'APPROVE'); await act(receipt, 'RECEIVE');
      await inventory({ A: [0,0], P: [0,0] }, '入库已收货但尚未上架');
      const taskId = (await detail(receipt)).tasks[0].id;
      await dispatch(receipt, taskId); await event(receipt, taskId, 'STARTED');
      await event(receipt, taskId, 'SUCCEEDED');
      assert.equal((await detail(receipt)).document.state, 'COMPLETED');
      await inventory({ A: [10,0], P: [0,0] }, '入库成功上架');
    });
    await step('移库释放仅预留，失败缺少原因拒绝且状态不变', async () => {
      move3 = await create('TRANSFER', 'EDGE-MOVE-3', [{ batchCode: 'EDGE-BATCH', sourceId: a.id, destinationId: p.id, quantity: 3 }]);
      await act(move3, 'APPROVE'); await act(move3, 'RELEASE');
      await inventory({ A: [10,3], P: [0,0] }, '移库3已释放');
      const taskId = (await detail(move3)).tasks[0].id;
      await dispatch(move3, taskId); await event(move3, taskId, 'STARTED');
      const error = await event(move3, taskId, 'FAILED', '', 409);
      assert.equal(error.code, 'INVALID_EVENT');
      assert.equal((await detail(move3)).tasks[0].state, 'RUNNING');
      await inventory({ A: [10,3], P: [0,0] }, '无原因失败回执被拒');
    });
    await step('失败后保留预留，未核对结果阻塞同设备派发', async () => {
      const task3 = (await detail(move3)).tasks[0].id;
      await event(move3, task3, 'FAILED', '测试现场状态暂未知，等待人员核对');
      assert.equal((await detail(move3)).tasks[0].state, 'EXCEPTION');
      await inventory({ A: [10,3], P: [0,0] }, '失败但实物未核对');
      move2 = await create('TRANSFER', 'EDGE-MOVE-2', [{ batchCode: 'EDGE-BATCH', sourceId: a.id, destinationId: p.id, quantity: 2 }]);
      await act(move2, 'APPROVE'); await act(move2, 'RELEASE');
      const task2 = (await detail(move2)).tasks[0].id;
      const error = await dispatch(move2, task2, 409);
      assert.equal(error.code, 'DEVICE_BUSY');
      assert.equal((await detail(move2)).tasks[0].state, 'READY');
      await inventory({ A: [10,5], P: [0,0] }, '设备阻塞拒绝新派发');
    });
    await step('确认未作业后保留预留，重派轮次2成功原子移库', async () => {
      const task3 = (await detail(move3)).tasks[0].id;
      await reconcile(move3, task3, false);
      assert.equal((await detail(move3)).tasks[0].state, 'READY');
      await inventory({ A: [10,5], P: [0,0] }, '确认未作业后保留预留');
      const command = await dispatch(move3, task3);
      assert.equal(command.attempt, 2);
      await event(move3, task3, 'STARTED'); await event(move3, task3, 'SUCCEEDED');
      assert.equal((await detail(move3)).document.state, 'COMPLETED');
      await inventory({ A: [7,2], P: [3,0] }, '重派成功一次结算');
    });
    await step('失败后确认实际已完成，移动只结算一次', async () => {
      const task2 = (await detail(move2)).tasks[0].id;
      await dispatch(move2, task2); await event(move2, task2, 'STARTED');
      await event(move2, task2, 'FAILED', '回执通信异常，现场确认货物实际已到目标');
      await inventory({ A: [7,2], P: [3,0] }, '第二次移库失败保留预留');
      await reconcile(move2, task2, true);
      assert.equal((await detail(move2)).document.state, 'COMPLETED');
      await inventory({ A: [5,0], P: [5,0] }, '确认实际完成只记一次移动');
      const task = await openTask(move2, task2);
      assert.equal(await task.getByRole('button', { name: '确认核对', exact: true }).count(), 0);
    });
    await step('部分拣货不能普通取消或打包，确认退拣后取消释放预留', async () => {
      outbound = await create('OUTBOUND', 'EDGE-PARTIAL-PICK', [
        { batchCode: 'EDGE-BATCH', sourceId: a.id, quantity: 2 },
        { batchCode: 'EDGE-BATCH', sourceId: p.id, quantity: 2 }
      ]);
      await act(outbound, 'APPROVE'); await act(outbound, 'RELEASE');
      await inventory({ A: [5,2], P: [5,2] }, '出库只预留');
      const first = (await detail(outbound)).tasks[0].id;
      await dispatch(outbound, first); await event(outbound, first, 'STARTED'); await event(outbound, first, 'SUCCEEDED');
      const current = await detail(outbound);
      assert.equal(current.document.state, 'EXECUTING');
      assert.equal(current.tasks.filter(task => task.state === 'DONE').length, 1);
      await openDoc(outbound);
      const options = await docCard(outbound).locator('select[name=action] option').evaluateAll(nodes => nodes.map(node => node.value));
      assert.deepEqual(options, ['UNPICK_CANCEL']);
      await inventory({ A: [5,2], P: [5,2] }, '部分已拣仍挂源位且保持预留');
      await act(outbound, 'UNPICK_CANCEL');
      assert.equal((await detail(outbound)).document.state, 'CANCELLED');
      await inventory({ A: [5,0], P: [5,0] }, '退拣取消只释放预留，不重复增加在库');
    });
    await step('整波后单缺货，全波状态任务与预留回滚', async () => {
      const first = await create('OUTBOUND', 'EDGE-WAVE-1', [{ batchCode: 'EDGE-BATCH', sourceId: a.id, quantity: 4 }]);
      const second = await create('OUTBOUND', 'EDGE-WAVE-2', [{ batchCode: 'EDGE-BATCH', sourceId: a.id, quantity: 4 }]);
      await act(first, 'APPROVE'); await act(second, 'APPROVE');
      await nav('waves');
      const list = card('波次列表');
      const details = list.locator('details');
      if (await details.getAttribute('open') === null) await details.locator('summary').click();
      const form = details.locator('form');
      await form.locator('input[name=code]').fill('EDGE-WAVE');
      await form.locator('input[name=priority]').fill('20');
      await form.getByRole('checkbox', { name: '选择 ' + first.ref, exact: true }).check();
      await form.getByRole('checkbox', { name: '选择 ' + second.ref, exact: true }).check();
      wave = await mutation(/\/waves$/, () => form.getByRole('button', { name: '创建波次', exact: true }).click(), 200, '已创建波次');
      const waveCard = card('EDGE-WAVE');
      await waveCard.locator('select[name=action]').selectOption('RELEASE');
      await waveCard.locator('input[name=reason]').fill('检查后一单缺货时全波原子回滚');
      const error = await mutation(new RegExp('/waves/' + wave.id + '/actions/RELEASE$'), () => waveCard.getByRole('button', { name: '提交', exact: true }).click(), 409);
      assert.equal(error.code, 'INSUFFICIENT_STOCK');
      for (const doc of [first, second]) {
        const state = await detail(doc);
        assert.equal(state.document.state, 'APPROVED'); assert.deepEqual(state.tasks, []);
      }
      assert.equal((await get('/waves/' + wave.id)).wave.state, 'DRAFT');
      await inventory({ A: [5,0], P: [5,0] }, '整波缺货完整回滚');
      await waveCard.locator('select[name=action]').selectOption('CANCEL');
      await waveCard.locator('input[name=reason]').fill('验收结束取消草稿波次，释放单据编排关系');
      await mutation(new RegExp('/waves/' + wave.id + '/actions/CANCEL$'), () => waveCard.getByRole('button', { name: '提交', exact: true }).click(), 200, '波次动作已提交');
      assert.equal((await get('/waves/' + wave.id)).wave.state, 'CANCELLED');
      await inventory({ A: [5,0], P: [5,0] }, '取消草稿波次后库存保持');
    });
    assert.deepEqual(report.pageErrors, []);
    report.status = 'passed';
    report.completedAt = new Date().toISOString();
    console.log('All exception UI acceptance steps passed. Evidence: ' + runDir);
  } catch (error) {
    report.status = 'failed';
    report.failure = { message: error.message, stack: error.stack, classification: 'requires-diagnosis-script-or-product' };
    if (page) {
      await page.screenshot({ path: path.join(runDir, 'failure.png'), fullPage: true }).catch(() => {});
      fs.writeFileSync(path.join(runDir, 'failure.txt'), await page.locator('body').innerText().catch(() => ''));
    }
    console.error(error);
    process.exitCode = 1;
  } finally {
    await Promise.allSettled([...pendingEvents]);
    if (context) {
      await context.tracing.stop({ path: path.join(runDir, 'trace.zip') }).catch(() => {});
      const video = page && page.video();
      await context.close();
      if (video) { await video.saveAs(path.join(runDir, 'flow.webm')); report.video = path.join(runDir, 'flow.webm'); }
    }
    if (browser) await browser.close();
    await client.dispose();
    fs.writeFileSync(path.join(runDir, 'report.json'), JSON.stringify(report, null, 2));
    fs.writeFileSync(path.join(artifactRoot, 'edge-latest.json'), JSON.stringify({ runDir, status: report.status, report: path.join(runDir, 'report.json'), video: report.video }, null, 2));
  }
})();
