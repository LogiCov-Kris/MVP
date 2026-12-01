# Saved workspace operations

The workspace persists original statements, cited grids, complete credit records, review decisions and generated artifacts in PostgreSQL. Every payload is encrypted with a separate tenant key. Tenant keys are wrapped with an application master key. Each workspace transaction switches to a non-bypass role and sets a transaction-local tenant identifier. Forced row-level security covers workspace storage, policy and syndicate membership; migrations verify the current schema and policies.

## Local startup

Use the same PostgreSQL settings as the authentication service. Set `LOGICOV_MASTER_KEY` to a base64-encoded 32-byte random key, or persist the local file selected by `LOGICOV_MASTER_KEY_FILE` (default `.logicov/master.key`). Production requires the environment secret and never creates a local replacement. Keep the key across restarts. Loss of the key makes retained documents and records unreadable.

Set `LOGICOV_PUBLIC_URL` to the application origin so exported PDFs link back to authenticated evidence. Local development accepts a loopback HTTP origin. Production requires HTTPS. Set `LOGICOV_CHROMIUM` when the browser executable differs from the container default `/usr/local/bin/chromium`.

Schema initialization runs locally on startup under a migration lock. Production startup verifies the installed schema and role, then refuses to start if required isolation is absent.

## First GCP deployment

1. Apply the infrastructure foundation with an empty image. Protect the Terraform state bucket: it contains database credentials and the master key. Secret Manager access is limited to the runtime service account.
2. Build and publish the reviewed image. Set `image` to its immutable digest and `public_url` to the final HTTPS origin. If the hostname is not yet known, leave `public_url` empty for the initial service bootstrap; memo generation requires a configured origin.
3. Create the migration job before the web service: `terraform apply -target=google_cloud_run_v2_job.migrate`. Review the plan first. This is a deliberate first-deployment bootstrap step.
4. Execute the job with `gcloud run jobs execute logicov-dev-migrate --region=us-central1 --project=PROJECT_ID --wait` (substitute the selected environment and region).
5. Apply the complete plan to create the service. If needed, set `public_url` to the resulting `service_url` output and apply again before generating memos. Provision tenant accounts using `ProvisionApp` and verify login, cross-tenant denial, saved edits, approval and PDF download in the deployed environment.

The migration job needs the database owner's schema/role privileges. Workspace requests explicitly reduce their database role inside each transaction. Authentication uses its existing application tables. This is application tenant isolation, not a claim that a compromised database-owner credential is restricted to one tenant.

Run migrations before deploying future schema-dependent versions. The deployment script changes traffic only after candidate readiness checks pass. Cloud Run keeps CPU allocated for background jobs. A persisted 15-minute lease prevents duplicate memo work and allows a user to resume an interrupted job after lease expiry. A superseded worker cannot overwrite a newer revision. A failed job retains its approved snapshot for retry.

## Source-pack onboarding

An administrator can load an existing source pack into an existing analyst's tenant:

```sh
target/runtime/bin/logicov-server -main logicov.workspace.WorkspaceLoadApp analyst@example.com /path/to/source-pack
```

The importer builds the record deterministically, retains source files, and leaves the deal awaiting review. It does not fetch new public filings, contact a model provider or grant credit approval. A pack may contain up to 200 MB, with individual files limited to 50 MB. Symlinks outside the pack are rejected.

Users can import PDF/CSV/XLS/XLSX statements through the browser, save the original and extracted grid, explain extraction issues, correct cited values and approve a financial review. Users can attach supporting documents and complete the credit-profile form. It requires three fiscal years of cash flow, capital expenditures and sourced annual EBITDA, plus the latest required balance-sheet and income-statement facts. Missing values are listed rather than filled with zero. Complete profiles support risk rating, actual-covenant analysis, analyst judgments, sensitivities and committee memo sections. Zero-debt and zero-interest cases require a separate methodology review.

## Policy and narratives

No institution policy is invented. The Golden Source calculation baseline applies until a workspace administrator configures an institutional overlay. This is not a claim that every prose provision of a future institution's policy has been evaluated. Configure versioned numerical rules with a source reference. Missing inputs are reported as unavailable; breaches and unavailable configured rules require an explicit explanation. Edits revoke previous approval. A changed calculated risk rating with an existing override requires review before approval. The analyst records the credit recommendation separately; approving inputs does not recommend lending.

