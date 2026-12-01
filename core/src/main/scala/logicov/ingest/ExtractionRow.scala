package logicov.ingest

import fabric.rw.*
import logicov.grid.LineItem

case class ExtractionRow(label: String, location: String, amounts: List[String], mapped: Option[LineItem]) derives RW
