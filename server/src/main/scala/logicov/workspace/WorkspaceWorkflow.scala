package logicov.workspace

import fabric.io.{JsonFormatter, JsonParser}
import fabric.rw.*
import logicov.analysis.CreditAnalysis
import logicov.deal.{DealCorrections, DealRecord}
import logicov.grid.{GridValidation, GridValue}
import logicov.ingest.{ExtractionAssistance, ImportIssueKind, ImportReview, StatementImporter}
import logicov.model.SessionView
import logicov.memo.{NarrativeBasis, NarrativeText}
import logicov.source.{Source, Sourced}
import logicov.publiccompany.{PublicRecordEvidence, PublicRiskPrefill}

import java.security.MessageDigest
import java.time.Instant
import java.util.{Base64, HexFormat, UUID}

class WorkspaceWorkflow(val store: WorkspaceStore) {
  def now: String = Instant.now().toString
  def identifier(): String = UUID.randomUUID().toString
  def sha(bytes: Array[Byte]): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

  def document(name: String, contentType: String, bytes: Array[Byte]): WorkspaceDocument =
    WorkspaceDocument(identifier(), name, contentType, sha(bytes), bytes.length.toLong, now)

  def create(session: SessionView, request: CreateDealRequest, retained: List[(WorkspaceDocument, Array[Byte])] = Nil): WorkspaceDeal = {
    require(request.title.trim.nonEmpty && request.title.length <= 200, "Deal name required (up to 200 characters)")
    require(request.upload.isDefined != request.record.isDefined, "Provide one statement or complete deal record")
    val (grid, record, issues, files) = request.upload match {
      case Some(upload) =>
        val bytes = Base64.getDecoder.decode(upload.data)
        val result = StatementImporter.run(upload.filename, bytes, upload.options)
        val original = document(upload.filename, "application/octet-stream", bytes)
        (result.grid, Option.empty[DealRecord], result.issues, List(original -> bytes))
      case None =>
        val value = request.record.getOrElse(throw new IllegalArgumentException("Deal record required"))
        CreditAnalysis.run(value)
        require(value.grid.values.size <= 10000, "Deal record exceeds 10000 values")
        val bytes = JsonFormatter.Compact(value.json).getBytes("UTF-8")
        val original = document("original-deal.json", "application/json", bytes)
        (value.grid, Some(value), GridValidation.check(value.grid), List(original -> bytes))
    }
    val deal = WorkspaceDeal(identifier(), request.title.trim, DealStage.Review, 1, grid, record, issues,
      (files ++ retained).map(_._1), List(WorkspaceEvent(now, session.email, "Created", "Source retained; awaiting analyst review", 1)),
      importOptions = request.upload.map(_.options))
    store.create(session.tenantId, deal, (files ++ retained).map((meta, bytes) => meta.id -> bytes))
  }

  private def reason(value: String): Unit = require(value.trim.nonEmpty && value.length <= 2000, "A review reason is required (up to 2000 characters)")

  private def editable(deal: WorkspaceDeal): Unit =
    require(!Set(DealStage.Generating, DealStage.Importing, DealStage.ImportFailed, DealStage.Researching).contains(deal.stage), "Finish or retry the active operation before editing")

  private def event(deal: WorkspaceDeal, session: SessionView, action: String, detail: String): List[WorkspaceEvent] =
    deal.events :+ WorkspaceEvent(now, session.email, action, detail, deal.revision + 1)

  private def revised(deal: WorkspaceDeal): WorkspaceDeal = deal.copy(stage = DealStage.Review, approval = None, lease = None, memo = None, failure = None, progress = GenerationProgress(),
    generatedNarratives = deal.generatedNarratives.filter((_, text) => text.basis == NarrativeBasis.PublicEvidence), sectionReviews = Nil, submission = None,
    policyResults = PolicyEngine.evaluate(deal.policy, deal.record, deal.policyBasis))

