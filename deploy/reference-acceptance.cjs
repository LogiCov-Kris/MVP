const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const { request } = require('playwright');

(async () => {
  const base = process.env.LOGICOV_TEST_URL;
  assert(base && process.env.LOGICOV_TEST_EMAIL === 'reference-smoke@example.test', 'Use the isolated reference acceptance account');
  const context = await request.newContext({baseURL:base, extraHTTPHeaders:{'X-LogiCov-Request':'1'}});
  try {
    const login = await context.post('/api/auth/login',{data:{email:process.env.LOGICOV_TEST_EMAIL,password:process.env.LOGICOV_TEST_PASSWORD}});
    assert.equal(login.status(),200);
    const list = await (await context.get('/api/deals')).json();
    const results = [];
    await fs.mkdir('target/reference-acceptance',{recursive:true});
    for (const ticker of ['KMI','WLK','OXY']) {
      let deal;
      for (const entry of list) {
        const candidate=await (await context.get('/api/deals/'+entry.id)).json();
        if(candidate.record?.ticker===ticker && !candidate.title.startsWith('Credit workflow validation')) {deal=candidate;break;}
      }
      assert(deal,'Missing reference '+ticker);
      const url='/api/deals/'+deal.id;
      const originalHash=deal.documents[0].sha256;
      const post=async(route,body,expected=200)=>{
        const response=await context.post(url+'/'+route,{data:{revision:deal.revision,...body}});
        assert.equal(response.status(),expected,(await response.text()).slice(0,1000));
        deal=await response.json();
      };
      for(let i=0;i<deal.issues.length;i++) await post('issues',{issue:i,reason:'Automated reference acceptance: retained fixture discrepancy remains documented; no source value substituted.'});
      await post('approve',{reason:'Isolated release acceptance on retained reference package; no customer lending decision.'});
      await post('resume',{},202);
      const deadline=Date.now()+180000;
      while(!deal.memo && Date.now()<deadline) {
        assert.notEqual(deal.stage,'DealStage.Failed',deal.failure);
        await new Promise(resolve=>setTimeout(resolve,1000));
        deal=await (await context.get(url)).json();
      }
      assert(deal.memo,'Reference PDF did not complete');
      assert.equal(deal.recommendation,'CreditRecommendation.Pending');
      assert.equal(deal.documents[0].sha256,originalHash);
      const review=await (await context.get(url+'/review')).json();
      await fs.writeFile('target/reference-acceptance/'+ticker.toLowerCase()+'-review.json',JSON.stringify(review,null,2));
      const pdf=await context.get(url+'/files/'+deal.memo);
      assert.equal(pdf.status(),200);
      const bytes=await pdf.body();
      assert.equal(bytes.subarray(0,5).toString(),'%PDF-');
      assert(bytes.length>10000);
      await fs.writeFile('target/reference-acceptance/'+ticker.toLowerCase()+'-memo.pdf',bytes);
      results.push({ticker,revision:deal.revision,values:deal.grid.values.length,pdfBytes:bytes.length,originalHash});
    }
    await fs.writeFile('target/reference-acceptance/results.json',JSON.stringify(results,null,2));
    console.log('Reference acceptance passed: KMI, WLK and OXY approval, calculated commentary, retained sources and PDF generation');
  } finally {await context.dispose();}
})().catch(error=>{console.error(error.message.replaceAll(process.env.LOGICOV_TEST_PASSWORD||'__unset__','[redacted]'));process.exitCode=1;});
