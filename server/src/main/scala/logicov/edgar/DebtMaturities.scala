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
      val aggregateBridge = for {
        total <- consolidated("LongTermDebt")
        carrying <- grid.get(LineItem.LongTermDebtCarrying, period)
        current <- grid.get(LineItem.CurrentDebt, period)
        leases <- grid.get(LineItem.FinanceLeases, period)
        costs <- consolidated("UnamortizedDebtIssuanceExpense")
        discounts = facts.filter(_.concept == "DebtInstrumentUnamortizedDiscount").groupBy(_.dimensions)
        currentCosts = facts.filter(_.concept == "UnamortizedDebtIssuanceExpenseCurrent").groupBy(_.dimensions)
        if discounts.nonEmpty && currentCosts.nonEmpty &&
          discounts.values.forall(rows => rows.map(_.amount).distinct.size == 1 && rows.head.amount >= 0) &&
          currentCosts.values.forall(rows => rows.map(_.amount).distinct.size == 1) &&
          !facts.exists(f => Set("DebtInstrumentUnamortizedPremium", "HedgedLiabilityFairValueHedgeCumulativeIncreaseDecrease").contains(f.concept) && f.amount != 0)
        discount = discounts.values.map(_.head.amount).sum
        currentCost = currentCosts.values.map(_.head.amount.abs).sum
        amount = total.amount - leases.value * Million + discount + costs.amount + currentCost
        if total.amount == (carrying.value + current.value) * Million && amount > 0 && costs.amount >= 0 &&
          consolidated("DebtInstrumentCarryingAmountNet").forall(_.amount == amount)
      } yield amount -> s"Aggregate debt reconciles exactly: carrying debt ${carrying.value + current.value} less finance leases ${leases.value} plus discounts ${discount / Million}, noncurrent issuance costs ${costs.amount / Million} and current issuance costs ${currentCost / Million}."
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
      val replaceable = existing.forall { value =>
        val extracted = value.source match {
          case Source.Xbrl("DebtInstrumentCarryingAmount", _, _) => true
          case Source.Upload(_, _, "Statement detail", excerpt) => excerpt.startsWith("DebtInstrumentCarryingAmount;")
          case _ => false
        }
        extracted && consolidated("DebtInstrumentCarryingAmount").exists(_.amount == value.value * Million)
      }
      val scheduled = Option.when(schedule.size == Buckets.size && schedule.forall(_.amount >= 0) && principal > 0 &&
        (explicitTotal || reconciliation.flatten.nonEmpty)) {
        val basis = if (explicitTotal) "The complete maturity schedule equals the separately disclosed aggregate debt amount."
          else reconciliation.flatten.getOrElse(throw new IllegalStateException("Debt reconciliation missing"))
        principal -> s"Complete principal maturity schedule ${schedule.map(_.amount / Million).mkString(" + ")} = ${principal / Million}. $basis"
      }
      scheduled.orElse(aggregateBridge).filter(_ => replaceable).map { (amount, basis) =>
        GridValue(LineItem.DebtPrincipal, period, amount / Million, source(
          s"USD millions at ${period.end}: $basis Finance leases remain separate from debt principal."))
      }
    }
    grid.copy(values = grid.values.filterNot(v => replacements.exists(r => r.item == v.item && r.period == v.period)) ++ replacements)
  }
}