  def importPreview(session: SessionView, id: String, request: ImportReviewRequest): ImportReview = {
    val before = store.get(session.tenantId, id)
    require(before.revision == request.revision, "The file changed; reload before reviewing extraction")
    editable(before)
    require(before.record.isEmpty && before.publicIssuer.isEmpty, "Layout review applies to uploaded statements before credit setup")
    val (document, bytes) = store.file(session.tenantId, id, request.documentId)
    require(!document.name.startsWith("generated-"), "Choose an original financial statement")
    StatementImporter.review(document.name, bytes, request.options.copy(entity = before.title))
      .copy(assistanceAvailable = ExtractionAssistance.configured(sys.env))
  }

  def suggestImport(session: SessionView, id: String, request: ImportReviewRequest): WorkspaceDeal = {
    require(ExtractionAssistance.configured(sys.env), "Assisted extraction is not enabled; use the manual mapping review")
    val preview = importPreview(session, id, request)
    val proposal = ExtractionAssistance.suggest(preview, request.documentId, now, sys.env)
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      require(before.record.isEmpty, "Review extraction before credit setup")
      before.copy(extractionProposal = Some(proposal), events = event(before, session, "Extraction mappings suggested",
        JsonFormatter.Compact(proposal.json)))
    }
  }

  def replaceImport(session: SessionView, id: String, request: ImportReviewRequest): WorkspaceDeal = {
    reason(request.reason)
    val preview = importPreview(session, id, request)
    require(preview.result.grid.values.nonEmpty, "The reviewed layout must extract at least one financial value")
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      require(before.record.isEmpty && before.publicIssuer.isEmpty, "Review extraction before credit setup")
      val detail = JsonFormatter.Compact(Map("reason" -> request.reason.json, "documentId" -> request.documentId.json,
        "previousGrid" -> before.grid.json, "previousOptions" -> before.importOptions.json, "options" -> preview.options.json,
        "reviewedProposal" -> before.extractionProposal.filter(p => p.documentId == request.documentId && p.sourceHash == preview.result.sha256).json).json)
      revised(before.copy(grid = preview.result.grid, issues = preview.result.issues, dispositions = Map.empty,
        importOptions = Some(preview.options), profileDraft = Nil, extractionProposal = None,
        events = event(before, session, "Statement layout reviewed", detail)))
    }
  }

  def saveProfileDraft(session: SessionView, id: String, request: ProfileDraftRequest): WorkspaceDeal = {
    require(request.entries.map(_.field).distinct.size == request.entries.size, "Duplicate profile fields")
    require(request.entries.forall(_.value.length <= 2000), "Profile fields must be at most 2000 characters")
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      require(before.record.isEmpty, "This deal already has a completed credit profile")
      revised(before.copy(profileDraft = request.entries,
        events = event(before, session, "Credit profile draft saved", "Partial inputs retained for continued review")))
    }
  }

  def borrower(session: SessionView, id: String, request: BorrowerRequest): WorkspaceDeal = {
    reason(request.reason)
    require(request.name.trim.nonEmpty && request.name.length <= 200, "Borrower legal name is required (up to 200 characters)")
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      val name = request.name.trim
      val grid = before.grid.copy(entity = name)
      revised(before.copy(title = name, grid = grid, record = before.record.map(_.copy(borrower = name, grid = grid)), stopReviews = before.stopReviews.filter(_.status == ReviewStatus.Stop),
        events = event(before, session, "Borrower name corrected", s"${before.title} -> $name. ${request.reason}")))
    }
  }

  def correct(session: SessionView, id: String, request: DealCorrectionRequest): WorkspaceDeal = {
    reason(request.correction.reason)
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      request.correction.source match {
        case Source.Upload(name, hash, location, excerpt) =>
          require(before.documents.exists(d => d.name == name && d.sha256 == hash) && location.trim.nonEmpty && excerpt.trim.nonEmpty,
            "Correction must cite a retained source document and location")
        case Source.Derived(_) => throw new IllegalArgumentException("A correction requires a source citation")
        case source => require(source.describe.trim.nonEmpty, "A source citation is required")
      }
      val correction = request.correction.copy(analyst = session.email, recordedAt = now)
      val matching = before.grid.values.filter(v => v.item == correction.item && v.period == correction.period)
      require(matching.size == 1 && matching.head.value == correction.expected, "The selected cell changed; reload before correcting")
      val record = before.record.map(r => DealCorrections(r, List(correction)))
      val grid = record.fold(before.grid.copy(values = before.grid.values.map { v =>
        if (v == matching.head) GridValue(v.item, v.period, correction.value, correction.source) else v
      }))(_.grid)
      val retainedIssues = before.issues.filterNot(i => Set(ImportIssueKind.Duplicate, ImportIssueKind.Reconciliation).contains(i.kind))
      revised(before.copy(stopReviews = before.stopReviews.filter(_.status == ReviewStatus.Stop), grid = grid, record = record, issues = retainedIssues ++ GridValidation.check(grid), dispositions = Map.empty,
        events = event(before, session, "Grid corrected", JsonFormatter.Compact(correction.json))))
    }
  }

  def resolve(session: SessionView, id: String, request: IssueResolutionRequest): WorkspaceDeal = {
    reason(request.reason)
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      require(before.issues.indices.contains(request.issue), "Review issue not found")
      revised(before.copy(dispositions = before.dispositions.updated(request.issue.toString, request.reason),
        events = event(before, session, "Issue reviewed", s"${request.issue}: ${request.reason}")))
    }
  }

  def addValue(session: SessionView, id: String, request: GridAdditionRequest): WorkspaceDeal = {
    reason(request.reason)
    require(request.citation.trim.nonEmpty && request.citation.length <= 2000, "A source page or section is required")
    require(request.value.abs <= BigDecimal("1000000000000"), "Financial amount exceeds the supported range")
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      require(before.record.isEmpty, "Add missing values before completing the credit profile; use corrections for existing values")
      require(before.grid.values.size < 10000 && before.grid.get(request.item, request.period).isEmpty, "This financial line already exists or the grid is full")
      require(request.period.start.isDefined == request.item.flow && request.period.start.forall(!_.isAfter(request.period.end)), "Select a matching balance or income/cash-flow period")
      val source = before.documents.find(d => d.id == request.documentId && !d.name.startsWith("generated-"))
        .getOrElse(throw new IllegalArgumentException("Choose a retained source document"))
      val value = GridValue(request.item, request.period, request.value, Source.Upload(source.name, source.sha256, request.citation, request.reason))
      val grid = before.grid.copy(values = before.grid.values :+ value)
      val issues = before.issues.filterNot(i => Set(ImportIssueKind.Duplicate, ImportIssueKind.Reconciliation).contains(i.kind)) ++ GridValidation.check(grid)
      revised(before.copy(grid = grid, issues = issues, dispositions = Map.empty, stopReviews = before.stopReviews.filter(_.status == ReviewStatus.Stop),
        events = event(before, session, "Sourced financial value added", JsonFormatter.Compact(request.json))))
    }
  }

  def policy(session: SessionView, id: String, request: PolicyRequest): WorkspaceDeal = {
    request.policy.validate()
    reason(request.reason)
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      revised(before.copy(policy = Some(request.policy), policyBasis = PolicyBasis.Institution, events = event(before, session, "Policy changed",
        JsonFormatter.Compact(request.json))))
    }
  }

  def attach(session: SessionView, id: String, request: DocumentRequest): WorkspaceDeal = {
    require(request.filename.nonEmpty && request.filename.length <= 180 && !request.filename.exists(c => c == '/' || c == '\\') &&
      !request.filename.startsWith("generated-") && request.filename != "." && request.filename != "..", "Invalid source filename")
    val bytes = Base64.getDecoder.decode(request.data)
    require(bytes.nonEmpty && bytes.length <= 5 * 1024 * 1024, "Source document must be between 1 byte and 5 MB")
    val metadata = document(request.filename, "application/octet-stream", bytes)
    store.change(session.tenantId, id, request.revision, List(metadata.id -> bytes)) { before =>
      editable(before)
      require(before.documents.count(d => !d.name.startsWith("generated-")) < 100, "This deal already has 100 source documents")
      revised(before.copy(stopReviews = before.stopReviews.filter(_.status == ReviewStatus.Stop), documents = before.documents :+ metadata,
        events = event(before, session, "Source attached", s"${metadata.name}; SHA-256 ${metadata.sha256}")))
    }
  }

  def setup(session: SessionView, id: String, request: CreditSetupRequest): WorkspaceDeal = {
    reason(request.reason)
    if (request.recommendation != CreditRecommendation.Pending) reason(request.recommendationBasis)
    val retained = store.get(session.tenantId, id)
    if (retained.revision != request.revision) throw new WorkspaceConflict("This deal changed. Reload it before saving.")
    val suggested = if (retained.publicIssuer.nonEmpty) PublicRiskPrefill.suggestions(store, session.tenantId, retained, request.year) else Nil
    val initial = CreditSetup.build(retained, request)
    val enriched = if (retained.publicIssuer.nonEmpty) PublicRecordEvidence.enrich(store, session.tenantId, retained, initial) else initial
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      val built = enriched
      def source(field: ProfileField, share: BigDecimal): Option[Source] = suggested.find(s => s.field == field && BigDecimal(s.value) / 100 == share)
        .map(s => Source.Derived(s.explanation + " " + s.sources.map(_.describe).mkString("; ")))
      val concentration = if (suggested.exists(s => s.field == ProfileField.ConcentrationBasis && s.value == request.concentrationBasis))
        source(ProfileField.Concentration, request.largestShare) else None
      val linked = source(ProfileField.PriceLinked, request.priceLinkedShare)
      val record = built.copy(profile = built.profile.copy(
        largestShare = concentration.fold(built.profile.largestShare)(s => Sourced(request.largestShare, s)),
        priceLinkedShare = linked.fold(built.profile.priceLinkedShare)(s => Sourced(request.priceLinkedShare, s))))
      revised(before.copy(stopReviews = before.stopReviews.filter(_.status == ReviewStatus.Stop), grid = record.grid, record = Some(record),
        recommendation = request.recommendation, recommendationBasis = request.recommendationBasis,
        events = event(before, session, "Credit profile added", JsonFormatter.Compact(request.json))))
    }
  }

  def refreshPublicEvidence(session: SessionView, id: String, request: DealActionRequest): WorkspaceDeal = {
    val retained = store.get(session.tenantId, id)
    require(retained.publicIssuer.nonEmpty, "This action requires a public-company file")
    if (retained.revision != request.revision) throw new WorkspaceConflict("This deal changed. Reload it before refreshing.")
    val record = retained.record.getOrElse(throw new IllegalArgumentException("Build the credit profile first"))
    val enriched = PublicRecordEvidence.enrich(store, session.tenantId, retained, PublicRecordEvidence.periods(record))
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      revised(before.copy(grid = enriched.grid, record = Some(enriched), generatedNarratives = Map.empty, events = event(before, session, "Filing details refreshed",
        s"Retained filing details refreshed; ${enriched.grid.values.size - before.grid.values.size} missing financial values added with source reconciliation; public drafts cleared for regeneration; analyst decisions and authored text preserved")))
    }
  }

  def clearPolicy(session: SessionView, id: String, request: DealActionRequest): WorkspaceDeal = {
    reason(request.reason)
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      revised(before.copy(policy = None, policyBasis = PolicyBasis.Unselected, events = event(before, session, "Policy removed",
        s"${request.reason}; prior policy: ${JsonFormatter.Compact(before.policy.json)}")))
    }
  }

  def baselinePolicy(session: SessionView, id: String, request: DealActionRequest): WorkspaceDeal = {
    reason(request.reason)
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      revised(before.copy(policy = None, policyBasis = PolicyBasis.GoldenSource,
        events = event(before, session, "Golden Source baseline selected", request.reason)))
    }
  }

  def judgments(session: SessionView, id: String, request: JudgmentRequest): WorkspaceDeal = {
    reason(request.reason)
    require(request.recommendation.isDefined == request.recommendationBasis.isDefined, "Provide both recommendation and rationale")
    if (request.recommendation.exists(_ != CreditRecommendation.Pending)) reason(request.recommendationBasis.getOrElse(""))
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      val record = before.record.getOrElse(throw new IllegalArgumentException("A complete sourced deal record is required for credit judgments"))
      require(request.inputs.ticker == record.inputs.ticker && request.inputs.cik == record.inputs.cik, "Borrower identity cannot be changed here")
      require(request.inputs.support == request.profile.support && request.inputs.ratingOverride == request.profile.ratingOverride &&
        request.inputs.commodityModifier == request.profile.commodityModifier, "Analyst inputs and credit profile must use the same judgments")
      require(request.inputs.customerOverTenPercent == request.profile.customerOverTenPercent &&
        request.inputs.stressScenarios == request.profile.stressScenarios && request.inputs.proForma == request.profile.proForma &&
        request.inputs.covenantIndicative == request.profile.covenant.indicative, "Analyst inputs and credit profile must agree")
      require(request.profile.largestShare.value >= 0 && request.profile.largestShare.value <= 1 &&
        request.profile.priceLinkedShare.value >= 0 && request.profile.priceLinkedShare.value <= 1, "Concentration shares must be between zero and one")
      require(request.profile.hold.forall(v => v.value > 0 && v.value <= request.profile.commitment.value), "Hold must be positive and no greater than the facility commitment")
      val updated = record.copy(inputs = request.inputs, profile = request.profile)
      val previousRating = CreditAnalysis.run(record).rating.machineGrade
      val updatedRating = CreditAnalysis.run(updated).rating.machineGrade
      val pending = if (request.overrideReviewed) None
        else if (updated.profile.ratingOverride.nonEmpty && previousRating != updatedRating)
          Some("Judgment changes affected the calculated risk rating; review the existing override before approval.")
        else record.inputs.ratingReview
      val reviewed = updated.copy(inputs = updated.inputs.copy(ratingReview = pending))
      revised(before.copy(stopReviews = before.stopReviews.filter(_.status == ReviewStatus.Stop), record = Some(reviewed),
        recommendation = request.recommendation.getOrElse(before.recommendation), recommendationBasis = request.recommendationBasis.getOrElse(before.recommendationBasis),
        events = event(before, session, "Analyst judgments changed", JsonFormatter.Compact(request.json))))
    }
  }

  def recommendation(session: SessionView, id: String, request: RecommendationRequest): WorkspaceDeal = {
    reason(request.rationale)
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      require(before.record.nonEmpty, "A complete credit record is required for a credit recommendation")
      revised(before.copy(recommendation = request.recommendation, recommendationBasis = request.rationale,
        events = event(before, session, "Credit recommendation changed", JsonFormatter.Compact(request.json))))
    }
  }

  def narrative(session: SessionView, id: String, request: NarrativeRequest): WorkspaceDeal = {
    reason(request.reason)
    require(WorkspaceDraft.sectionTitles.contains(request.section) && request.text.length <= 20000, "Invalid narrative section")
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      if (!request.reset) WorkspaceDraft.validateText(before, request.section, request.text)
      revised(before.copy(narratives = if (request.reset) before.narratives - request.section else before.narratives.updated(request.section, request.text),
        events = event(before, session, if (request.reset) "Narrative override removed" else "Narrative edited", JsonFormatter.Compact(request.json))))
    }
  }

  private def requireReviewed(deal: WorkspaceDeal): Unit = {
    require(deal.stage == DealStage.Completed && deal.memo.nonEmpty, "Generate the current memo before committee review")
    require(WorkspaceDraft.sectionTitles.forall(title => deal.sectionReviews.exists(_.section == title)), "Review every memo section before choosing a recommendation or submitting")
    StopReview.requireNoStops(deal.stopReviews)
  }

  def reviewSection(session: SessionView, id: String, request: SectionReviewRequest): WorkspaceDeal =
    store.change(session.tenantId, id, request.revision) { before =>
      require(before.stage == DealStage.Completed && before.memo.nonEmpty, "Generate the current memo before marking sections reviewed")
      require(WorkspaceDraft.sectionTitles.contains(request.section), "Unknown memo section")
      val retained = before.sectionReviews.filterNot(_.section == request.section)
      before.copy(sectionReviews = if (request.reviewed) retained :+ SectionReview(request.section, session.email, now) else retained,
        events = event(before, session, "Memo section reviewed", s"${request.section}: ${request.reviewed}"))
    }

  def submit(session: SessionView, id: String, request: SubmissionRequest): WorkspaceDeal = {
    reason(request.rationale)
    require(Set(CreditRecommendation.Approve, CreditRecommendation.Conditional, CreditRecommendation.Decline).contains(request.recommendation), "Choose Approve, Conditional or Decline")
    store.changeWithPolicy(session.tenantId, id, request.revision) { (before, settings) =>
      require(before.workspacePolicyRevision.getOrElse(0L) == settings.revision, "Workspace policy changed. Reopen the input review and regenerate before submission.")
      requireReviewed(before)
      require(before.record.nonEmpty && before.approval.nonEmpty, "A complete approved credit record is required for committee submission")
      before.copy(stage = DealStage.Generating, lease = Some(JobLease(identifier(), System.currentTimeMillis() + 15 * 60 * 1000)),
        recommendation = request.recommendation, recommendationBasis = request.rationale, failure = None, progress = GenerationProgress(),
        submission = Some(SubmissionRecord(session.email, now, request.recommendation, request.rationale)),
        events = event(before, session, "Committee submission requested", JsonFormatter.Compact(request.json)))
    }
  }

  def reopen(session: SessionView, id: String, request: DealActionRequest): WorkspaceDeal =
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      reason(request.reason)
      revised(before.copy(events = event(before, session, "Input review reopened", request.reason)))
    }

  def reviewStops(session: SessionView, id: String, request: StopReviewRequest): WorkspaceDeal = {
    StopReview.validate(request.reviews)
    store.change(session.tenantId, id, request.revision) { before =>
      editable(before)
      require(before.stopReviews.filter(_.status == ReviewStatus.Stop).forall(old =>
        request.reviews.exists(r => r.topic == old.topic && r.status != ReviewStatus.Pending && r.evidence.trim.nonEmpty)),
        "Resolve each recorded stop with evidence; it cannot be removed or changed to pending")
      revised(before.copy(stopReviews = request.reviews,
        events = event(before, session, "Required checks reviewed", JsonFormatter.Compact(request.reviews.json))))
    }
  }

  def approve(session: SessionView, id: String, request: DealActionRequest): WorkspaceDeal =
    store.changeWithPolicy(session.tenantId, id, request.revision) { (before, settings) =>
      require(Set(DealStage.Review, DealStage.Failed, DealStage.Approved).contains(before.stage), "This revision is not awaiting approval")
      require(request.reason.length <= 2000, "Approval explanation exceeds 2000 characters")
      require(before.record.forall(_.inputs.ratingReview.isEmpty), "Review the existing rating override after the financial correction before approval")
      require(before.grid.values.nonEmpty, "An empty grid cannot be approved")
      before.publicIssuer.flatMap(_.methodologyIssue).foreach(issue => throw new IllegalArgumentException(issue))
      require(before.publicIssuer.isEmpty || before.record.nonEmpty, "Complete the sourced credit profile before approving a public-company memo")
      require(before.issues.indices.forall(i => before.dispositions.contains(i.toString)), "Review and document every extraction issue before approval")
      StopReview.requireNoStops(before.stopReviews)
      val policy = if (settings.revision == 0) before.policy else settings.policy
      val basis = if (policy.nonEmpty) PolicyBasis.Institution else PolicyBasis.GoldenSource
      val results = PolicyEngine.evaluate(policy, before.record, basis)
      if (results.exists(r => !Set(PolicyStatus.Pass, PolicyStatus.NotApplicable).contains(r.status))) reason(request.reason)
      before.copy(stage = DealStage.Approved, approval = Some(ApprovalRecord(session.email, now, before.revision, request.reason)),
        policy = policy, policyBasis = basis, workspacePolicyRevision = Some(settings.revision), policyResults = results, failure = None, lease = None,
        events = event(before, session, "Approved", s"Approved revision ${before.revision}. Policy exception: ${request.reason}"))
    }

  def claim(session: SessionView, id: String, request: DealActionRequest): WorkspaceDeal =
    store.changeWithPolicy(session.tenantId, id, request.revision) { (before, settings) =>
      require(before.workspacePolicyRevision.getOrElse(0L) == settings.revision, "Workspace policy changed. Review and approve the inputs again before generation.")
      StopReview.requireNoStops(before.stopReviews)
      require(before.approval.nonEmpty, "Analyst approval is required before generation")
      require(before.stage == DealStage.Approved || before.stage == DealStage.Failed ||
        (before.stage == DealStage.Generating && before.lease.exists(_.expiresAt < System.currentTimeMillis())), "Generation is already active or this revision is complete")
      before.copy(stage = DealStage.Generating, lease = Some(JobLease(identifier(), System.currentTimeMillis() + 15 * 60 * 1000)),
        failure = None, progress = GenerationProgress(), events = event(before, session, "Generation started", "Approved snapshot claimed for memo generation"))
    }

  def generationProgress(session: SessionView, claimed: WorkspaceDeal, progress: GenerationProgress): WorkspaceDeal =
    store.change(session.tenantId, claimed.id, claimed.revision) { current =>
      require(current.stage == DealStage.Generating && current.lease == claimed.lease, "Generation lease changed")
      current.copy(progress = progress)
    }

  def complete(session: SessionView, claimed: WorkspaceDeal, files: List[(WorkspaceDocument, Array[Byte])], pdf: String): WorkspaceDeal =
    store.change(session.tenantId, claimed.id, claimed.revision, files.map((m, bytes) => m.id -> bytes)) { current =>
      require(current.stage == DealStage.Generating && current.lease == claimed.lease, "Generation lease changed")
      current.copy(stage = if (current.submission.nonEmpty) DealStage.Submitted else DealStage.Completed, lease = None, memo = Some(pdf), generatedNarratives = files.find(_._1.name == "generated-narrative-evidence.json").fold(current.generatedNarratives)(f => JsonParser(new String(f._2, "UTF-8")).as[Map[String, NarrativeText]]), documents = current.documents ++ files.map(_._1),
        events = event(current, session, "Memo generated", s"PDF $pdf; approved revision ${current.approval.map(_.revision).getOrElse(0L)}"))
    }

  def fail(session: SessionView, claimed: WorkspaceDeal, failure: MemoFailure = MemoFailure.Generic): Unit = {
    store.change(session.tenantId, claimed.id, claimed.revision) { current =>
      require(current.lease == claimed.lease, "Generation lease changed")
      current.copy(stage = DealStage.Failed, lease = None, failure = Some(failure.explanation),
        events = event(current, session, "Generation failed", s"${failure.toString}: approved snapshot retained for retry"))
    }
    ()
  }
}
