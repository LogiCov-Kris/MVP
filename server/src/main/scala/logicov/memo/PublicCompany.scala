package logicov.memo

import fabric.Json
import fabric.io.JsonParser
import logicov.edgar.OfficerSection

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.time.Duration

case class PublicCompany private[memo](name: String, industry: String, officers: Option[String], source: String,
                                      excerpts: Map[String, String] = Map.empty, leadershipSource: Option[String] = None)

object PublicCompany {
  def load(cik: Long): PublicCompany = {
    require(cik > 0 && cik <= 9999999999L, "A public SEC issuer is required")
    val contact = sys.env.getOrElse("EDGAR_USER_AGENT", throw new IllegalStateException("Configure the SEC contact before enabling public narratives"))
    val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    def read(url: String): String = {
      val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).header("User-Agent", contact).build()
      val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
      val stream = response.body()
      try {
        require(response.statusCode() == 200, s"Public SEC source returned ${response.statusCode()}")
        val bytes = stream.readNBytes(20 * 1024 * 1024 + 1)
        require(bytes.length <= 20 * 1024 * 1024, "Public SEC source exceeds the supported size")
        new String(bytes, StandardCharsets.UTF_8)
      } finally stream.close()
    }
    try {
      val url = f"https://data.sec.gov/submissions/CIK$cik%010d.json"
      fromSubmissions(JsonParser(read(url)), cik, read)
    } finally client.close()
  }

  private[memo] def fromSubmissions(data: Json, cik: Long, read: String => String): PublicCompany = {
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
    val proxy = Option.when(currentOfficers.isEmpty && annualOfficers.isEmpty && proxyIndex >= 0) {
      val accession = recent("accessionNumber").asVector(proxyIndex).asString.replace("-", "")
      val filename = recent("primaryDocument").asVector(proxyIndex).asString
      require(accession.matches("[0-9]{18}") && filename.matches("[A-Za-z0-9_-][A-Za-z0-9_.-]*"), "Invalid public proxy location")
      val url = s"https://www.sec.gov/Archives/edgar/data/$cik/$accession/$filename"
      url -> OfficerSection.find(read(url)).map(dated(proxyIndex, _))
    }.filter(_._2.nonEmpty)
    val officers = currentOfficers.flatMap(_._2).orElse(annualOfficers.map(dated(annual, _)))
      .orElse(proxy.flatMap(_._2)).orElse(certifications(text).map(dated(annual, _)))
    val excerpts = List(
      PublicNarratives.Industry -> section("Item\\s+1\\.?\\s+Business", 20000),
      PublicNarratives.Financial -> section("Item\\s+7\\.?\\s+Management[’']s Discussion and Analysis of Financial Condition and Results of Operations\\.?", 30000),
      PublicNarratives.Risks -> section("Item\\s+1A\\.?\\s+Risk Factors", 40000)
    ).flatMap((title, text) => text.map(title -> _)).toMap
    PublicCompany(name, industry, officers, filing.getOrElse(f"https://data.sec.gov/submissions/CIK$cik%010d.json"), excerpts,
      currentOfficers.map(_._1).orElse(proxy.map(_._1)))
  }
}
