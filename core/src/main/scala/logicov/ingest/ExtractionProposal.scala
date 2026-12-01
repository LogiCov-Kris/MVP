package logicov.ingest

import fabric.rw.*

case class ExtractionProposal(documentId: String, sourceHash: String, mappings: List[LabelMapping],
                              promptHash: String, provider: String, createdAt: String) derives RW
