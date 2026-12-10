const { chromium, request } = require('playwright');
const { expect } = require('playwright/test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const labels = { INBOUND:'入库',OUTBOUND:'出库',RETURN:'销售退货',TRANSFER:'移库',REPLENISH:'补货',COUNT:'盘点',
  DRAFT:'草稿',APPROVED:'已审核',EXECUTING:'执行中',PICKED:'待复核打包',PACKED:'待发运',COUNTED:'待确认差异',COMPLETED:'已完成',CANCELLED:'已取消' };
class Driver {
  async init(name) {
    this.name=name;
    this.art=process.env.WMS_UAT_ARTIFACT_DIR || '/workspace/artifacts/wms-uat-20261203';
    this.baseURL=process.env.WMS_UAT_BASE_URL || process.env.WMS_UAT_URL || 'http://127.0.0.1:18090';
    fs.mkdirSync(this.art,{recursive:true});
    this.browser=await chromium.launch({executablePath:process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE || process.env.CHROMIUM_PATH || '/usr/bin/chromium',headless:true,slowMo:30});
    this.context=await this.browser.newContext({viewport:{width:1280,height:900},acceptDownloads:true,
      recordVideo:{dir:path.join(this.art,name+'-video-raw'),size:{width:1280,height:900}}});
    this.page=await this.context.newPage();
    this.api=await request.newContext({baseURL:this.baseURL});
    this.writes=[];this.errors=[];this.steps=[];this.startedAt=Date.now();this.pending=[];
    this.page.on('pageerror',error=>this.errors.push(error.message));
    this.page.on('response',response=>{
      const req=response.request();
      if(new URL(response.url()).pathname.startsWith('/api/') && req.method()!=='GET') {
        this.pending.push((async()=>{
          let body;try{body=await response.json();}catch{body=await response.text();}
          this.writes.push({atMs:Date.now()-this.startedAt,method:req.method(),path:new URL(response.url()).pathname,
            request:req.postDataJSON(),status:response.status(),response:body});
        })());
      }
    });
    this.video=this.page.video();
    await this.page.goto(this.baseURL);
    return this;
  }
  card(title) { return this.page.locator('article').filter({has:this.page.getByRole('heading',{name:title,exact:true})}); }
  async get(route) {
    const response=await this.api.get('/api'+route);
    assert(response.ok(),route+' '+response.status()+' '+await response.text());
    return response.json();
  }
  async renderedClick(click) {
    const previous=await this.page.locator('#content > :first-child').elementHandle();
    await click();
    await expect.poll(()=>previous.evaluate(node=>node.isConnected).catch(()=>false)).toBe(false);
    await this.page.locator('#content > :first-child').waitFor({state:'visible'});
    await previous.dispose();
  }
  async nav(name) { await this.renderedClick(()=>this.page.locator('nav button[data-page="'+name+'"]').click()); }
  async mutate(pathname,click,status=200) {
    const pending=this.page.waitForResponse(r=>new URL(r.url()).pathname==='/api'+pathname && r.request().method()!=='GET');
    await click();const response=await pending;
    const body=await response.json();
    assert.equal(response.status(),status,pathname+' '+JSON.stringify(body));
    return body;
  }
  async openDoc(id) {
    const detail=await this.get('/documents/'+id);const doc=detail.document;
    await this.nav('documents');
    const row=this.card('单据列表').locator('tbody tr').filter({has:this.page.getByText(doc.externalRef,{exact:true})});
    await this.renderedClick(()=>row.getByRole('button',{name:'查看',exact:true}).click());
    await expect(this.card(doc.externalRef+' · '+labels[doc.kind])).toBeVisible();
    return doc;
  }
  async create(kind,ref,lines,options={}) {
    await this.nav('documents');
    const details=this.card('单据列表').locator('details');
    if(await details.getAttribute('open')===null) await details.locator('summary').click();
    const form=details.locator('form');
    await form.locator('select[name=kind]').selectOption(kind);
    await form.locator('input[name=externalRef]').fill(ref);
    if(options.sourceDocumentId) await form.locator('input[name=sourceDocumentId]').fill(options.sourceDocumentId);
    for(let i=0;i<lines.length;i++) {
      if(i) await form.getByRole('button',{name:'添加明细',exact:true}).click();
      const group=form.locator('fieldset').nth(i);
      for(const [key,value] of Object.entries(lines[i])) {
        const control=group.locator('[name="'+key+'"]');
        if(value===undefined || value===null) continue;
        if(await control.evaluate(node=>node.tagName)==='SELECT') await control.selectOption(String(value));
        else await control.fill(String(value));
      }
    }
    const result=await this.mutate('/warehouses/'+this.wh+'/documents',()=>form.getByRole('button',{name:'创建单据',exact:true}).click(),options.status || 200);
    if((options.status || 200)===200) await expect(this.page.locator('#notice')).toHaveText('已打开单据 '+result.externalRef+'。');
    else await expect(this.page.locator('#notice.error')).toBeVisible();
    return result;
  }
  async act(id,action,status=200) {
    const doc=await this.openDoc(id);const card=this.card(doc.externalRef+' · '+labels[doc.kind]);
    await card.locator('select[name=action]').selectOption(action);
    await card.locator('input[name=reason]').fill('UAT 页面验收，实物核对与状态检查');
    const result=await this.mutate('/documents/'+id+'/actions/'+action,()=>card.getByRole('button',{name:'提交',exact:true}).click(),status);
    if(status===200) await expect(card.locator('.pill').first()).toHaveText(labels[result.state]);
    else await expect(this.page.locator('#notice.error')).toBeVisible();
    return result;
  }
  async taskCard(docId,index=0) {
    const doc=await this.openDoc(docId);const detail=await this.get('/documents/'+docId);const task=detail.tasks[index];
    const docCard=this.card(doc.externalRef+' · '+labels[doc.kind]);
    await this.renderedClick(()=>docCard.locator('table').filter({has:this.page.getByRole('columnheader',{name:'数量 / 账面数',exact:true})})
      .locator('tbody tr').nth(index).getByRole('button',{name:'查看执行',exact:true}).click());
    const card=this.card('任务 '+task.id.slice(0,8)+' · '+doc.externalRef);
    await expect(card).toBeVisible();
    return {card,task};
  }
  async dispatch(docId,index=0,status=200) {
    const {card,task}=await this.taskCard(docId,index);
    await card.locator('select[name=deviceId]').selectOption(this.device);
    const result=await this.mutate('/tasks/'+task.id+'/dispatch',()=>card.getByRole('button',{name:'派发',exact:true}).click(),status);
    if(status===200) await expect(card.locator('select[name=eventType]')).toBeVisible();
    return result;
  }
  async event(docId,index,type,{quantity,detail,status=200}={}) {
    const {card,task}=await this.taskCard(docId,index);const data=await this.get('/tasks/'+task.id);
    const command=data.commands[data.commands.length-1];
    await card.locator('select[name=eventType]').selectOption(type);
    if(quantity!==undefined) await card.locator('input[name=observedQuantity]').fill(String(quantity));
    if(detail!==undefined) await card.locator('input[name=detail]').fill(detail);
    const result=await this.mutate('/commands/'+command.id+'/events',()=>card.getByRole('button',{name:'提交回执',exact:true}).click(),status);
    if(status===200) await expect(this.page.locator('#notice')).toHaveText('回执已处理。');
    return result;
  }
  async finish(docId,index=0,quantity) {
    await this.dispatch(docId,index);await this.event(docId,index,'STARTED');await this.event(docId,index,'SUCCEEDED',{quantity});
  }
  async inventory(name,expected) {
    const rows=await this.get('/warehouses/'+this.wh+'/inventory?limit=200');
    for(const [code,pair] of Object.entries(expected)) {
      const row=rows.find(item=>item.locationCode===code && item.batchCode==='BATCH-001');
      assert.deepEqual(row?[row.onHand,row.reserved]:[0,0],pair,name+' '+code);
    }
    const reconciliation=await this.get('/warehouses/'+this.wh+'/inventory-reconciliation?limit=200');
    assert(reconciliation.every(row=>row.consistent),name+' reconciliation mismatch');
    await this.nav('inventory');await expect(this.card('库存余额')).toBeVisible();
    return {rows,reconciliation};
  }
  async step(name,work) {
    const start=Date.now();
    try {
      const evidence=await work();
      const index=String(this.steps.length+1).padStart(2,'0');
      const filename=this.name+'-'+index+'.png';
      await this.page.screenshot({path:path.join(this.art,filename),fullPage:true});
      this.steps.push({name,status:'passed',atMs:start-this.startedAt,durationMs:Date.now()-start,screenshot:filename,evidence});
      console.log('PASS '+name);
      return evidence;
    } catch(error) {
      const filename=this.name+'-failure.png';
      await this.page.screenshot({path:path.join(this.art,filename),fullPage:true}).catch(()=>{});
      fs.writeFileSync(path.join(this.art,this.name+'-failure.txt'),await this.page.locator('body').innerText().catch(()=>''));
      this.steps.push({name,status:'failed',atMs:start-this.startedAt,error:error.message,screenshot:filename});
      throw error;
    }
  }
  async close() {
    if(!this.page) return;
    await this.context.close();
    await this.video.saveAs(path.join(this.art,this.name+'.webm'));
    await Promise.allSettled(this.pending);
    fs.writeFileSync(path.join(this.art,this.name+'-results.json'),JSON.stringify({warehouseId:this.wh,steps:this.steps,pageErrors:this.errors,uiWrites:this.writes},null,2));
    await this.api.dispose();await this.browser.close();
  }
}
module.exports={Driver,expect,assert};
