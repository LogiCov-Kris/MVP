package logicov.workspace

import fabric.rw.*
import logicov.ingest.ImportOptions

case class ImportReviewRequest(revision: Long, documentId: String, options: ImportOptions, reason: String = "") derives RW
