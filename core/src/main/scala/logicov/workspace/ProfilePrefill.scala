package logicov.workspace

import logicov.grid.{GoldenGrid, LineItem, Period}
import logicov.analysis.FacilityAction
import logicov.rating.Support

object ProfilePrefill {
  def recorded(deal: WorkspaceDeal): Map[ProfileField, String] = deal.record.fold(Map.empty[ProfileField, String]) { record =>
    val p = record.profile
    Map(ProfileField.Identifier -> record.ticker, ProfileField.Year -> record.periods.lastYear.toString,
      ProfileField.Ebitda -> p.annualEbitda.sortBy(_.year).map(_.value).mkString(", "),
      ProfileField.FacilityKind -> p.facility.kind, ProfileField.Action -> FacilityAction.values.indexOf(p.facility.action).toString,
      ProfileField.Maturity -> p.facility.maturity.value, ProfileField.Agent -> p.facility.agent.value,
      ProfileField.Commitment -> p.commitment.value.toString, ProfileField.Availability -> p.availability.value.toString,
      ProfileField.Covenant -> (p.covenant.kind.ordinal + 1).toString, ProfileField.Threshold -> p.covenant.threshold.value.toString,
      ProfileField.Concentration -> (p.largestShare.value * 100).toString, ProfileField.ConcentrationBasis -> p.concentrationBasis,
      ProfileField.PriceLinked -> (p.priceLinkedShare.value * 100).toString, ProfileField.Customer -> (if (p.customerOverTenPercent) "1" else "0"),
      ProfileField.Support -> Support.values.indexOf(p.support).toString, ProfileField.SupportBasis -> record.inputs.supportBasis,
      ProfileField.Hold -> p.hold.fold("")(_.value.toString),
      ProfileField.Recommendation -> deal.recommendation.ordinal.toString,
      ProfileField.RecommendationBasis -> deal.recommendationBasis)
  }
  def annualEbitda(grid: GoldenGrid, year: Int): Option[ProfileSuggestion] = {
    val periods = (year - 2 to year).map(Period.fiscalYear).toList
    val components = periods.map(p => List(LineItem.PretaxIncome, LineItem.InterestExpense, LineItem.Depreciation).flatMap(grid.get(_, p)))
    if (components.forall(_.size == 3)) Some(ProfileSuggestion(ProfileField.Ebitda,
      components.map(_.map(_.value).sum.bigDecimal.stripTrailingZeros.toPlainString).mkString(", "),
      "Calculated EBITDA = pretax income + interest expense + depreciation, depletion and amortization. This is unadjusted EBITDA, not covenant or management-adjusted EBITDA. Confirm the appropriate basis before building the analysis.",
      components.flatten.map(_.source).distinct)) else None
  }

  def suggestions(deal: WorkspaceDeal): List[ProfileSuggestion] = {
    val year = deal.grid.values.filter(_.period.label.startsWith("FY")).map(_.period.end.getYear).maxOption
    deal.publicIssuer.toList.map(i => ProfileSuggestion(ProfileField.Identifier, i.ticker, "SEC issuer identity", Nil)) ++
      year.toList.map(y => ProfileSuggestion(ProfileField.Year, y.toString, "Latest retained annual financial period", Nil)) ++
      year.toList.flatMap(y => annualEbitda(deal.grid, y))
  }
}
