package logicov.ui

import everyui.component.{Column, Component, Container, Row, Select, TextInput}
import everyui.layout.{HorizontalLayout, VerticalLayout}
import logicov.analysis.{CovenantKind, FacilityAction}
import logicov.rating.Support
import logicov.workspace.*
import org.scalajs.dom
import reactify.*

import scala.util.Try

class CreditSetupPanel(width: () => Double, deal: WorkspaceDeal, busy: () => Boolean, changed: () => Unit,
                       submit: CreditSetupRequest => Unit, upload: DocumentRequest => Unit,
                       error: String => Unit, draftSaved: WorkspaceDeal => Unit, reloadSaved: () => Unit) extends Container {
  layout @= Some(VerticalLayout(18.0))
  size.width := width()
  private var revision = deal.revision
  private var initialized = false
  private var saving = false
  private val saveFailure = Var(false)
  private var timer = 0
  private var queued = Option.empty[() => Unit]
  private var lastSaved = List.empty[ProfileEntry]
  private val draftStatus = WorkspaceStyle.text("Draft saves automatically", 13.0, muted = true)
  def processing: Boolean = saving
  def unsaved: Boolean = entries != lastSaved
  private def entries: List[ProfileEntry] = (fields.toList.map((key, input) => ProfileEntry(key, input.value())) ++
    selections.toList.map((key, input) => ProfileEntry(key, input.selected().toString)) ++
    sources.lift(source.selected()).map(document => ProfileEntry(ProfileField.DocumentId, document.id))).sortBy(_.field.ordinal)
  private def edited(): Unit = if (initialized) {
    changed()
    draftStatus.content @= "Unsaved changes"
    dom.window.clearTimeout(timer)
    timer = dom.window.setTimeout(() => if (node.el.isConnected && !saving) flush(() => ()), 1000)
  }
  def flush(after: () => Unit): Unit = {
    dom.window.clearTimeout(timer)
    if (saving) queued = Some(after)
    else if (!unsaved) after()
    else {
      saving = true
      val snapshot = entries
      draftStatus.content @= "Saving draft..."
      ApiClient.action(deal.id, "profile-draft", ProfileDraftRequest(revision, snapshot)) {
        case Right(updated) =>
          saving = false
          saveFailure @= false
          revision = updated.revision
          lastSaved = snapshot
          draftSaved(updated)
          val next = queued.getOrElse(after)
          queued = None
          if (unsaved) flush(next)
          else { draftStatus.content @= "Draft saved"; next() }
        case Left(message) =>
          saving = false
          queued = None
          saveFailure @= true
          draftStatus.content @= "Draft not saved. Your entries are still here. Retry Save profile draft."
          error(message)
      }
    }
  }
  private val inner = () => width() - 48.0
  private val suggestions = ProfilePrefill.suggestions(deal)
  private val initialValues = suggestions.map(s => s.field -> s.value).toMap ++ deal.profileDraft.map(e => e.field -> e.value) ++ ProfilePrefill.recorded(deal)
  private var fields = Map.empty[ProfileField, TextInput]
  private var selections = Map.empty[ProfileField, Select]
  private def field(key: ProfileField, label: String, value: String = ""): TextInput = {
    val input = new TextInput(label)
    input.value @= initialValues.getOrElse(key, value)
    fields += key -> input
    input.size.width := inner()
    input.readOnly := busy()
    input.value.attach(_ => edited())
    input
  }
  private def select(key: ProfileField, label: String, values: List[String], index: Int = 0): Select = {
    val input = new Select(values)
    input.selected @= initialValues.get(key).flatMap(_.toIntOption).filter(i => i >= 0 && i < values.size).getOrElse(index)
    selections += key -> input
    input.size.width := inner()
    input.size.height @= 46.0
    input.node.el.querySelector("select").setAttribute("aria-label", label)
    Val(busy()).attach(v => input.node.el.querySelector("select").asInstanceOf[dom.html.Select].disabled = v)
    input.selected.attach(_ => edited())
    input
  }
  private val retained = deal.documents.filterNot(_.name.startsWith("generated-"))
  private val sources = retained.filterNot(d => d.name.toLowerCase.endsWith(".json"))
  private def sourceLabel(document: WorkspaceDocument): String = {
    if (document.name.startsWith("sec-")) {
      val filing = if (document.name.toLowerCase.contains("10-k")) "Annual SEC filing" else if (document.name.toLowerCase.contains("10-q")) "Quarterly SEC filing" else "SEC filing"
      val period = "-(\\d{4})(\\d{2})(\\d{2})\\.".r.findFirstMatchIn(document.name).map(m => s"${m.group(1)}-${m.group(2)}-${m.group(3)}")
      s"$filing · ${period.getOrElse(document.name.stripPrefix("sec-").take(20))}"
    } else document.name
  }
  private val source = select(ProfileField.Document, "Credit profile source", sources.map(sourceLabel))
  private val previousDocument = initialValues.get(ProfileField.DocumentId).orElse(
    initialValues.get(ProfileField.Document).flatMap(_.toIntOption).flatMap(retained.lift).map(_.id))
  source.selected @= previousDocument.fold(0)(id => sources.indexWhere(_.id == id))
  private val citation = field(ProfileField.Citation, "Source location (optional)")
  private val identifier = field(ProfileField.Identifier, "Borrower reference", deal.publicIssuer.fold("")(_.ticker))
  private val year = field(ProfileField.Year, "Latest fiscal year", deal.grid.values.filter(_.period.label.startsWith("FY")).map(_.period.end.getYear).maxOption
    .orElse(deal.grid.values.map(_.period.end.getYear).maxOption).fold("")(_.toString))
  private val ebitda = field(ProfileField.Ebitda, "Three annual EBITDA amounts, oldest first (USD millions)")
  private val facilityKind = field(ProfileField.FacilityKind, "Facility type")
  private val action = select(ProfileField.Action, "Facility action", FacilityAction.values.toList.map(_.label))
  private val maturity = field(ProfileField.Maturity, "Maturity date or stated target")
  private val agent = field(ProfileField.Agent, "Administrative agent or direct lender")
  private val commitment = field(ProfileField.Commitment, "Facility commitment (USD millions)")
  private val hold = field(ProfileField.Hold, "Your bank's Hold (USD millions, optional)")
  private val availability = field(ProfileField.Availability, "Undrawn availability (USD millions)")
  private val covenant = select(ProfileField.Covenant, "Covenant type", List("Select the facility covenant", "Maximum net leverage", "Maximum debt to capitalization"))
  private val threshold = field(ProfileField.Threshold, "Covenant threshold (multiple or fraction)")
  private val concentration = field(ProfileField.Concentration, "Largest concentration (%)")
  private val basis = field(ProfileField.ConcentrationBasis, "What the largest concentration measures")
  private val linked = field(ProfileField.PriceLinked, "Commodity-price-linked share (%)")
  private val customer = select(ProfileField.Customer, "Customer concentration", List("No customer above 10%", "Customer above 10%"))
  private val support = select(ProfileField.Support, "Ownership support", Support.values.toList.map(_.label), Support.values.indexOf(Support.Neutral))
  private val supportBasis = field(ProfileField.SupportBasis, "Ownership support rationale")
  private val reason = field(ProfileField.Reason, "Additional underwriting notes (optional)")
  private val recommendation = select(ProfileField.Recommendation, "Credit recommendation", CreditRecommendation.values.toList.map(_.label), deal.recommendation.ordinal)
  private val recommendationBasis = field(ProfileField.RecommendationBasis, "Recommendation rationale", deal.recommendationBasis)
  private val attach = WorkspaceStyle.button("Attach supporting document", () => {
    val picker = dom.document.createElement("input").asInstanceOf[dom.html.Input]
    picker.`type` = "file"
    picker.accept = ".pdf,.csv,.xls,.xlsx,.txt,.md,.json"
    picker.onchange = _ => if (picker.files.length == 1) {
      val file = picker.files(0)
      if (file.size > 5 * 1024 * 1024) error("Supporting documents must be 5 MB or smaller.")
      else {
        val reader = new dom.FileReader()
        reader.onerror = _ => error("The supporting document could not be read.")
        reader.onload = _ => flush(() => upload(DocumentRequest(revision, file.name, reader.result.toString.split(",", 2).last)))
        reader.readAsDataURL(file)
      }
    }
    picker.click()
  })
  attach.enabled := !busy()
  private def validate(): Boolean = {
    var problems = List.empty[(ProfileField, String)]
    def problem(key: ProfileField, message: String): Unit = problems = problems :+ (key -> message)
    val required = List(ProfileField.Identifier -> "Borrower reference", ProfileField.FacilityKind -> "Facility type",
      ProfileField.Maturity -> "Maturity", ProfileField.Agent -> "Administrative agent or lender",
      ProfileField.ConcentrationBasis -> "What the largest concentration measures",
      ProfileField.SupportBasis -> "Ownership support rationale")
    required.foreach { (key, label) => if (fields(key).value().trim.isEmpty) problem(key, s"$label is required.") }
    if (recommendation.selected() != CreditRecommendation.Pending.ordinal && recommendationBasis.value().trim.isEmpty)
      problem(ProfileField.RecommendationBasis, "Explain the credit recommendation.")
    if (!identifier.value().matches("[A-Za-z0-9.-]{1,20}")) problem(ProfileField.Identifier, "Borrower reference must contain 1 to 20 letters, numbers, periods or hyphens.")
    if (!year.value().toIntOption.exists(y => y >= 1902 && y <= 2100)) problem(ProfileField.Year, "Latest fiscal year: enter a year such as 2025.")
    def number(key: ProfileField, label: String, valid: BigDecimal => Boolean, hint: String): Unit =
      if (!Try(BigDecimal(fields(key).value().trim.replace(",", ""))).toOption.exists(valid)) problem(key, s"$label: $hint")
    number(ProfileField.Commitment, "Facility commitment", _ > 0, "enter a positive amount in USD millions.")
    if (hold.value().trim.nonEmpty) number(ProfileField.Hold, "Bank hold", v => v > 0 && Try(BigDecimal(commitment.value().replace(",", ""))).toOption.exists(v <= _), "enter a positive amount no greater than the facility commitment.")
    number(ProfileField.Availability, "Undrawn availability", _ >= 0, "enter zero or a positive amount in USD millions.")
    if (Try(BigDecimal(availability.value().replace(",", "")) > BigDecimal(commitment.value().replace(",", ""))).getOrElse(false))
      problem(ProfileField.Availability, "Undrawn availability cannot exceed the commitment.")
    number(ProfileField.Threshold, "Covenant threshold", v => v > 0 && (covenant.selected() != 2 || v < 1), "enter a multiple such as 4.0, or a capitalization fraction such as 0.65.")
    number(ProfileField.Concentration, "Largest concentration", v => v >= 0 && v <= 100, "enter a percentage from 0 to 100.")
    number(ProfileField.PriceLinked, "Commodity-price-linked share", v => v >= 0 && v <= 100, "enter a percentage from 0 to 100.")
    if (!Try(ebitda.value().split(",").toList.map(v => BigDecimal(v.trim))).toOption.exists(v => v.size == 3 && v.forall(_ > 0)))
      problem(ProfileField.Ebitda, "Annual EBITDA: enter three positive amounts separated by commas, oldest year first. Zero or negative EBITDA requires methodology review.")
    if (covenant.selected() <= 0) problem(ProfileField.Covenant, "Select the actual facility covenant.")
    if (sources.lift(source.selected()).isEmpty) problem(ProfileField.Document, "Select a source document or attach the facility terms.")
    fields.foreach { (key, input) => input.node.el.querySelector("input").setAttribute("aria-invalid", problems.exists(_._1 == key).toString) }
    if (problems.nonEmpty) {
      error("Please complete these fields:\n" + problems.map(_._2).distinct.mkString("\n"))
      problems.headOption.flatMap(p => fields.get(p._1)).foreach { input =>
        dom.window.setTimeout(() => { input.node.el.scrollIntoView(); input.node.el.querySelector("input").asInstanceOf[dom.html.Input].focus() }, 100)
      }
    }
    problems.isEmpty
  }
  private val save = WorkspaceStyle.button("Build credit analysis", () => {
    if (validate()) flush(() => {
      def amount(input: TextInput): BigDecimal = BigDecimal(input.value().trim.replace(",", ""))
      sources.lift(source.selected()).foreach { document => submit(CreditSetupRequest(revision, identifier.value(), year.value().toInt, facilityKind.value(), FacilityAction.values(action.selected()),
        maturity.value(), agent.value(), amount(commitment), amount(availability), CovenantKind.values(covenant.selected() - 1),
        amount(threshold), ebitda.value().split(",").toList.map(s => BigDecimal(s.trim)), amount(concentration) / 100,
        amount(linked) / 100, basis.value(), Support.values(support.selected()), supportBasis.value(), customer.selected() == 1,
        document.id, Option(citation.value().trim).filter(_.nonEmpty).getOrElse("Retained source document; facility terms confirmed in underwriting"),
        Option(reason.value().trim).filter(_.nonEmpty).getOrElse("Credit profile confirmed by the analyst"),
        Option(hold.value().trim).filter(_.nonEmpty).map(v => BigDecimal(v.replace(",", ""))),
        CreditRecommendation.values(recommendation.selected()), recommendationBasis.value())) }
    })
  }, primary = true)
  save.enabled := !busy() && deal.publicIssuer.flatMap(_.methodologyIssue).isEmpty
  private val draft = WorkspaceStyle.button("Save profile draft", () => flush(() => ()))
  draft.enabled := !busy()
  private val disclosurePanel = Column(12.0)(WorkspaceStyle.paragraph("Loading disclosed facility terms...", inner))
  if (deal.publicIssuer.nonEmpty) ApiClient.creditDisclosures(deal.id) {
    case Left(message) => disclosurePanel.children @= Vector(WorkspaceStyle.paragraph(message, inner))
    case Right(disclosures) =>
      val withCovenant = disclosures.filter(_.suggestions.exists(_.field == ProfileField.Covenant))
      val initialDisclosure = if (disclosures.size == 1) disclosures.headOption else if (withCovenant.size == 1) withCovenant.headOption else None
      if (initialDisclosure.nonEmpty && deal.profileDraft.isEmpty && deal.record.isEmpty && !unsaved) {
        initialized = false
        val disclosure = initialDisclosure.toList.head
        disclosure.suggestions.foreach { entry =>
          fields.get(entry.field).filter(_.value().trim.isEmpty).foreach(_.value @= entry.value)
          if (entry.field == ProfileField.Covenant && covenant.selected() == 0) entry.value.toIntOption.foreach(v => covenant.selected @= v + 1)
        }
        if (citation.value().trim.isEmpty) {
          source.selected @= sources.indexWhere(_.id == disclosure.documentId)
          citation.value @= "Credit agreement disclosure in " + disclosure.documentName
        }
        lastSaved = entries
        initialized = true
      }
      disclosurePanel.children @= (if (disclosures.isEmpty)
      Vector(WorkspaceStyle.paragraph("No unambiguous facility terms were identified in the latest retained filing. Review the source documents and enter the supported terms below.", inner))
    else disclosures.map { disclosure =>
      val use = WorkspaceStyle.button("Use these disclosed terms", () => {
        List(ProfileField.FacilityKind, ProfileField.Maturity, ProfileField.Agent, ProfileField.Commitment, ProfileField.Availability, ProfileField.Threshold)
          .foreach(key => fields.get(key).foreach(_.value @= ""))
        covenant.selected @= 0
        disclosure.suggestions.foreach { entry =>
          fields.get(entry.field).foreach(_.value @= entry.value)
          selections.get(entry.field).foreach(input => entry.value.toIntOption.foreach(v => input.selected @= (if (entry.field == ProfileField.Covenant) v + 1 else v)))
        }
        source.selected @= sources.indexWhere(_.id == disclosure.documentId)
        citation.value @= "Credit agreement disclosure in " + disclosure.documentName
        edited()
      })
      use.enabled := !busy()
      val expanded = Var(false)
      val excerpt = WorkspaceStyle.paragraph(disclosure.excerpt, inner, 13.0)
      val toggle = WorkspaceStyle.button("Show filing excerpt", () => expanded @= !expanded())
      expanded.attach(value => toggle.node.el.setAttribute("aria-expanded", value.toString))
      val values = disclosure.suggestions.map(entry => entry.field -> entry.value).toMap
      val covenantName = values.get(ProfileField.Covenant).map {
        case "0" => "Maximum net leverage"
        case "1" => "Maximum debt to capitalization"
        case _ => "Review filing definition"
      }.getOrElse("Not identified; review the filing")
      val rows = List("Facility" -> values.getOrElse(ProfileField.FacilityKind, "Not identified"),
        "Administrative agent" -> values.getOrElse(ProfileField.Agent, "Not identified"),
        "Commitment (USD millions)" -> values.getOrElse(ProfileField.Commitment, "Not identified"),
        "Available (USD millions)" -> values.getOrElse(ProfileField.Availability, "Not identified"),
        "Maturity" -> values.getOrElse(ProfileField.Maturity, "Not identified"),
        "Covenant" -> covenantName, "Threshold" -> values.getOrElse(ProfileField.Threshold, "Not identified"))
      val sourceTitle = WorkspaceStyle.paragraph("Retained filing: " + sourceLabel(sources.find(_.id == disclosure.documentId).getOrElse(
        WorkspaceDocument(disclosure.documentId, disclosure.documentName, "", "", 0L, ""))), inner, 13.0)
      val table = new TermsTablePanel(inner, rows)
      val panel = Column(10.0)()
      panel.children := Vector(sourceTitle, table, toggle) ++ (if (expanded()) Vector(excerpt) else Vector.empty) ++ Vector(use)
      panel

    }.toVector)
  } else disclosurePanel.children @= Vector(WorkspaceStyle.paragraph("Attach and cite the facility document below. SEC disclosures are available for public-company imports.", inner))
  private val riskEvidence = Column(10.0)(WorkspaceStyle.paragraph("Checking retained annual disclosures for concentration and commodity exposure...", inner, 12.0))
  if (deal.publicIssuer.nonEmpty) ApiClient.riskPrefill(deal.id) {
    case Left(message) => riskEvidence.children @= Vector(WorkspaceStyle.paragraph("Source suggestions are unavailable: " + message + " Enter supported values or retry by reopening the review.", inner, 12.0))
    case Right(found) =>
      if (!unsaved) {
        initialized = false
        found.filterNot(s => deal.profileDraft.exists(_.field == s.field)).foreach { suggestion =>
          fields.get(suggestion.field).filter(_.value().trim.isEmpty).foreach(_.value @= suggestion.value)
        }
        lastSaved = entries
        initialized = true
      }
      riskEvidence.children @= (if (found.isEmpty) Vector(WorkspaceStyle.paragraph("No supported concentration or commodity-exposure figures were identified. Enter a sourced judgment; missing figures are not assumed to be zero.", inner, 12.0))
        else found.filterNot(_.field == ProfileField.ConcentrationBasis).map { suggestion =>
          val use = WorkspaceStyle.button("Use " + (if (suggestion.field == ProfileField.Concentration) "disclosed concentration" else "commodity exposure suggestion"), () => {
            fields.get(suggestion.field).foreach(_.value @= suggestion.value)
            if (suggestion.field == ProfileField.Concentration) found.find(_.field == ProfileField.ConcentrationBasis).foreach(v => basis.value @= v.value)
          })
          use.enabled := !busy()
          val expanded = Var(false)
          val toggle = WorkspaceStyle.button("View supporting disclosure", () => expanded @= !expanded())
          expanded.attach(value => toggle.node.el.setAttribute("aria-expanded", value.toString))
          val explanation = if (suggestion.field == ProfileField.Concentration)
            "Source-supported concentration. Confirm that the measure above is appropriate for the credit review."
          else "Source-supported commodity exposure. Hedging does not remove industry exposure."
          val panel = Column(8.0)()
          panel.children := Vector(WorkspaceStyle.paragraph(suggestion.value + "% · " + explanation, inner, 13.0), toggle) ++
            (if (expanded()) Vector(WorkspaceStyle.paragraph(suggestion.explanation + "\n" + suggestion.sources.map(_.describe).mkString("\n"), inner, 12.0)) else Vector.empty) ++ Vector(use)
          panel
        }.toVector)
  } else riskEvidence.children @= Vector.empty
  private val derived = suggestions.filter(_.field == ProfileField.Ebitda).map(s => WorkspaceStyle.paragraph(s.explanation + "\n" + s.sources.map(_.describe).mkString("\n"), inner, 12.0))
  private val earningsExpanded = Var(derived.isEmpty)
  private val earningsToggle = WorkspaceStyle.button("Review or adjust EBITDA basis", () => earningsExpanded @= !earningsExpanded())
  private val earningsSummary = WorkspaceStyle.paragraph(s"Annual EBITDA (USD millions), oldest year first: ${ebitda.value()}. Confirm the basis before using covenant or rating results.", inner)
  private val earningsDetails = Vector[Component](identifier, year, ebitda) ++ derived
  private val earnings = WorkspaceStyle.card(width, WorkspaceStyle.text("Financial Analysis: EBITDA basis", 18.0, bold = true), earningsSummary, earningsToggle)
  private val earningsHeader = earnings.children()
  earnings.children := earningsHeader ++ (if (earningsExpanded()) earningsDetails else Vector.empty)
  private val reloadDraft = WorkspaceStyle.button("Reload saved draft", () => {
    if (saving) error("Wait for the current save to finish before reloading.")
    else if (dom.window.confirm("Discard local draft entries and reload the latest saved version?")) reloadSaved()
  })
  reloadDraft.enabled := !busy()
  private val tools = Row(12.0)(draft, attach)
  tools.layout := Some(if (inner() < 480.0) VerticalLayout(8.0) else HorizontalLayout(12.0))
  private val disclosures = WorkspaceStyle.card(width, WorkspaceStyle.text("Disclosed facility terms", 18.0, bold = true),
    WorkspaceStyle.paragraph("Choose the facility your bank is joining. Its disclosed terms populate the fields below; your bank's Hold is entered separately.", inner), disclosurePanel)
  private val reviewHeader = WorkspaceStyle.card(width, WorkspaceStyle.text("Credit review", 20.0, bold = true),
      WorkspaceStyle.paragraph(deal.publicIssuer.flatMap(_.methodologyIssue).getOrElse(if (deal.record.isEmpty && deal.publicIssuer.nonEmpty)
        "Financials are imported, but this file does not yet have a saved credit profile. Choose the disclosed facility below and confirm the source-prefilled terms and risk inputs. This one-time setup creates the memo; afterward Financials continues directly to Memo Review. Your draft saves automatically."
        else "Review the financial basis and facility terms. Your draft saves automatically; building analysis remains an explicit action."), inner),
      tools, draftStatus)
  private val reviewHeaderContents = reviewHeader.children()
  reviewHeader.children := reviewHeaderContents ++ (if (saveFailure()) Vector(reloadDraft) else Vector.empty)
  children @= Vector(
    reviewHeader,
    disclosures,
    WorkspaceStyle.card(width, WorkspaceStyle.text("Loan Structure and Pricing", 18.0, bold = true), facilityKind, action, maturity, agent, commitment, hold, availability, covenant, threshold,
      WorkspaceStyle.paragraph("Use the actual facility covenant: 4.0 means 4.0x net leverage; 0.65 means 65% debt to capitalization. Other covenant definitions require review and must not be substituted.", inner, 12.0)),
    earnings,
    WorkspaceStyle.card(width, WorkspaceStyle.text("Key Risk Factors and Mitigants", 18.0, bold = true),
      WorkspaceStyle.paragraph("Largest concentration is the share of revenue or activity represented by the largest segment, geography or customer. State which measure and period you used. Commodity-price-linked share measures earnings exposed to commodity prices; it does not mean a single commodity.", inner, 12.0),
      concentration, basis, linked, riskEvidence, customer, support, supportBasis),
    WorkspaceStyle.card(width, WorkspaceStyle.text("Recommendation", 18.0, bold = true),
      WorkspaceStyle.paragraph("This recommendation and rationale appear in the memo. Input approval and committee submission are separate steps.", inner), recommendation, recommendationBasis),
    WorkspaceStyle.card(width, (Vector[Component](WorkspaceStyle.text("Reporting Documentation", 18.0, bold = true),
      WorkspaceStyle.paragraph("Open retained reports in a separate tab or attach supporting documentation. Source locations and additional notes are optional; selecting disclosed terms retains the filing reference.", inner, 12.0)) ++
      sources.map { document =>
        WorkspaceStyle.button(sourceLabel(document), () => dom.window.open(s"/api/deals/${deal.id}/files/${document.id}", "_blank", "noopener,noreferrer"))
      } ++ Vector(source, citation, reason, save))*))
  lastSaved = entries
  initialized = true
  dom.window.addEventListener("beforeunload", (event: dom.Event) => {
    if (node.el.isConnected && unsaved) {
      event.preventDefault()
      event.asInstanceOf[dom.BeforeUnloadEvent].returnValue = "Draft changes are still being saved."
    }
  })
}
