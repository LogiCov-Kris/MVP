package logicov.workspace

import fabric.rw.*

case class SyndicateView(id: String, revision: Long, closedAt: Option[String], lead: Boolean,
                         members: List[SyndicateMember], history: List[WorkspaceEvent], borrower: String, leadBank: String) derives RW
