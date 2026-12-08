package logicov.workspace

import fabric.io.JsonFormatter
import fabric.rw.*
import logicov.memo.{NarrativeBasis, NarrativeText}
import logicov.config.DBConfig
import logicov.analysis.SampleDeals
import logicov.db.ManagedConnections
import logicov.grid.{GridCorrection, GridValue, LineItem, Period}
import logicov.source.Source
import logicov.ingest.{AmountUnit, ImportColumn, ImportOptions, ImportRequest}
import logicov.model.SessionView
import logicov.publiccompany.{PublicIntake, PublicIntakeRequest, PublicIssuer, PublicSnapshot}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.sql.SQLException
import java.time.LocalDate
import java.util.{Base64, UUID}
import java.util.concurrent.{Callable, Executors, TimeUnit}
import javax.crypto.AEADBadTagException

class WorkspaceSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {
  private val enabled = sys.env.get("LOGICOV_AUTH_TESTS").contains("1")
  private val connections = new ManagedConnections(DBConfig(sys.env.getOrElse("LOGICOV_DB_URL", ""), sys.env.getOrElse("LOGICOV_DB_USER", "logicov"), sys.env.getOrElse("LOGICOV_DB_PASSWORD", "logicov-dev"), 2))
  private val database = new WorkspaceDatabase(connections)
  private val cipher = new TenantCipher(Array.fill[Byte](32)(17))
  private val store = new WorkspaceStore(database, cipher)
  private val workflow = new WorkspaceWorkflow(store)
  private def clearChecks: List[StopReview] = ReviewTopic.values.toList.map(t => StopReview(t, ReviewStatus.Clear, "Synthetic test evidence"))
  private def session(): SessionView = SessionView("analyst@example.test", UUID.randomUUID().toString, "Test tenant")
  private def create(user: SessionView): WorkspaceDeal = workflow.create(user, CreateDealRequest("Private borrower", Some(ImportRequest(
    "financials.csv", Base64.getEncoder.encodeToString("Revenue,120\nCash,10\n".getBytes("UTF-8")),
    ImportOptions("Private borrower", AmountUnit.Millions, List(ImportColumn(2, "FY2025", LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31))))))))

  "Statement layout review" should "preserve originals, audit replacements and reject cross-tenant or stale changes" in {
    assume(enabled)
    val user = session()
    val original = create(user)
    val document = original.documents.head
    val options = original.importOptions.getOrElse(fail("Original import settings must be retained"))
    val request = ImportReviewRequest(original.revision, document.id, options.copy(unit = AmountUnit.Thousands), "Confirmed source units")
    val preview = workflow.importPreview(user, original.id, request)
    preview.result.grid.values.find(_.item == LineItem.Revenue).map(_.value) should be(Some(BigDecimal("0.12")))
    store.get(user.tenantId, original.id).grid should be(original.grid)
    intercept[NoSuchElementException](workflow.importPreview(session(), original.id, request))
    intercept[IllegalArgumentException](workflow.replaceImport(user, original.id, request.copy(reason = "")))
    val updated = workflow.replaceImport(user, original.id, request)
    updated.revision should be(original.revision + 1)
    updated.grid should be(preview.result.grid)
    updated.approval should be(None)
    updated.events.last.detail should include("previousGrid")
    store.file(user.tenantId, original.id, document.id)._1.sha256 should be(document.sha256)
    intercept[IllegalArgumentException](workflow.replaceImport(user, original.id, request))
  }

  "Syndicated deals" should "isolate bank files, require invitations, enforce Lead authority and lock roles after closing" in {
    assume(enabled)
    val syndicates = new SyndicateStore(database, store)
    val lead = session()
    val participant = session()
    val outsider = session()
    val leadDeal = create(lead)
    val participantDeal = create(participant)
    val outsiderDeal = create(outsider)
    intercept[IllegalArgumentException](syndicates.create(participant, participantDeal.id, SyndicateRequest(role = SyndicateRole.Participant)))
    val opened = syndicates.create(lead, leadDeal.id, SyndicateRequest(role = SyndicateRole.LeadAndAgent))
    val request = SyndicateRequest(opened.revision, opened.id, participant.tenantId, "Participant Bank", SyndicateRole.Participant, "Invite participating bank")
    val invited = syndicates.change(lead, leadDeal.id, request, close = false)
    syndicates.invitations(outsider) should be(Nil)
    syndicates.invitations(participant).map(_.id) should be(List(opened.id))
    intercept[NoSuchElementException](syndicates.join(outsider, outsiderDeal.id, request.copy(revision = invited.revision)))
    intercept[IllegalArgumentException](syndicates.change(lead, leadDeal.id, request.copy(revision = invited.revision), close = true))
    val joined = syndicates.join(participant, participantDeal.id, request.copy(revision = invited.revision))
    joined.lead should be(false)
    joined.members.map(_.workspaceId) should be(List(participant.tenantId))
    syndicates.invitations(participant) should be(Nil)
    intercept[NoSuchElementException](store.get(participant.tenantId, leadDeal.id))
    intercept[IllegalArgumentException](syndicates.change(participant, participantDeal.id, request.copy(revision = joined.revision, role = SyndicateRole.Agent), close = false))
    intercept[SQLException] {
      database.tenant(participant.tenantId) { connection =>
        val statement = connection.prepareStatement("UPDATE syndicate_members SET role='Agent' WHERE syndicate_id=? AND tenant_id=?")
        try { statement.setString(1, opened.id); statement.setString(2, participant.tenantId); statement.executeUpdate() }
        finally statement.close()
      }
    }
    val updated = syndicates.change(lead, leadDeal.id, request.copy(revision = invited.revision, role = SyndicateRole.Agent), close = false)
    intercept[WorkspaceConflict](syndicates.change(lead, leadDeal.id, request.copy(revision = invited.revision), close = false))
    syndicates.current(participant, participantDeal.id).toList.flatMap(_.members).head.role should be(SyndicateRole.Agent)
    val closed = syndicates.change(lead, leadDeal.id, request.copy(revision = updated.revision), close = true)
    closed.closedAt should not be empty
    syndicates.current(participant, participantDeal.id).flatMap(_.closedAt) should be(closed.closedAt)
    intercept[IllegalArgumentException](syndicates.change(lead, leadDeal.id, request.copy(revision = closed.revision), close = false))
    intercept[IllegalArgumentException](syndicates.join(participant, participantDeal.id, request.copy(revision = closed.revision)))
    closed.history.exists(_.action == "Invitation accepted") should be(true)
    syndicates.current(outsider, outsiderDeal.id) should be(None)
  }

  it should "cancel pending invitations and serialize closing against role changes" in {
    assume(enabled)
    val syndicates = new SyndicateStore(database, store)
    val lead = session()
    val bank = session()
    val deal = create(lead)
    val opened = syndicates.create(lead, deal.id, SyndicateRequest(role = SyndicateRole.LeadArranger))
    val invitation = SyndicateRequest(opened.revision, opened.id, bank.tenantId, "Invited bank", SyndicateRole.Agent, "Assign agent")
    val invited = syndicates.change(lead, deal.id, invitation, close = false)
    val cancelled = syndicates.change(lead, deal.id, invitation.copy(revision = invited.revision, reason = "Invitation withdrawn"), close = false, cancel = true)
    syndicates.invitations(bank) should be(Nil)
    val executor = Executors.newFixedThreadPool(2)
    try {
      val changes = List(true, false).map { closing => executor.submit(new Callable[Boolean] {
        override def call(): Boolean = {
          try {
            syndicates.change(lead, deal.id, SyndicateRequest(cancelled.revision, cancelled.id, lead.tenantId,
              lead.tenantName, SyndicateRole.LeadAndAgent, "Concurrent role or closing request"), close = closing)
            true
          } catch {
            case _: WorkspaceConflict => false
            case error: IllegalArgumentException if error.getMessage.contains("closed") => false
          }
        }
      }) }
      changes.map(_.get(15, TimeUnit.SECONDS)).count(identity) should be(1)
    } finally executor.shutdownNow()
  }

  "Credit profile drafts" should "persist partial inputs, reject stale saves and remain tenant isolated" in {
    assume(enabled)
    val user = session()
    val deal = create(user)
    val request = ProfileDraftRequest(deal.revision, List(ProfileEntry(ProfileField.Commitment, "25")))
    val saved = workflow.saveProfileDraft(user, deal.id, request)
    store.get(user.tenantId, deal.id).profileDraft should be(request.entries)
    saved.record should be(None)
    intercept[WorkspaceConflict](workflow.saveProfileDraft(user, deal.id, request))
    intercept[NoSuchElementException](workflow.saveProfileDraft(session(), deal.id, request.copy(revision = saved.revision)))
    intercept[IllegalArgumentException](workflow.saveProfileDraft(user, deal.id, request.copy(revision = saved.revision, entries = request.entries ++ request.entries)))
  }

  "Recorded stops" should "survive financial corrections without requiring unrelated bank attestations" in {
    assume(enabled)
    val user = session()
    val deal = create(user)
    val stopped = workflow.reviewStops(user, deal.id, StopReviewRequest(deal.revision,
      List(StopReview(ReviewTopic.GoingConcern, ReviewStatus.Stop, "Unresolved source finding"))))
    val cell = stopped.grid.values.head
    val corrected = workflow.correct(user, deal.id, DealCorrectionRequest(stopped.revision,
      GridCorrection(cell.item, cell.period, cell.value, cell.value + 1, cell.source, "Corrected source amount", "", "")))
    corrected.stopReviews should be(stopped.stopReviews)
    intercept[IllegalArgumentException](workflow.approve(user, deal.id, DealActionRequest(corrected.revision)))
    val resolved = workflow.reviewStops(user, deal.id, StopReviewRequest(corrected.revision,
      List(StopReview(ReviewTopic.GoingConcern, ReviewStatus.Clear, "Source finding resolved and documented"))))
    workflow.approve(user, deal.id, DealActionRequest(resolved.revision)).stage should be(DealStage.Approved)
  }

  "Workspace policy" should "isolate configuration and require renewed approval after policy changes" in {
    assume(enabled)
    val user = session()
    val other = session()
    val deal = create(user)
    val approved = workflow.approve(user, deal.id, DealActionRequest(deal.revision))
    approved.stopReviews should be(Nil)
    approved.policyBasis should be(PolicyBasis.GoldenSource)
    val settings = store.savePolicy(user.tenantId, WorkspacePolicy(reason = "Institution configuration changed"))
    store.policy(other.tenantId) should be(WorkspacePolicy())
    store.policy(user.tenantId) should be(settings)
    intercept[WorkspaceConflict](store.savePolicy(user.tenantId, WorkspacePolicy(reason = "Stale settings")))
    intercept[IllegalArgumentException](workflow.claim(user, deal.id, DealActionRequest(approved.revision)))
    val renewed = workflow.approve(user, deal.id, DealActionRequest(approved.revision))
    renewed.workspacePolicyRevision should be(Some(settings.revision))
    workflow.claim(user, deal.id, DealActionRequest(renewed.revision)).stage should be(DealStage.Generating)
  }

  "Public imports" should "retain sources, isolate tenants and reject stale workers after retry" in {
    assume(enabled)
    val user = session()
    val other = session()
    val intake = new PublicIntake(workflow)
    val issuer = PublicIssuer(123, "EX", "Example", "1311", "1231")
    val request = PublicIntakeRequest(123, UUID.randomUUID().toString)
    val (first, created) = intake.begin(user, request, issuer)
    created should be(true)
    intake.begin(user, request, issuer)._2 should be(false)
    intercept[NoSuchElementException](store.get(other.tenantId, first.id))
    intercept[IllegalArgumentException](workflow.borrower(user, first.id, BorrowerRequest(first.revision, "Changed", "Test")))
    val failed = intake.fail(user, first)
    failed.stage should be(DealStage.ImportFailed)
    val retry = intake.retry(user, first.id, failed.revision)
    val snapshot = PublicSnapshot(issuer, SampleDeals.occidental.grid, List(("sec-facts.json", "application/json", "{}".getBytes("UTF-8"))))
    intercept[WorkspaceConflict](intake.complete(user, first, snapshot))
    val done = intake.complete(user, retry, snapshot)
    done.stage should be(DealStage.Review)
    done.record should be(None)
    store.file(user.tenantId, done.id, done.documents.head.id)._2.toSeq should be("{}".getBytes("UTF-8").toSeq)
    intercept[NoSuchElementException](store.file(other.tenantId, done.id, done.documents.head.id))
  }

  "Baseline policy selection" should "invalidate approval without inventing policy thresholds" in {
    assume(enabled)
    val user = session()
    val initial = create(user)
    val baseline = workflow.baselinePolicy(user, initial.id, DealActionRequest(initial.revision, "No institution pilot yet"))
    baseline.policy should be(None)
    baseline.policyResults.head.status should be(PolicyStatus.NotApplicable)
    val checked = workflow.reviewStops(user, baseline.id, StopReviewRequest(baseline.revision, clearChecks))
    val approved = workflow.approve(user, checked.id, DealActionRequest(checked.revision))
    val changed = workflow.clearPolicy(user, approved.id, DealActionRequest(approved.revision, "Reconsider policy"))
    changed.approval should be(None)
    changed.policyResults.head.status should be(PolicyStatus.NotConfigured)
  }

  "Missing financial inputs" should "require a retained source and reject duplicate additions" in {
    assume(enabled)
    val user = session()
    val initial = create(user)
    val request = GridAdditionRequest(initial.revision, LineItem.InterestExpense, Period.fiscalYear(2025), 2,
      initial.documents.head.id, "Note 4", "Explicit interest expense in the retained statement")
    intercept[IllegalArgumentException](workflow.addValue(user, initial.id, request.copy(documentId = "not-retained")))
    val updated = workflow.addValue(user, initial.id, request)
    updated.grid(LineItem.InterestExpense, Period.fiscalYear(2025)) should be(BigDecimal(2))
    updated.events.last.actor should be(user.email)
    intercept[IllegalArgumentException](workflow.addValue(user, initial.id, request.copy(revision = updated.revision)))
    intercept[NoSuchElementException](workflow.addValue(session(), initial.id, request.copy(revision = updated.revision)))
  }

  override def beforeAll(): Unit = {
    super.beforeAll()
    if (enabled) {
      require(sys.env.get("LOGICOV_DB_URL").exists(_.contains("logicov_m1_test")))
      database.initialize()
      database.verify()
    }
  }
  override def afterAll(): Unit = {
    try { if (enabled) connections.dispose.sync() }
    finally super.afterAll()
  }

  "Tenant encryption" should "bind keys and ciphertext to their tenant and document identities" in {
    val key = cipher.newKey()
    val wrapped = cipher.wrap("first", key)
    cipher.unwrap("first", wrapped).toSeq should be(key.toSeq)
    intercept[AEADBadTagException](cipher.unwrap("second", wrapped))
    val payload = cipher.encrypt(key, "document:first", "confidential".getBytes("UTF-8"))
    intercept[AEADBadTagException](cipher.decrypt(key, "document:second", payload))
    payload(payload.length - 1) = (payload.last ^ 1).toByte
    intercept[AEADBadTagException](cipher.decrypt(key, "document:first", payload))
  }

  "Saved workspaces" should "isolate records and files with database policies and encrypted payloads" in {
    assume(enabled)
    val first = session()
    val second = session()
    val deal = create(first)
    store.list(first.tenantId).map(_.id) should contain(deal.id)
    store.list(second.tenantId) should be(empty)
    intercept[NoSuchElementException](store.get(second.tenantId, deal.id))
    intercept[NoSuchElementException](store.file(second.tenantId, deal.id, deal.documents.head.id))
    new String(store.file(first.tenantId, deal.id, deal.documents.head.id)._2, "UTF-8") should include("Revenue,120")
    database.tenant(second.tenantId) { connection =>
      val query = connection.createStatement()
      try {
        val rows = query.executeQuery("SELECT count(*) FROM workspace_deals")
        try { rows.next(); rows.getInt(1) should be(0) } finally rows.close()
        intercept[java.sql.SQLException](query.executeUpdate(s"INSERT INTO workspace_keys VALUES ('${first.tenantId}', decode('00','hex'))"))
      } finally query.close()
    }
    database.tenant(first.tenantId) { connection =>
      val query = connection.createStatement()
      try {
        val rows = query.executeQuery("SELECT payload FROM workspace_deals")
        try { rows.next(); new String(rows.getBytes(1), "UTF-8") should not include "Private borrower" } finally rows.close()
      } finally query.close()
    }
    connections.jdbc { connection =>
      val query = connection.createStatement()
      try {
        query.execute("SET LOCAL ROLE logicov_workspace")
        val rows = query.executeQuery("SELECT count(*) FROM workspace_deals")
        try { rows.next(); rows.getInt(1) should be(0) } finally rows.close()
      } finally query.close()
    }
  }

  it should "require explicit approval, reject stale edits and revoke approval after a correction" in {
    assume(enabled)
    val user = session()
    val deal = create(user)
    intercept[IllegalArgumentException](workflow.claim(user, deal.id, DealActionRequest(deal.revision)))
    val checked = workflow.reviewStops(user, deal.id, StopReviewRequest(deal.revision, clearChecks))
    val approved = workflow.approve(user, deal.id, DealActionRequest(checked.revision, "Policy not yet configured; analyst reviewed the source"))
    val cell = approved.grid.values.head
    val correction = GridCorrection(cell.item, cell.period, cell.value, cell.value + 1, cell.source, "Source correction", "forged", "forged")
    intercept[WorkspaceConflict](workflow.correct(user, deal.id, DealCorrectionRequest(deal.revision, correction)))
    val changed = workflow.correct(user, deal.id, DealCorrectionRequest(approved.revision, correction))
    changed.approval should be(None)
    changed.stopReviews should be(Nil)
    changed.stage should be(DealStage.Review)
    changed.events.last.actor should be(user.email)
    changed.events.last.detail should not include "forged"
  }

  it should "recover an expired generation lease and preserve the approved snapshot across store instances" in {
    assume(enabled)
    val user = session()
    val deal = create(user)
    val checked = workflow.reviewStops(user, deal.id, StopReviewRequest(deal.revision, clearChecks))
    val approved = workflow.approve(user, deal.id, DealActionRequest(checked.revision, "Reviewed without institution policy"))
    val claimed = workflow.claim(user, deal.id, DealActionRequest(approved.revision))
    intercept[IllegalArgumentException](workflow.claim(user, deal.id, DealActionRequest(claimed.revision)))
    val expired = store.change(user.tenantId, deal.id, claimed.revision)(_.copy(lease = claimed.lease.map(_.copy(expiresAt = 0))))
    val restored = new WorkspaceWorkflow(new WorkspaceStore(database, cipher))
    val resumed = restored.claim(user, deal.id, DealActionRequest(expired.revision))
    resumed.approval should be(approved.approval)
    resumed.lease should not be claimed.lease
    intercept[WorkspaceConflict](workflow.fail(user, claimed))
    restored.fail(user, resumed)
    store.get(user.tenantId, deal.id).stage should be(DealStage.Failed)
  }
  it should "require an explicit override review rather than accepting a cleared warning from the client" in {
    assume(enabled)
    val user = session()
    val record = SampleDeals.occidental.copy(inputs = SampleDeals.occidental.inputs.copy(ratingReview = Some("Review existing override")))
    val deal = workflow.create(user, CreateDealRequest("Override review", record = Some(record)))
    intercept[IllegalArgumentException](workflow.approve(user, deal.id, DealActionRequest(deal.revision, "Reviewed without policy")))
    val unreviewed = workflow.judgments(user, deal.id, JudgmentRequest(deal.revision, record.inputs.copy(ratingReview = None), record.profile, "Changed explanation"))
    unreviewed.record.flatMap(_.inputs.ratingReview) should not be empty
    val reviewed = workflow.judgments(user, deal.id, JudgmentRequest(unreviewed.revision, record.inputs.copy(ratingReview = None), record.profile, "Confirmed existing override", overrideReviewed = true))
    reviewed.record.flatMap(_.inputs.ratingReview) should be(None)
    reviewed.recommendation should be(CreditRecommendation.Pending)
    val recommended = workflow.recommendation(user, deal.id, RecommendationRequest(reviewed.revision, CreditRecommendation.Conditional, "Draft recommendation subject to review"))
    recommended.recommendation should be(CreditRecommendation.Conditional)
    recommended.submission should be(None)
    intercept[IllegalArgumentException](workflow.submit(user, deal.id, SubmissionRequest(recommended.revision, CreditRecommendation.Conditional, "Review still required")))
  }

  it should "block stopped checks, preserve their evidence and invalidate approval when changed" in {
    assume(enabled)
    val user = session()
    val deal = create(user)
    val stopped = workflow.reviewStops(user, deal.id, StopReviewRequest(deal.revision,
      clearChecks.map(r => if (r.topic == ReviewTopic.Sanctions) r.copy(status = ReviewStatus.Stop, evidence = "Unresolved screening match") else r)))
    stopped.stopReviews.exists(_.evidence == "Unresolved screening match") should be(true)
    intercept[IllegalArgumentException](workflow.reviewStops(user, deal.id, StopReviewRequest(stopped.revision, Nil)))
    intercept[IllegalArgumentException](workflow.reviewStops(user, deal.id, StopReviewRequest(stopped.revision,
      List(StopReview(ReviewTopic.Sanctions, ReviewStatus.Pending, "")))))
    intercept[IllegalArgumentException](workflow.approve(user, deal.id, DealActionRequest(stopped.revision, "Cannot override a stop")))
    intercept[IllegalArgumentException](workflow.reviewStops(user, deal.id, StopReviewRequest(stopped.revision,
      List(StopReview(ReviewTopic.Sanctions, ReviewStatus.Clear, "")))))
    val cleared = workflow.reviewStops(user, deal.id, StopReviewRequest(stopped.revision, clearChecks))
    val approved = workflow.approve(user, deal.id, DealActionRequest(cleared.revision, "Reviewed without institution policy"))
    val reopened = workflow.reviewStops(user, deal.id, StopReviewRequest(approved.revision, Nil))
    reopened.approval should be(None)
    intercept[IllegalArgumentException](workflow.claim(user, deal.id, DealActionRequest(reopened.revision)))
  }

  it should "coordinate repeated migration checks with active workspace transactions" in {
    assume(enabled)
    val user = session()
    val deal = create(user)
    val executor = Executors.newFixedThreadPool(2)
    try {
      val reads = executor.submit(new Callable[Unit] {
        override def call(): Unit = (1 to 20).foreach(_ => store.get(user.tenantId, deal.id).id should be(deal.id))
      })
      val migrations = executor.submit(new Callable[Unit] {
        override def call(): Unit = (1 to 20).foreach(_ => database.initialize())
      })
      reads.get(30, TimeUnit.SECONDS)
      migrations.get(30, TimeUnit.SECONDS)
    } finally executor.shutdownNow()
  }

  it should "refresh reconciled debt in both saved grids while preserving decisions and requiring renewed approval" in {
    assume(enabled)
    val user = session()
    val period = Period.balance("2026-09-30", LocalDate.of(2026, 9, 30))
    val reference = SampleDeals.kinderMorgan
    val grid = reference.grid.copy(values = reference.grid.values ++ List(
      GridValue(LineItem.LongTermDebtCarrying, period, BigDecimal(4632), Source.Filing("Balance sheet")),
      GridValue(LineItem.Cash, period, BigDecimal(100), Source.Filing("Synthetic cash")),
      GridValue(LineItem.TotalEquity, period, BigDecimal(19500), Source.Filing("Balance sheet"))))
    val created = workflow.create(user, CreateDealRequest("Synthetic debt refresh", record = Some(reference.copy(grid = grid))))
    val stream = getClass.getResourceAsStream("/edgar/debt-reconciliation.htm")
    val bytes = try stream.readAllBytes() finally stream.close()
    val filing = workflow.document("sec-debt.htm", "text/html", bytes)
    val manifestBytes = """{"filings":[{"name":"sec-debt.htm","form":"10-Q","accession":"0000895126-26-000068"}]}""".getBytes("UTF-8")
    val manifest = workflow.document("sec-source-manifest.json", "application/json", manifestBytes)
    val retained = store.change(user.tenantId, created.id, created.revision, List(filing.id -> bytes, manifest.id -> manifestBytes)) { before =>
      before.copy(documents = before.documents ++ List(filing, manifest), publicIssuer = Some(PublicIssuer(895126, "EXE", "Synthetic debt refresh", "1311", "1231")),
        recommendation = CreditRecommendation.Conditional, recommendationBasis = "Synthetic retained decision",
        narratives = Map("Executive Summary" -> "Authored text stays unchanged."))
    }
    val refreshed = workflow.refreshPublicEvidence(user, retained.id, DealActionRequest(retained.revision))
    refreshed.grid(LineItem.CurrentDebt, period) should be(BigDecimal(86))
    refreshed.grid(LineItem.DebtPrincipal, period) should be(BigDecimal(4774))
    refreshed.record.map(_.grid) should be(Some(refreshed.grid))
    refreshed.record.map(_.periods.latest) should be(Some(period))
    refreshed.narratives should be(retained.narratives)
    refreshed.recommendation should be(retained.recommendation)
    refreshed.recommendationBasis should be(retained.recommendationBasis)
    refreshed.record.map(_.profile) should be(retained.record.map(_.profile))
    refreshed.approval should be(None)
    refreshed.stage should be(DealStage.Review)
    refreshed.events.last.detail should include("2 missing financial values added")
    intercept[WorkspaceConflict](workflow.refreshPublicEvidence(user, retained.id, DealActionRequest(retained.revision)))
    val repeated = workflow.refreshPublicEvidence(user, refreshed.id, DealActionRequest(refreshed.revision))
    repeated.grid should be(refreshed.grid)
  }

  it should "enforce section review and invalidate submission eligibility on edits" in {
    assume(enabled)
    val user = session()
    val created = workflow.create(user, CreateDealRequest("Committee review", record = Some(SampleDeals.kinderMorgan)))
    intercept[IllegalArgumentException](workflow.submit(user, created.id, SubmissionRequest(created.revision, CreditRecommendation.Approve, "Too early")))
    val reviewed = workflow.reviewStops(user, created.id, StopReviewRequest(created.revision, clearChecks))
    val approved = workflow.approve(user, created.id, DealActionRequest(reviewed.revision, "Synthetic policy exception"))
    val claimed = workflow.claim(user, created.id, DealActionRequest(approved.revision))
    val evidence = Map("1.1" -> NarrativeText("Reviewed generated prose", Nil, promptHash = "synthetic", basis = NarrativeBasis.ApprovedRecord),
      "3.0" -> NarrativeText("Public business context", Nil, publicSources = List("https://www.sec.gov/example"), basis = NarrativeBasis.PublicEvidence))
    val bytes = JsonFormatter.Compact(evidence.json).getBytes("UTF-8")
    val metadata = workflow.document("generated-narrative-evidence.json", "application/json", bytes)
    val completed = workflow.complete(user, claimed, List(metadata -> bytes), "synthetic-pdf")
    completed.narratives should be(empty)
    completed.generatedNarratives should be(evidence)
    intercept[IllegalArgumentException](workflow.submit(user, completed.id, SubmissionRequest(completed.revision, CreditRecommendation.Approve, "Sections still pending")))
    val marked = WorkspaceDraft.sectionTitles.foldLeft(completed) { (deal, title) =>
      workflow.reviewSection(user, deal.id, SectionReviewRequest(deal.revision, title))
    }
    intercept[WorkspaceConflict](workflow.submit(user, marked.id, SubmissionRequest(completed.revision, CreditRecommendation.Approve, "Stale review")))
    intercept[NoSuchElementException](workflow.submit(session(), marked.id, SubmissionRequest(marked.revision, CreditRecommendation.Approve, "Wrong tenant")))
    val submitting = workflow.submit(user, marked.id, SubmissionRequest(marked.revision, CreditRecommendation.Conditional, "Subject to documented conditions"))
    submitting.stage should be(DealStage.Generating)
    val submitted = workflow.complete(user, submitting, Nil, "final-pdf")
    submitted.stage should be(DealStage.Submitted)
    submitted.submission.map(_.actor) should be(Some(user.email))
    val edited = workflow.narrative(user, submitted.id, NarrativeRequest(submitted.revision, "Executive Summary", "Updated {{borrower}} assessment", "New assessment"))
    edited.stage should be(DealStage.Review)
    edited.sectionReviews should be(empty)
    edited.submission should be(None)
    edited.memo should be(None)
    edited.generatedNarratives should be(evidence.filter((_, text) => text.basis == NarrativeBasis.PublicEvidence))
    edited.narratives("Executive Summary") should be("Updated {{borrower}} assessment")
    intercept[IllegalArgumentException](workflow.submit(user, edited.id, SubmissionRequest(edited.revision, CreditRecommendation.Approve, "Review was invalidated")))
    val publicFile = store.change(user.tenantId, edited.id, edited.revision)(_.copy(
      publicIssuer = Some(PublicIssuer(SampleDeals.kinderMorgan.cik, "KMI", "Kinder Morgan", "4922", "1231"))))
    val refreshed = workflow.refreshPublicEvidence(user, publicFile.id, DealActionRequest(publicFile.revision))
    refreshed.generatedNarratives should be(empty)
    refreshed.narratives should be(edited.narratives)
    refreshed.recommendation should be(edited.recommendation)
  }

}
