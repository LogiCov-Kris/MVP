package logicov.ui

import everyui.component.Container
import logicov.grid.{GoldenGrid, LineItem}
import logicov.memo.Format
import org.scalajs.dom
import reactify.*

class FinancialStatementsPanel(width: () => Double, grid: GoldenGrid, inspect: Int => Unit) extends Container {
  size.width := width()
  private val root = dom.document.createElement("div").asInstanceOf[dom.html.Div]
  root.style.cssText = "position:absolute;top:0;left:0;right:0;font:14px Arial,sans-serif;"
  node.el.appendChild(root)
  private val incomeOrder = List(LineItem.Revenue, LineItem.CostOfRevenue, LineItem.ProductionExpense,
    LineItem.TransportationExpense, LineItem.ProductionTaxes, LineItem.ExplorationExpense,
    LineItem.GeneralAdministrativeExpense, LineItem.Depreciation, LineItem.ReportedCostsAndExpenses, LineItem.OperatingIncome,
    LineItem.InterestExpense, LineItem.PretaxIncome, LineItem.IncomeTax, LineItem.ContinuingIncome,
    LineItem.NetIncomeConsolidated, LineItem.NetIncomeAttributable, LineItem.CommonIncome)
  private val balanceOrder = List(LineItem.Cash, LineItem.AvailableForSaleSecurities, LineItem.Receivables,
    LineItem.Inventory, LineItem.CurrentAssets, LineItem.PropertyPlantEquipment, LineItem.Goodwill,
    LineItem.DeferredTaxAssets, LineItem.OtherNoncurrentAssets, LineItem.TotalAssets, LineItem.AccountsPayable, LineItem.CurrentDebt,
    LineItem.CurrentLiabilities, LineItem.LongTermDebtCarrying, LineItem.DeferredTaxes,
    LineItem.OtherNoncurrentLiabilities, LineItem.TotalLiabilities, LineItem.PreferredEquity,
    LineItem.NoncontrollingInterest, LineItem.TotalEquity, LineItem.DebtPrincipal,
    LineItem.FinanceLeases, LineItem.ReportedTotalDebt)
  private val flowOrder = List(LineItem.OperatingCashFlow, LineItem.ContinuingOperatingCashFlow,
    LineItem.DiscontinuedOperatingCashFlow, LineItem.CashCapex, LineItem.InvestingCashFlow,
    LineItem.FinancingCashFlow, LineItem.DividendsPaid)
  private def element(tag: String, text: String, parent: dom.Element): dom.html.Element = {
    val value = dom.document.createElement(tag).asInstanceOf[dom.html.Element]
    value.textContent = text
    parent.appendChild(value)
    value
  }
  private def render(): Unit = {
    root.textContent = ""
    root.style.color = if (Appearance.dark()) "#e5eaf4" else "#203344"
    var height = 0.0
    List(("Income statement", incomeOrder), ("Balance sheet", balanceOrder), ("Cash flow statement", flowOrder)).foreach { (title, order) =>
      val items = order.filter(item => grid.values.exists(_.item == item))
      if (items.nonEmpty) {
        val heading = element("h3", title, root)
        heading.style.cssText = "font-size:18px;margin:16px 0 12px;line-height:24px;"
        val scroll = element("div", "", root)
        scroll.style.cssText = "overflow-x:auto;border:1px solid #8795a655;border-radius:8px;"
        scroll.tabIndex = 0
        scroll.setAttribute("aria-label", s"$title by period; scroll horizontally for additional periods")
        val table = element("table", "", scroll)
        table.style.cssText = "border-collapse:collapse;width:100%;font-size:14px;"
        val periods = grid.values.filter(v => items.contains(v.item)).map(_.period).distinct.sortBy(p => (p.end.toEpochDay, p.start.fold(0L)(_.toEpochDay)))
        val header = element("tr", "", element("thead", "", table))
        ("USD millions" :: periods.map(_.label)).zipWithIndex.foreach { (label, index) =>
          val cell = element("th", label, header)
          cell.setAttribute("scope", "col")
          cell.style.cssText = s"padding:12px;text-align:${if (index == 0) "left" else "right"};white-space:nowrap;background:${if (Appearance.dark()) "#253148" else "#eef2f6"};height:44px;"
        }
        val body = element("tbody", "", table)
        items.foreach { item =>
          val row = element("tr", "", body)
          val label = item match {
            case LineItem.Cash => "Cash and cash equivalents"
            case LineItem.PropertyPlantEquipment => "Property, plant and equipment, net"
            case LineItem.LongTermDebtCarrying => "Long-term debt, carrying amount"
            case LineItem.Depreciation => "Depreciation, depletion and amortization"
            case LineItem.CashCapex => "Capital expenditures"
            case LineItem.NetIncomeAttributable => "Net income attributable to the parent"
            case LineItem.CommonIncome => "Net income available to common"
            case _ => item.toString.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase.capitalize
          }
          val total = Set(LineItem.Revenue, LineItem.OperatingIncome, LineItem.PretaxIncome,
            LineItem.NetIncomeConsolidated, LineItem.NetIncomeAttributable, LineItem.CurrentAssets,
            LineItem.TotalAssets, LineItem.CurrentLiabilities, LineItem.TotalLiabilities, LineItem.TotalEquity,
            LineItem.OperatingCashFlow, LineItem.InvestingCashFlow, LineItem.FinancingCashFlow).contains(item)
          if (total) row.style.cssText = s"font-weight:600;background:${if (Appearance.dark()) "#253148" else "#eef2f6"};"
          val name = element("th", label, row)
          name.setAttribute("scope", "row")
          name.style.cssText = "text-align:left;padding:10px 12px;white-space:nowrap;font-weight:normal;border-top:1px solid #8795a633;height:44px;"
          if (total) name.style.fontWeight = "600"
          periods.foreach { period =>
            val cell = element("td", "", row)
            cell.style.cssText = "padding:4px 10px;text-align:right;border-top:1px solid #8795a633;white-space:nowrap;height:44px;"
            val index = grid.values.indexWhere(v => v.item == item && v.period == period)
            if (index < 0) cell.textContent = "Not reported"
            else {
              val value = grid.values(index)
              val button = element("button", Format.millions(value.value), cell).asInstanceOf[dom.html.Button]
              button.`type` = "button"
              button.style.cssText = "font:inherit;color:inherit;background:transparent;border:0;text-decoration:underline;text-underline-offset:4px;cursor:pointer;padding:8px;min-height:36px;"
              button.setAttribute("aria-label", s"$label, ${period.label}: ${value.value} USD millions. Inspect source or correct")
              button.onclick = _ => inspect(index)
            }
          }
        }
        height += 52 + 44 * (items.size + 1) + 20
      }
    }
    size.height @= height
    dom.window.setTimeout(() => if (node.el.isConnected) size.height @= root.getBoundingClientRect().height + 4, 100)
  }
  Appearance.dark.attach(_ => render())
  render()
}
