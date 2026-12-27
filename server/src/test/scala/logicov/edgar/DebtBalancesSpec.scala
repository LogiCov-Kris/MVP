package logicov.edgar

import logicov.analysis.{CapitalizationTest, SpreadPeriods}
import logicov.grid.{GoldenGrid, GridValue, LineItem, Period}
import logicov.publiccompany.PublicFinancials
import logicov.source.Source
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.time.LocalDate

class DebtBalancesSpec extends AnyFlatSpec with Matchers {
  private val date = LocalDate.of(2026, 9, 30)
  private val period = Period.balance("2026-09-30", date)
  private val document = "sec-0000895126-26-000068-exe-20260930.htm"
  private val bytes = {
    val stream = getClass.getResourceAsStream("/edgar/debt-reconciliation.htm")
    try stream.readAllBytes() finally stream.close()
  }
  private val filing = XbrlInstance.parseInline("10-Q", "0000895126-26-000068", bytes)
  private val grid = GoldenGrid("Expand Energy", List(
    GridValue(LineItem.LongTermDebtCarrying, period, BigDecimal(4632), Source.Filing("Balance sheet")),
    GridValue(LineItem.Cash, period, BigDecimal(100), Source.Filing("Synthetic cash for period selection")),
    GridValue(LineItem.TotalEquity, period, BigDecimal(19500), Source.Filing("Balance sheet"))))
  private def enrich(instance: XbrlInstance = filing, input: GoldenGrid = grid): GoldenGrid =
    DebtBalances.supplement(input, instance, Source.Filing.apply)

  "Debt reconciliation" should "recover principal and current receivables financing without confusing fair value or issuance costs" in {
    val result = PublicFinancials.supplement(grid, document, "10-Q", filing.accession, bytes)
    result(LineItem.CurrentDebt, period) should be(BigDecimal(86))
    result(LineItem.DebtPrincipal, period) should be(BigDecimal(4774))
    result(LineItem.LongTermDebtCarrying, period) should be(BigDecimal(4632))
    SpreadPeriods.forGrid(List(2023, 2024, 2025), result).latest should be(period)
    val covenant = CapitalizationTest(BigDecimal("0.65"), result(LineItem.CurrentDebt, period) + result(LineItem.LongTermDebtCarrying, period), result(LineItem.TotalEquity, period))
    covenant.actual(0) should be(BigDecimal(4718) / BigDecimal(24218))
    result.values.drop(grid.values.size).foreach { value =>
      value.source shouldBe a[Source.Upload]
      value.source.describe should include(document)
      value.source.describe should include("net discounts 45")
      value.source.describe should include("issuance costs 11")
    }
    enrich(input = result) should be(result)
  }

  it should "decode explicit fixed-zero facts and deduplicate repeated instrument disclosures" in {
    filing.facts.exists(f => f.dimensions == Map("LongtermDebtTypeAxis" -> "SecuredDebtMember") && f.end == date && f.amount == 0) should be(true)
    enrich(filing.copy(facts = filing.facts ++ filing.facts)) should be(enrich())
  }

  it should "leave gaps unresolved when the debt schedule cannot be reconciled or supplementary financing is not established" in {
    val missingDiscount = filing.copy(facts = filing.facts.filterNot(_.concept == "DebtInstrumentUnamortizedDiscountPremiumNet"))
    enrich(missingDiscount) should be(grid)
    val noCurrent = filing.copy(facts = filing.facts.filterNot(_.dimensions.contains("TypeOfArrangementAxis")))
    enrich(noCurrent) should be(grid)
    val noZero = filing.copy(facts = filing.facts.filterNot(_.dimensions == Map("LongtermDebtTypeAxis" -> "SecuredDebtMember")))
    enrich(noZero) should be(grid)
    val omitted = filing.copy(facts = filing.facts.filterNot(f => f.concept == "LineOfCredit" && f.end == date))
    enrich(omitted) should be(grid)
    val conflict = filing.facts.find(f => f.concept == "LineOfCredit" && f.end == date).toList.map(_.copy(text = "451000000"))
    enrich(filing.copy(facts = filing.facts ++ conflict)) should be(grid)
  }

