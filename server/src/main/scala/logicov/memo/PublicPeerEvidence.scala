package logicov.memo

import fabric.io.JsonParser
import logicov.edgar.EdgarClient
import logicov.grid.LineItem
import logicov.publiccompany.PublicFinancials

import java.nio.charset.StandardCharsets
import java.time.LocalDate

object PublicPeerEvidence {
  def load(cik: Long, year: Int): (String, String) = {
    require(cik > 0 && cik <= 9999999999L, "Invalid public peer")
    val client = new EdgarClient(sys.env.getOrElse("EDGAR_USER_AGENT", throw new IllegalStateException("SEC contact required")))
    val raw = JsonParser(new String(client.companyFactsBytes(cik), StandardCharsets.UTF_8))
    require(raw("cik").asLong == cik, "Peer issuer mismatch")
    val grid = PublicFinancials.grid(raw, LocalDate.of(year, 12, 31))
    val selected = Set(LineItem.Revenue, LineItem.NetIncomeAttributable, LineItem.OperatingCashFlow, LineItem.CashCapex,
      LineItem.Cash, LineItem.CurrentDebt, LineItem.LongTermDebtCarrying, LineItem.TotalAssets, LineItem.TotalEquity)
    val rows = grid.values.filter(v => selected.contains(v.item) && v.period.end.getYear == year &&
      (v.period.isInstant || v.period.label == s"FY$year")).map(v => s"${v.item}: ${Format.millions(v.value)} USD millions; ${v.period.label}, ended ${v.period.end}; ${v.source.describe}")
    val source = f"https://data.sec.gov/api/xbrl/companyfacts/CIK$cik%010d.json"
    (s"Public comparator: ${grid.entity}. Source: $source\n${rows.mkString("\n")}\nCompare reported fiscal periods and business scope; these figures alone do not establish competitive superiority.", source)
  }
}
