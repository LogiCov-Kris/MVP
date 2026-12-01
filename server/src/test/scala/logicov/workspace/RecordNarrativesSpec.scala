package logicov.workspace

import logicov.analysis.SampleDeals
import logicov.grid.LineItem
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class RecordNarrativesSpec extends AnyFlatSpec with Matchers {
  private def deal = {
    val record = SampleDeals.kinderMorgan
    WorkspaceDeal("review", record.borrower, DealStage.Review, 1, record.grid, Some(record), Nil, Nil, Nil)
  }
  "Record commentary" should "cover each analytical block with no provider and preserve narrative placement" in {
    for (record <- List(SampleDeals.kinderMorgan, SampleDeals.westlake, SampleDeals.occidental)) {
      val draft = WorkspaceDraft.prepare(deal.copy(record = Some(record), grid = record.grid))
      draft.template.sections(1).blocks should be(WorkspaceDraft.narrativeTemplate.sections(1).blocks)
      WorkspaceDraft.blockSections.filter(_._2 != "Recommendation").keys.foreach { key =>
        draft.context.narratives(key).calculated should be(true)
        draft.context.narratives(key).text.length should be > 100
      }
      val risk = draft.texts("Key Risk Factors and Mitigants")
      risk.split("\n\n").length should be(6)
      risk.split("\n\n").foreach { paragraph =>
        paragraph should startWith("Risk:")
        paragraph should include("Mitigant:")
      }
      draft.texts("Executive Summary") should include("does not itself approve the lending decision")
      draft.review.appendix should include("No external model request")
    }
  }
  it should "recompute commentary after an underlying financial change and preserve authored text" in {
    val before = deal
    val record = before.record.getOrElse(fail("Record missing"))
    val changed = record.grid.copy(values = record.grid.values.map(v =>
      if (v.item == LineItem.OperatingCashFlow) v.copy(value = v.value + 100) else v))
    val after = before.copy(grid = changed, record = Some(record.copy(grid = changed)))
    WorkspaceDraft.prepare(before).texts("Financial Analysis") should not be WorkspaceDraft.prepare(after).texts("Financial Analysis")
    val authored = after.copy(narratives = Map("Financial Analysis" -> "Analyst's reviewed explanation"))
    WorkspaceDraft.prepare(authored).texts("Financial Analysis") should be("Analyst's reviewed explanation")
  }
  it should "explain the actual capitalization sensitivity without inventing an EBITDA covenant" in {
    val record = SampleDeals.occidental
    val draft = WorkspaceDraft.prepare(deal.copy(record = Some(record), grid = record.grid))
    draft.texts("Stress Testing") should include("capitalization covenant does not move")
    draft.texts("Covenant Evaluation") should include("must not be substituted with an EBITDA leverage covenant")
    draft.texts("Executive Summary") should not include "single commodity"
  }
  it should "keep frozen calculated commentary consistent with the final human recommendation" in {
    val original = deal
    val saved = original.copy(generatedNarratives = WorkspaceDraft.prepare(original).context.narratives,
      recommendation = CreditRecommendation.Decline, recommendationBasis = "Repayment concerns")
    val draft = WorkspaceDraft.prepare(saved)
    draft.texts("Executive Summary") should not include "pending analyst recommendation"
    val recommendation = draft.review.sections.find(_.title == "Recommendation").getOrElse(fail("Recommendation section missing"))
    recommendation.html should include("Recommended to decline")
    recommendation.html should include("Repayment concerns")
  }
}
