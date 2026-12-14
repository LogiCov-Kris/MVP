package logicov.ui

import everyui.component.{Button, Column, Component, Container, Row, Select, TextInput, TextView}
import everyui.component.types.{Semantics, WhiteSpace}
import everyui.layout.{HorizontalLayout, VerticalLayout}
import everyui.theme.Theme
import fabric.io.JsonParser
import fabric.rw.*
import logicov.analysis.{CovenantKind, CreditAnalysis, StressScenario}
import logicov.deal.DealRecord
import logicov.grid.{GridCorrection, LineItem}
import logicov.memo.Format
import logicov.rating.Support
import logicov.source.Sourced
import logicov.workspace.*
import org.scalajs.dom
import reactify.*

import scala.util.Try

class DealPanel(width: () => Double, initial: WorkspaceDeal, back: () => Unit, initialSection: String = "Financials") extends Container {
  layout @= Some(VerticalLayout(20.0))
  size.width := width()
  private var deal = initial
  private var tab = initialSection
  private var dirty = false
  private var memoScroll = 0.0
  private var editingProfile = false
  private var editingJudgments = false
  private var underwritingSave = Option.empty[(() => Unit) => Unit]
  private var syndicatePanel = Option.empty[SyndicatePanel]
  private var creditPanel = Option.empty[CreditSetupPanel]
  private var reviewPanel = Option.empty[MemoReviewPanel]
  private var importPanel = Option.empty[ImportReviewPanel]
  private val busy = Var(false)
  private val message = Var("")
  private val saved = Var(false)
  private val inner = () => width() - 48.0
  private val content = Column(18.0)()
  private val status = TextView.bound(message(), 13.0, Theme.danger())
  status.size.width := width()
  status.color := (if (busy()) Theme.muted() else if (saved()) WorkspaceStyle.Teal else Theme.danger())
  status.node.el.setAttribute("role", "status")
  status.node.el.setAttribute("aria-live", "polite")
  status.node.el.setAttribute("id", "deal-feedback")
  status.node.el.setAttribute("tabindex", "-1")
  private def focusMessage(): Unit = {
    dom.window.setTimeout(() => {
      status.node.el.scrollIntoView()
      status.node.el.asInstanceOf[dom.html.Element].focus()
    }, 50)
  }
  message.attach { value => if (value.nonEmpty) focusMessage() }
  private val heading = WorkspaceStyle.text(deal.title, 28.0, bold = true)
  heading.size.width := width()
  heading.whiteSpace @= WhiteSpace.Normal
  heading.wrapAnywhere @= true
  heading.semantics @= Semantics.heading(1)
  private val state = WorkspaceStyle.paragraph("", width, 13.0)
  private val toolbar = Row(10.0)(WorkspaceStyle.button("Back to deals", () => leave(() => back())),
    WorkspaceStyle.button("Reload", () => leave(() => reload())))
  private val tabs = Row(8.0)()
  toolbar.layout := Some(if (width() < 280.0) VerticalLayout(8.0) else HorizontalLayout(10.0))
  private val tabNames = List("Overview", "Financials", "Underwriting", "Memo", "Syndicate", "History")
  private val mobileTabs = new Select(tabNames)
  mobileTabs.size.width := width()
  mobileTabs.size.height @= 46.0
  mobileTabs.node.el.querySelector("select").setAttribute("aria-label", "Review section")
  mobileTabs.selected.attach { index =>
    val selected = tabNames(index)
    if (selected != tab) {
      leave(() => { dirty = false; tab = selected; render() })
      if (selected != tab) mobileTabs.selected @= tabNames.indexOf(tab)
    }
  }

