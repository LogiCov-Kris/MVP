package logicov.ingest

import fabric.rw.*
import logicov.grid.LineItem

case class LabelMapping(label: String, item: LineItem) derives RW
