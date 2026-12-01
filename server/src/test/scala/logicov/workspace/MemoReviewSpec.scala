package logicov.workspace

import logicov.analysis.{CreditAnalysis, SampleDeals}
import logicov.memo.MemoRenderer
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class MemoReviewSpec extends AnyFlatSpec with Matchers {
  private def deal: WorkspaceDeal = {
    val record = SampleDeals.kinderMorgan
    WorkspaceDeal("review", record.borrower, DealStage.Review, 1, record.grid, Some(record), Nil, Nil, Nil)
  }
  "Memo review" should "render shared record values and shared prose consistently without interpreting markup" in {
    val original = deal.copy(narratives = Map("Executive Summary" -> "Assessment for {{borrower}}: <script>alert(1)</script>",
      "Financial Analysis" -> "{{narrative.Executive Summary}}\n\nFinal rating: {{rating.mapping}}"))
    val draft = WorkspaceDraft.prepare(original)
    val review = draft.review
    review.sections.size should be(WorkspaceDraft.sectionTitles.size)
    review.sections.zipWithIndex.foreach { (section, index) =>
      val keys = draft.context.narratives.keys.filter(_.startsWith(s"$index.")).toList
      keys should not be empty
      keys.foreach { key =>
        section.html should include(s"#narrative-$key")
        review.appendix should include(s"id=\"evidence-narrative-$key\"")
      }
    }
    review.sections.find(_.title == "Financial Analysis").map(_.html).getOrElse("") should include("Assessment for Kinder Morgan")
    val html = MemoRenderer.render(draft.template, draft.context)
    html should not include "<script>"
    html should include("&lt;script&gt;")
    val changed = WorkspaceDraft.prepare(original.copy(narratives = original.narratives.updated("Executive Summary", "Revised {{borrower}} assessment")))
    changed.review.sections.find(_.title == "Financial Analysis").map(_.html).getOrElse("") should include("Revised Kinder Morgan")
    changed.review.appendix should include("id=\"evidence-")
  }
  it should "reject unknown fields and cyclic shared text" in {
    intercept[IllegalArgumentException](WorkspaceDraft.validateText(deal, "Executive Summary", "{{missing.field}}"))
    val circular = deal.copy(narratives = Map("Executive Summary" -> "{{narrative.Financial Analysis}}", "Financial Analysis" -> "{{narrative.Executive Summary}}"))
    intercept[IllegalArgumentException](WorkspaceDraft.prepare(circular))
  }
  it should "export a concise memo with a separate linked audit and preserve inline review evidence" in {
    val draft = WorkspaceDraft.prepare(deal)
    val url = "https://example.test/api/deals/review/files/audit"
    val html = draft.exportHtml(url)
    html.split("id=\"financials\"", -1).length should be(2)
    html should include("id=\"analyst-inputs\"")
    html should include("id=\"rating-map\"")
    html should include(s"$url#narrative-0.0")
    html should not include "href=\"#evidence-"
    html should not include "id=\"evidence-"
    draft.review.appendix should include("id=\"evidence-narrative-0.0\"")
  }
}