  def processing: Boolean = busy() || reviewPanel.exists(_.processing) || creditPanel.exists(_.processing) || syndicatePanel.exists(_.processing) || importPanel.exists(_.processing)
  def canLeave: Boolean = !processing && reviewPanel.forall(_.canLeave) && syndicatePanel.forall(_.canLeave) && (!(dirty || creditPanel.exists(_.unsaved)) || dom.window.confirm("Discard your unsaved changes?"))
  def leave(after: () => Unit): Unit = if (syndicatePanel.nonEmpty && !processing) {
    syndicatePanel.foreach(_.flush(after))
  } else creditPanel match {
    case Some(panel) if !busy() => panel.flush(() => { dirty = false; message @= ""; after() })
    case None if !processing && dirty && underwritingSave.nonEmpty => underwritingSave.foreach(_(after))
    case _ =>
      if (processing) { saved @= false; message @= "A save is still in progress. Your entries are retained; please wait for it to finish before changing sections." }
      else if (canLeave) after()
  }
  private def editable: Boolean = !Set(DealStage.Generating, DealStage.Importing, DealStage.ImportFailed, DealStage.Researching).contains(deal.stage)
  private def field(label: String, value: String = ""): TextInput = {
    val input = new TextInput(label)
    input.value @= value
    input.size.width := inner()
    input.readOnly := busy() || !editable
    input.value.attach(_ => dirty = true)
    input
  }
  private def select(label: String, values: List[String], index: Int = 0, track: Boolean = true): Select = {
    val input = new Select(values)
    input.selected @= index
    input.size.width := inner()
    input.size.height @= 46.0
    input.node.el.querySelector("select").setAttribute("aria-label", label)
    Val(busy() || !editable).attach(value => input.node.el.querySelector("select").asInstanceOf[dom.html.Select].disabled = value)
    if (track) input.selected.attach(_ => dirty = true)
    input
  }
  private def action(label: String)(run: => Unit): Button = {
    val button = WorkspaceStyle.button(label, () => run, primary = true)
    button.enabled := !busy() && editable
    button
  }
  private def save[A: RW](route: String, value: A, after: () => Unit = () => ()): Unit = {
    busy @= true
    saved @= false
    message @= "Saving changes..."
    ApiClient.action(deal.id, route, value) {
      case Right(updated) => busy @= false; dirty = false; deal = updated; saved @= true; message @= "Changes saved."; render(); after()
      case Left(error) => busy @= false; message @= error
    }
  }
  private def reload(): Unit = {
    saved @= false
    message @= ""
    busy @= true
    ApiClient.deal(deal.id) {
      case Right(updated) => busy @= false; dirty = false; deal = updated; render()
      case Left(error) => busy @= false; message @= error
    }
  }
  private def download(document: WorkspaceDocument): Unit = {
    val link = dom.document.createElement("a").asInstanceOf[dom.html.Anchor]
    link.href = s"/api/deals/${deal.id}/files/${document.id}"
    link.download = document.name
    link.click()
  }
  private def render(): Unit = {
    children := (Vector(toolbar, heading, state) ++ (if (width() < 700.0) Vector(mobileTabs) else Vector(tabs))) ++
      (if (message().nonEmpty) Vector(status) else Vector.empty) ++ Vector(content)
    heading.content @= deal.title
    state.content @= s"${WorkspaceStyle.stageLabel(deal.stage)} · Revision ${deal.revision} · ${deal.grid.values.size} cited values · ${deal.issues.indices.count(i => !deal.dispositions.contains(i.toString))} open review items"
    mobileTabs.selected @= tabNames.indexOf(tab)
    tabs.children @= tabNames.map { name =>
      val button = WorkspaceStyle.button(name, () => leave(() => { dirty = false; tab = name; render() }), primary = name == tab)
      button.enabled := !busy()
      button
    }.toVector
    reviewPanel = None
    importPanel = None
    creditPanel = None
    underwritingSave = None
    syndicatePanel = None
    content.children @= (if (deal.stage == DealStage.Researching) Vector(WorkspaceStyle.card(width,
      WorkspaceStyle.text("Retrieving public research", 22.0, bold = true),
      WorkspaceStyle.paragraph("Retrieving leadership disclosures and comparable-company evidence. Your saved work is retained. You can return later while this runs.", inner),
      WorkspaceStyle.button("Retry interrupted research", () => save("public-research", PublicResearchRequest(deal.revision)))))
    else if (Set(DealStage.Importing, DealStage.ImportFailed).contains(deal.stage)) importProgress() else tab match {
      case "Overview" => overview()
      case "Financials" => financials()
      case "Underwriting" => judgments()
      case "Memo" => memo()
      case "Syndicate" =>
        val panel = new SyndicatePanel(width, deal)
        syndicatePanel = Some(panel)
        Vector(panel)
      case _ => history()
    })
    if (Set(DealStage.Generating, DealStage.Importing, DealStage.Researching).contains(deal.stage)) dom.window.setTimeout(() => {
      if (node.el.isConnected && Set(DealStage.Generating, DealStage.Importing, DealStage.Researching).contains(deal.stage) && !busy() && !dirty) reload()
    }, 3000)
  }

  private def importProgress(): Vector[Component] = {
    val retry = WorkspaceStyle.button("Retry SEC import", () => save("public-retry", DealActionRequest(deal.revision, "Retry SEC retrieval")))
    retry.enabled := !busy() && (deal.stage == DealStage.ImportFailed || deal.lease.exists(_.expiresAt < System.currentTimeMillis()))
    Vector(WorkspaceStyle.card(width,
      WorkspaceStyle.text(WorkspaceStyle.stageLabel(deal.stage), 22.0, bold = true),
      WorkspaceStyle.paragraph(deal.failure.getOrElse("Retrieving SEC filings and reported financial facts. This import is saved; you can return from the portfolio. No financial values or credit terms are invented."), inner), retry))
  }

