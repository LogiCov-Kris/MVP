package logicov.ingest

import fabric.rw.*

case class ImportReview(result: ImportResult, rows: List[ExtractionRow], options: ImportOptions,
                        assistanceAvailable: Boolean = false) derives RW
