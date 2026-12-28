package logicov.edgar

import logicov.grid.{GoldenGrid, GridValue, LineItem}
import logicov.source.Source

object DebtMaturities {
  private val Million = BigDecimal(1000000)
  private val Buckets = List("LongTermDebtMaturitiesRepaymentsOfPrincipalInNextTwelveMonths",
    "LongTermDebtMaturitiesRepaymentsOfPrincipalInYearTwo", "LongTermDebtMaturitiesRepaymentsOfPrincipalInYearThree",
    "LongTermDebtMaturitiesRepaymentsOfPrincipalInYearFour", "LongTermDebtMaturitiesRepaymentsOfPrincipalInYearFive",
    "LongTermDebtMaturitiesRepaymentsOfPrincipalAfterYearFive")

  def supplement(grid: GoldenGrid, filing: XbrlInstance, source: String => Source): GoldenGrid = {
    val replacements = grid.values.map(_.period).filter(_.isInstant).distinct.flatMap { period =>
      val facts = filing.facts.filter(f => f.isUsd && f.start.isEmpty && f.end == period.end).distinct
      def consolidated(concept: String): Option[InstanceFact] = {
        val found = facts.filter(f => f.concept == concept && f.dimensions.isEmpty)
        Option.when(found.nonEmpty && found.map(_.amount).distinct.size == 1)(found.head)
      }
      def instruments(concept: String): Option[List[InstanceFact]] = {
        val grouped = facts.filter(f => f.concept == concept && f.dimensions.contains("DebtInstrumentAxis") &&
          f.dimensions.keySet.subsetOf(Set("DebtInstrumentAxis", "LegalEntityAxis", "ConsolidatedEntitiesAxis"))).groupBy(_.dimensions("DebtInstrumentAxis"))
        Option.when(grouped.nonEmpty && grouped.values.forall(_.map(_.amount).distinct.size == 1))(
          grouped.toList.sortBy(_._1).map(_._2.head))
      }
      val schedule = Buckets.flatMap(consolidated)
      val principal = schedule.map(_.amount).sum
      val explicitTotal = consolidated("DebtInstrumentCarryingAmountNet").exists(_.amount == principal)
      val reconciliation = for {
        carrying <- grid.get(LineItem.LongTermDebtCarrying, period)
        current <- grid.get(LineItem.CurrentDebt, period)
        discounts <- instruments("DebtInstrumentUnamortizedDiscount")
        costs <- instruments("DeferredFinanceCostsNet")
        hedge <- consolidated("HedgedLiabilityFairValueHedgeCumulativeIncreaseDecrease")
        if discounts.forall(_.amount >= 0) && costs.forall(_.amount >= 0)
      } yield {
        val bridge = (carrying.value + current.value) * Million + discounts.map(_.amount).sum + costs.map(_.amount).sum - hedge.amount
        val rounded = schedule ++ discounts ++ costs :+ hedge
        val tolerance = rounded.flatMap(_.decimals).map { d =>
          (if (d < 0) BigDecimal(10).pow(-d) else BigDecimal(1) / BigDecimal(10).pow(d)) / 2
        }.sum
        val difference = (principal - bridge).abs
        Option.when(difference <= tolerance && difference <= principal / 1000)(
          s"Carrying debt ${(carrying.value + current.value)} plus disclosed instrument discounts ${discounts.map(_.amount).sum / Million} plus issuance costs ${costs.map(_.amount).sum / Million} less signed hedge adjustment ${hedge.amount / Million}; rounded bridge difference ${difference / Million} is within disclosed precision.")
      }
      val existing = grid.get(LineItem.DebtPrincipal, period)
      val replaceable = existing.forall(_.source match {
        case Source.Xbrl("DebtInstrumentCarryingAmount", _, _) => true
        case _ => false
      })
      Option.when(replaceable && schedule.size == Buckets.size && schedule.forall(_.amount >= 0) && principal > 0 &&
        (explicitTotal || reconciliation.flatten.nonEmpty)) {
        val basis = if (explicitTotal) "The complete maturity schedule equals the separately disclosed aggregate debt amount."
          else reconciliation.flatten.getOrElse(throw new IllegalStateException("Debt reconciliation missing"))
        GridValue(LineItem.DebtPrincipal, period, principal / Million, source(
          s"USD millions at ${period.end}: complete principal maturity schedule ${schedule.map(_.amount / Million).mkString(" + ")} = ${principal / Million}. $basis Finance leases remain separate from scheduled debt principal."))
      }
    }
    grid.copy(values = grid.values.filterNot(v => replacements.exists(r => r.item == v.item && r.period == v.period)) ++ replacements)
  }
}
