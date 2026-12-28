package logicov.edgar

import logicov.grid.{GoldenGrid, GridValue, LineItem, Period}
import logicov.source.Source
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class StatementExtensionsSpec extends AnyFlatSpec with Matchers {
  private val annual = Period.fiscalYear(2025)
  private val balance = Period.yearEnd(2025)
  private val grid = GoldenGrid("Example", List(
    GridValue(LineItem.Revenue, annual, 17028, Source.Filing("Statement")),
    GridValue(LineItem.Cash, balance, 100, Source.Filing("Statement"))))
  private val facts = List(
    InstanceFact("PaymentsOfOrdinaryDividendsCommonAndPreferredShareholders", annual.start, annual.end, Map.empty, Some("USD"), "818300000"),
    InstanceFact("DebtCurrentNetOfIssuanceCost", None, balance.end, Map.empty, Some("USD"), "770100000"))
  private def extract(rows: List[InstanceFact], input: GoldenGrid = grid): GoldenGrid =
    StatementExtensions.supplement(input, XbrlInstance("10-K", "example", rows, Map.empty), Source.Filing.apply)

  "Statement extensions" should "retain exact consolidated cash dividends and current carrying debt with provenance" in {
    val result = extract(facts ++ facts)
    result(LineItem.DividendsPaid, annual) should be(BigDecimal("818.3"))
    result(LineItem.CurrentDebt, balance) should be(BigDecimal("770.1"))
    result.get(LineItem.CurrentDebt, balance).map(_.source.describe).getOrElse("") should include("DebtCurrentNetOfIssuanceCost")
    extract(facts, result) should be(result)
  }

  it should "reject ambiguous, foreign-currency, segment and wrong-period amounts" in {
    extract(facts ++ facts.map(_.copy(text = "1"))) should be(grid)
    extract(facts.map(_.copy(unit = Some("EUR")))) should be(grid)
    extract(facts.map(_.copy(dimensions = Map("SegmentAxis" -> "ExampleMember")))) should be(grid)
    extract(facts.map(f => f.copy(end = f.end.minusYears(1)))) should be(grid)
  }
}