  private def overview(): Vector[Component] = {
    val unresolved = deal.issues.indices.count(i => !deal.dispositions.contains(i.toString))
    def step(title: String, detail: String, destination: String, label: String): Component = {
      WorkspaceStyle.card(width, WorkspaceStyle.text(title, 18.0, bold = true),
        WorkspaceStyle.paragraph(detail, inner), WorkspaceStyle.button(label, () => {
          if (canLeave) { dirty = false; tab = destination; render() }
        }))
    }
    Vector(
      WorkspaceStyle.card(width, WorkspaceStyle.text("Your review at a glance", 20.0, bold = true),
        WorkspaceStyle.paragraph(if (deal.record.nonEmpty) "Review the financials, then approve the inputs and prepare your memo. Underwriting is available for optional changes to the saved terms and judgments."
          else "Work through the financials, document your judgment, then approve the inputs for your memo. You can revisit any section before approval.", inner)),
      step("1. Financials and sources", s"${deal.grid.values.size} cited values · $unresolved extraction issues awaiting review. Inspect source evidence and record corrections here.", "Financials", "Review financials"),
      step(if (deal.record.isEmpty) "2. Credit judgment" else "Underwriting changes (optional)", if (deal.record.isEmpty) "Complete the credit profile before generating a full credit memo." else "Inspect saved facility terms and judgments, or open an editor when changes are needed.", "Underwriting", "Review judgments"),
      step("3. Approval and memo", "Review any remaining blockers, approve the financial inputs, then generate your draft. Bank-side screening is handled outside this underwriting workflow.", "Memo", "Review and prepare memo"),
      step("Review history", "See saved changes, evidence and approvals for this deal.", "History", "View history"))
  }

  private def financials(): Vector[Component] = {
    val extraction = new ImportReviewPanel(width, deal, () => busy(), () => dirty = true,
      (route, request) => save(route, request), error => message @= error)
    importPanel = Some(extraction)
    val borrower = field("Borrower legal name", deal.title)
    val identityReason = field("Reason for borrower name correction")
    val identity = WorkspaceStyle.card(width, WorkspaceStyle.text("Borrower details", 20.0, bold = true), borrower, identityReason,
      action("Save borrower name") { save("identity", BorrowerRequest(deal.revision, borrower.value(), identityReason.value())) })
    val detail = WorkspaceStyle.card(width, WorkspaceStyle.text("Inspect a value", 17.0, bold = true),
      WorkspaceStyle.paragraph("Select a financial line to see its citation or record a correction.", inner))
    def label(i: Int): String = deal.grid.values(i).item.toString.replaceAll("([a-z])([A-Z])", "$1 $2")
    val statements = new FinancialStatementsPanel(inner, deal.grid, index => {
      if (canLeave) {
        dirty = false
        val cell = deal.grid.values(index)
        val amount = field("Corrected amount (USD millions)", cell.value.toString)
        val reason = field("Reason for correction")
        detail.children @= Vector(WorkspaceStyle.text(s"${label(index)} · ${cell.period.label}", 17.0, bold = true),
          WorkspaceStyle.paragraph(cell.source.describe, inner, 13.0), amount, reason,
          action("Save correction") {
            Try(BigDecimal(amount.value())).toOption match {
              case None => message @= "Enter a valid amount."
              case Some(value) => save("corrections", DealCorrectionRequest(deal.revision,
                GridCorrection(cell.item, cell.period, cell.value, value, cell.source, reason.value(), "", "")))
            }
          })
        dom.window.setTimeout(() => detail.node.el.scrollIntoView(), 50)
      }
    })
    val issues = deal.issues.zipWithIndex.map { (issue, index) =>
      val reason = field("Review explanation", deal.dispositions.getOrElse(index.toString, ""))
      WorkspaceStyle.card(width, WorkspaceStyle.text(s"${if (deal.dispositions.contains(index.toString)) "Reviewed" else "Needs review"}: ${issue.kind}", 16.0, bold = true),
        WorkspaceStyle.paragraph(s"${issue.location}\n${issue.message}", inner), reason,
        action("Record issue review") { save("issues", IssueResolutionRequest(deal.revision, index, reason.value())) })
    }
    val sources = deal.documents.filterNot(_.name.startsWith("generated-")).map { doc =>
      WorkspaceStyle.button(s"Download ${doc.name}", () => download(doc))
    }
    Vector(WorkspaceStyle.card(width, WorkspaceStyle.text("Financial statements", 20.0, bold = true),
      WorkspaceStyle.paragraph("USD millions. Periods appear side by side within each statement. Select an amount to inspect its source or record a correction. Scroll a table horizontally to see additional periods. Missing values are not treated as zero.", inner),
      statements), detail,
      WorkspaceStyle.button(if (deal.record.nonEmpty) "Continue to memo review" else "Continue to credit review",
        () => leave(() => { tab = if (deal.record.nonEmpty) "Memo" else "Underwriting"; render() }), primary = true),
      WorkspaceStyle.card(width, (Vector(WorkspaceStyle.text("Source documents", 18.0, bold = true)) ++ sources)*),
      extraction, new MissingFinancialPanel(width, deal, () => busy(), r => save("financial-values", r), error => message @= error), identity) ++ issues
  }

