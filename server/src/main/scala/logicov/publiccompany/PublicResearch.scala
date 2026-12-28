package logicov.publiccompany

import fabric.io.{JsonFormatter, JsonParser}
import fabric.rw.*
import logicov.deal.{ContextDocument, DealRecord, OfficerExtractor, Peer}
import logicov.edgar.{EdgarClient, OfficerSection}
import logicov.memo.PublicCompany
import logicov.source.Source
import logicov.workspace.WorkspaceDocument

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.LocalDate
import java.util.HexFormat
import scala.collection.mutable

case class PublicResearch(record: DealRecord, sources: List[(String, String, Array[Byte])])

object PublicResearch {
  def fetch(record: DealRecord, selectedPeers: List[String], client: EdgarClient): PublicResearch = {
    require(record.cik > 0, "Public research requires an SEC issuer")
    require(selectedPeers.size <= 5 && selectedPeers.forall(_.matches("[A-Z0-9.-]{1,10}")), "Choose up to five peer tickers")
    val retained = mutable.LinkedHashMap.empty[String, Array[Byte]]
    def read(url: String): String = {
      val bytes = retained.getOrElseUpdate(url, client.bytes(url))
      require(retained.valuesIterator.map(_.length.toLong).sum <= 120L * 1024 * 1024, "Public research exceeds the source size limit")
      new String(bytes, StandardCharsets.UTF_8)
    }
    val submissionsUrl = f"https://data.sec.gov/submissions/CIK${record.cik}%010d.json"
    val submissions = JsonParser(read(submissionsUrl))
    val company = PublicCompany.fromSubmissions(submissions, record.cik, read)
    val announcements = company.excerpts.toList.filter(_._1.startsWith("Leadership appointment")).map(_._2)
    val leadership = (company.officers.toList ++ company.excerpts.get("Historical leadership biographies").toList ++ announcements).mkString("\n\n")
    val leadershipBytes = leadership.getBytes(StandardCharsets.UTF_8)
    val leadershipName = "public-leadership-" + hash(leadershipBytes).take(16) + ".txt"
    val officers = if (leadership.isEmpty) Nil else OfficerExtractor.extract(leadership, "Public filings", "research").sync().map { officer =>
      officer.copy(source = Source.Upload(leadershipName, hash(leadershipBytes), "Dated leadership disclosures", officer.name + "; " + officer.title + "; " + officer.background))
    }
    val directory = JsonParser(read("https://www.sec.gov/files/company_tickers.json")).asObj.value.values.toList
    val publicText = retained.iterator.filter(_._1.contains("/Archives/edgar/")).map((_, b) => OfficerSection.plain(new String(b, StandardCharsets.UTF_8)).toLowerCase).mkString(" ")
    val automatic = directory.filter { entry =>
      val name = entry("title").asString.toLowerCase.replaceAll("(?i)[, ]+(?:inc\\.?|corp\\.?|corporation|company|co\\.?|ltd\\.?)$", "").trim
      name.length >= 8 && entry("cik_str").asLong != record.cik && publicText.contains(name)
    }.sortBy(e => -e("title").asString.length).take(12)
    val candidates = if (selectedPeers.nonEmpty) selectedPeers.map { ticker =>
      directory.find(_("ticker").asString == ticker).getOrElse(throw new IllegalArgumentException(s"SEC peer ticker not found: $ticker"))
    } else automatic
    val issuerSic = submissions.get("sic").map(_.asString).getOrElse("")
    val exclusions = mutable.ListBuffer.empty[String]
    val peers = candidates.iterator.flatMap { entry =>
      val cik = entry("cik_str").asLong
      val ticker = entry("ticker").asString
      require(cik != record.cik, "The borrower cannot be its own peer")
      val peerSubmissions = JsonParser(read(f"https://data.sec.gov/submissions/CIK$cik%010d.json"))
      val sameIndustry = issuerSic.nonEmpty && peerSubmissions.get("sic").exists(_.asString == issuerSic)
      if (selectedPeers.isEmpty && !sameIndustry) None else {
        val raw = JsonParser(read(f"https://data.sec.gov/api/xbrl/companyfacts/CIK$cik%010d.json"))
        require(raw("cik").asLong == cik, "Peer identity mismatch")
        PublicFinancials.peerGrid(raw, LocalDate.of(record.periods.lastYear, 12, 31)) match {
          case Left(reason) =>
            require(selectedPeers.isEmpty, s"Selected comparator $ticker: $reason Choose a supported comparator or provide reviewed financials.")
            exclusions += s"$ticker: $reason"
            None
          case Right(grid) =>
            val filings = peerSubmissions("filings")("recent")
            val annual = filings("form").asVector.indexWhere(_.asString == "10-K")
            val ratings = if (annual < 0) Nil else {
              val acc = filings("accessionNumber").asVector(annual).asString
              val primary = filings("primaryDocument").asVector(annual).asString
              require(acc.matches("[0-9]{10}-[0-9]{2}-[0-9]{6}") && primary.matches("[A-Za-z0-9_.-]+"), "Invalid peer filing path")
              val url = s"https://www.sec.gov/Archives/edgar/data/$cik/${acc.replace("-", "")}/$primary"
              val html = read(url)
              PublicRecordEvidence.ratings(WorkspaceDocument("", filename(url), "text/html", hash(html.getBytes(StandardCharsets.UTF_8)), html.getBytes(StandardCharsets.UTF_8).length, ""), html)
            }
            Some(Peer(ticker, cik, grid, "Not extracted", disclosedRatings = ratings))
        }
      }
    }.take(if (selectedPeers.isEmpty) 3 else 5).toList
    val manifest = retained.keys.toList.map(url => Map("url" -> url, "name" -> filename(url), "sha256" -> hash(retained(url))))
    val sources = retained.toList.map((url, bytes) => (filename(url), if (url.endsWith(".json")) "application/json" else "text/html", bytes)) :+
      ("public-research-manifest-" + hash(JsonFormatter.Compact(manifest.json).getBytes(StandardCharsets.UTF_8)).take(16) + ".json", "application/json", JsonFormatter.Default(manifest.json).getBytes(StandardCharsets.UTF_8)) :+
      (leadershipName, "text/plain", leadershipBytes)
    val updatedOfficers = if (officers.nonEmpty) officers else record.officers
    val context = record.contextDocuments.filterNot(d => d.name.startsWith("Public research:")) ++
      company.excerpts.toList.map((title, text) => ContextDocument("Public research: " + title, text)) ++
      announcements.zipWithIndex.map((text, i) => ContextDocument(s"Public research: leadership announcement $i", text)) ++
      Option.when(exclusions.nonEmpty)(ContextDocument("Public research: comparator exclusions", exclusions.mkString("\n"))).toList
    PublicResearch(record.copy(officers = updatedOfficers, peers = if (peers.nonEmpty) peers else record.peers,
      contextDocuments = context, callFacts = record.callFacts.updated("Peer selection basis", if (selectedPeers.nonEmpty)
        "Analyst-selected public comparators: " + selectedPeers.mkString(", ") else "Filing-named companies with the same SEC industry classification; analyst comparability review required")), sources)
  }

  private def hash(bytes: Array[Byte]): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
  private def filename(url: String): String = "research-" + hash(url.getBytes(StandardCharsets.UTF_8)).take(16) + "-" + url.split('/').last
}
