# Analyst guide

## Sign in and appearance

Use the Email field to request a sign-in link, or choose the password option. Delivery may take a few minutes; check spam before requesting another link. Forgot password starts the reset process. Access is invitation-only.

Appearance follows the device by default. Choose Light, Dark or Device theme to change it. The preference is saved in this browser. Exported PDFs keep their print layout.

## Prepare a credit file

1. Select **New Credit File**, enter the borrower legal name and choose a statement. PDF, CSV, XLS, XLSX and supported standalone XBRL/XML are accepted. Scanned documents require OCR, which is outside the supported workflow.
2. Check the statement years and amount units before choosing **Ingest & Analyze**. Advanced settings allow explicit column/label mapping and sign handling. Missing values remain missing; they are not silently replaced with zero.
3. In **Financials**, review the income statement, balance sheet and cash flow tables with periods side by side. Use the period and search controls to narrow the view. Select a financial value for its citation. Enter a corrected amount and a reason when needed. Corrections retain the original source and record who changed the value.
4. Resolve extraction issues. In **Underwriting**, attach supporting documents and complete the sourced credit profile when the statement alone does not establish facility terms, EBITDA basis or other credit inputs. Review sensitivities and any rating override.
5. Your workspace policy applies automatically. Administrators configure it under **Admin → Underwriting policy**. There is no per-deal policy selection. Policy breaches or unavailable metrics require a documented exception where permitted.

Choose **Public company** from New Credit File to look up an exact ticker or numeric SEC CIK. Confirm the legal issuer before importing. Imports are saved and can be revisited from the portfolio; failed or expired imports can be retried. Financial facts, source filings and their manifest are retained. In Underwriting, borrower identity, fiscal year and complete annual unadjusted EBITDA components are prefilled from retained facts. Review the calculation basis. Disclosed facility candidates include source excerpts; choose the relevant facility to populate unambiguous terms, then confirm or amend them for the proposed deal. Unsupported terms and subjective judgments remain for the analyst. **Save profile draft** retains partial inputs without approving them. Financial/investment businesses, unknown industry classifications and noncalendar fiscal years require methodology review before the current scorecard can be used. Add missing required financial values in Financials with a retained source and explanation; never assume a missing value is zero. Supported upload layouts and limits are described in [IMPORTS.md](IMPORTS.md).

## Review and submit the memo

1. Once the credit profile is saved, **Financials → Continue to memo review** opens **Memo** directly. A newly imported public file still needs its initial credit profile confirmed in **Underwriting**. In Memo, resolve the displayed blockers. Routine bank-side screening is handled before underwriting and is not repeated here. Previously recorded Stop conditions remain visible and require evidenced resolution.
2. Choose **Memo recommendation**, enter **Memo recommendation rationale**, and select **Save memo recommendation**. Changes also save when leaving the Memo screen or approving inputs. This is the decision shown on the cover and in the Recommendation section; an input-review explanation is not a credit recommendation.
3. Approve the reviewed inputs, recording an explanation where required, then select **Generate memo**. A calculated preview is not a completed narrative draft. Progress reflects actual processing. A failed generation retains the approved input snapshot for retry; follow the displayed failure guidance.
4. Use the left-hand navigation to read the continuous memo. Follow citations to the source appendix. Edit prose inline with a reason and save it before leaving the editor. Shared-value chips and shared narrative references update from the underlying record; arbitrary literal sentences do not automatically propagate.
5. Relevant edits invalidate prior approval, generated output and section review. Regenerate and review the updated document before submitting.
6. Mark every section reviewed. Confirm the saved draft recommendation or choose Approve, Conditional or Decline, explain it, and select **Submit to Committee**.
7. The status becomes **Submitted for Approval** after the final PDF is generated. This records submission, not committee approval or voting. Download the PDF, source audit or review ZIP as needed.

