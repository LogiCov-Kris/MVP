package logicov.memo

import fabric.Json
import fabric.io.JsonParser
import logicov.edgar.OfficerSection

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.time.Duration
import scala.collection.mutable

case class PublicCompany private[memo](name: String, industry: String, officers: Option[String], source: String,
                                      excerpts: Map[String, String] = Map.empty, leadershipSource: Option[String] = None,
                                      sources: List[String] = Nil)

object PublicCompany {
  private[memo] def debtDisclosure(document: String): Option[String] = {
    val opening = "(?is)<ix:nonNumeric\\b(?=[^>]*\\bname=[\"']us-gaap:DebtDisclosureTextBlock[\"'])[^>]*>".r.findFirstMatchIn(document)
    opening.flatMap { start =>
      var depth = 1
      val tags = "(?is)<(/?)ix:nonNumeric\\b[^>]*>".r.findAllMatchIn(document.substring(start.end))
      var end = Option.empty[Int]
      while (tags.hasNext && end.isEmpty) {
        val tag = tags.next()
        depth += (if (tag.group(1) == "/") -1 else 1)
        if (depth == 0) end = Some(start.end + tag.start)
      }
      end.map(stop => OfficerSection.plain(document.substring(start.end, stop)).take(30000))
    }
  }

  def load(cik: Long): PublicCompany = {
    require(cik > 0 && cik <= 9999999999L, "A public SEC issuer is required")
    val contact = sys.env.getOrElse("EDGAR_USER_AGENT", throw new IllegalStateException("Configure the SEC contact before enabling public narratives"))
    val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    val cache = mutable.Map.empty[String, String]
    def read(url: String): String = cache.getOrElseUpdate(url, {
      val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).header("User-Agent", contact).build()
      val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
      val stream = response.body()
      try {
        require(response.statusCode() == 200, s"Public SEC source returned ${response.statusCode()}")
        val bytes = stream.readNBytes(20 * 1024 * 1024 + 1)
        require(bytes.length <= 20 * 1024 * 1024, "Public SEC source exceeds the supported size")
        new String(bytes, StandardCharsets.UTF_8)
      } finally stream.close()
    })
    try {
      val url = f"https://data.sec.gov/submissions/CIK$cik%010d.json"
      fromSubmissions(JsonParser(read(url)), cik, read)
    } finally client.close()
  }

  def fromSubmissions(data: Json, cik: Long, read: String => String): PublicCompany = {
    require(data("cik").asString.toLong == cik, "Public issuer identifier does not match")
    val name = data("name").asString
    val industry = data("sicDescription").asString
    val recent = data("filings")("recent")
    val annual = recent("form").asVector.indexWhere(_.asString == "10-K")
    def filingUrl(index: Int): String = {
      val accession = recent("accessionNumber").asVector(index).asString.replace("-", "")
      val document = recent("primaryDocument").asVector(index).asString
      require(accession.matches("[0-9]{18}") && document.matches("[A-Za-z0-9_-][A-Za-z0-9_.-]*"), "Invalid public filing location")
      s"https://www.sec.gov/Archives/edgar/data/$cik/$accession/$document"
    }
    val filing = Option.when(annual >= 0)(filingUrl(annual))
    val document = filing.map(read)
    val text = document.map(OfficerSection.plain).getOrElse("")
    val blocks = document.toList.flatMap(_.replaceAll("(?i)</(?:div|p|tr|h[1-6])\\s*>", "\n").split("\n").toList)
      .map(OfficerSection.plain).map(_.trim).filter(_.nonEmpty)
    def section(heading: String, length: Int): Option[String] = {
      val start = blocks.indexWhere(_.matches("(?i)" + heading))
      Option.when(start >= 0)(blocks.drop(start).mkString(" ").take(length))
    }
    def certifications(value: String): Option[String] = {
      val found = "31\\.[12]\\s+[A-Z][A-Za-z .’'-]{3,70},\\s+[^;]{5,180}?,\\s+Certification pursuant[^.]{0,150}".r.findAllIn(value).toList.distinct
      Option.when(found.nonEmpty)(found.mkString("\n"))
    }
    def dated(index: Int, excerpt: String): String =
      recent.get("filingDate").flatMap(_.asVector.lift(index)).fold("")(date => s"Filing date: ${date.asString}. ") +
        recent.get("reportDate").flatMap(_.asVector.lift(index)).fold("")(date => s"Reporting period ended: ${date.asString}. ") + excerpt
    val quarterIndex = recent("form").asVector.indexWhere(_.asString == "10-Q")
    val currentOfficers = Option.when(quarterIndex >= 0 && (annual < 0 || quarterIndex < annual)) {
      val url = filingUrl(quarterIndex)
      val html = read(url)
      url -> OfficerSection.find(html).orElse(certifications(OfficerSection.plain(html))).map(dated(quarterIndex, _))
    }.filter(_._2.nonEmpty)
    val annualOfficers = document.flatMap(OfficerSection.find)
    val proxyIndex = recent("form").asVector.indexWhere(_.asString == "DEF 14A")
    val proxy = Option.when(proxyIndex >= 0) {
      val accession = recent("accessionNumber").asVector(proxyIndex).asString.replace("-", "")
      val filename = recent("primaryDocument").asVector(proxyIndex).asString
      require(accession.matches("[0-9]{18}") && filename.matches("[A-Za-z0-9_-][A-Za-z0-9_.-]*"), "Invalid public proxy location")
      val url = s"https://www.sec.gov/Archives/edgar/data/$cik/$accession/$filename"
      val html = read(url)
      url -> ((OfficerSection.find(html).toList ++ OfficerSection.research(html).toList).distinct match {
        case Nil => None
        case parts => Some(dated(proxyIndex, parts.mkString("\n\n")))
      })
    }.filter(_._2.nonEmpty)
    val officers = currentOfficers.flatMap(_._2).orElse(annualOfficers.map(dated(annual, _)))
      .orElse(proxy.flatMap(_._2)).orElse(certifications(text).map(dated(annual, _)))
    val excerpts = List(
      PublicNarratives.Industry -> section("Item\\s+1\\.?\\s+Business", 20000),
      PublicNarratives.Financial -> section("Item\\s+7\\.?\\s+Management[’']s Discussion and Analysis of Financial Condition and Results of Operations\\.?", 30000),
      PublicNarratives.Risks -> section("Item\\s+1A\\.?\\s+Risk Factors", 40000)
    ).flatMap((title, text) => text.map(title -> _)).toMap
    val quarterly = Option.when(quarterIndex >= 0 && (annual < 0 || quarterIndex < annual)) {
      val url = filingUrl(quarterIndex)
      val html = read(url)
      val paragraphs = html.replaceAll("(?i)</(?:div|p|tr|h[1-6])\\s*>", "\n").split("\n").toList.map(OfficerSection.plain).map(_.trim).filter(_.nonEmpty)
      val start = paragraphs.indexWhere(_.matches("(?i)Item\\s+2\\.?\\s+Management[’']s Discussion and Analysis of Financial Condition and Results of Operations\\.?"))
      val discussion = if (start < 0) "Management discussion heading not located in the latest interim filing."
        else paragraphs.drop(start).takeWhile(p => !p.matches("(?i)Item\\s+[34]\\..*")).mkString(" ").take(45000)
      url -> dated(quarterIndex, discussion)
    }
    val appointments = recent("form").asVector.indices.filter { i =>
      recent("form").asVector(i).asString == "8-K" &&
        recent.get("items").exists(_.asVector(i).asString.split(",").exists(_.trim == "5.02"))
    }.take(6).map { i =>
      val url = filingUrl(i)
      url -> dated(i, OfficerSection.plain(read(url)).take(24000))
    }.toList
    val debtIndex = if (quarterIndex >= 0 && (annual < 0 || quarterIndex < annual)) quarterIndex else annual
    val debt = Option.when(debtIndex >= 0)(filingUrl(debtIndex)).flatMap { url =>
      debtDisclosure(read(url)).map(body => "Disclosed debt and facility terms" -> s"Source: $url\n${dated(debtIndex, body)}")
    }
    val enriched = excerpts ++ debt ++ quarterly.map((url, body) => "Latest interim financial discussion" -> s"Source: $url\n$body") ++
      proxy.flatMap((url, body) => body.map(t => "Historical leadership biographies" -> s"Source: $url\n$t\nThese roles are historical; later certifications and appointment disclosures govern current positions."))
    val updates = appointments.zipWithIndex.map { case ((url, body), i) => s"Leadership appointment disclosure $i" -> s"Source: $url\n$body" }.toMap
    PublicCompany(name, industry, officers, filing.getOrElse(f"https://data.sec.gov/submissions/CIK$cik%010d.json"), enriched ++ updates,
      currentOfficers.map(_._1).orElse(proxy.map(_._1)), quarterly.map(_._1).toList ++ proxy.map(_._1).toList ++ appointments.map(_._1))
  }
}