  private def judgments(): Vector[Component] = deal.record.filter(_ => !editingProfile) match {
    case None =>
      val panel = new CreditSetupPanel(width, deal, () => busy(), () => dirty = true,
        request => { editingProfile = false; tab = "Memo"; save("profile", request) }, request => save("documents", request), error => message @= error,
        updated => { deal = updated; dirty = false; state.content @= s"${WorkspaceStyle.stageLabel(deal.stage)} · Revision ${deal.revision} · ${deal.grid.values.size} cited values" }, () => reload())
      creditPanel = Some(panel)
      Vector(panel)
    case Some(record) =>
      if (!editingJudgments) return underwritingSummary(record)
      val analysis = CreditAnalysis.run(record)
      val covenantLabel = record.profile.covenant.kind match {
        case CovenantKind.MaxNetLeverage => "Maximum net leverage"
        case CovenantKind.MaxDebtToCapitalization => "Maximum debt to capitalization"
      }
      def covenantValue(value: BigDecimal): String = record.profile.covenant.kind match {
        case CovenantKind.MaxNetLeverage => s"${value.setScale(2, BigDecimal.RoundingMode.HALF_UP)}x"
        case CovenantKind.MaxDebtToCapitalization => s"${(value * 100).setScale(2, BigDecimal.RoundingMode.HALF_UP)}%"
      }
      val support = select("Ownership support", Support.values.toList.map(_.label), Support.values.indexOf(record.inputs.support))
      val basis = field("Ownership support rationale", record.inputs.supportBasis)
      val concentration = field("Largest concentration (%)", (record.profile.largestShare.value * 100).toString)
      val linked = field("Commodity-price-linked share (%)", (record.profile.priceLinkedShare.value * 100).toString)
      val customer = select("Customer above 10%", List("No customer above 10%", "Customer above 10%"), if (record.inputs.customerOverTenPercent) 1 else 0)
      val reason = field("Reason for judgment changes")
      val ratingReview = select("Rating override review", List("Keep existing review status", "Existing override reviewed and confirmed"))
      val shock = field("Additional EBITDA reduction (%)")
      val equityShock = field("Additional book-equity reduction (%)", "0")
      val recommendation = select("Credit recommendation", CreditRecommendation.values.toList.map(_.label), CreditRecommendation.values.indexOf(deal.recommendation))
      val rationale = field("Recommendation rationale", deal.recommendationBasis)
      def saveUnderwriting(scenarios: List[StressScenario], after: () => Unit): Unit = {
        val selected = Support.values(support.selected())
        val decision = CreditRecommendation.values(recommendation.selected())
        saved @= false
        def invalid(input: TextInput, detail: String): Unit = {
          message @= detail + " Your entries are still here. Correct the highlighted field to save and continue."
          val element = input.node.el.querySelector("input").asInstanceOf[dom.html.Input]
          element.setAttribute("aria-invalid", "true")
          element.setAttribute("aria-describedby", "deal-feedback")
          element.style.outline = "2px solid #b91c1c"
          focusMessage()
        }
        List(concentration, linked, rationale).foreach { input =>
          val element = input.node.el.querySelector("input").asInstanceOf[dom.html.Input]
          element.removeAttribute("aria-invalid")
          element.removeAttribute("aria-describedby")
          element.style.outline = ""
        }
        if (decision != CreditRecommendation.Pending && rationale.value().trim.isEmpty) invalid(rationale, "Explain the credit recommendation before saving.")
        else Try((BigDecimal(concentration.value()) / 100, BigDecimal(linked.value()) / 100)).toOption match {
          case None =>
            val input = if (Try(BigDecimal(concentration.value())).isFailure) concentration else linked
            invalid(input, s"${if (input == concentration) "Largest concentration" else "Commodity-price-linked share"}: enter a percentage from 0 to 100.")
          case Some((largest, _)) if largest < 0 || largest > 1 => invalid(concentration, "Largest concentration must be between 0% and 100%.")
          case Some((_, priceLinked)) if priceLinked < 0 || priceLinked > 1 => invalid(linked, "Commodity-price-linked share must be between 0% and 100%.")
          case Some((largest, priceLinked)) =>
            val above = customer.selected() == 1
            val note = Option(reason.value().trim).filter(_.nonEmpty).getOrElse("Underwriting inputs confirmed")
            save("judgments", JudgmentRequest(deal.revision, record.inputs.copy(support = selected, supportBasis = basis.value(),
              customerOverTenPercent = above, stressScenarios = scenarios, ratingReview = if (ratingReview.selected() == 1) None else record.inputs.ratingReview),
              record.profile.copy(support = selected, customerOverTenPercent = above, stressScenarios = scenarios,
                largestShare = Sourced(largest, record.profile.largestShare.source), priceLinkedShare = Sourced(priceLinked, record.profile.priceLinkedShare.source)),
              note, overrideReviewed = ratingReview.selected() == 1, recommendation = Some(decision), recommendationBasis = Some(rationale.value())), after)
        }
      }
      underwritingSave = Some(after => saveUnderwriting(record.inputs.stressScenarios, after))
      Vector(WorkspaceStyle.button("Return to underwriting summary", () => leave(() => { editingJudgments = false; render() })),
        WorkspaceStyle.card(width, WorkspaceStyle.text("Credit analysis", 20.0, bold = true),
        WorkspaceStyle.paragraph(s"Final risk rating: ${analysis.rating.grade.label} (Calculated: ${analysis.rating.machineGrade.label})\nNet leverage: ${analysis.ratios.netLeverage.setScale(2, BigDecimal.RoundingMode.HALF_UP)}x\nEBITDA: ${analysis.ratios.ebitda} million\nActual covenant: $covenantLabel\nCovenant result: ${covenantValue(analysis.covenant.actual)} against ${covenantValue(analysis.covenant.threshold)}", inner, muted = false),
        WorkspaceStyle.button("Edit facility, Hold and earnings basis", () => leave(() => { editingProfile = true; render() })),
        WorkspaceStyle.button("Bank role and syndicate", () => leave(() => { tab = "Syndicate"; render() }))),
        WorkspaceStyle.card(width, WorkspaceStyle.text("Key Risk Factors and Mitigants", 20.0, bold = true),
          WorkspaceStyle.paragraph("Changes recalculate the analysis and require a new approval.", inner), support, basis, concentration, linked, customer, ratingReview, reason,
          action("Save judgments") { saveUnderwriting(record.inputs.stressScenarios, () => ()) }), WorkspaceStyle.card(width, WorkspaceStyle.text("Sensitivity scenarios", 20.0, bold = true),
            WorkspaceStyle.paragraph("Standard EBITDA reductions of 20%, 30% and 40% are included. Add an institution-specific reduction below. Tests use the facility's actual covenant.", inner),
            WorkspaceStyle.paragraph("For debt-to-capitalization, equity means the covenant's book-equity basis. Add an explicit equity shock to model losses or impairments. An EBITDA decline does not automatically change book equity or market capitalization.", inner),
            shock, equityShock, action("Add sensitivity") {
              Try((BigDecimal(shock.value()), BigDecimal(equityShock.value()))).toOption.filter((v, e) => v > 0 && v <= 100 && e >= 0 && e <= 100) match {
                case None => message @= "Enter an EBITDA reduction above 0% and up to 100%, and an equity reduction from 0% to 100%."
                case Some((value, equity)) =>
                  val balance = record.grid.get(LineItem.TotalEquity, record.periods.latest).map(_.value)
                  if (equity > 0 && !balance.exists(_ > 0)) { message @= "A positive sourced book-equity balance is required for an equity shock." }
                  else {
                  val scenarios = record.inputs.stressScenarios :+ StressScenario(s"EBITDA -$value%; book equity -$equity%", ebitdaChange = -value / 100,
                    equityChange = -balance.getOrElse(BigDecimal(0)) * equity / 100)
                  saveUnderwriting(scenarios, () => ())
                  }
              }
            }), WorkspaceStyle.card(width, WorkspaceStyle.text("Recommendation", 20.0, bold = true),
              WorkspaceStyle.paragraph("Save the recommendation and rationale to include in the draft memo. Committee submission still requires review of every memo section.", inner),
              recommendation, rationale, action("Save recommendation") {
                saveUnderwriting(record.inputs.stressScenarios, () => ())
              }), WorkspaceStyle.button("Continue to memo review", () => leave(() => { tab = "Memo"; render() }), primary = true)) ++
        (if (deal.publicIssuer.nonEmpty) Vector(action("Refresh retained filing details") {
          leave(() => save("public-evidence", DealActionRequest(deal.revision)))
        }) else Vector.empty)

  }

