package logicov.ui

import everyui.component.Container
import org.scalajs.dom
import reactify.*

class TermsTablePanel(width: () => Double, rows: List[(String, String)]) extends Container {
  size.width := width()
  size.height @= rows.size * 46.0
  private val table = dom.document.createElement("table").asInstanceOf[dom.html.Table]
  table.style.cssText = "width:100%;border-collapse:collapse;font:14px Arial,sans-serif;"
  node.el.appendChild(table)
  rows.foreach { (label, value) =>
    val row = dom.document.createElement("tr")
    List("th" -> label, "td" -> value).foreach { (tag, text) =>
      val cell = dom.document.createElement(tag).asInstanceOf[dom.html.Element]
      cell.textContent = text
      cell.style.cssText = "text-align:left;padding:10px 12px;border-bottom:1px solid #8795a633;height:46px;overflow-wrap:anywhere;"
      if (tag == "th") { cell.setAttribute("scope", "row"); cell.style.width = "42%" }
      row.appendChild(cell)
    }
    table.appendChild(row)
  }
  private def resizeTable(): Unit = {
    table.style.color = if (Appearance.dark()) "#e5eaf4" else "#203344"
    dom.window.setTimeout(() => if (node.el.isConnected) size.height @= table.getBoundingClientRect().height, 0)
  }
  Val(width()).attach(_ => resizeTable())
  Appearance.dark.attach(_ => resizeTable())
  dom.window.setTimeout(() => resizeTable(), 100)
}