  it should "preserve existing analyst values and reject unclassified additional borrowings" in {
    val overridden = grid.copy(values = grid.values :+ GridValue(LineItem.CurrentDebt, period, BigDecimal(90), Source.Filing("Analyst correction")))
    enrich(input = overridden) should be(overridden)
    val other = InstanceFact("ShortTermBorrowings", None, date, Map.empty, Some("USD"), "1000000")
    enrich(filing.copy(facts = filing.facts :+ other)) should be(grid)
    val wrongPeriod = filing.copy(facts = filing.facts.map(_.copy(end = date.minusDays(1))))
    enrich(wrongPeriod) should be(grid)
  }
  it should "reconcile premium-bearing senior notes without adding undrawn revolver costs to debt" in {
    def fact(concept: String, amount: Long, dimensions: Map[String, String] = Map.empty): InstanceFact =
      InstanceFact(concept, None, date, dimensions, Some("USD"), amount.toString)
    val notes = Map("LongtermDebtTypeAxis" -> "SeniorNotesMember")
    val facts = List(
      fact("LongTermDebt", 1950000000L), fact("LongTermDebtNoncurrent", 2028000000L),
      fact("DebtInstrumentUnamortizedPremium", 83000000L),
      fact("UnamortizedDebtIssuanceExpense", 5000000L, notes),
      fact("UnamortizedDebtIssuanceExpense", 19000000L, Map("LongtermDebtTypeAxis" -> "LineOfCreditMember")),
      fact("DebtInstrumentCarryingAmount", 500000000L, notes + ("DebtInstrumentAxis" -> "FirstNotesMember")),
      fact("DebtInstrumentCarryingAmount", 500000000L, notes + ("DebtInstrumentAxis" -> "SecondNotesMember")),
      fact("DebtInstrumentCarryingAmount", 950000000L, notes + ("DebtInstrumentAxis" -> "ThirdNotesMember")))
    val input = GoldenGrid("Example", List(
      GridValue(LineItem.CurrentDebt, period, 0, Source.Filing("Reported zero current debt")),
      GridValue(LineItem.LongTermDebtCarrying, period, 2028, Source.Filing("Reported carrying debt"))))
    val instance = filing.copy(facts = facts)
    val result = enrich(instance, input)
    result(LineItem.DebtPrincipal, period) should be(BigDecimal(1950))
    enrich(instance, result) should be(result)
    enrich(instance.copy(facts = facts.filterNot(_.concept == "DebtInstrumentUnamortizedPremium")), input) should be(input)
    enrich(instance.copy(facts = facts :+ fact("ShortTermBorrowings", 1000000L)), input) should be(input)
    val conflict = input.copy(values = input.values.map(v => if (v.item == LineItem.CurrentDebt) v.copy(value = 1) else v))
    enrich(instance, conflict) should be(conflict)
  }

  it should "recover the retained annual filing principal from the premium and note issuance cost bridge" in {
    val stream = getClass.getResourceAsStream("/edgar/debt-premium-reconciliation.htm")
    val bytes = try stream.readAllBytes() finally stream.close()
    val instance = XbrlInstance.parseInline("10-K", "0000895126-24-000013", bytes)
    val annual = Period.yearEnd(2023)
    val input = GoldenGrid("Expand Energy", List(
      GridValue(LineItem.CurrentDebt, annual, 0, Source.Filing("Comparative balance sheet")),
      GridValue(LineItem.LongTermDebtCarrying, annual, 2028, Source.Filing("Comparative balance sheet"))))
    val result = DebtBalances.supplement(input, instance, Source.Filing.apply)
    result(LineItem.DebtPrincipal, annual) should be(BigDecimal(1950))
    result.get(LineItem.DebtPrincipal, annual).map(_.source.describe).getOrElse("") should include("premium 83")
  }

}
