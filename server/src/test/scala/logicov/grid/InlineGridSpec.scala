package logicov.grid

import logicov.edgar.{InstanceFact, XbrlInstance}
import logicov.source.Source
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class InlineGridSpec extends AnyFlatSpec with Matchers {
  "Retained statement supplementation" should "add missing detail without replacing analyst values or using segment-only facts" in {
    val period = Period.fiscalYear(2025)
    def fact(name: String, amount: String, dimensions: Map[String, String] = Map.empty): InstanceFact =
      InstanceFact(name, period.start, period.end, dimensions, Some("USD"), amount)
    val source = Source.Filing("Retained filing")
    val grid = GoldenGrid("Borrower", List(GridValue(LineItem.Revenue, period, 123, source)))
    val instance = XbrlInstance("10-K", "annual", List(
      fact("Revenues", "999000000"), fact("CostsAndExpenses", "40000000"),
      fact("CostOfGoodsAndServicesSold", "12000000", Map("ProductAxis" -> "MarketingMember")),
      fact("GeneralAndAdministrativeExpense", "5000000"), fact("GeneralAndAdministrativeExpense", "6000000")), Map.empty)
    val result = GridBuilder.supplement(grid, instance, Source.Filing(_))
    result(LineItem.Revenue, period) should be(BigDecimal(123))
    result(LineItem.ReportedCostsAndExpenses, period) should be(BigDecimal(40))
    result.get(LineItem.CostOfRevenue, period) should be(None)
    result.get(LineItem.GeneralAdministrativeExpense, period) should be(None)
  }
}
