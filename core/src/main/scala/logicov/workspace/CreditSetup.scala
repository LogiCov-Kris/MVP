package logicov.workspace

import logicov.analysis.*
import logicov.deal.{AnalystInputs, DealRecord, EbitdaBasis}
import logicov.grid.{LineItem, Period}
import logicov.source.{Source, Sourced}

object CreditSetup {
  def build(deal: WorkspaceDeal, request: CreditSetupRequest): DealRecord = {
    deal.publicIssuer.flatMap(_.methodologyIssue).foreach(issue => throw new IllegalArgumentException(issue))
    require(request.identifier.matches("[A-Za-z0-9.-]{1,20}"), "Use a borrower reference of 1 to 20 letters, digits, periods or hyphens")
    require(request.year >= 1902 && request.year <= 2100, "Invalid fiscal year")
    require(List(request.facilityKind, request.maturity, request.agent, request.concentrationBasis, request.supportBasis, request.citation, request.reason)
      .forall(v => v.trim.nonEmpty && v.length <= 2000), "Complete the source reference, terms and judgment explanations")
    require(request.commitment > 0 && request.availability >= 0 && request.availability <= request.commitment, "Check the commitment and undrawn availability")
    require(request.hold.forall(v => v > 0 && v <= request.commitment), "Hold must be positive and no greater than the facility commitment")
    require(request.covenantThreshold > 0 && (request.covenantKind != CovenantKind.MaxDebtToCapitalization || request.covenantThreshold < 1), "Check the covenant threshold; capitalization uses a fraction such as 0.60")
    require(request.annualEbitda.size == 3 && request.annualEbitda.forall(_ > 0), "Provide positive EBITDA for each of the three fiscal years")
    require(List(request.largestShare, request.priceLinkedShare).forall(v => v >= 0 && v <= 1), "Concentration shares must be between 0% and 100%")
    val document = deal.documents.find(d => d.id == request.documentId && !d.name.startsWith("generated-"))
      .getOrElse(throw new IllegalArgumentException("Choose a retained source document"))
    val source = Source.Upload(document.name, document.sha256, request.citation, request.reason)
    val years = List(request.year - 2, request.year - 1, request.year)
    val yearEnd = Period.yearEnd(request.year)
    val required = CreditRequirements.required(request.year)
    val missing = required.filter((item, period) => deal.grid.get(item, period).isEmpty)
    require(missing.isEmpty, "The grid needs these cited values before credit analysis: " + missing.map((item, period) => s"$item (${period.label})").mkString(", "))
    require(deal.grid(LineItem.InterestExpense, Period.fiscalYear(request.year)) > 0 && KeyRatios.grossDebt(deal.grid, yearEnd) > 0,
      "The current scorecard requires positive interest expense and gross debt; zero-debt or zero-interest cases require a separate methodology review")
    require(KeyRatios.grossDebt(deal.grid, yearEnd) + deal.grid(LineItem.TotalEquity, yearEnd) > 0, "Debt plus equity must be positive for capitalization analysis")
    val calculated = ProfilePrefill.annualEbitda(deal.grid, request.year)
      .filter(s => s.value.split(",").toList.map(v => BigDecimal(v.trim)) == request.annualEbitda)
    val earningsSource = calculated.fold[Source](source)(s => Source.Derived(s.explanation + " " + s.sources.map(_.describe).mkString("; ")))
    val profile = CreditProfile(
      Facility(request.facilityKind, request.action, Sourced(request.maturity, source), Sourced(request.agent, source)),
      Sourced(request.commitment, source), Sourced(request.availability, source),
      Covenant(request.covenantKind, Sourced(request.covenantThreshold, source)), None,
      years.zip(request.annualEbitda).map((year, amount) => AnnualFigure(year, amount, earningsSource)), Nil,
      Sourced(request.largestShare, source), Sourced(request.priceLinkedShare, source), request.concentrationBasis,
      None, None, request.customerOverTenPercent, request.support, Nil, None, Nil, Nil, None,
      request.hold.map(v => Sourced(v, Source.Derived("Analyst-entered bank hold; distinct from the disclosed facility commitment"))))
    val identifier = deal.publicIssuer.map(_.ticker).filter(_.nonEmpty).getOrElse(request.identifier.toUpperCase)
    val cik = deal.publicIssuer.fold(0L)(_.cik)
    val inputs = AnalystInputs(identifier, cik, request.support, request.supportBasis, Nil, None,
      request.customerOverTenPercent, None, EbitdaBasis(None, Some(if (calculated.nonEmpty) "Analyst-confirmed unadjusted EBITDA" else "Analyst-confirmed EBITDA"), None),
      false, None, Nil, None, Nil)
    val interim = deal.grid.values.map(_.period).filter(p => p.start.nonEmpty && p.end.isAfter(yearEnd.end))
      .sortBy(p => (p.end.toEpochDay, -p.start.fold(0L)(_.toEpochDay))).lastOption.getOrElse(Period.fiscalYear(request.year))
    val latest = deal.grid.values.map(_.period).filter(p => p.start.isEmpty && !p.end.isBefore(yearEnd.end))
      .sortBy(_.end.toEpochDay).lastOption.getOrElse(yearEnd)
    val created = DealRecord(deal.grid.entity, identifier, cik, SpreadPeriods(years, interim, latest),
      deal.grid, profile, Map.empty, Nil, inputs)
    val record = deal.record.fold(created) { previous =>
      previous.copy(grid = deal.grid, periods = created.periods, profile = profile.copy(
        agencyRatings = previous.profile.agencyRatings, segments = previous.profile.segments,
        ltmEbitda = previous.profile.ltmEbitda, commodityModifier = previous.profile.commodityModifier,
        contractLifeYears = previous.profile.contractLifeYears, ratingOverride = previous.profile.ratingOverride,
        stressScenarios = previous.profile.stressScenarios, fundedDebt = previous.profile.fundedDebt,
        proForma = previous.profile.proForma), inputs = previous.inputs.copy(support = request.support,
        supportBasis = request.supportBasis, customerOverTenPercent = request.customerOverTenPercent,
        ratingReview = previous.profile.ratingOverride.map(_ => "Review the existing rating override after changing the credit profile")))
    }
    CreditAnalysis.run(record)
    record
  }
}
