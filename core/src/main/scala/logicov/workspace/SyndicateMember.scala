package logicov.workspace

import fabric.rw.*

case class SyndicateMember(workspaceId: String, bankName: String, role: SyndicateRole, accepted: Boolean) derives RW
