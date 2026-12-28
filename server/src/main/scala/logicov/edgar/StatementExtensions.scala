package logicov.edgar

import logicov.grid.{GoldenGrid, GridValue, LineItem}
import logicov.source.Source

object StatementExtensions {
  private val Concepts = Map(
    LineItem.DividendsPaid -> "PaymentsOfOrdinaryDividendsCommonAndPreferredShareholders",
    LineItem.CurrentDebt -> "DebtCurrentNetOfIssuanceCost")

  def supplement(grid: GoldenGrid, filing: XbrlInstance, source: String => Source): GoldenGrid = {
    val additions = for {
      period <- grid.values.map(_.period).distinct
      (item, concept) <- Concepts.toList
      if item.flow != period.isInstant && grid.get(item, period).isEmpty
      amounts = filing.facts.filter(f => f.concept == concept && f.isUsd && f.dimensions.isEmpty &&
        f.start == period.start && f.end == period.end).map(_.amount).distinct
      if amounts.size == 1 && amounts.head >= 0
      amount = amounts.head / BigDecimal(1000000)
    } yield GridValue(item, period, amount, source(s"$concept; ${period.label}; reported USD millions $amount. Current debt is the reported carrying amount net of issuance costs; dividends include common and preferred shareholders."))
    grid.copy(values = grid.values ++ additions)
  }
}
