package logicov.memo

import logicov.analysis.{CovenantKind, CreditAnalysis}

object EquitySensitivity {
  def build(analysis: CreditAnalysis): MemoTable = {
    val test = analysis.stress.flatMap(_.capitalizationCovenant)
      .filter(_ => analysis.record.profile.covenant.kind == CovenantKind.MaxDebtToCapitalization)
      .filter(_.equity > 0)
    val rows = test.toList.flatMap { capital =>
      List(0, 20, 30, 40).map { reduction =>
        val change = -BigDecimal(reduction) / 100
        val equity = capital.equity * (1 + change)
        List(s"$reduction% earnings / equity decline", (100 - reduction).toString,
          Format.millions(equity), capital.actualOption(0, capital.equity * change).fold("n.m.")(Format.percent(_)))
      }
    }
    MemoTable("SUPPLEMENTARY EQUITY SENSITIVITY", List("Assumption", "Equity market-value index (base 100)",
      "Assumed book equity ($ mm)", "Debt / assumed book capitalization"), rows,
      Some("Two separate illustrations use the same 20%, 30% and 40% shocks. The market-value index assumes positive net earnings and equity market value decline proportionately at a constant P/E multiple and share count. An EBITDA decline alone does not establish the same net-earnings decline. The balance-sheet illustration separately assumes reported book equity falls by those percentages, with debt fixed; it is not a forecast or a consequence of share-price changes. No market capitalization amount is inferred from book equity, and no contractual compliance conclusion is made from the market-value index. The actual covenant and reverse book-equity stress appear separately."))
  }
}
