package logicov.memo

import logicov.analysis.{CreditAnalysis, SampleDeals, StressScenario}
import logicov.workspace.WorkspaceDraft
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import rapid.Task

import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*

class PublicMemoNarrativesSpec extends AnyFlatSpec with Matchers {
  "Public debt evidence" should "retain terms after nested schedule blocks without including subsequent notes" in {
    val html = """<ix:nonNumeric name="us-gaap:DebtDisclosureTextBlock">Debt note.
      |<ix:nonNumeric name="us-gaap:ScheduleOfDebtTableTextBlock">Notes due 2031.</ix:nonNumeric>
      |Revolver margin 1.25%. Covenant 65%.</ix:nonNumeric><p>Unrelated note.</p>""".stripMargin
    val text = PublicCompany.debtDisclosure(html).getOrElse(fail("Debt disclosure missing"))
    text should include("Notes due 2031")
    text should include("Revolver margin 1.25%")
    text should not include "Unrelated note"
  }

  "Public memorandum drafting" should "draft each financial subsection independently and exclude credit decisions" in {
    val template = WorkspaceDraft.narrativeTemplate
    val keys = PublicMemoNarratives.keys(template)
    val prompts = new ConcurrentLinkedQueue[String]()
    val company = PublicCompany("Public borrower", "Energy", Some("Jane Example is Chief Executive Officer."),
      "https://www.sec.gov/annual", Map("Financial Analysis" -> "Acquisition expanded operations. Prices increased and supported cash generation.",
        "Latest interim financial discussion" -> "Interim cash generation funded capital expenditure."))
    val drafts = PublicMemoNarratives.generate(123, template, keys, _ => company, (_, prompt) => {
      prompts.add(prompt)
      Task.pure(if (prompt.contains("exactly six paragraphs"))
        List.fill(6)("Risk: Price volatility affects cash generation. Mitigant: No specific protection is established in this evidence.").mkString("\n\n")
      else "The acquisition expanded operations while stronger prices supported cash generation. Interim cash generation funded capital expenditure.")
    }).sync()
    drafts.keySet should be(keys)
    val financial = WorkspaceDraft.blockSections.filter(_._2 == "Financial Analysis").keySet
    financial.subsetOf(drafts.keySet) should be(true)
    financial.size should be > 1
    drafts.values.foreach { text =>
      text.basis should be(NarrativeBasis.PublicEvidence)
      text.publicEvidence should startWith("Public memorandum evidence v2\n")
      text.publicEvidence should include("Interim cash generation")
    }
    prompts.asScala.exists(_.contains("Subsection: 2.3 Balance Sheet")) should be(true)
    WorkspaceDraft.blockSections.filter((_, title) => Set("Recommendation", "Risk Rating", "Covenant Evaluation", "Stress Testing").contains(title))
      .keys.exists(drafts.contains) should be(false)
  }

  it should "avoid external requests for fully authored sections and reject unsupported output" in {
    PublicMemoNarratives.generate(123, WorkspaceDraft.narrativeTemplate, Set.empty,
      _ => fail("No fetch expected")).sync() should be(Map.empty)
    val company = PublicCompany("Public borrower", "Energy", None, "https://www.sec.gov/annual")
    intercept[IllegalArgumentException] {
      PublicMemoNarratives.generate(123, WorkspaceDraft.narrativeTemplate, Set("0.0"), _ => company,
        (_, _) => Task.pure("Revenue was $987654 million.")).sync()
    }
    intercept[IllegalArgumentException] {
      PublicMemoNarratives.generate(123, WorkspaceDraft.narrativeTemplate, Set("0.0"), _ => company,
        (_, _) => Task.pure("The analyst recommends approval.")).sync()
    }
  }

  "Memo sensitivities" should "include a base and standard shocks when no scenarios were saved" in {
    val original = SampleDeals.occidental
    val record = original.copy(profile = original.profile.copy(stressScenarios = Nil))
    val tables = MemoTables.build(CreditAnalysis.run(record))
    tables("stress").rows.take(4).map(_.head) should be(List("Base case", "EBITDA -20%", "EBITDA -30%", "EBITDA -40%"))
    tables("stress-repayment").rows.size should be(4)
    tables("stress").rows.take(4).map(_(2)).distinct.size should be(1)
    tables("stress-repayment").rows.take(4).map(_(3)).distinct.size should be(4)
    val explicit = StressScenario("Reviewed downside", ebitdaChange = BigDecimal("-0.2"))
    record.profile.copy(stressScenarios = List(explicit)).sensitivities.count(_.ebitdaChange == BigDecimal("-0.2")) should be(1)
  }
}
