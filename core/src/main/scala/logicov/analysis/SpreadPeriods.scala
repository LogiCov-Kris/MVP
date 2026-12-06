package logicov.analysis

import fabric.rw.*
import logicov.grid.{GoldenGrid, LineItem, Period}

case class SpreadPeriods(fiscalYears: List[Int], interim: Period, latest: Period) derives RW {
  def lastYear: Int = fiscalYears.last

  def all: List[Period] = fiscalYears.map(Period.fiscalYear) ++ fiscalYears.map(Period.yearEnd) ++ List(interim, latest)

  def reportedBalance(grid: GoldenGrid): Period = grid.values.map(_.period).filter(_.start.isEmpty)
    .sortBy(_.end.toEpochDay).lastOption.getOrElse(latest)
}

object SpreadPeriods {
  def forGrid(years: List[Int], grid: GoldenGrid): SpreadPeriods = {
    val yearEnd = Period.yearEnd(years.last)
    val interim = grid.values.map(_.period).filter(p => p.start.nonEmpty && p.end.isAfter(yearEnd.end))
      .sortBy(p => (p.end.toEpochDay, -p.start.fold(0L)(_.toEpochDay))).lastOption.getOrElse(Period.fiscalYear(years.last))
    val required = List(LineItem.CurrentDebt, LineItem.LongTermDebtCarrying, LineItem.DebtPrincipal, LineItem.Cash, LineItem.TotalEquity)
    val latest = grid.values.map(_.period).distinct.filter(p => p.start.isEmpty && !p.end.isBefore(yearEnd.end) && required.forall(grid.get(_, p).nonEmpty))
      .sortBy(_.end.toEpochDay).lastOption.getOrElse(yearEnd)
    SpreadPeriods(years, interim, latest)
  }
}
