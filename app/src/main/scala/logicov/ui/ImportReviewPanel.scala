package logicov.ui

import everyui.component.{Column, Component, Container, Select, TextInput}
import everyui.layout.VerticalLayout
import fabric.io.JsonFormatter
import fabric.rw.*
import logicov.grid.LineItem
import logicov.ingest.{AmountUnit, ExtractionRow, ImportColumn, ImportOptions, ImportReview}
import logicov.workspace.{ImportReviewRequest, WorkspaceDeal}
import org.scalajs.dom
import reactify.*

import java.time.LocalDate
import scala.scalajs.js
import scala.util.Try

class ImportReviewPanel(width: () => Double, deal: WorkspaceDeal, busy: () => Boolean, changed: () => Unit,
                        submit: (String, ImportReviewRequest) => Unit, error: String => Unit) extends Container {
  layout @= Some(VerticalLayout(12.0))
  size.width := width()
  private val inner = () => width() - 48.0
  private val pending = Var(false)
  private val open = Var(false)
  private val ready = Var(false)
  private var rows = List.empty[ExtractionRow]
  private var page = 0
  private var preview = Option.empty[ImportReview]
  private val documents = deal.documents.filter(d => !d.name.startsWith("generated-") &&
    Set("csv", "xls", "xlsx", "pdf").contains(d.name.toLowerCase.split('.').last))
  private val years = deal.grid.values.map(_.period.end.getYear).distinct.sorted.reverse
  private var options = deal.importOptions.getOrElse(ImportOptions(deal.title, AmountUnit.Millions,
    (if (years.nonEmpty) years else List(LocalDate.now().getYear - 1)).zipWithIndex.map { (year, index) =>
      ImportColumn(index + 2, s"FY$year", LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))
    }))
  private val initialYears = options.columns.map(_.end.getYear).mkString(",")
  private def field(label: String, value: String = ""): TextInput = {
    val input = new TextInput(label)
    input.size.width := inner()
    input.value @= value
    input.readOnly := pending() || busy()
    input
  }
  private def select(label: String, values: List[String]): Select = {
    val input = new Select(values)
    input.size.width := inner()
    input.size.height @= 46.0
    input.node.el.querySelector("select").setAttribute("aria-label", label)
    Val(pending() || busy()).attach(v => input.node.el.querySelector("select").asInstanceOf[dom.html.Select].disabled = v)
    input
  }
  private val source = select("Statement to re-extract", documents.map(_.name))
  private val yearInput = field("Statement years in source column order", initialYears)
  private val units = select("Reviewed statement units", List("USD millions", "USD thousands", "USD dollars"))
  units.selected @= List(AmountUnit.Millions, AmountUnit.Thousands, AmountUnit.Dollars).indexOf(options.unit)
  private val pages = field("PDF pages, comma separated; blank means all", options.pdfPages.mkString(","))
  private val reason = field("Reason for reviewed extraction")
  private val search = field("Find a statement row")
  private val details = Column(12.0)()
  private val mappingRows = Column(12.0)()
  private val status = WorkspaceStyle.paragraph("Preview the retained source before changing any saved values.", inner)
  private def invalidate(): Unit = {
    ready @= false
    changed()
  }
  yearInput.value.attach(_ => invalidate())
  units.selected.attach(_ => invalidate())
  pages.value.attach(_ => invalidate())
  source.selected.attach(_ => { ready @= false; preview = None; rows = Nil; mappingRows.children @= Vector.empty })
  search.value.attach(_ => { page = 0; renderRows() })
  private def request(): Option[ImportReviewRequest] = Try {
    val columns = if (yearInput.value() == initialYears) options.columns else
      yearInput.value().split(",").toList.zipWithIndex.map { (value, index) =>
        val year = value.trim.toInt
        require(year >= 1902 && year <= 2100, "Use valid calendar years")
        ImportColumn(index + 2, s"FY$year", LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))
      }
    val selectedPages = if (pages.value().trim.isEmpty) Nil else pages.value().split(",").toList.map(_.trim.toInt)
    val selected = documents.lift(source.selected()).getOrElse(throw new IllegalArgumentException("Select a source statement"))
    val value = options.copy(entity = deal.title, columns = columns, pdfPages = selectedPages,
      unit = List(AmountUnit.Millions, AmountUnit.Thousands, AmountUnit.Dollars)(units.selected()))
    value.validate()
    ImportReviewRequest(deal.revision, selected.id, value, reason.value())
  }.fold(failure => { error(failure.getMessage); None }, Some(_))
  private def run(): Unit = request().foreach { value =>
    pending @= true
    ready @= false
    ApiClient.importPreview(deal.id, value) {
      case Left(message) => pending @= false; error(message)
      case Right(review) =>
        pending @= false
        options = review.options
        preview = Some(review)
        rows = review.rows.filter(r => r.amounts.nonEmpty && !Set("account", "description", "line item").contains(r.label.toLowerCase))
        ready @= true
        page = 0
        status.content @= s"Preview: ${review.result.grid.values.size} cited values and ${review.result.issues.size} review issues. Saved grid currently contains ${deal.grid.values.size} values. No changes have been applied."
        renderRows()
        val issueSummary = review.result.issues.take(15).map(i => s"${i.location}: ${i.message}").mkString("\n")
        val assisted = if (review.assistanceAvailable) Vector(suggest) else Vector.empty
        details.children @= Vector(status, search, mappingRows) ++ assisted ++
          Vector(WorkspaceStyle.paragraph(issueSummary, inner, 12.0), reason, apply, downloadSettings)
    }
  }
  private val inspect = WorkspaceStyle.button("Preview extraction", () => run(), primary = true)
  inspect.enabled := !pending() && !busy()
  private val apply = WorkspaceStyle.button("Apply reviewed extraction", () => request().foreach { value =>
    if (!ready()) error("Preview the current mappings before applying them.")
    else if (value.reason.trim.isEmpty) error("Explain the extraction change before applying it.")
    else if (dom.window.confirm("Replace the current grid with this reviewed extraction? Existing financial corrections and partial credit-profile entries will be replaced. The original source and previous grid remain in history."))
      submit("import-replace", value)
  }, primary = true)
  apply.enabled := !pending() && !busy() && ready()
  private val suggest = WorkspaceStyle.button("Suggest mappings for unfamiliar rows", () => request().foreach { value =>
    if (dom.window.confirm("Send the unmapped row labels to the approved extraction provider for suggestions? Amounts and full documents are not sent. You must review every suggested mapping before applying it.")) submit("import-suggest", value)
  })
  suggest.enabled := !pending() && !busy() && ready()
  private val downloadSettings = WorkspaceStyle.button("Download reusable mapping settings", () => request().foreach { value =>
    val blob = new dom.Blob(js.Array(JsonFormatter.Default(value.options.json)), new dom.BlobPropertyBag { `type` = "application/json" })
    val url = dom.URL.createObjectURL(blob)
    val anchor = dom.document.createElement("a").asInstanceOf[dom.html.Anchor]
    anchor.href = url
    anchor.download = "statement-mapping.json"
    anchor.click()
    dom.window.setTimeout(() => dom.URL.revokeObjectURL(url), 1000)
  })
  downloadSettings.enabled := !pending() && !busy() && ready()
  private def renderRows(): Unit = {
    val filtered = rows.filter(r => r.label.toLowerCase.contains(search.value().trim.toLowerCase))
    val start = page * 12
    val choices = LineItem.values.toList
    val entries = filtered.slice(start, start + 12).map { row =>
      val mapping = select(s"Map row: ${row.label}", "Use default mapping if recognized" :: choices.map(_.toString.replaceAll("([a-z])([A-Z])", "$1 $2")))
      mapping.selected @= options.mappings.get(row.label).orElse(row.mapped).fold(0)(item => choices.indexOf(item) + 1)
      mapping.selected.attach { index =>
        options = options.copy(mappings = choices.lift(index - 1).fold(options.mappings - row.label)(item => options.mappings.updated(row.label, item)))
        invalidate()
      }
      Column(6.0)(WorkspaceStyle.paragraph(row.label + " · " + row.location + "\n" + row.amounts.mkString(" | "), inner, 13.0), mapping)
    }
    val previous = WorkspaceStyle.button("Previous source rows", () => { page -= 1; renderRows() })
    val next = WorkspaceStyle.button("Next source rows", () => { page += 1; renderRows() })
    previous.enabled := !pending() && page > 0
    next.enabled := !pending() && start + 12 < filtered.size
    mappingRows.children @= entries.toVector ++ Vector(WorkspaceStyle.paragraph(s"${filtered.size} matching rows; showing ${math.min(start + 1, filtered.size)} to ${math.min(start + 12, filtered.size)}.", inner, 12.0), previous, next)
  }
  private val suggested = deal.extractionProposal.toList.map { proposal =>
    WorkspaceStyle.button("Load suggested mappings for review", () => {
      source.selected @= documents.indexWhere(_.id == proposal.documentId)
      options = options.copy(mappings = options.mappings ++ proposal.mappings.map(m => m.label -> m.item))
      invalidate()
      run()
    })
  }
  private val body = Column(12.0)(
    WorkspaceStyle.paragraph("Adjust years, units, pages and row mappings against the retained source. Amounts are parsed by code. Preview before applying; unresolved rows still require review. Download the reviewed settings to reuse with the same statement layout through Advanced options on upload.", inner),
    source, yearInput, units, pages, inspect)
  body.children ++= suggested
  body.children += details
  private val toggle = WorkspaceStyle.button("Review statement layout", () => open @= !open())
  private val heading = WorkspaceStyle.card(width, WorkspaceStyle.text("Resolve extraction issues", 18.0, bold = true), toggle)
  private val contents = WorkspaceStyle.card(width, body)
  children := (if (deal.record.isEmpty && deal.publicIssuer.isEmpty && documents.nonEmpty)
    Vector(heading) ++ (if (open()) Vector(contents) else Vector.empty) else Vector.empty)
  def processing: Boolean = pending()
}
