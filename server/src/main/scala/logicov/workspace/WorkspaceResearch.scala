package logicov.workspace

import logicov.edgar.EdgarClient
import logicov.model.SessionView
import logicov.publiccompany.{PublicRecordEvidence, PublicResearch}

class WorkspaceResearch(workflow: WorkspaceWorkflow) {
  def begin(session: SessionView, id: String, request: PublicResearchRequest): WorkspaceDeal = {
    require(request.peers.size <= 5 && request.peers.forall(_.matches("[A-Z0-9.-]{1,10}")), "Choose up to five peer tickers")
    require(WorkspaceNarratives.configured(sys.env) != NarrativeMode.Disabled, "Public research requires the configured public narrative provider")
    workflow.store.change(session.tenantId, id, request.revision) { before =>
      require(before.publicIssuer.nonEmpty && before.record.nonEmpty, "Save the public credit profile before enriching research")
      require(Set(DealStage.Review, DealStage.Approved, DealStage.Completed, DealStage.Failed).contains(before.stage) ||
        (before.stage == DealStage.Researching && before.lease.exists(_.expiresAt < System.currentTimeMillis())), "Research or another operation is already active")
      before.copy(stage = DealStage.Researching, lease = Some(JobLease(workflow.identifier(), System.currentTimeMillis() + 15 * 60 * 1000)), failure = None,
        events = before.events :+ WorkspaceEvent(workflow.now, session.email, "Public research started", "Retaining leadership and comparator evidence", before.revision + 1))
    }
  }

  def complete(session: SessionView, claimed: WorkspaceDeal, request: PublicResearchRequest): WorkspaceDeal = {
    val existing = claimed.record.getOrElse(throw new IllegalArgumentException("Credit profile required"))
    val record = PublicRecordEvidence.enrich(workflow.store, session.tenantId, claimed, existing)
    val result = PublicResearch.fetch(record, request.peers, new EdgarClient(sys.env.getOrElse("EDGAR_USER_AGENT",
      throw new IllegalStateException("SEC contact is not configured"))))
    val files = result.sources.filterNot((name, _, bytes) => claimed.documents.exists(d => d.name == name && d.sha256 == workflow.sha(bytes)))
      .map((name, contentType, bytes) => workflow.document(name, contentType, bytes) -> bytes)
    workflow.store.change(session.tenantId, claimed.id, claimed.revision, files.map((meta, bytes) => meta.id -> bytes)) { before =>
      require(before.stage == DealStage.Researching && before.lease == claimed.lease, "Public research lease changed")
      before.copy(stage = DealStage.Review, grid = result.record.grid, record = Some(result.record), documents = before.documents ++ files.map(_._1),
        approval = None, memo = None, generatedNarratives = Map.empty, sectionReviews = Nil, submission = None, lease = None, failure = None,
        events = before.events :+ WorkspaceEvent(workflow.now, session.email, "Public research completed",
          s"${result.record.officers.size} sourced officers; ${result.record.peers.size} public comparators. Analyst text and recommendation preserved; review refreshed evidence before generation.", before.revision + 1))
    }
  }

  def fail(session: SessionView, claimed: WorkspaceDeal): WorkspaceDeal = workflow.store.change(session.tenantId, claimed.id, claimed.revision) { before =>
    require(before.stage == DealStage.Researching && before.lease == claimed.lease, "Public research lease changed")
    before.copy(stage = DealStage.Review, lease = None, failure = Some("Public research did not complete. Existing data and analyst work are retained. Retry public research; contact support if it continues."),
      events = before.events :+ WorkspaceEvent(workflow.now, session.email, "Public research failed", "No partial research was applied", before.revision + 1))
  }
}