Analysts can write section narratives directly. Without generated narratives, the memo uses deterministic summaries and the analyst's saved prose. Production requires a verified client-owned Anthropic organization and zero-retention arrangement. With explicit client approval, development may enable public-source-only testing while retention confirmation is pending. Uploaded financials and analyst notes are excluded by the public narrative boundary. To enable approved generated narrative drafts, configure `ANTHROPIC_API_KEY`, `LOGICOV_NARRATIVE_MODEL`, `LOGICOV_PROVIDER_APPROVED=true` and `LOGICOV_NARRATIVES_ENABLED=true`. Do not enable these flags with a personal provider account for private-company documents. Terraform creates the provider-key secret container without a value. Add the client credential through Secret Manager, then set `provider_key_version` to its numeric version, `narrative_model` to the configured model identifier, and `narratives_enabled=true`; the key is not supplied through Terraform variables. Figures are checked against the record and retained source context; analyst review remains necessary.

Generated PDFs link to authenticated audit documents. The downloadable ZIP also includes portable PDF/HTML, audit history, retained sources, the approved snapshot and SHA-256 hashes. Source documents remain unchanged by grid corrections. Older memo artifacts remain available after later edits.

## Assisted statement mappings

Manual retained-source mapping review is always available for supported uploaded layouts before credit setup. Optional provider suggestions require `LOGICOV_EXTRACTION_ENABLED=true`, `LOGICOV_PROVIDER_APPROVED=true`, `LOGICOV_RETENTION_APPROVED=true` and `LOGICOV_CONFIDENTIAL_EXTRACTION_APPROVED=true`, plus the client provider key and model settings. Terraform uses `extraction_enabled` and `confidential_extraction_approved`, both false by default, alongside the existing narrative provider configuration. Do not enable document-data access based solely on permission to test public SEC data.

Only unmapped row labels are submitted, capped at 200 labels and 20,000 characters. Source identity, prompt hash and returned mappings are retained. Every label is verified against the source, amounts remain deterministic and the analyst must preview and apply mappings explicitly. Suggestions never change the grid by themselves. A revised grid invalidates previous review and retains the old grid in audit history. This is a label-resolution fallback, not OCR or arbitrary page-layout extraction.

## Backup and recovery

Cloud SQL automated backups and point-in-time recovery are enabled. Preserve the master-key secret version and the encrypted tenant-key table along with the database. Protect the Terraform state separately. A database backup without the matching master key is insufficient.

For a recovery drill, restore a backup into an isolated database, configure the matching master key, run schema verification, and confirm that an authorized analyst can download a retained source and that another tenant receives 404. Compare the source's SHA-256 and the approved snapshot before shifting traffic. Never test a restore by overwriting the live database. Master-key rotation requires rewrapping tenant keys; replacing the environment key alone is not a rotation procedure.

## Verification

Run `LOGICOV_AUTH_TESTS=1` with a dedicated database whose URL contains `logicov_m1_test`, then run `server/testFull`. Integration tests cover encrypted payloads, tenant-bound keys, forced RLS, transaction scope reset, source isolation, stale writes, approval invalidation and lease recovery. `deploy/workspace-smoke.cjs` exercises browser save/correct/approve/generate/download. `deploy/profile-ui-smoke.cjs` covers a statement-to-credit-profile workflow; `deploy/reference-ui-smoke.cjs` covers reference-deal judgments and narrative ordering; the admin browser check covers workspace policy configuration. `deploy/tools.sh verify-restore` checks an isolated restore using authorized and second-tenant accounts. `deploy/tools.sh verify-artifacts` verifies the three already-generated reference borrowers and portable artifact hashes without changing approvals. Build these standalone tools first with `deploy/tools.sh build`; see [operator tools](TOOLS.md).

## Workspace policy and review issues

