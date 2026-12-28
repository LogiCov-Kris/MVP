package logicov.edgar

import logicov.grid.{GoldenGrid, GridValue, LineItem, Period}
import logicov.publiccompany.PublicFinancials
import logicov.source.Source
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.time.LocalDate

class DebtMaturitiesSpec extends AnyFlatSpec with Matchers {
  private val period = Period.yearEnd(2025)
  private val base = GoldenGrid("Retained filing", List(
    GridValue(LineItem.Cash, period, 100, Source.Filing("Period selection")),
    GridValue(LineItem.Revenue, Period.fiscalYear(2025), 100, Source.Filing("Period selection"))))

  private def bytes(ticker: String): Array[Byte] = {
    val stream = getClass.getResourceAsStream(s"/edgar/$ticker-debt-maturities.htm")
    try stream.readAllBytes() finally stream.close()
  }

  "Principal maturity reconciliation" should "recover rounded principal and all current borrowings from the retained chemical-company filing" in {
    val result = PublicFinancials.supplement(base, "annual.htm", "10-K", "annual", bytes("lyb"))
    result(LineItem.CurrentDebt, period) should be(BigDecimal(814))
    result(LineItem.DebtPrincipal, period) should be(BigDecimal(13199))
    result.get(LineItem.DebtPrincipal, period).map(_.source.describe).getOrElse("") should include("rounded bridge difference 3")
  }

  it should "replace a partial carrying subtotal only when the full maturity schedule matches the disclosed total" in {
    val input = base.copy(values = base.values :+ GridValue(LineItem.DebtPrincipal, period, BigDecimal("16522.6"),
      Source.Xbrl("DebtInstrumentCarryingAmount", "10-K", "annual")))
    val result = PublicFinancials.supplement(input, "annual.htm", "10-K", "annual", bytes("trgp"))
    result(LineItem.DebtPrincipal, period) should be(BigDecimal("17240.2"))
    result(LineItem.CurrentDebt, period) should be(BigDecimal("770.1"))
    result(LineItem.DividendsPaid, Period.fiscalYear(2025)) should be(BigDecimal("818.3"))
    val reviewed = input.copy(values = input.values.map(v => if (v.item == LineItem.DebtPrincipal) v.copy(source = Source.Filing("Analyst-confirmed amount")) else v))
    PublicFinancials.supplement(reviewed, "annual.htm", "10-K", "annual", bytes("trgp"))(LineItem.DebtPrincipal, period) should be(BigDecimal("16522.6"))
    PublicFinancials.supplement(input, "annual.htm", "10-K", "annual", bytes("trgp"),
      Set(LineItem.DebtPrincipal -> period))(LineItem.DebtPrincipal, period) should be(BigDecimal("16522.6"))
  }

  it should "reject incomplete maturity schedules and unreconciled instrument costs" in {
    val filing = XbrlInstance.parseInline("10-K", "annual", bytes("lyb"))
    val grid = base.copy(values = base.values ++ List(
      GridValue(LineItem.CurrentDebt, period, 814, Source.Filing("Reported")),
      GridValue(LineItem.LongTermDebtCarrying, period, 12124, Source.Filing("Reported"))))
    val incomplete = filing.copy(facts = filing.facts.filterNot(_.concept == "LongTermDebtMaturitiesRepaymentsOfPrincipalAfterYearFive"))
    DebtMaturities.supplement(grid, incomplete, Source.Filing.apply) should be(grid)
    val altered = filing.copy(facts = filing.facts.map(f => if (f.concept == "DeferredFinanceCostsNet") f.copy(text = "1000000000") else f))
    DebtMaturities.supplement(grid, altered, Source.Filing.apply) should be(grid)
  }

  it should "reconcile interim principal without requiring an annual maturity schedule" in {
    val stream = getClass.getResourceAsStream("/edgar/trgp-interim-debt.htm")
    val bytes = try stream.readAllBytes() finally stream.close()
    val interim = Period.balance("2026-09-30", LocalDate.of(2026, 9, 30))
    val input = GoldenGrid("Retained interim", List(
      GridValue(LineItem.Cash, interim, 100, Source.Filing("Period selection"))))
    val result = PublicFinancials.supplement(input, "interim.htm", "10-Q", "interim", bytes)
    result(LineItem.DebtPrincipal, interim) should be(BigDecimal("19210.9"))
    result(LineItem.CurrentDebt, interim) should be(BigDecimal("562.5"))
    result.get(LineItem.DebtPrincipal, interim).map(_.source.describe).getOrElse("") should include("reconciles exactly")
  }
}
