package logicov.memo

import fabric.rw.*

/** A generated narrative: figures not in the record (`unverified`), and figures found only in the discovery transcript. */
case class NarrativeText(text: String, unverified: List[String], fromTranscript: List[String] = Nil, publicSources: List[String] = Nil, publicEvidence: String = "", promptHash: String = "", providerModel: String = "", basis: NarrativeBasis = NarrativeBasis.Analyst, calculated: Boolean = false) derives RW