Schema version 2 adds the encrypted, forced-RLS workspace policy table. Run the migration before deploying this version. Administrators configure one workspace policy under Admin; approval snapshots its revision. Policy changes and approval/generation claims coordinate within tenant-scoped transactions so a stale policy cannot be silently used for new generation. Previously generated artifacts retain their original snapshots.

Routine bank-side screening is outside underwriting and no longer requires duplicate attestations. Existing recorded Stop conditions must be resolved with evidence; they cannot be removed, changed to Pending or cleared through a financial correction. Other review entries remain historical evidence. The application does not claim screening completion. Extraction issues, methodology gates, override review and committee section approval remain enforced.

## Public narrative boundary

Hosted model requests contain only issuer identity, industry classification and available executive-officer excerpts independently fetched from SEC endpoints using a numeric CIK. Only industry and leadership sections are drafted. Uploaded financials, record figures, transcripts, analyst notes, institution policies, recommendations and manual narrative text are excluded. Private-company records without a public CIK make no model request. Manual section text takes precedence. The public sources, supplied evidence and prompt hash appear in the audit companion. Financial/rating/recommendation text remains deterministic or analyst-written. Public drafts use current SEC sources and require analyst review against the deal's as-of date.

Enable only with the approved client account, existing provider flags and `EDGAR_USER_AGENT` identifying the operator. Source or provider failures stop generation and preserve the approved snapshot for retry. No personal provider account is used by hosted generation. The standalone public-data demonstration CLI remains a separate operator tool; its broader prompt interface must not be used with confidential material.

Production preparation and rollback are in [PRODUCTION.md](PRODUCTION.md).

### Full-record drafting

Public-only drafting remains the default when narrative generation is enabled. It retrieves
SEC evidence independently and does not send the approved workspace record to the provider.
Full-record drafting additionally requires `LOGICOV_RECORD_NARRATIVES_ENABLED=true` and
`LOGICOV_RETENTION_APPROVED=true` and `LOGICOV_RECORD_DATA_APPROVED=true`. In Terraform these are
`record_narratives_enabled`, `retention_approved` and `record_data_approved`, all false by default.
Retention terms do not by themselves authorize sending confidential records. Confirm both the
client account's zero-retention terms and explicit permission for deal-record data. Startup rejects incomplete settings.

Full-record mode drafts the analytical blocks in the existing memo template, including the
separate financial narratives before their tables. Numerical checks and wording checks run
before a draft is accepted. These checks do not replace analyst review. The Recommendation
section reflects the analyst's selected decision and rationale, never a generated decision.

Generated prose and its prompt hash, configured model and evidence basis are stored separately
from authored prose. Financial and judgment edits invalidate generated drafts; authored text
remains. Committee submission reuses reviewed drafts. Downloads include generated narrative
evidence in the portable bundle, and the evidence appendix retains links for each block.
Existing saved section prose is treated as authored text and is preserved.

Schema version 3 adds a separate syndicate membership registry. Run the migration before releasing a version that uses syndicate roles. Rollback binaries must support schema version 3. Each bank keeps its own tenant-encrypted credit file, documents, financial corrections and underwriting judgments. The registry shares the borrower name, Lead bank, assigned role and closing state only with invited workspaces. The Lead sees its member roster and audit history; other banks see their own membership and history.

Open a syndicated deal as Lead Arranger or Lead Arranger and Agent. Other banks provide their workspace code, and the Lead assigns Agent or Participant from the Syndicate section. The invitation appears in the receiving workspace, where a user explicitly links it to a credit file. No email is sent by this action. Roles are enforced per workspace and syndicated deal, not per user. The originating Lead cannot be replaced through this workflow. Cancel mistaken pending invitations before closing. All invited banks must accept before the Lead closes the deal; closing permanently locks membership and role changes. It does not freeze each bank's ongoing internal underwriting review or imply credit approval.

Validate the schema upgrade, cross-bank invitation acceptance, access denial, stale revision handling and closing locks in the development environment before production. Syndicate metadata is protected by forced RLS; it does not grant access to another tenant's deal/file endpoints. Draft credit profiles save after editing pauses and before in-application navigation. Failed saves retain the form, and closing a browser with unsaved changes prompts the user instead of silently losing entries.
