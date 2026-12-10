const {Driver,expect,assert}=require('./ui-driver.cjs');
const fs=require('node:fs');
const path=require('node:path');
(async()=>{
  const u=new Driver();let inbound,refill,count,outbound,returned,move,wave;const docs={};
  try {
    await u.init('main');
    await u.step('页面载入演示基础资料和入库单，收货前无库存',async()=>{
      await u.nav('settings');
      const pending=u.page.waitForResponse(r=>new URL(r.url()).pathname.endsWith('/documents') && r.request().method()==='POST');
      await u.page.getByRole('button',{name:'载入演示数据',exact:true}).click();
      const response=await pending;assert.equal(response.status(),200);inbound=await response.json();
      await expect(u.page.locator('#notice')).toContainText('演示单已载入');
      const warehouse=(await u.get('/warehouses')).find(item=>item.code==='DEMO');u.wh=warehouse.id;
      const catalog=await u.get('/warehouses/'+u.wh+'/catalog');
      u.sku=catalog.skus.find(item=>item.code==='SKU-100').id;
      u.device=catalog.devices.find(item=>item.code==='SIM-01').id;
      u.A=catalog.locations.find(item=>item.code==='A-01').id;
      u.P=catalog.locations.find(item=>item.code==='P-01').id;
      u.Q=catalog.locations.find(item=>item.code==='Q-01').id;
      docs.inbound=inbound.id;
      return u.inventory('草稿不入账',{'A-01':[0,0]});
    });
    await u.step('入库审核和收货只生成任务，成功上架才增加24件',async()=>{
      await u.act(inbound.id,'APPROVE');await u.act(inbound.id,'RECEIVE');
      await u.inventory('收货未入账',{'A-01':[0,0]});
      await u.finish(inbound.id);
      assert.equal((await u.get('/documents/'+inbound.id)).document.state,'COMPLETED');
      return u.inventory('上架后',{'A-01':[24,0]});
    });
    await u.step('补货8件，释放预留源位，成功后源出目标入',async()=>{
      refill=await u.create('REPLENISH','UAT-REPLENISH',[{skuId:u.sku,batchCode:'BATCH-001',sourceId:u.A,destinationId:u.P,quantity:8}]);
      docs.replenish=refill.id;await u.act(refill.id,'APPROVE');await u.act(refill.id,'RELEASE');
      await u.inventory('补货释放',{'A-01':[24,8],'P-01':[0,0]});
      await u.finish(refill.id);
      return u.inventory('补货完成',{'A-01':[16,0],'P-01':[8,0]});
    });
    let blockedReceipt;
    await u.step('盘点实盘7件进入待确认时仍保留账面8件和冻结',async()=>{
      count=await u.create('COUNT','UAT-COUNT',[{skuId:u.sku,batchCode:'BATCH-001',sourceId:u.P}]);
      docs.count=count.id;await u.act(count.id,'APPROVE');await u.act(count.id,'RELEASE');
      await u.finish(count.id,0,7);
      assert.equal((await u.get('/documents/'+count.id)).document.state,'COUNTED');
      await u.inventory('实盘未确认',{'P-01':[8,0]});
      blockedReceipt=await u.create('INBOUND','UAT-FROZEN-IN',[{skuId:u.sku,batchCode:'BATCH-001',destinationId:u.P,quantity:1}]);
      docs.blockedReceipt=blockedReceipt.id;await u.act(blockedReceipt.id,'APPROVE');
      const error=await u.act(blockedReceipt.id,'RECEIVE',409);assert.equal(error.code,'COUNT_LOCKED');
      const detail=await u.get('/documents/'+blockedReceipt.id);
      assert.equal(detail.document.state,'APPROVED');assert.equal(detail.tasks.length,0);
      return u.inventory('盘点冻结拒绝收货',{'P-01':[8,0]});
    });
    await u.step('确认盘点差异才减1件，并解除冻结',async()=>{
      await u.act(blockedReceipt.id,'CANCEL');await u.act(count.id,'ACCEPT_COUNT');
      assert.equal((await u.get('/documents/'+count.id)).document.state,'COMPLETED');
      return u.inventory('盘点确认',{'A-01':[16,0],'P-01':[7,0]});
    });
    await u.step('出库预检和释放只预留4件，未发运仍为7件',async()=>{
      outbound=await u.create('OUTBOUND','UAT-SHIP',[{skuId:u.sku,batchCode:'BATCH-001',sourceId:u.P,quantity:4}]);
      docs.outbound=outbound.id;await u.act(outbound.id,'APPROVE');
      await expect(u.card('出库库存预检').getByText('可单单释放',{exact:true})).toBeVisible();
      await u.act(outbound.id,'RELEASE');
      return u.inventory('出库释放',{'A-01':[16,0],'P-01':[7,4]});
    });
    await u.step('拣货和复核打包保持在库与预留，发运才同时扣减',async()=>{
      await u.finish(outbound.id);
      assert.equal((await u.get('/documents/'+outbound.id)).document.state,'PICKED');
      await u.inventory('拣货后',{'P-01':[7,4]});
      await u.act(outbound.id,'PACK');await u.inventory('打包后',{'P-01':[7,4]});
      await u.act(outbound.id,'SHIP');
      assert.equal((await u.get('/documents/'+outbound.id)).document.state,'COMPLETED');
      return u.inventory('发运后',{'P-01':[3,0]});
    });
    await u.step('原单退货2件进入隔离位，超出剩余额度被拒',async()=>{
      returned=await u.create('RETURN','UAT-RETURN',[{skuId:u.sku,batchCode:'BATCH-001',destinationId:u.Q,quantity:2}],{sourceDocumentId:outbound.id});
      docs.returned=returned.id;await u.act(returned.id,'APPROVE');await u.act(returned.id,'RECEIVE');
      await u.inventory('退货收货未上架',{'Q-01':[0,0]});
      await u.finish(returned.id);
      const error=await u.create('RETURN','UAT-RETURN-OVER',[{skuId:u.sku,batchCode:'BATCH-001',destinationId:u.Q,quantity:3}],{sourceDocumentId:outbound.id,status:409});
      assert.equal(error.code,'RETURN_EXCEEDS_SHIPMENT');
      assert(!(await u.get('/warehouses/'+u.wh+'/documents?limit=200')).some(doc=>doc.externalRef==='UAT-RETURN-OVER'));
      return u.inventory('退货完成',{'A-01':[16,0],'P-01':[3,0],'Q-01':[2,0]});
    });
    await u.step('同源目标移库和隔离位出库被拒，正常移库3件守恒',async()=>{
      const same=await u.create('TRANSFER','UAT-SAME-LOCATION',[{skuId:u.sku,batchCode:'BATCH-001',sourceId:u.A,destinationId:u.A,quantity:1}],{status:400});
      assert.equal(same.code,'INVALID_LOCATION');
      const isolated=await u.create('OUTBOUND','UAT-ISOLATED',[{skuId:u.sku,batchCode:'BATCH-001',sourceId:u.Q,quantity:1}],{status:400});
      assert.equal(isolated.code,'INVALID_LOCATION');
      move=await u.create('TRANSFER','UAT-MOVE',[{skuId:u.sku,batchCode:'BATCH-001',sourceId:u.A,destinationId:u.P,quantity:3}]);
      docs.move=move.id;await u.act(move.id,'APPROVE');await u.act(move.id,'RELEASE');
      await u.inventory('移库释放',{'A-01':[16,3],'P-01':[3,0]});await u.finish(move.id);
      return u.inventory('移库完成',{'A-01':[13,0],'P-01':[6,0],'Q-01':[2,0]});
    });
    const orders=[];
    await u.step('页面创建两单波次，整波释放预留5件',async()=>{
      for(const [ref,quantity] of [['UAT-WAVE-A',2],['UAT-WAVE-B',3]]) {
        const order=await u.create('OUTBOUND',ref,[{skuId:u.sku,batchCode:'BATCH-001',sourceId:u.A,quantity}]);
        orders.push(order);await u.act(order.id,'APPROVE');
      }
      await u.nav('waves');const details=u.card('波次列表').locator('details');
      await details.locator('summary').click();const form=details.locator('form');
      await form.locator('input[name=code]').fill('UAT-WAVE');
      await form.locator('input[name=priority]').fill('20');
      for(const order of orders) await form.getByRole('checkbox',{name:'选择 '+order.externalRef,exact:true}).check();
      wave=await u.mutate('/warehouses/'+u.wh+'/waves',()=>form.getByRole('button',{name:'创建波次',exact:true}).click());
      docs.wave=wave.id;const waveCard=u.card('UAT-WAVE');await expect(waveCard).toBeVisible();
      await waveCard.locator('select[name=action]').selectOption('RELEASE');
      await waveCard.locator('input[name=reason]').fill('UAT 整波释放核验');
      await u.mutate('/waves/'+wave.id+'/actions/RELEASE',()=>waveCard.getByRole('button',{name:'提交',exact:true}).click());
      for(const order of orders) assert.equal((await u.get('/documents/'+order.id)).document.state,'EXECUTING');
      return u.inventory('整波释放',{'A-01':[13,5],'P-01':[6,0],'Q-01':[2,0]});
    });
    await u.step('整波成员分别拣货打包发运，库存流水保持一致',async()=>{
      for(const order of orders) {await u.finish(order.id);await u.act(order.id,'PACK');await u.act(order.id,'SHIP');}
      return u.inventory('整波发运',{'A-01':[8,0],'P-01':[6,0],'Q-01':[2,0]});
    });
    await u.step('缺货预检及实际释放拒绝，原单和库存不变',async()=>{
      const short=await u.create('OUTBOUND','UAT-SHORTAGE',[{skuId:u.sku,batchCode:'BATCH-001',sourceId:u.A,quantity:100}]);
      docs.shortage=short.id;await u.act(short.id,'APPROVE');
      const preview=await u.get('/warehouses/'+u.wh+'/documents/'+short.id+'/allocation-preview');
      assert.equal(preview.lines[0].shortageQuantity,92);
      await expect(u.card('出库库存预检').getByText('库存不足',{exact:true})).toBeVisible();
      const error=await u.act(short.id,'RELEASE',409);assert.equal(error.code,'INSUFFICIENT_STOCK');
      const detail=await u.get('/documents/'+short.id);assert.equal(detail.document.state,'APPROVED');assert.equal(detail.tasks.length,0);
      await u.act(short.id,'CANCEL');
      return u.inventory('缺货拒绝后',{'A-01':[8,0],'P-01':[6,0],'Q-01':[2,0]});
    });
    await u.step('原生表单拒绝数量0，未产生创建请求',async()=>{
      await u.nav('documents');const details=u.card('单据列表').locator('details');await details.locator('summary').click();
      const form=details.locator('form');await form.locator('select[name=kind]').selectOption('OUTBOUND');
      await form.locator('input[name=externalRef]').fill('UAT-NATIVE-ZERO');
      await form.locator('select[name=skuId]').selectOption(u.sku);await form.locator('input[name=quantity]').fill('0');
      let posted=false;const listener=req=>{if(req.method()==='POST' && req.url().endsWith('/documents'))posted=true;};
      u.page.on('request',listener);await form.getByRole('button',{name:'创建单据',exact:true}).click();
      assert(await form.locator('input[name=quantity]').evaluate(node=>node.validity.rangeUnderflow));
      assert.equal(posted,false);u.page.off('request',listener);
      return {nativeRangeUnderflow:true,creationRequestSent:false};
    });
    let snapshot;
    await u.step('保存当前快照，差异视图与CSV均为零差异',async()=>{
      await u.nav('reconciliation');
      snapshot=await u.mutate('/warehouses/'+u.wh+'/inventory-reconciliation-snapshots',()=>u.page.getByRole('button',{name:'保存当前对账',exact:true}).click());
      docs.snapshot=snapshot.id;assert.equal(snapshot.differenceCount,0);
      await expect(u.page.locator('.snapshot-id')).toHaveText(snapshot.id);
      await u.page.getByRole('checkbox',{name:'只看差异',exact:true}).check();
      await expect(u.page.getByText('此快照没有对账差异。',{exact:true})).toBeVisible();
      const pending=u.page.waitForEvent('download');await u.page.getByRole('link',{name:'导出差异 CSV',exact:true}).click();
      const download=await pending;const csv=fs.readFileSync(await download.path(),'utf8');
      assert.equal(csv.split('\r\n').filter(Boolean).length,1);await download.saveAs(path.join(u.art,'main-differences.csv'));
      return {snapshot,headerOnly:true};
    });
    await u.step('继续入库后旧快照保持原值，新快照反映新库存',async()=>{
      const replenish=await u.create('INBOUND','UAT-AFTER-SNAPSHOT',[{skuId:u.sku,batchCode:'BATCH-001',destinationId:u.A,quantity:1}]);
      docs.afterSnapshot=replenish.id;await u.act(replenish.id,'APPROVE');await u.act(replenish.id,'RECEIVE');await u.finish(replenish.id);
      await u.inventory('快照后入库',{'A-01':[9,0],'P-01':[6,0],'Q-01':[2,0]});
      const old=await u.get('/warehouses/'+u.wh+'/inventory-reconciliation-snapshots/'+snapshot.id+'/lines?limit=200');
      assert.equal(old.find(row=>row.locationCode==='A-01').onHand,'8');
      await u.nav('reconciliation');
      const latest=await u.mutate('/warehouses/'+u.wh+'/inventory-reconciliation-snapshots',()=>u.page.getByRole('button',{name:'保存当前对账',exact:true}).click());
      assert.notEqual(latest.id,snapshot.id);assert.equal(latest.differenceCount,0);
      await expect(u.page.locator('.snapshot-id')).toHaveText(latest.id);
      const history=u.card('历史快照');await history.locator('tbody tr').filter({hasText:snapshot.id.slice(0,8)}).getByRole('button',{name:'查看',exact:true}).click();
      await expect(u.page.locator('.snapshot-id')).toHaveText(snapshot.id);
      await u.page.getByRole('checkbox',{name:'只看差异',exact:true}).uncheck();
      const pending=u.page.waitForEvent('download');await u.page.getByRole('link',{name:'导出 CSV',exact:true}).click();
      const download=await pending;await download.saveAs(path.join(u.art,'main-frozen.csv'));
      return {oldSnapshotId:snapshot.id,newSnapshotId:latest.id,oldOnHand:8,newOnHand:9};
    });
    await u.step('多仓长名称下360和390宽度仍可筛选下载，无整体横向溢出',async()=>{
      await u.nav('settings');
      const master=u.card('仓库');
      await master.locator('input[name=code]').fill('L'.repeat(40));
      await master.locator('input[name=name]').fill('长名称仓库'.repeat(18));
      const longWarehouse=await u.mutate('/warehouses',()=>master.getByRole('button',{name:'新增',exact:true}).click());
      await expect(u.page.locator('#notice')).toContainText('已新增');
      await u.page.locator('#warehouse').selectOption(u.wh);
      await u.nav('reconciliation');
      for(const width of [360,390,768]) {
        await u.page.setViewportSize({width,height:844});
        await expect(u.page.getByRole('checkbox',{name:'只看差异',exact:true})).toBeVisible();
        assert(await u.page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'page overflow at '+width);
        await u.page.locator('#warehouse').selectOption(longWarehouse.id);
        await expect(u.page.getByText('暂无对账快照，保存当前对账后即可查看和导出。',{exact:true})).toBeVisible();
        assert(await u.page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'selected long warehouse overflow at '+width);
        await u.page.locator('#warehouse').selectOption(u.wh);
        await expect(u.page.getByRole('link',{name:'导出 CSV',exact:true})).toBeVisible();
        const pending=u.page.waitForEvent('download');
        await u.page.getByRole('link',{name:'导出 CSV',exact:true}).click();
        const downloaded=await pending;
        const csv=fs.readFileSync(await downloaded.path(),'utf8');
        assert.equal(csv.trimEnd().split('\r\n').length,4);
        if(width===390) await downloaded.saveAs(path.join(u.art,'main-mobile.csv'));
      }
      await u.page.setViewportSize({width:390,height:844});
      return {widths:[360,390,768],warehouseCodeLength:40,warehouseNameLength:90};
    });
    assert.deepEqual(u.errors,[]);
    fs.writeFileSync(path.join(u.art,'main-identifiers.json'),JSON.stringify({warehouseId:u.wh,skuId:u.sku,locations:{A:u.A,P:u.P,Q:u.Q},docs},null,2));
    console.log('Completed '+u.steps.length+' real UI acceptance checkpoints; every business write came from page interactions');
  } finally {await u.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