  private def underwritingSummary(record: DealRecord): Vector[Component] = {
    val analysis = CreditAnalysis.run(record)
    val profile = record.profile
    val covenant = profile.covenant.kind match {
      case CovenantKind.MaxNetLeverage => s"Maximum net leverage: ${Format.multiple(profile.covenant.threshold.value)}"
      case CovenantKind.MaxDebtToCapitalization => s"Maximum debt to capitalization: ${Format.percent(profile.covenant.threshold.value)}"
    }
    val result = profile.covenant.kind match {
      case CovenantKind.MaxNetLeverage => Format.multiple(analysis.covenant.actual)
      case CovenantKind.MaxDebtToCapitalization => Format.percent(analysis.covenant.actual)
    }
    val terms = List("Facility" -> profile.facility.kind, "Action" -> profile.facility.action.label,
      "Administrative agent / lender" -> profile.facility.agent.value, "Maturity" -> profile.facility.maturity.value,
      "Facility commitment (USD millions)" -> Format.millions(profile.commitment.value),
      "Bank Hold (USD millions)" -> profile.hold.fold("Not entered")(v => Format.millions(v.value)),
      "Available (USD millions)" -> Format.millions(profile.availability.value),
      "Covenant" -> covenant, "Calculated result" -> result, "Balance-sheet date" -> Format.date(record.periods.latest.end))
    Vector(WorkspaceStyle.card(width, WorkspaceStyle.text("Underwriting summary", 22.0, bold = true),
      WorkspaceStyle.paragraph(record.inputs.ratingReview.fold("The saved financials and credit terms are available for memo review. No additional input is required on this screen. Open an editor only to change terms, add a proposed structure, or record a judgment.")(
        review => s"The memo is available to review. Before input approval, open the risk editor to review the existing rating override: $review"), inner),
      WorkspaceStyle.button("Continue to memo review", () => leave(() => { tab = "Memo"; render() }), primary = true)),
      WorkspaceStyle.card(width, WorkspaceStyle.text("Loan Structure and Pricing", 18.0, bold = true), new TermsTablePanel(inner, terms),
        WorkspaceStyle.paragraph("These are the saved terms and selections. Source disclosures and analyst changes remain in the audit trail.", inner, 12.0),
        WorkspaceStyle.button("Edit facility, Hold and earnings basis", () => { editingProfile = true; render() }),
        WorkspaceStyle.button("Bank role and syndicate", () => { tab = "Syndicate"; render() })),
      WorkspaceStyle.card(width, WorkspaceStyle.text("Key Risk Factors and Mitigants", 18.0, bold = true),
        new TermsTablePanel(inner, List("Risk rating" -> analysis.rating.grade.label,
          "Largest concentration" -> Format.percent(profile.largestShare.value), "Concentration basis" -> profile.concentrationBasis,
          "Commodity-price-linked share" -> Format.percent(profile.priceLinkedShare.value),
          "Ownership support" -> profile.support.label, "Support basis" -> record.inputs.supportBasis,
          "Credit recommendation" -> deal.recommendation.label)),
        WorkspaceStyle.paragraph("The memo includes the risk analysis and standard sensitivities. Changes here are optional and require renewed input approval.", inner, 12.0),
        WorkspaceStyle.button("Edit risk inputs, recommendation and sensitivities", () => { editingJudgments = true; render() }))) ++
      (if (deal.publicIssuer.nonEmpty) Vector(action("Refresh retained filing details") {
        save("public-evidence", DealActionRequest(deal.revision))
      }) else Vector.empty)
  }

