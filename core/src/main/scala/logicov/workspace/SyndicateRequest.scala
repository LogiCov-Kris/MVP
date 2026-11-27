package logicov.workspace

import fabric.rw.*

case class SyndicateRequest(revision: Long = 0, syndicateId: String = "", workspaceId: String = "",
                            bankName: String = "", role: SyndicateRole = SyndicateRole.Participant,
                            reason: String = "") derives RW