The memo includes calculated commentary on financial trends, liquidity, facility terms, covenant headroom, rating drivers and stress results. This commentary uses the saved record without an external model request. It identifies unavailable evidence rather than inventing explanations. Analyst-authored text takes precedence. Optional public-source generation adds SEC-based financial context, company-specific risk discussion, industry and leadership prose without sending private uploads or analyst notes. Broader provider drafting requires both approved retention terms and explicit permission to send deal-record data. Every mode requires analyst review, and the credit recommendation always remains the analyst’s decision.

For an uploaded statement with unfamiliar row names, use **Financials → Review statement layout** before completing the credit profile. Preview the source rows, confirm years and units, assign the appropriate financial line items, and preview again. Apply only after checking the values and recording a reason. This replaces the grid and partial profile inputs while retaining the source and previous grid in history. Download the reviewed mapping settings to reuse through Advanced options on future uploads with the same layout. Optional mapping suggestions appear only when the operator has configured the required document-data permissions; suggestions never approve or apply themselves.

## Refresh public research and replace an older draft

For a public company with a saved credit profile, open **Memo → Review public research coverage → Refresh public research**. Leave peer tickers blank for filing-named companies in the same SEC industry classification, or enter up to five comma-separated tickers. Automatic selection excludes comparators without supported US GAAP financials and retains the exclusion reason with the research evidence. An explicitly selected unsupported comparator must be replaced or supplied with reviewed financials. Review the companies' business mix and reporting periods before relying on the comparison; an industry classification alone does not establish comparability.

The refresh retrieves public leadership disclosures and comparator financials, retains their sources, and supplements supported missing financial values. It preserves analyst financial corrections, saved analyst prose and the recommendation. Automatically extracted debt subtotals may be reconciled to a complete disclosed principal schedule; review the retained calculation and source before approval. Refreshed evidence invalidates input approval and the previous generated memo, so review and approve the inputs again before generating. If research fails, existing data is retained and the failure is shown.

A saved prose edit takes precedence over generated text. To replace it, select **Use generated [section title]** for that section and confirm. The previous text remains in History. This removes the override; it does not immediately generate replacement prose. Approve the revised inputs and generate the memo again. Reset only sections whose saved wording you intend to replace.

An application update does not automatically refresh or regenerate every saved file. A completed older memo, a calculated preview and an edited section are different states. Check the preview notice, research coverage and saved recommendation when reviewing an existing file.

## Administration and support

**Admin** opens a separate administration section. Workspace administrators manage users in their workspace. Platform administrators also manage customer workspaces. **Exit Admin** returns to credit work. Details are in [USERS.md](USERS.md).

If a save reports a revision conflict, reload the current record before applying the change again. If generation fails, retain the deal identifier and failure time for support. Do not repeatedly submit the same action or create a replacement deal merely to bypass an unresolved review issue.

## Facility and recommendation review

Choose the disclosed facility in Underwriting to populate its terms and covenant. The full facility commitment and your bank's Hold are separate; a supplied Hold is used as the exposure in expected-loss calculations. Use the **Syndicate** section to set or review deal-specific membership. When opening a syndicate, choosing Lead Arranger or Lead Arranger and Agent saves on navigation. Joining another bank's deal follows its invitation workflow. Only the Lead can change shared roles before closing; closing locks those roles.

Save the draft recommendation in Memo using the controls above; the detailed Underwriting editor also retains recommendation inputs. Building credit analysis opens the memo preview; approval and Generate memo remain explicit actions. Existing public files can use **Refresh retained filing details** to add supported missing details from already retained sources. **Refresh public research** retrieves additional public leadership and comparator evidence. Both require renewed review and preserve authored prose and analyst decisions.

Reporting Documentation opens retained documents separately and supports attachments. Source locations and additional notes are optional. Annual EBITDA is shown separately because its basis can differ from reported operating earnings; statement values remain in Financials.

Debt-to-capitalization uses the recorded covenant equity basis. Standard EBITDA shocks do not automatically revalue book equity. Additional book-equity shocks model an explicitly chosen loss or impairment assumption, with separate review.