  private def requiredChecks(): Component = {
    val rows = deal.stopReviews.map(_.topic).distinct.toVector.map { topic =>
      val previous = deal.stopReviews.find(_.topic == topic)
      val state = select(s"${topic.label} status", List("Pending review", "Clear", "Stop"), previous.fold(0)(_.status.ordinal))
      val evidence = field(s"${topic.label} evidence", previous.fold("")(_.evidence))
      (topic, state, evidence)
    }
    WorkspaceStyle.card(width, (Vector(
      WorkspaceStyle.text("Previously recorded review issues", 20.0, bold = true),
      WorkspaceStyle.paragraph("These entries were retained from earlier reviews. An explicit Stop must be resolved with evidence before approval; routine bank-side screening is not repeated here.", inner)) ++
      rows.flatMap { (topic, state, evidence) => Vector(WorkspaceStyle.text(topic.label, 14.0, bold = true), state, evidence) } ++
      Vector(action("Save review issues") {
        save("checks", StopReviewRequest(deal.revision, rows.map { (topic, state, evidence) =>
          StopReview(topic, ReviewStatus.values(state.selected()), evidence.value())
        }.toList))
      }))* )
  }

  private def memo(): Vector[Component] = {
    if (deal.stage == DealStage.Generating) {
      val resume = WorkspaceStyle.button("Resume interrupted generation", () => save("resume", DealActionRequest(deal.revision)))
      resume.enabled := !busy() && deal.lease.exists(_.expiresAt < System.currentTimeMillis())
      return Vector(new ProcessingPanel(width, if (deal.submission.nonEmpty) "Preparing committee submission" else "Preparing your memo", Some(deal.progress)), resume)
    }
    val reason = field("Input review explanation or policy exception (not a credit recommendation)")
    val decision = select("Memo recommendation", CreditRecommendation.values.toList.map(_.label), deal.recommendation.ordinal)
    val rationale = field("Memo recommendation rationale", deal.recommendationBasis)
    def saveDecision(after: () => Unit): Unit = {
      val chosen = CreditRecommendation.values(decision.selected())
      if (chosen == deal.recommendation && rationale.value() == deal.recommendationBasis) after()
      else if (chosen != CreditRecommendation.Pending && rationale.value().trim.isEmpty) {
        saved @= false; message @= "Add the recommendation rationale before continuing. Your selection is retained."; focusMessage()
      } else save("recommendation", RecommendationRequest(deal.revision, chosen, rationale.value()), after)
    }
    if (deal.record.nonEmpty) underwritingSave = Some(saveDecision)
    val recommendation = if (deal.record.isEmpty) Vector.empty else Vector(WorkspaceStyle.card(width,
      WorkspaceStyle.text("Analyst recommendation", 20.0, bold = true),
      WorkspaceStyle.paragraph("This decision appears on the cover and in the Recommendation section. Input approval below only confirms the reviewed data. Changes save before you leave this screen.", inner),
      decision, rationale, action("Save memo recommendation") { saveDecision(() => ()) }))
    val approve = action("Approve reviewed inputs") {
      val explanation = reason.value()
      saveDecision(() => save("approve", DealActionRequest(deal.revision, explanation)))
    }
    approve.enabled := !busy() && (deal.stage == DealStage.Review || deal.stage == DealStage.Failed)
    val generate = WorkspaceStyle.button("Generate memo", () => saveDecision(() => {
      if (deal.stage == DealStage.Approved || deal.stage == DealStage.Failed) save("resume", DealActionRequest(deal.revision))
      else { saved @= false; message @= "Recommendation saved. Approve the updated inputs before generating the memo." }
    }), primary = true)
    val policyChanged = Var(false)
    generate.enabled := !busy() && !policyChanged() && (deal.stage == DealStage.Approved || deal.stage == DealStage.Failed)
    val ready = deal.stage == DealStage.Completed || deal.stage == DealStage.Submitted
    val policySummary = Column(10.0)(WorkspaceStyle.paragraph("Loading workspace policy...", inner))
    ApiClient.workspacePolicy {
      case Left(error) => policySummary.children @= Vector(WorkspaceStyle.paragraph(error, inner))
      case Right(settings) =>
        val active = if (settings.revision == 0) deal.policy else settings.policy
        val basis = if (active.nonEmpty) PolicyBasis.Institution else PolicyBasis.GoldenSource
        val results = PolicyEngine.evaluate(active, deal.record, basis)
        policyChanged @= deal.approval.nonEmpty && deal.workspacePolicyRevision.getOrElse(0L) != settings.revision
        val reopen = WorkspaceStyle.button("Reopen input review", () => save("reopen", DealActionRequest(deal.revision, "Review the updated workspace policy")))
        policySummary.children @= Vector(WorkspaceStyle.paragraph(active.fold("Golden Source guidance applies. No institution overlay is configured.")(p => s"Workspace policy: ${p.name}, version ${p.version}"), inner)) ++
          results.filterNot(_.status == PolicyStatus.NotApplicable).map(r => WorkspaceStyle.paragraph(s"${r.description}: ${r.status.label}", inner)).toVector ++
          (if (policyChanged()) Vector(WorkspaceStyle.paragraph("The workspace policy changed after input approval. Review it and approve the inputs again before generation or committee submission.", inner)) ++ (if (ready) Vector(reopen) else Vector.empty) else Vector.empty)
    }
    val blockers = Vector(
      Option.when(deal.publicIssuer.nonEmpty && deal.record.isEmpty)("Complete and save the credit profile in Underwriting."),
      Option.when(deal.issues.indices.exists(i => !deal.dispositions.contains(i.toString)))("Resolve the extraction review items in Financials."),
      deal.publicIssuer.flatMap(_.methodologyIssue),
      Option.when(deal.record.exists(_.inputs.ratingReview.nonEmpty))("Review the existing risk-rating override in Underwriting."),
      Option.when(deal.stopReviews.exists(_.status == ReviewStatus.Stop))("Resolve the recorded stop condition before approval.")
    ).flatten
    approve.enabled := !busy() && blockers.isEmpty && (deal.stage == DealStage.Review || deal.stage == DealStage.Failed || deal.stage == DealStage.Approved)
    val prepare = if (ready) Vector.empty else Vector(WorkspaceStyle.card(width,
      WorkspaceStyle.text("Prepare the memo", 20.0, bold = true),
      WorkspaceStyle.paragraph(deal.failure.getOrElse("Review your financials and credit profile, approve the inputs, then generate the draft. Your workspace policy applies automatically. Bank-side screening is outside this workflow; existing recorded stops still require resolution."), inner),
      WorkspaceStyle.paragraph(if (blockers.isEmpty) "Inputs are ready for analyst approval." else "Before approval:\n" + blockers.mkString("\n"), inner), reason, approve, generate))
    val research = if (deal.record.nonEmpty && deal.publicIssuer.nonEmpty) {
      val peers = new TextInput("Peer tickers (optional, comma-separated)")
      peers.size.width := inner()
      val expanded = Var(false)
      val toggle = WorkspaceStyle.button("Review public research coverage", () => expanded @= !expanded())
      val details = Vector[Component](
        WorkspaceStyle.paragraph(deal.record.fold("")(r => s"${r.officers.size} officers; ${r.peers.size} comparators retained. ") +
          "Refresh to retrieve leadership biographies and peer financials. Leave tickers blank to find filing-named companies in the same SEC industry, or choose up to five. Review comparability before relying on the table. Saved analyst prose and recommendations are preserved; refreshed research requires input review again.", inner),
        peers, action("Refresh public research") {
          val selected = peers.value().split(",").map(_.trim.toUpperCase).filter(_.nonEmpty).toList.distinct
          saveDecision(() => save("public-research", PublicResearchRequest(deal.revision, selected)))
        })
      val panel = Column(12.0)()
      panel.children := Vector(toggle) ++ (if (expanded()) details else Vector.empty)
      Vector(panel)
    } else Vector.empty
    val document = if (deal.record.nonEmpty) {
      val panel = new MemoReviewPanel(width, deal, updated => {
        memoScroll = reviewPanel.fold(0.0)(_.scrollPosition)
        deal = updated; dirty = false; saved @= true; message @= "Changes saved."; render()
      }, memoScroll, value => busy @= value)
      reviewPanel = Some(panel)
      Vector(panel)
    } else Vector(WorkspaceStyle.card(width, WorkspaceStyle.text("Complete the credit profile", 20.0, bold = true),
      WorkspaceStyle.paragraph("Financial statements alone do not establish facility terms or credit judgments. Complete the sourced profile before preparing a committee memo.", inner),
      WorkspaceStyle.button("Complete credit profile", () => { tab = "Underwriting"; render() })))
    val latest = deal.documents.filter(d => d.name.startsWith("generated-") && d.contentType != "application/json").reverse.groupBy(d => if (d.name.contains("audit")) "audit" else d.contentType).values.map(_.head).toVector
    val downloads = if (!ready) Vector.empty else Vector(WorkspaceStyle.card(width, (Vector(WorkspaceStyle.text("Memo and evidence", 18.0, bold = true)) ++ latest.map { document =>
      val label = document.contentType match {
        case "application/pdf" => "memo PDF"
        case "application/zip" => "review bundle"
        case _ if document.name.contains("audit") => "source audit"
        case _ => "memo HTML"
      }
      WorkspaceStyle.button(s"Download $label", () => download(document))
    })* ))
    recommendation ++ Vector(WorkspaceStyle.card(width, WorkspaceStyle.text("Applicable policy", 18.0, bold = true), policySummary)) ++
      (if (deal.stopReviews.nonEmpty && !ready) Vector(requiredChecks()) else Vector.empty) ++ research ++ prepare ++ document ++ downloads
  }

