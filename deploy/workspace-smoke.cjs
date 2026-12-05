const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const { chromium } = require('playwright');

(async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || undefined, headless: true, args: ['--no-sandbox'] });
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
    page.setDefaultTimeout(30000);
    const errors = [];
    page.on('pageerror', e => errors.push(e.message));
    await page.goto(process.env.LOGICOV_TEST_URL || 'http://127.0.0.1:18301/');
    await page.locator('input[name=email]').fill(process.env.LOGICOV_TEST_EMAIL);
    await page.locator('input[name=password]').fill(process.env.LOGICOV_TEST_PASSWORD);
    await page.locator('input[name=password]').press('Enter');
    await page.getByRole('button', { name: 'New Credit File', exact: true }).click();
    await page.locator('input[name=borrower]').fill('Saved review ' + Date.now());
    const chooser = page.waitForEvent('filechooser');
    await page.getByRole('button', { name: 'Choose statement', exact: true }).click();
    await (await chooser).setFiles({ name: 'retained.csv', mimeType: 'text/csv', buffer: Buffer.from('Revenue,120\nCash,10\n') });
    const savedResponse = page.waitForResponse(r => r.url().endsWith('/api/deals') && r.request().method() === 'POST');
    await page.getByRole('button', { name: 'Ingest & Analyze', exact: true }).click();
    const saved = await (await savedResponse).json();
    const baselineDenied = await page.request.post((process.env.LOGICOV_TEST_URL || 'http://127.0.0.1:18301') + '/api/deals/' + saved.id + '/policy-baseline', {
      headers: { 'X-LogiCov-Request': '1' }, data: { revision: saved.revision, reason: 'Analyst cannot select policy' },
    });
    assert.equal(baselineDenied.status(), 403);
    assert.equal((await page.request.post((process.env.LOGICOV_TEST_URL || 'http://127.0.0.1:18301') + '/api/deals/workspace-policy', {
      headers: { 'X-LogiCov-Request': '1' }, data: { revision: 0, policy: null, reason: 'Forbidden analyst change' }
    })).status(), 403);
    await page.getByText('Inspect a value', { exact: true }).waitFor();
    if (process.env.LOGICOV_OTHER_EMAIL) {
      const other = await browser.newContext();
      const base = process.env.LOGICOV_TEST_URL || 'http://127.0.0.1:18301';
      const login = await other.request.post(base + '/api/auth/login', { headers: { 'X-LogiCov-Request': '1' }, data: {
        email: process.env.LOGICOV_OTHER_EMAIL, password: process.env.LOGICOV_TEST_PASSWORD,
      }});
      assert.equal(login.status(), 200);
      assert.equal((await other.request.get(base + '/api/deals/' + saved.id)).status(), 404);
      assert.equal((await other.request.get(base + '/api/deals/' + saved.id + '/files/' + saved.documents[0].id)).status(), 404);
      assert.equal((await other.request.post(base + '/api/deals/' + saved.id + '/approve', {
        headers: { 'X-LogiCov-Request': '1' }, data: { revision: saved.revision, reason: 'Cross-tenant attempt' },
      })).status(), 404);
      const post = async (client, id, action, data, expected = 200) => {
        const response = await client.post(base + '/api/deals/' + id + '/syndicate-' + action,
          {headers: {'X-LogiCov-Request':'1'}, data});
        assert.equal(response.status(), expected, await response.text());
        return response.json();
      };
      const memberSession = await (await other.request.get(base + '/api/session')).json();
      const originalRequest = (await savedResponse).request().postDataJSON();
      const memberCreated = await other.request.post(base + '/api/deals', {
        headers: {'X-LogiCov-Request':'1'}, data: {...originalRequest, title:'Participating bank review'}
      });
      assert.equal(memberCreated.status(),200,await memberCreated.text());
      const memberDeal = await memberCreated.json();
      await page.getByRole('button',{name:'Syndicate',exact:true}).click();
      await page.getByLabel('Bank role for this deal',{exact:true}).selectOption({label:'Lead Arranger and Agent'});
      await page.getByRole('button',{name:'Open syndicated deal',exact:true}).click();
      await page.getByText(/Open: the Lead Arranger manages membership/).waitFor();
      let syndicate = await (await page.request.get(base+'/api/deals/'+saved.id+'/syndicate')).json();
      const assignment = {revision:syndicate.revision,syndicateId:syndicate.id,workspaceId:memberSession.tenantId,
        bankName:'Participating bank',role:'SyndicateRole.Participant',reason:'Syndicate integration verification'};
      await post(other.request,memberDeal.id,'join',assignment,404);
      syndicate = await post(page.request,saved.id,'role',assignment);
      assignment.revision = syndicate.revision;
      await post(page.request,saved.id,'close',assignment,400);
      assert((await (await other.request.get(base+'/api/deals/syndicate-invitations')).json()).some(i=>i.id===syndicate.id));
      const joined = await post(other.request,memberDeal.id,'join',assignment);
      assert.equal(joined.lead,false);assert.equal(joined.members.length,1);
      await post(other.request,memberDeal.id,'role',{...assignment,role:'SyndicateRole.Agent'},400);
      await post(other.request,memberDeal.id,'close',assignment,400);
      syndicate = await post(page.request,saved.id,'role',{...assignment,role:'SyndicateRole.Agent'});
      await post(page.request,saved.id,'role',assignment,409);
      assignment.revision = syndicate.revision;
      syndicate = await post(page.request,saved.id,'close',assignment);
      assert(syndicate.closedAt);
      await post(page.request,saved.id,'role',{...assignment,revision:syndicate.revision},400);
      assert.equal((await other.request.get(base+'/api/deals/'+saved.id+'/files/'+saved.documents[0].id)).status(),404);
      await page.getByRole('button',{name:'Financials',exact:true}).click();
      await page.getByRole('button',{name:'Syndicate',exact:true}).click();
      await page.getByText(/Membership and roles are locked/).waitFor();
      assert.equal(await page.getByRole('button',{name:'Assign role and invite bank',exact:true}).count(),0);
      await page.getByRole('button',{name:'Financials',exact:true}).click();
      await other.close();
    }
    await page.getByRole('button', {name: /Revenue, FY2025:/}).click();
    await page.getByRole('textbox', { name: 'Corrected amount (USD millions)', exact: true }).fill('125');
    await page.getByRole('textbox', { name: 'Reason for correction', exact: true }).fill('Analyst reviewed the source and corrected transcription');
    await page.getByRole('button', { name: 'Save correction', exact: true }).click();
    await page.getByText('125', { exact: true }).filter({ visible: true }).first().waitFor();
    await page.getByRole('button', { name: 'Memo', exact: true }).click();
    assert.equal(await page.getByRole('button', { name: 'Generate memo', exact: true }).getAttribute('aria-disabled'), 'true');
    await page.getByRole('textbox', { name: 'Input review explanation or policy exception (not a credit recommendation)', exact: true }).fill('Financial review approved; institution policy not yet supplied');
    await page.getByRole('button', { name: 'Approve reviewed inputs', exact: true }).click();
    await page.getByRole('button', { name: 'Generate memo', exact: true }).click();
    const pdf = page.getByRole('button', { name: /^Download memo PDF/ });
    await pdf.waitFor({ timeout: 180000 });
    const downloaded = page.waitForEvent('download');
    await pdf.click();
    const download = await downloaded;
    const bytes = await fs.readFile(await download.path());
    assert.equal(bytes.subarray(0, 5).toString(), '%PDF-');
    const zipped = page.waitForEvent('download');
    await page.getByRole('button', { name: /^Download review bundle/ }).click();
    const zip = await zipped;
    assert((await fs.readFile(await zip.path())).length > bytes.length);
    if (process.env.LOGICOV_SCREENSHOT) await page.screenshot({ path: process.env.LOGICOV_SCREENSHOT, fullPage: true });
    await page.getByRole('button', { name: 'History', exact: true }).click();
    await page.getByText('Grid corrected', { exact: true }).waitFor();
    await page.getByText('Approved', { exact: true }).waitFor();
    await page.getByText('Memo generated', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Financials', exact: true }).click();
    const source = page.waitForEvent('download');
    await page.getByRole('button', { name: 'Download retained.csv', exact: true }).click();
    assert.equal(await fs.readFile(await (await source).path(), 'utf8'), 'Revenue,120\nCash,10\n');
    await page.reload();
    await page.getByRole('button', { name: 'New Credit File', exact: true }).waitFor();
    assert.deepEqual(errors, []);
    console.log('Workspace browser passed: save, correct, approve, generate PDF, portable bundle, audit, original source and reload');
  } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
