package logicov.workspace

import logicov.analysis.{CovenantKind, CreditAnalysis, KeyRatios, StressScenario}
import logicov.grid.{LineItem, Period}
import logicov.memo.{Format, MemoBlock, MemoContext, MemoRenderer, MemoTemplate, NarrativeText}
import logicov.rating.Support

object RecordNarratives {
  def build(deal: WorkspaceDeal, template: MemoTemplate): Map[String, NarrativeText] = {
    val record = deal.record.getOrElse(throw new IllegalArgumentException("Complete the credit profile before drafting"))
    val analysis = CreditAnalysis.run(record)
    val profile = record.profile
    val grid = record.grid
    val year = record.periods.lastYear
    val annual = Period.fiscalYear(year)
    val latest = record.periods.latest
    val ratios = analysis.ratios
    val covenant = analysis.covenant
    val c = MemoContext.build(analysis, latest.end, deal.id)
    def amount(value: BigDecimal): String = s"USD ${Format.millions(value)} million"
    def read(item: LineItem, period: Period): Option[BigDecimal] = grid.get(item, period).map(_.value)
    def statement(item: LineItem, label: String, period: Period): String =
      read(item, period).fold("")(v => s"$label was ${amount(v)} for ${period.label}.")
    def paragraphs(parts: String*): String = parts.filter(_.trim.nonEmpty).mkString("\n\n")
    def trend(item: LineItem, label: String): String = {
      val points = record.periods.fiscalYears.flatMap(y => read(item, Period.fiscalYear(y)).map(y -> _))
      points match {
        case first :: rest if rest.nonEmpty =>
          val last = rest.last
          val movement = if (last._2 > first._2) "increased" else if (last._2 < first._2) "decreased" else "was unchanged"
          val percent = Option.when(first._2 > 0 && last._2 != first._2)(s" (${Format.percent((last._2 - first._2) / first._2)} over the period)").getOrElse("")
          s"$label $movement from ${amount(first._2)} in FY${first._1} to ${amount(last._2)} in FY${last._1}$percent."
        case _ => statement(item, label, annual)
      }
    }
    val liquidity = {
      val cash = grid(LineItem.Cash, latest)
      val due = grid(LineItem.CurrentDebt, latest)
      val available = profile.availability.value
      s"At ${Format.date(latest.end)}, cash of ${amount(cash)} and recorded undrawn availability of ${amount(available)} provide ${amount(cash + available)} of stated liquidity against ${amount(due)} of current debt. " +
        (if (due > 0) s"The resulting liquidity cover is ${Format.multiple((cash + available) / due)}. " else "With no positive current-debt balance, a maturity coverage multiple is not meaningful. ") +
        "Availability is subject to the facility conditions; this comparison does not deduct operating cash needs or assume unrestricted access to every cash balance."
    }
    val earnings = s"The rating uses EBITDA of ${amount(ratios.ebitda)} on ${if (profile.ltmEbitda.nonEmpty) "the recorded LTM basis" else s"the FY$year basis"}, with net leverage of ${Format.multiple(ratios.netLeverage)} and interest coverage of ${Format.multiple(ratios.interestCoverage)}. " +
      "The source and adjustments for EBITDA are retained separately from reported net income."
    val covenantText = {
      val position = if (covenant.headroom < 0) "exceeds" else "is within"
      s"The recorded maintenance test is ${c.value("covenant.description")}. The calculated ratio of ${c.value("covenant.actual")} $position that limit, with ${c.value("covenant.headroom")} of headroom. " +
        (if (profile.covenant.indicative) "The threshold is an indicative proxy, not a verified contractual compliance conclusion. " else "The calculation uses the recorded threshold and basis; the executed definition and compliance certificate govern. ") +
        (profile.covenant.kind match {
          case CovenantKind.MaxDebtToCapitalization => "The test uses carrying debt and equity. It must not be substituted with an EBITDA leverage covenant; earnings deterioration affects this test only through an explicitly modeled balance-sheet change."
          case CovenantKind.MaxNetLeverage => "The standard calculation uses principal debt plus finance leases, less cash, divided by recorded EBITDA. Agreement-specific permitted add-backs, exclusions and netting restrictions require reconciliation before certifying compliance."
        })
    }
    val cashFlow = {
      val ocf = grid(LineItem.OperatingCashFlow, annual)
      val capex = grid(LineItem.CashCapex, annual)
      val free = ocf - capex
      val distributions = read(LineItem.DividendsPaid, annual).fold("Dividends are not available in the selected period; no distribution coverage is assumed.") { dividends =>
        s"Dividends of ${amount(dividends)} leave ${amount(free - dividends)} after capital expenditure and dividends. " +
          (if (free - dividends < 0) "The resulting shortfall requires cash balances, financing or a change in spending/distributions; it is not self-funded by this period's operating cash flow."
          else "This residual is before acquisitions, debt repayments and other financing uses, so it is not automatically available to reduce debt.")
      }
      s"FY$year operating cash flow was ${amount(ocf)}, compared with cash capital expenditures of ${amount(capex)}. Free cash flow on the grid basis was ${amount(free)}. $distributions " +
        "This definition is operating cash flow less cash capital expenditure and may differ from management's adjusted free cash flow."
    }
    val concentration = s"The recorded largest concentration is ${Format.percent(profile.largestShare.value)} (${profile.concentrationBasis}). Commodity-price-linked exposure is ${Format.percent(profile.priceLinkedShare.value)}. " +
      "These are separate dimensions of risk: concentration does not identify a single commodity, and commodity sensitivity does not by itself establish a lack of customer diversification."
    val stressText = analysis.stress.fold("A complete stress calculation requires a cited dividend amount as well as operating cash flow and capital spending. Missing distributions are not assumed to be zero.") { stress =>
      val scenarios = List(BigDecimal("-0.2"), BigDecimal("-0.3"), BigDecimal("-0.4")).map { change =>
        val row = stress.run(StressScenario(s"EBITDA ${Format.percent(change, 0)}", ebitdaChange = change))
        val actual = profile.covenant.kind match {
          case CovenantKind.MaxNetLeverage => row.leverage.map(Format.multiple).getOrElse("not meaningful")
          case CovenantKind.MaxDebtToCapitalization => stress.capitalizationCovenant.map(t => Format.percent(t.actual(0))).getOrElse("not available")
        }
        val position = row.covenantHeadroom.fold("cannot be evaluated")(v => if (v < 0) "exceeds the recorded limit" else "remains within the recorded limit")
        s"At ${Format.percent(change.abs, 0)} lower EBITDA, the covenant ratio is $actual and $position; modeled cash after capex and dividends is ${amount(row.cashAfterCapexAndDividends)}."
      }
      paragraphs("The sensitivities reduce EBITDA by 20%, 30% and 40%; they are not forecasts. Debt, interest, capital expenditure and dividends are held fixed, and the EBITDA change flows one-for-one into operating cash flow. " +
        (if (profile.covenant.kind == CovenantKind.MaxDebtToCapitalization) "Debt and equity remain unchanged in these EBITDA-only cases, so the capitalization covenant does not move even when cash generation weakens. The supplementary equity sensitivity separately illustrates a constant-P/E market-value decline and an explicit book-equity haircut; a stock-price decline does not automatically reduce accounting equity." else "With net debt fixed, lower positive EBITDA increases leverage and reduces covenant headroom."), scenarios.mkString(" "),
        "The table also shows any additional analyst scenarios. Refinancing capacity, working-capital changes, taxes and management responses are not predicted by these mechanical tests.")
    }
    def financial(subsection: String): String = subsection match {
      case title if title.contains("Summary") => paragraphs(trend(LineItem.Revenue, "Revenue"), trend(LineItem.NetIncomeAttributable, "Net income attributable to the parent"), earnings,
        if (record.periods.interim == annual) "" else statement(LineItem.Revenue, "Interim revenue", record.periods.interim) + " Interim and full-year figures cover different durations and are not directly comparable growth rates. Business causes and one-off effects require the cited disclosures and analyst assessment.")
      case title if title.contains("Income Statement") =>
        val margin = for { revenue <- read(LineItem.Revenue, annual) if revenue > 0; operating <- read(LineItem.OperatingIncome, annual) } yield
          s"FY$year operating margin was ${Format.percent(operating / revenue)} on operating income of ${amount(operating)}."
        val segments = profile.segments.flatMap(s => s.sales.get(year).map(v => s"${s.name}: ${amount(v)}"))
        paragraphs(margin.getOrElse("Operating margin is not computed where the selected revenue or operating-income basis is unavailable."), earnings,
          if (segments.nonEmpty) s"Recorded FY$year segment sales are ${segments.mkString("; ")}. Segment totals may include intersegment sales or eliminations; the segment table states its basis." else "A segment breakdown has not been retained in this record. No segment shares are inferred from the company name or industry.", concentration)
      case title if title.contains("Balance Sheet") => paragraphs(
        statement(LineItem.TotalAssets, "Total assets", latest) + " " + statement(LineItem.TotalEquity, "Total equity", latest),
        s"At ${Format.date(latest.end)}, principal debt plus finance leases was ${amount(KeyRatios.grossDebt(grid, latest))}, versus carrying debt of ${amount(grid(LineItem.CurrentDebt, latest) + grid(LineItem.LongTermDebtCarrying, latest))}. These bases are distinct; discounts, premiums, issue costs and lease treatment must not be silently mixed. The rating's debt and cash basis follows the recorded EBITDA measurement date.", liquidity)
      case title if title.contains("Funded Debt") => paragraphs(
        if (profile.fundedDebt.nonEmpty) "The retained funded-debt schedule identifies " + profile.fundedDebt.map(d => s"${d.instrument} (${d.status})").mkString("; ") + ". The table preserves the instrument terms and source dates; it is not an assertion that all instruments share the revolver's maturity."
        else "An instrument-level funded-debt schedule has not been retained. The reported current and long-term debt balances establish the financial basis but do not establish individual maturities or refinancing terms.",
        s"The reviewed facility is ${c.value("facility.summary")}, administered by ${profile.facility.agent.value}. Recorded undrawn availability is ${amount(profile.availability.value)}. A commitment is not the same as a funded balance, and a maturity extension is not assumed without documented terms.")
      case title if title.contains("Cash Flow") => paragraphs(trend(LineItem.OperatingCashFlow, "Operating cash flow"), cashFlow)
      case _ => paragraphs(earnings,
        s"The average annual free-cash-flow-to-debt measure is ${Format.percent(ratios.fcfToDebt)} across the recorded fiscal years. This is a historical ratio, not a projected debt-paydown rate.",
        profile.proForma.fold("No quantified pro forma action has been entered. The analysis does not invent a forecast or assume management guidance has been achieved.")(p =>
          s"The recorded illustration, ${p.event}, changes cash by ${amount(p.cashChange)} and debt by ${amount(p.debtChange)}. " + p.ebitda.fold("EBITDA is held at the recorded basis. ")(v => s"Illustrative EBITDA is ${amount(v)}. ") + "Its source and assumptions are shown in the pro forma table; it is not a complete forecast."))
    }
    def prose(section: String, subsection: String): String = section match {
      case "Executive Summary" => paragraphs(
        s"${record.borrower} is reviewed for ${c.value("facility.summary")}. The proposed action is ${profile.facility.action.label.toLowerCase}. The analyst records the credit recommendation separately in the cover and Recommendation section; approving the financial inputs does not itself approve the lending decision.",
        earnings, s"The final risk rating is ${c.value("rating.mapping")}, from a calculated composite of ${c.value("rating.composite")}." +
          profile.ratingOverride.fold("")(_ => " " + c.value("rating.override")), covenantText)
      case "Financial Analysis" => financial(subsection)
      case "Company Leadership and Management Team" => paragraphs(
        if (record.officers.nonEmpty) "Retained disclosures identify " + record.officers.take(5).map(o => s"${o.name}, ${o.title}").mkString("; ") + ". The table retains the disclosed backgrounds. These are as-of-source appointments; continuity and later succession events must be checked against subsequent disclosures."
        else "Officer biographies have not been retained in the structured record. The analyst should document relevant management experience, succession and execution capability before relying on a management assessment.",
        s"Ownership support is recorded as ${profile.support}. ${record.inputs.supportBasis} Ownership support is a scorecard judgment, not a documented guarantee or an unconditional source of repayment.")
      case "Industry and Competitive Analysis" => paragraphs(concentration,
        if (record.peers.nonEmpty) "The comparison uses retained data for " + record.peers.map(_.ticker).mkString(", ") + ". Financial periods, currency, leverage definitions and ratings dates are shown separately. A stronger or weaker peer metric is not by itself evidence of competitive advantage; business mix and operating constraints require a supported analyst assessment. Missing peer values are not zero."
        else "No peer financial dataset has been retained for this record. The analysis makes no unsupported peer ranking. The analyst can supplement industry economics and competitive positioning with cited evidence.",
        if (profile.priceLinkedShare.value > 0) "Commodity exposure creates a channel through which market prices can affect earnings and debt-service capacity. The amount of a price shock reaching EBITDA depends on contracts, costs, hedging and product mix; a one-for-one commodity-price pass-through is not assumed."
        else "The recorded commodity-price-linked share is zero. That judgment does not eliminate volume, counterparty, cost or refinancing risk, and it is not evidence that all revenue is contractually guaranteed.")
      case "Covenant Evaluation" => paragraphs(covenantText,
        "Headroom measures the difference between the recorded limit and calculated ratio, not a permission to incur additional debt. Cure rights, testing frequency and baskets must be supported by the facility documents; their absence from the extracted record is not evidence that no such terms exist.")
      case "Risk Rating" =>
        val strongest = analysis.rating.components.filter(_.score == analysis.rating.components.map(_.score).min)
        val weakest = analysis.rating.components.filter(_.score == analysis.rating.components.map(_.score).max)
        val drivers = "The strongest internal assessments are " + strongest.map(s => s"${s.component.label.toLowerCase} (${s.basis})").mkString("; ") +
          ". The weaker assessments are " + weakest.map(s => s"${s.component.label.toLowerCase} (${s.basis})").mkString("; ") +
          "." + (if (profile.support == Support.Neutral) " Neutral ownership support is not a guarantee and is not an adverse support finding." else "")
        val comparison = profile.agencyRatings.map { agency =>
          val gap = analysis.rating.notchesVersus(agency.rating)
          val position = if (gap == 0) "aligns with" else s"is ${gap.abs} notch${if (gap.abs == 1) "" else "es"} ${if (gap < 0) "stronger" else "more conservative"} than"
          s"The final internal risk rating $position ${agency.house} ${agency.rating} (${agency.outlook}; ${agency.asOf}). The internal result follows the disclosed ratio anchors and weighted assessments above. The methodology comparison below explains the agency framework and the relevant recorded credit drivers; a dated issuer rating action is needed to attribute its actual rationale."
        }
        paragraphs((drivers :: comparison)* )
      case "Loan Structure and Pricing Rationale" => paragraphs(
        s"The facility under review is ${c.value("facility.summary")}, with ${profile.facility.agent.value} as the recorded agent or lender. The action is ${profile.facility.action.label.toLowerCase}. Undrawn availability of ${amount(profile.availability.value)} is used in the liquidity analysis, subject to facility conditions.",
        c.value("facility.pricing"), "Structure and pricing must be assessed alongside the actual maintenance covenant and repayment capacity. The analysis does not infer collateral, guarantees, fees or a lending margin from the rating alone.")
      case "Stress Testing" => stressText
      case "Key Risk Factors and Mitigants" =>
        val risks = List(
          (if (profile.priceLinkedShare.value >= BigDecimal("0.5")) 10 else 5) -> s"Risk: Commodity and market exposure. $concentration Mitigant: The recorded sensitivities quantify repayment effects at the stated earnings reductions. They provide a review framework, not evidence that hedging or contracts eliminate the exposure.",
          (if (covenant.headroom < 0) 11 else 8) -> s"Risk: Leverage and covenant capacity. Net leverage is ${Format.multiple(ratios.netLeverage)} and recorded covenant headroom is ${c.value("covenant.headroom")}. Mitigant: The actual recorded covenant is tested explicitly, with retained input sources and sensitivity results. Any breach or indicative threshold requires resolution rather than treating the ratio calculation as a compliance certificate.",
          7 -> s"Risk: Liquidity and refinancing. Current debt of ${amount(grid(LineItem.CurrentDebt, latest))} creates a repayment requirement at the latest balance-sheet date. Mitigant: Cash plus recorded undrawn availability totals ${amount(grid(LineItem.Cash, latest) + profile.availability.value)}. Facility access conditions and operating cash needs limit how much of that amount is available for maturities.",
          (if (profile.largestShare.value > BigDecimal("0.5")) 9 else 6) -> s"Risk: Concentration. The largest recorded exposure is ${Format.percent(profile.largestShare.value)} on the ${profile.concentrationBasis} basis. Mitigant: The concentration basis and source are explicit, allowing the analyst to evaluate correlated exposures. No unsupported customer, geographic or product diversification is asserted.",
          6 -> s"Risk: Cash allocation. Capital spending and distributions can absorb operating cash before debt reduction. Mitigant: $cashFlow",
          4 -> s"Risk: Execution and support. Management execution and the availability of ownership support cannot be established by a financial ratio alone. Mitigant: The recorded support rationale is: ${record.inputs.supportBasis} Any reliance on an enforceable guarantee or future management action requires separate documentary evidence.")
        risks.sortBy(-_._1).map(_._2).mkString("\n\n")
      case _ => ""
    }
    template.sections.zipWithIndex.flatMap { (section, index) =>
      var subsection = ""
      section.blocks.zipWithIndex.flatMap {
        case (MemoBlock.Subheading(text), _) => subsection = text; None
        case (_: MemoBlock.Narrative, block) if section.title != "Recommendation" =>
          Some(MemoRenderer.narrativeKey(index, block) -> NarrativeText(prose(section.title, subsection), Nil, calculated = true))
        case _ => None
      }
    }.toMap
  }
}
