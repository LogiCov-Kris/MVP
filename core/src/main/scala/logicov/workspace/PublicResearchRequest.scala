package logicov.workspace

import fabric.rw.*

case class PublicResearchRequest(revision: Long, peers: List[String] = Nil) derives RW
