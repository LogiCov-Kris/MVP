package logicov.memo

import logicov.analysis.{CreditAnalysis, SampleDeals}
import logicov.edgar.OfficerSection
import logicov.grid.{LineItem, Period}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class YearEndFeedbackSpec extends AnyFlatSpec with Matchers {
  "Proxy research" should "retain director biographies even when an executive listing was also located" in {
    val document = "Executive Officers Name Age Current Title Alex Example 50 Chief Financial Officer " +
      ("Other disclosure. " * 1100) +
      "MICHAEL A. WICHTERICH Chairman of the Board Age: 59 Director since February 2021 Committees: None " +
      "Education: BBA Accounting, University of Texas Career Highlights • Founder, CEO and Chairman of Three Rivers Operating Company LLC " +
      "Director Skills and Qualifications Mr. Wichterich brings leadership experience."
    val research = OfficerSection.research(document).getOrElse(fail("Director research missing"))
    research should include("Three Rivers Operating Company")
    val biography = OfficerSection.biography(research, "Michael A. Wichterich").getOrElse(fail("Biography missing"))
    biography should startWith("Education:")
    biography should include("Three Rivers Operating Company")
    OfficerSection.plain(document) should include(biography)
    OfficerSection.biography(research, "Someone Else") should be(None)
  }

  "Key ratios" should "calculate historical covenant measures and fiscal-year distribution cover from available inputs" in {
    List(SampleDeals.kinderMorgan, SampleDeals.westlake, SampleDeals.occidental).foreach { record =>
      val table = MemoTables.build(CreditAnalysis.run(record))("key-ratios")
      val covenant = table.rows.find(_.head.startsWith("Facility covenant:")).getOrElse(fail("Covenant row missing"))
      covenant.slice(1, 4) should not contain "n.a."
      val dividends = table.rows.find(_.head == "OCF / dividends paid").getOrElse(fail("Dividend row missing"))
      dividends.last should be(dividends(3))
      table.rows.foreach(_.size should be(table.headers.size))
    }
  }

  it should "avoid dividing by zero for historical interest and distributions" in {
    val record = SampleDeals.occidental
    val period = Period.fiscalYear(record.periods.fiscalYears.head)
    val grid = record.grid.copy(values = record.grid.values.map { value =>
      if (value.period == period && Set(LineItem.InterestExpense, LineItem.DividendsPaid).contains(value.item)) value.copy(value = 0)
      else value
    })
    noException should be thrownBy MemoTables.build(CreditAnalysis.run(record.copy(grid = grid)))
  }

  "Supplementary equity sensitivity" should "show explicit equity deterioration without changing the contractual EBITDA-only test" in {
    val analysis = CreditAnalysis.run(SampleDeals.occidental)
    val table = EquitySensitivity.build(analysis)
    table.rows.map(_(1)) should be(List("100", "80", "70", "60"))
    val capital = analysis.stress.flatMap(_.capitalizationCovenant).getOrElse(fail("Capitalization test missing"))
    table.rows(1).last should be(Format.percent(capital.actual(0, -capital.equity * BigDecimal("0.2"))))
    val stress = analysis.stress.getOrElse(fail("Stress grid missing"))
    val scenarios = analysis.record.profile.sensitivities.filter(s => s.ebitdaChange < 0 && s.equityChange == 0 && s.addedDebt == 0)
    scenarios.map(stress.run).flatMap(_.covenantHeadroom).distinct.size should be(1)
    table.note.getOrElse("") should include("An EBITDA decline alone does not establish")
    EquitySensitivity.build(CreditAnalysis.run(SampleDeals.kinderMorgan)).rows should be(empty)
  }

  "Agency context" should "cite each methodology and distinguish methodology from an issuer rating rationale" in {
    val table = AgencyMethodology.build(CreditAnalysis.run(SampleDeals.occidental))
    table.rows.map(_.head) should be(List("S&P", "Moody's", "Fitch"))
    table.links.size should be(3)
    table.note.getOrElse("") should include("not issuer-specific agency rationales")
    table.note.getOrElse("") should include("Recorded net leverage")
  }

  "Analyst appendix" should "show the saved profile basis when no source-pack segment selection exists" in {
    val original = SampleDeals.occidental
    val record = original.copy(inputs = original.inputs.copy(priceLinkedSegments = Nil, concentration = None),
      profile = original.profile.copy(concentrationBasis = "United States share of operating revenues"))
    val rows = MemoTables.build(CreditAnalysis.run(record))("analyst-inputs").rows.map(row => row.head -> row(1)).toMap
    rows("Commodity-price-linked share") should be("100.0%")
    rows("Concentration measure") should startWith("United States share of operating revenues:")
    rows("Concentration measure") should not include "Largest segment share"
  }
}
