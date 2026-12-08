package logicov.edgar

import logicov.grid.{GoldenGrid, GridValue, LineItem}
import logicov.source.Source

object DebtBalances {
  private val Million = BigDecimal(1000000)
  private val DebtAxes = Set("LongtermDebtTypeAxis", "DebtInstrumentAxis", "CreditFacilityAxis")
  private val Amounts = Set("DebtInstrumentCarryingAmount", "LineOfCredit")

  /** Only supplement missing cells when the instrument schedule reconciles exactly to reported noncurrent debt. */
  def supplement(grid: GoldenGrid, filing: XbrlInstance, source: String => Source): GoldenGrid = {
    val additions = grid.values.map(_.period).filter(_.isInstant).distinct.flatMap { period =>
      val facts = filing.facts.filter(f => f.isUsd && f.start.isEmpty && f.end == period.end)
      def unique(concept: String): Option[BigDecimal] = {
        val amounts = facts.filter(f => f.concept == concept && f.dimensions.isEmpty).map(_.amount).distinct
        Option.when(amounts.size == 1)(amounts.head)
      }
      val instruments = facts.filter(f => Amounts.contains(f.concept) && f.dimensions.nonEmpty &&
        f.dimensions.keySet.subsetOf(DebtAxes) &&
        f.dimensions.get("LongtermDebtTypeAxis").exists(Set("SeniorNotesMember", "LineOfCreditMember")))
      val grouped = instruments.groupBy(_.dimensions)
      val unambiguous = grouped.nonEmpty && grouped.values.forall(_.map(_.amount).distinct.size == 1)
      val principal = grouped.values.map(_.head.amount).sum
      val supplemental = facts.filter(f => f.concept == "OtherLiabilitiesCurrent" &&
        f.dimensions.keySet == Set("TypeOfArrangementAxis") &&
        f.dimensions("TypeOfArrangementAxis").toLowerCase.contains("tradereceivablespurchaseagreement"))
      val arrangements = supplemental.groupBy(_.dimensions)
      val currentFinancing = arrangements.values.map(_.head.amount).sum
      val explicitNoOtherSecuredDebt = facts.exists(f => f.concept == "DebtInstrumentCarryingAmount" &&
        f.dimensions == Map("LongtermDebtTypeAxis" -> "SecuredDebtMember") && f.amount == 0)
      val unsupportedDebt = facts.exists(f => f.amount > 0 && (
        (Amounts.contains(f.concept) && f.dimensions.nonEmpty && !instruments.contains(f)) ||
          Set("ShortTermBorrowings", "CommercialPaper", "ShortTermDebtCurrent").contains(f.concept)))
      val reportedCurrent = LineItem.CurrentDebt.tags.flatMap(tag => unique(tag.name)).distinct
      val current = if (reportedCurrent.size == 1) Some(reportedCurrent.head)
        else if (reportedCurrent.isEmpty && currentFinancing > 0 && explicitNoOtherSecuredDebt &&
          arrangements.values.forall(_.map(_.amount).distinct.size == 1) && !unsupportedDebt) Some(currentFinancing)
        else None
      val reconciled = for {
        carrying <- unique("LongTermDebtNoncurrent")
        discount <- unique("DebtInstrumentUnamortizedDiscountPremiumNet")
        costs <- unique("UnamortizedDebtIssuanceExpense")
        due <- current
        if unambiguous && !unsupportedDebt && due >= 0 && costs >= 0 &&
          principal - discount - costs == carrying &&
          grid.get(LineItem.LongTermDebtCarrying, period).exists(_.value * Million == carrying) &&
          grid.get(LineItem.CurrentDebt, period).forall(_.value * Million == due)
      } yield {
        val components = grouped.toList.sortBy(_._1.toString).map { (dimensions, rows) =>
          s"${dimensions.toList.sorted.map((axis, member) => s"$axis=$member").mkString(", ")}: ${rows.head.amount / Million}"
        }.mkString("; ")
        val currentBasis = if (reportedCurrent.nonEmpty) "reported current debt"
          else "trade receivables purchase agreement liabilities classified as current; other secured debt explicitly zero"
        val evidence = s"USD millions at ${period.end}: $components. Instrument total ${principal / Million} less net discounts ${discount / Million} less issuance costs ${costs / Million} = noncurrent carrying debt ${carrying / Million}. Current financing ${due / Million}: $currentBasis."
        List(GridValue(LineItem.CurrentDebt, period, due / Million, source(evidence)),
          GridValue(LineItem.DebtPrincipal, period, (principal + due) / Million, source(evidence)))
          .filter(v => grid.get(v.item, period).isEmpty)
      }
      reconciled.toList.flatten
    }
    grid.copy(values = grid.values ++ additions)
  }
}
