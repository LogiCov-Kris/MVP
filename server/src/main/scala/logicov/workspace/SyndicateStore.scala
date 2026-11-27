package logicov.workspace

import logicov.model.SessionView

import java.sql.{Connection, ResultSet}
import java.time.Instant
import java.util.UUID
import scala.collection.mutable.ListBuffer

class SyndicateStore(database: WorkspaceDatabase, deals: WorkspaceStore) {
  private def execute(connection: Connection, sql: String, values: String*): Int = {
    val statement = connection.prepareStatement(sql)
    try { values.zipWithIndex.foreach((value, i) => statement.setString(i + 1, value)); statement.executeUpdate() }
    finally statement.close()
  }
  private def lock(connection: Connection, id: String): Unit = {
    val statement = connection.prepareStatement("SELECT pg_advisory_xact_lock(1845249095, hashtext(?))")
    try { statement.setString(1, id); statement.execute() } finally statement.close()
  }
  private def query[A](connection: Connection, sql: String, values: List[String])(read: ResultSet => A): A = {
    val statement = connection.prepareStatement(sql)
    try {
      values.zipWithIndex.foreach((value, i) => statement.setString(i + 1, value))
      val rows = statement.executeQuery()
      try read(rows) finally rows.close()
    } finally statement.close()
  }
  private def view(connection: Connection, session: SessionView, id: String): SyndicateView = {
    val state = query(connection, "SELECT revision,closed_at,lead_tenant,borrower,lead_bank FROM syndicates WHERE id=?", List(id)) { rows =>
      if (!rows.next()) throw new NoSuchElementException("Syndicated deal not found or not invited")
      (rows.getLong(1), Option(rows.getString(2)), rows.getString(3) == session.tenantId, rows.getString(4), rows.getString(5))
    }
    val members = query(connection, "SELECT tenant_id,bank_name,role,deal_id FROM syndicate_members WHERE syndicate_id=? ORDER BY bank_name", List(id)) { rows =>
      val found = ListBuffer.empty[SyndicateMember]
      while (rows.next()) found += SyndicateMember(rows.getString(1), rows.getString(2), SyndicateRole.valueOf(rows.getString(3)), rows.getString(4) != null)
      found.toList
    }
    val history = query(connection, "SELECT at,actor,action,detail,revision FROM syndicate_events WHERE syndicate_id=? ORDER BY at::timestamptz,id", List(id)) { rows =>
      val found = ListBuffer.empty[WorkspaceEvent]
      while (rows.next()) found += WorkspaceEvent(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4), rows.getLong(5))
      found.toList
    }
    SyndicateView(id, state._1, state._2, state._3, members, history, state._4, state._5)
  }
  private def audit(connection: Connection, session: SessionView, id: String, revision: Long, action: String, detail: String): Unit = {
    val inserted = execute(connection, "INSERT INTO syndicate_events(id,actor_tenant,syndicate_id,lead_tenant,revision,actor,at,action,detail) SELECT ?,?,?,lead_tenant,CAST(? AS bigint),?,?,?,? FROM syndicates WHERE id=?",
      UUID.randomUUID().toString, session.tenantId, id, revision.toString, session.email, Instant.now().toString, action, detail, id)
    require(inserted == 1, "Syndicate audit event could not be saved")
  }
  def current(session: SessionView, deal: String): Option[SyndicateView] = {
    deals.get(session.tenantId, deal)
    database.tenant(session.tenantId) { connection =>
      query(connection, "SELECT syndicate_id FROM syndicate_members WHERE tenant_id=? AND deal_id=?", List(session.tenantId, deal)) { rows =>
        if (rows.next()) Some(view(connection, session, rows.getString(1))) else None
      }
    }
  }
  def invitations(session: SessionView): List[SyndicateView] = database.tenant(session.tenantId) { connection =>
    val ids = query(connection, "SELECT syndicate_id FROM syndicate_members WHERE tenant_id=? AND deal_id IS NULL", List(session.tenantId)) { rows =>
      val found = ListBuffer.empty[String]
      while (rows.next()) found += rows.getString(1)
      found.toList
    }
    ids.map(view(connection, session, _)).filter(_.closedAt.isEmpty)
  }
  def create(session: SessionView, deal: String, request: SyndicateRequest): SyndicateView = {
    val credit = deals.get(session.tenantId, deal)
    require(request.role.leads, "An Agent or Participant joins through an invitation from the Lead Arranger")
    database.tenant(session.tenantId) { connection =>
      lock(connection, s"${session.tenantId}:$deal")
      val id = UUID.randomUUID().toString
      execute(connection, "INSERT INTO syndicates(id,lead_tenant,borrower,lead_bank) VALUES (?,?,?,?)", id, session.tenantId, credit.title, session.tenantName)
      execute(connection, "INSERT INTO syndicate_members(syndicate_id,lead_tenant,tenant_id,bank_name,role,deal_id) VALUES (?,?,?,?,?,?)",
        id, session.tenantId, session.tenantId, session.tenantName, request.role.toString, deal)
      audit(connection, session, id, 1, "Syndicate opened", request.role.label)
      view(connection, session, id)
    }
  }
  def join(session: SessionView, deal: String, request: SyndicateRequest): SyndicateView = {
    deals.get(session.tenantId, deal)
    database.tenant(session.tenantId) { connection =>
      lock(connection, request.syndicateId)
      val before = view(connection, session, request.syndicateId)
      require(before.closedAt.isEmpty, "This deal has closed; membership and roles are locked")
      if (before.revision != request.revision) throw new WorkspaceConflict("Syndicate changed; reload before joining")
      require(before.members.exists(m => m.workspaceId == session.tenantId && !m.accepted), "A pending invitation for this workspace is required")
      require(before.members.exists(m => m.workspaceId == session.tenantId && m.role == request.role), "Your selected role must match the Lead assignment; ask the Lead to change it before joining")
      require(execute(connection, "UPDATE syndicate_members SET deal_id=? WHERE syndicate_id=? AND tenant_id=? AND deal_id IS NULL",
        deal, request.syndicateId, session.tenantId) == 1, "Invitation already accepted")
      audit(connection, session, before.id, before.revision, "Invitation accepted", "Linked workspace credit file")
      view(connection, session, before.id)
    }
  }
  def change(session: SessionView, deal: String, request: SyndicateRequest, close: Boolean, cancel: Boolean = false): SyndicateView = {
    deals.get(session.tenantId, deal)
    require(request.reason.trim.nonEmpty && request.reason.length <= 2000, "Explain this syndicate change")
    database.tenant(session.tenantId) { connection =>
      lock(connection, request.syndicateId)
      val before = view(connection, session, request.syndicateId)
      require(before.lead, "Only the Lead Arranger can change roles or close the deal")
      val linked = query(connection, "SELECT 1 FROM syndicate_members WHERE syndicate_id=? AND tenant_id=? AND deal_id=?",
        List(before.id, session.tenantId, deal))(_.next())
      require(linked, "Use the credit file linked to this syndicate")
      require(before.closedAt.isEmpty, "This deal has closed; membership and roles are locked")
      if (before.revision != request.revision) throw new WorkspaceConflict("Syndicate changed; reload before saving")
      if (close) {
        require(before.members.forall(_.accepted), "All invited banks must accept before closing")
        execute(connection, "UPDATE syndicates SET closed_at=?,revision=revision+1 WHERE id=?", Instant.now().toString, before.id)
      } else if (cancel) {
        require(execute(connection, "DELETE FROM syndicate_members WHERE syndicate_id=? AND tenant_id=? AND deal_id IS NULL",
          before.id, request.workspaceId) == 1, "Only a pending invitation can be cancelled")
        execute(connection, "UPDATE syndicates SET revision=revision+1 WHERE id=?", before.id)
      } else {
        require(request.workspaceId.nonEmpty && request.workspaceId.length <= 128, "Enter the invited bank's workspace code")
        require(request.bankName.trim.nonEmpty && request.bankName.length <= 200, "Enter the bank name")
        require((request.workspaceId == session.tenantId) == request.role.leads, "The originating Lead remains responsible; choose Agent or Participant for another bank")
        execute(connection, "INSERT INTO syndicate_members(syndicate_id,lead_tenant,tenant_id,bank_name,role) VALUES (?,?,?,?,?) ON CONFLICT(syndicate_id,tenant_id) DO UPDATE SET bank_name=EXCLUDED.bank_name,role=EXCLUDED.role",
          before.id, session.tenantId, request.workspaceId, request.bankName.trim, request.role.toString)
        execute(connection, "UPDATE syndicates SET revision=revision+1 WHERE id=?", before.id)
      }
      audit(connection, session, before.id, before.revision + 1, if (close) "Deal closed" else if (cancel) "Invitation cancelled" else "Syndicate role assigned",
        (if (close) "" else s"${request.bankName}: ${request.role.label}. ") + request.reason.trim)
      view(connection, session, before.id)
    }
  }
}
