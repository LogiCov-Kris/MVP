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
    await page.goto(process.env.LOGICOV_TEST_URL || 'http://127.0.0.1:18301');
    await page.locator('input[name=email]').fill(process.env.LOGICOV_TEST_EMAIL);
    await page.locator('input[name=password]').fill(process.env.LOGICOV_TEST_PASSWORD);
    await page.locator('input[name=password]').press('Enter');
    await page.getByRole('button', { name: 'New Credit File', exact: true }).click();
    await page.locator('input[name=borrower]').fill('Private profile validation ' + Date.now());
    await page.locator('input[name=years]').fill('2025,2024,2023');
    const chooser = page.waitForEvent('filechooser');
    await page.getByRole('button', { name: 'Choose statement', exact: true }).click();
    await (await chooser).setFiles({ name: 'private-financials.csv', mimeType: 'text/csv', buffer: Buffer.from(
      'Account,2025,2024,2023\nRevenue,200,180,160\nOperatingCashFlow,22,20,18\nCashCapex,5,4,3\nInterestExpense,3,3,3\nDebtPrincipal,40,35,30\nCurrentDebt,5,5,5\nLongTermDebtCarrying,35,30,25\nCash,10,8,6\nTotalEquity,60,55,50\nDividendsPaid,2,2,2\n') });
    const createdResponse = page.waitForResponse(r => r.url().endsWith('/api/deals') && r.request().method() === 'POST');
    await page.getByRole('button', { name: 'Ingest & Analyze', exact: true }).click();
    const created = await (await createdResponse).json();
    await page.getByRole('columnheader',{name:'FY2023',exact:true}).first().waitFor();
    await page.getByRole('button',{name:/Revenue, FY2023:/}).waitFor();
    await page.getByRole('button', {name:'Review statement layout',exact:true}).click();
    await page.getByRole('button', {name:'Preview extraction',exact:true}).click();
    await page.getByText(/Preview: 30 cited values/).waitFor();
    await fs.mkdir('target/reference-acceptance',{recursive:true});
    await page.getByRole('button',{name:'Apply reviewed extraction',exact:true}).scrollIntoViewIfNeeded();
    await page.screenshot({path:'target/reference-acceptance/statement-mapping-desktop.png'});
    await page.setViewportSize({width:390,height:844});
    await page.screenshot({path:'target/reference-acceptance/statement-mapping-mobile.png'});
    const mappingBox=await page.getByLabel('Map row: Revenue',{exact:true}).boundingBox();
    assert(mappingBox&&mappingBox.x>=0&&mappingBox.x+mappingBox.width<=390,'Mapping control exceeds mobile viewport');
    await page.setViewportSize({width:1440,height:1000});
    await page.getByLabel('Map row: Revenue',{exact:true}).selectOption({label:'Cash'});
    await page.getByLabel('Map row: Revenue',{exact:true}).selectOption({label:'Revenue'});
    assert.equal(await page.getByRole('button',{name:'Apply reviewed extraction',exact:true}).getAttribute('aria-disabled'),'true');
    await page.getByRole('button', {name:'Preview extraction',exact:true}).click();
    await page.getByRole('textbox',{name:'Reason for reviewed extraction',exact:true}).fill('Confirmed source layout and revenue mapping');
    const extractionSaved=page.waitForResponse(r=>r.url().endsWith('/import-replace')&&r.request().method()==='POST');
    page.once('dialog',dialog=>dialog.accept());
    await page.getByRole('button',{name:'Apply reviewed extraction',exact:true}).click();
    const extractionResponse=await extractionSaved;
    assert.equal(extractionResponse.status(),200,await extractionResponse.text());
    const extracted=await extractionResponse.json();
    assert.equal(extracted.documents[0].sha256,created.documents[0].sha256);
    assert.equal(extracted.importOptions.mappings.Revenue,'Revenue');
    await page.getByText(new RegExp('Revision '+extracted.revision+' ·')).first().waitFor();
    assert.equal(await page.getByRole('button', {name:'Policy',exact:true}).count(),0);
    await page.getByRole('button', { name: 'Underwriting', exact: true }).click();
    const source = page.waitForEvent('filechooser');
    await page.getByRole('button', { name: 'Attach supporting document', exact: true }).click();
    await (await source).setFiles({ name: 'facility-terms.txt', mimeType: 'text/plain', buffer: Buffer.from(
      'Synthetic review source: senior revolver, $20 million commitment, $10 million availability; maximum net leverage 4.0x. EBITDA: 2023 $20 million, 2024 $25 million, 2025 $30 million. Independent ownership; largest customer share 40%; no commodity-price-linked earnings.') });
    await page.getByLabel('Credit profile source', { exact: true }).selectOption({ label: 'facility-terms.txt' });
    const fields = {
      'Source location (optional)': 'Facility terms and earnings summary', 'Borrower reference': 'PRIVATE', 'Latest fiscal year': '2025',
      'Three annual EBITDA amounts, oldest first (USD millions)': '20,25,30', 'Facility type': 'Senior revolver',
      'Maturity date or stated target': 'October 26, 2029', 'Administrative agent or direct lender': 'Example lender',
      'Facility commitment (USD millions)': '20', 'Undrawn availability (USD millions)': '10',
      'Covenant threshold (multiple or fraction)': '4', 'Largest concentration (%)': '40',
      'What the largest concentration measures': 'Largest customer revenue share', 'Commodity-price-linked share (%)': '0',
      'Ownership support rationale': 'Independent ownership', 'Additional underwriting notes (optional)': 'Analyst verified the synthetic supporting terms',
    };
    for (const [name, value] of Object.entries(fields)) await page.getByRole('textbox', { name, exact: true }).fill(value);
    await page.getByLabel('Covenant type',{exact:true}).selectOption({label:'Maximum net leverage'});
    await page.getByRole('button',{name:'Save profile draft',exact:true}).click();
    await page.getByText('Draft saved',{exact:true}).waitFor();
    await page.getByRole('button',{name:'Reload',exact:true}).click();
    await page.getByRole('textbox',{name:'Borrower reference',exact:true}).waitFor();
    assert.equal(await page.getByRole('textbox',{name:'Facility commitment (USD millions)',exact:true}).inputValue(),'20');
    await page.setViewportSize({width:390,height:844});
    await page.getByLabel('Review section',{exact:true}).selectOption({label:'Underwriting'});
    assert.equal(await page.getByRole('button',{name:'Underwriting',exact:true}).isVisible(),false);
    await page.getByLabel('Review section',{exact:true}).selectOption({label:'Financials'});
    const financialAmount=page.getByRole('button',{name:/Revenue, FY2025: 200/});
    await financialAmount.scrollIntoViewIfNeeded();
    const amountBox=await financialAmount.boundingBox();assert(amountBox&&amountBox.x>=0&&amountBox.x+amountBox.width<=390);
    await page.getByLabel('Review section',{exact:true}).selectOption({label:'Underwriting'});
    await page.setViewportSize({width:1440,height:1000});
    await page.getByRole('button',{name:'Underwriting',exact:true}).waitFor();
    await page.getByRole('textbox',{name:'Latest fiscal year',exact:true}).fill('invalid');
    await page.getByRole('button', { name: 'Build credit analysis', exact: true }).click();
    const error=page.getByText(/Latest fiscal year: enter a year such as 2025/);
    await error.waitFor();
    await page.waitForFunction(()=>document.activeElement?.getAttribute('aria-invalid')==='true');
    await page.getByRole('textbox',{name:'Latest fiscal year',exact:true}).fill('2025');
    await page.getByRole('textbox',{name:'Additional underwriting notes (optional)',exact:true}).fill('Autosaved review before leaving');
    await page.getByRole('button',{name:'Memo',exact:true}).click();
    await page.getByRole('button',{name:'Underwriting',exact:true}).click();
    assert.equal(await page.getByRole('textbox',{name:'Additional underwriting notes (optional)',exact:true}).inputValue(),'Autosaved review before leaving');
    await page.getByLabel('Credit recommendation',{exact:true}).selectOption({label:'Recommended for approval'});
    await page.getByRole('textbox',{name:'Recommendation rationale',exact:true}).fill('Supported by reviewed cash flow');
    await page.getByRole('button', { name: 'Build credit analysis', exact: true }).click();
    await page.getByRole('button', {name:'Edit Executive Summary',exact:true}).waitFor();
    await page.getByRole('article',{name:'Continuous credit memo'}).getByText('Recommended for approval',{exact:true}).first().waitFor();
    await page.getByRole('button', {name:'Edit Executive Summary',exact:true}).click();
    await page.getByRole('textbox', {name:'Executive Summary narrative',exact:true}).fill('Reviewed borrower: {{borrower}}.\n\nSecond paragraph. <script>must remain text</script>');
    await page.getByRole('textbox', {name:'Reason for narrative change',exact:true}).fill('Synthetic analyst review');
    const narrativeSaved=page.waitForResponse(r=>r.url().endsWith('/narratives')&&r.request().method()==='POST');
    await page.getByRole('button', {name:'Save narrative',exact:true}).click();
    const narrativeResponse=await narrativeSaved;assert.equal(narrativeResponse.status(),200,await narrativeResponse.text());
    const narrativeDeal=await narrativeResponse.json();assert.equal(narrativeDeal.narratives['Executive Summary'],'Reviewed borrower: {{borrower}}.\n\nSecond paragraph. <script>must remain text</script>');assert.equal(narrativeDeal.recommendation,'CreditRecommendation.Approve');await page.getByText(new RegExp('Revision '+narrativeDeal.revision+' ·')).first().waitFor();
    await page.locator('#memo-section-0').getByText(/Reviewed borrower:/).waitFor();
    assert.equal(await page.getByRole('button',{name:'Submit to Committee',exact:true}).count(),0);
    await page.getByRole('textbox', { name: 'Input review explanation or policy exception (not a credit recommendation)', exact: true }).fill('Synthetic profile verification without institution policy');
    const approved=page.waitForResponse(r=>r.url().endsWith('/approve')&&r.request().method()==='POST');
    await page.getByRole('button', { name: 'Approve reviewed inputs', exact: true }).click();
    const approvalResponse=await approved;assert.equal(approvalResponse.status(),200,await approvalResponse.text());
    await page.getByRole('button', { name: 'Generate memo', exact: true }).click();
    await page.getByRole('button', { name: /^Download memo PDF/ }).waitFor({ timeout: 180000 });
    const base = process.env.LOGICOV_TEST_URL || 'http://127.0.0.1:18301';
    const url = base + '/api/deals/' + created.id;
    let current = await (await page.request.get(url)).json();
    const denied = await page.request.post(url+'/submit',{headers:{'X-LogiCov-Request':'1'},data:{revision:current.revision,recommendation:'CreditRecommendation.Approve',rationale:'Too early'}});
    assert.equal(denied.status(),400);
    assert.equal(await page.getByRole('button',{name:'Submit to Committee',exact:true}).count(),0);
    const review = await (await page.request.get(url+'/review')).json();
    const article=page.getByRole('article',{name:'Continuous credit memo'});
    await article.waitFor();
    assert.equal(await article.locator('script').count(),0);
    const sourceLink=article.locator('a[href^="#evidence-"]').first();
    const sourceTarget=await sourceLink.getAttribute('href');assert(await article.locator('[id="'+sourceTarget.slice(1)+'"]').count()>0);
    for(const section of review.sections){
      const response=page.waitForResponse(r=>r.url().endsWith('/section-review')&&r.request().method()==='POST');
      await page.getByRole('button',{name:'Mark reviewed: '+section.title,exact:true}).click();
      assert.equal((await response).status(),200);
      await page.getByRole('button',{name:'Undo review: '+section.title,exact:true}).waitFor();
    }
    await page.getByLabel('Committee recommendation',{exact:true}).selectOption({label:'Conditional'});
    await page.getByRole('textbox',{name:'Recommendation rationale',exact:true}).fill('Subject to documented facility conditions');
    page.once('dialog',d=>d.accept());
    await page.getByRole('button',{name:'Submit to Committee',exact:true}).click();
    await page.locator('.lc-memo .badge').getByText('Submitted for Approval',{exact:true}).waitFor({timeout:180000});
    current=await(await page.request.get(url)).json();assert.equal(current.stage,'DealStage.Submitted');assert.equal(current.submission.recommendation,'CreditRecommendation.Conditional');
    const htmlMeta=current.documents.filter(d=>d.name.startsWith('generated-memo')&&d.contentType==='text/html').at(-1);
    const html=await(await page.request.get(url+'/files/'+htmlMeta.id)).text();assert(html.includes('Subject to documented facility conditions'));assert(html.includes('Submitted for Approval'));assert(!html.includes('<script>'));
    await page.getByRole('button',{name:'Back to deals',exact:true}).click();await page.getByText(/Submitted for Approval/).filter({visible:true}).first().waitFor();
    assert.deepEqual(errors, []);
    console.log('Private profile UI passed: multi-year statement, supporting source, sourced credit terms, deterministic ratios, approval and committee PDF');
  } finally { await browser.close(); }
})().catch(error => { console.error(error.message.replaceAll(process.env.LOGICOV_TEST_PASSWORD||'__unset__','[redacted]')); process.exitCode = 1; });
