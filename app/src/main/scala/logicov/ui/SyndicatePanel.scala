package logicov.ui

import everyui.component.{Component, Container, Select, TextInput}
import everyui.layout.VerticalLayout
import logicov.workspace.*
import org.scalajs.dom
import reactify.*

class SyndicatePanel(width: () => Double, deal: WorkspaceDeal) extends Container {
  layout @= Some(VerticalLayout(16.0))
  size.width := width()
  private val inner = () => width() - 48.0
  private val working = Var(false)
  private val status = WorkspaceStyle.paragraph("Loading syndicate membership...", inner)
  private var dirty = false
  private var openingRole = Option.empty[Select]
  def flush(after: () => Unit): Unit = {
    val role = openingRole.flatMap(input => SyndicateRole.values.lift(input.selected() - 1))
    if (!working() && dirty && current.isEmpty && role.exists(_.leads)) {
      role.foreach(selected => send("create", SyndicateRequest(role = selected), after))
    } else if (canLeave) after()
  }
  def canLeave: Boolean = !working() && (!dirty || dom.window.confirm("Discard unassigned syndicate changes? Roles change only when you apply them."))
  private var current = Option.empty[SyndicateView]
  private var workspace = ""
  private val content = WorkspaceStyle.card(width, status)
  children @= Vector(content)
  def processing: Boolean = working()
  private def field(label: String, value: String = ""): TextInput = {
    val input = new TextInput(label)
    input.value @= value
    input.size.width := inner()
    input.readOnly := working()
    input.value.attach(_ => dirty = true)
    input
  }
  private def rolePicker(value: SyndicateRole): Select = {
    val input = new Select("Select the bank's role" :: SyndicateRole.values.toList.map(_.label))
    input.selected @= value.ordinal + 1
    input.size.height @= 46.0
    input.size.width := inner()
    input.node.el.querySelector("select").setAttribute("aria-label", "Bank role for this deal")
    Val(working()).attach(value => input.node.el.querySelector("select").asInstanceOf[dom.html.Select].disabled = value)
    input.selected.attach(_ => dirty = true)
    input
  }
  private def button(label: String)(action: => Unit): Component = {
    val value = WorkspaceStyle.button(label, () => action)
    value.enabled := !working()
    value
  }
  private def send(action: String, request: SyndicateRequest, after: () => Unit = () => ()): Unit = {
    working @= true
    status.content @= "Saving syndicate changes..."
    ApiClient.syndicateAction(deal.id, action, request) {
      case Left(message) => working @= false; status.content @= message; status.node.el.scrollIntoView()
      case Right(value) => working @= false; current = Some(value); render(); after()
    }
  }
  private def render(): Unit = {
    openingRole = None
    status.content @= "Your workspace's role applies to this deal only. Shared membership does not share financials, source files or internal underwriting notes."
    val base = Vector[Component](WorkspaceStyle.text("Syndicate and bank role", 20.0, bold = true), status,
      WorkspaceStyle.paragraph(s"Your workspace code: $workspace", inner, 12.0))
    current match {
      case None =>
        val roles = rolePicker(SyndicateRole.LeadArranger)
        roles.selected @= 0
        openingRole = Some(roles)
        content.children @= base ++ Vector(
          WorkspaceStyle.paragraph("Lead Arranger originates and structures the deal. Agent administers it after closing. Participant buys a share. A Lead can also act as Agent. Choosing a Lead role saves when you leave this section or open the deal below. Agents and Participants join through a Lead invitation. For a bilateral deal, leave syndicate setup unused.", inner), roles,
          button("Open syndicated deal") {
            SyndicateRole.values.lift(roles.selected() - 1) match {
              case Some(role) if role.leads => send("create", SyndicateRequest(role = role))
              case Some(_) => status.content @= "Give your workspace code to the Lead Arranger. They assign your role and invite this workspace; accept the invitation below."
              case None => status.content @= "Select your bank's role for this deal."
            }
          })
        ApiClient.syndicateInvitations {
          case Left(message) => status.content @= message
          case Right(invitations) => content.children @= content.children() ++ invitations.flatMap { invite =>
            val assignedRole = invite.members.find(_.workspaceId == workspace).map(_.role).getOrElse(SyndicateRole.Participant)
            val assigned = assignedRole.label
            val selectedRole = rolePicker(assignedRole)
            Vector(WorkspaceStyle.paragraph(s"Invitation: ${invite.borrower}\nLead: ${invite.leadBank}\nYour role assigned by the Lead: $assigned", inner), selectedRole,
              button("Join " + invite.borrower) {
                SyndicateRole.values.lift(selectedRole.selected() - 1) match {
                  case Some(role) if role != assignedRole => status.content @= "Ask the Lead Arranger to update your assigned role before joining with a different role."
                  case Some(role) =>
                    if (dom.window.confirm(s"Link this credit file (${deal.title}) to ${invite.borrower}, led by ${invite.leadBank}, as $assigned?"))
                      send("join", SyndicateRequest(revision = invite.revision, syndicateId = invite.id, role = role))
                  case None => status.content @= "Select your bank's role for this deal."
                }
              })
          }.toVector
        }
      case Some(value) =>
        val state = WorkspaceStyle.paragraph(value.closedAt.fold("Open: the Lead Arranger manages membership and roles.")(at => s"Closed on ${at.take(10)}. Membership and roles are locked."), inner)
        val members = value.members.map { member =>
          WorkspaceStyle.paragraph(s"${member.bankName}: ${member.role.label} · ${if (member.accepted) "Joined" else "Invitation pending"}", inner)
        }
        val controls = if (value.lead && value.closedAt.isEmpty) {
          val code = field("Bank workspace code")
          val name = field("Bank name")
          val role = rolePicker(SyndicateRole.Participant)
          val reason = field("Reason for membership or role change")
          val existing = value.members.map { member => button("Edit role: " + member.bankName) {
            code.value @= member.workspaceId; name.value @= member.bankName; role.selected @= member.role.ordinal + 1
          }}
          Vector[Component](WorkspaceStyle.paragraph("Ask the other bank for its workspace code shown on this screen. Invitations appear in that workspace; no email is sent. Only this Lead workspace can change roles, and only before closing.", inner)) ++
            existing ++ Vector[Component](code, name, role, reason,
              button("Assign role and invite bank") {
                SyndicateRole.values.lift(role.selected() - 1) match {
                  case Some(selected) => send("role", SyndicateRequest(value.revision, value.id, code.value().trim, name.value(), selected, reason.value()))
                  case None => status.content @= "Select the bank's role for this deal."
                }
              },
              button("Cancel pending invitation") {
                send("cancel", SyndicateRequest(value.revision, value.id, code.value().trim, name.value(), reason = reason.value()))
              }, button("Close syndicated deal") {
                if (dom.window.confirm("Close this syndicated deal? All invitations must be accepted. Membership and roles will be locked permanently."))
                  send("close", SyndicateRequest(value.revision, value.id, reason = reason.value()))
              })
        } else Vector.empty
        content.children @= base ++ Vector(state) ++ members ++ controls ++
          Vector(WorkspaceStyle.text("Membership history", 17.0, bold = true)) ++ value.history.map(event =>
            WorkspaceStyle.paragraph(s"${event.at.take(10)} · ${event.action}\n${event.actor}: ${event.detail}", inner, 12.0))
    }
    dirty = false
  }
  ApiClient.session {
    case Right(Some(session)) =>
      workspace = session.tenantId
      ApiClient.syndicate(deal.id) {
        case Left(message) => status.content @= message
        case Right(value) => current = value; render()
      }
    case Right(None) => status.content @= "Sign in to view syndicate membership."
    case Left(message) => status.content @= message
  }
}
