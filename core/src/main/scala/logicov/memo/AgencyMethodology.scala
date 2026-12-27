package logicov.memo

import logicov.analysis.CreditAnalysis

object AgencyMethodology {
  def build(analysis: CreditAnalysis): MemoTable = {
    val profile = analysis.record.profile
    val metrics = s"Recorded net leverage ${Format.multiple(analysis.ratios.netLeverage)}; interest coverage ${Format.multiple(analysis.ratios.interestCoverage)}; " +
      s"commodity-price-linked share ${Format.percent(profile.priceLinkedShare.value)}; largest concentration ${Format.percent(profile.largestShare.value)} (${profile.concentrationBasis})."
    val rows = List(
      List("S&P", "Corporate methodology overview", "Business risk and cash-flow/leverage establish an anchor. Capital structure, financial policy, liquidity and other modifiers can change the standalone assessment.",
        "Compare the recorded leverage and coverage with cash-flow resilience, concentration and liquidity. Agency-adjusted debt, earnings and forward assumptions can differ from the financial grid."),
      List("Moody's", "Independent Exploration and Production methodology (December 2022; sector-specific example)", "The published E&P framework considers scale, resource-base quality and diversity, reinvestment needs and financial policy. Its scorecard does not capture every committee consideration.",
        "For an E&P borrower, assess reserve replacement and commodity exposure alongside leverage and liquidity. Do not apply this sector framework to a midstream, chemical, utility or financial borrower; use its applicable sector criteria."),
      List("Fitch", "Corporate Rating Criteria (January 2026)", "Forward-looking business and financial profiles are assessed using the relevant Sector Navigator, with operating environment and governance considerations.",
        "Assess competitive position, asset quality, diversification and sustainable cash generation alongside the recorded repayment measures. Sector-specific measures and agency adjustments may differ from the internal scorecard.")
    )
    MemoTable("AGENCY METHODOLOGY CONTEXT", List("Agency", "Published framework", "Analytical approach", "Application and reconciliation"), rows,
      Some(metrics + " These published frameworks explain analytical differences; they are not issuer-specific agency rationales or a reproduction of agency ratings. The internal scorecard remains independent. Use a dated issuer rating action to attribute an agency's actual conclusion. Methodology editions are identified rather than assumed current for every rating action."),
      links = Map(
        (0, 1) -> "https://www.spglobal.com/content/dam/spglobal/ratings/en/documents/pdfs/041019_howweratenonfinancialcorporateentities.pdf",
        (1, 1) -> "https://ratings.moodys.com/api/rmc-documents/396736",
        (2, 1) -> "https://assets.fitchratings.com/downloadFile?reportType=report&sfReport=false&slug=corporate-finance%2Fcorporate-rating-criteria-09-01-2026"))
  }
}