  private def history(): Vector[Component] = deal.events.reverse.map { event =>
    val detail = Try {
      event.action match {
        case "Credit profile added" => JsonParser(event.detail).as[CreditSetupRequest].reason
        case "Grid corrected" =>
          val correction = JsonParser(event.detail).as[GridCorrection]
          s"${correction.item}, ${correction.period.label}: ${correction.expected} to ${correction.value} million. ${correction.reason}"
        case "Analyst judgments changed" => JsonParser(event.detail).as[JudgmentRequest].reason
        case "Policy changed" =>
          val request = JsonParser(event.detail).as[PolicyRequest]
          s"${request.policy.name}, version ${request.policy.version}: ${request.reason}"
        case "Required checks reviewed" => JsonParser(event.detail).as[List[StopReview]]
          .map(r => s"${r.topic.label}: ${r.status}. ${r.evidence}").mkString("\n\n")
        case "Policy removed" => event.detail.split("; prior policy:", 2).head
        case "Narrative edited" =>
          val request = JsonParser(event.detail).as[NarrativeRequest]
          s"${request.section}: ${request.reason}"
        case "Credit recommendation changed" =>
          val request = JsonParser(event.detail).as[RecommendationRequest]
          s"${request.recommendation.label}: ${request.rationale}"
        case _ => event.detail
      }
    }.getOrElse(event.detail.take(1000))
    WorkspaceStyle.card(width, WorkspaceStyle.text(event.action, 17.0, bold = true),
      WorkspaceStyle.paragraph(s"${event.actor} · ${event.at} · Revision ${event.revision}", inner, 12.0),
      WorkspaceStyle.paragraph(detail, inner, 13.0))
  }.toVector
  render()
}
