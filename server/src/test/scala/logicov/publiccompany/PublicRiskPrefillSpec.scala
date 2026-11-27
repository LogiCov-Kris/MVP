package logicov.publiccompany

import logicov.edgar.XbrlInstance
import logicov.workspace.{ProfileField, WorkspaceDocument}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.charset.StandardCharsets

class PublicRiskPrefillSpec extends AnyFlatSpec with Matchers {
  private val document = WorkspaceDocument("source", "annual.htm", "text/html", "source-hash", 100, "2026-01-01")
  private def filing(total: String = "100", duplicate: String = "", description: String = ""): Array[Byte] = {
    val contexts = List("all" -> "", "north" -> "NorthMember", "south" -> "SouthMember").map { (id, member) =>
      s"""<xbrli:context id="$id"><xbrli:entity><xbrli:identifier scheme="example">1</xbrli:identifier>${if (member.isEmpty) "" else s"""<xbrli:segment><xbrldi:explicitMember dimension="srt:StatementGeographicalAxis">example:$member</xbrldi:explicitMember></xbrli:segment>"""}</xbrli:entity><xbrli:period><xbrli:startDate>2025-01-01</xbrli:startDate><xbrli:endDate>2025-12-31</xbrli:endDate></xbrli:period></xbrli:context>"""
    }.mkString
    def fact(id: String, amount: String): String = s"""<ix:nonFraction name="us-gaap:Revenues" contextRef="$id" unitRef="usd" scale="6">$amount</ix:nonFraction>"""
    s"""<html xmlns:ix="http://www.xbrl.org/2013/inlineXBRL" xmlns:xbrli="http://www.xbrl.org/2003/instance" xmlns:xbrldi="http://xbrl.org/2006/xbrldi"><ix:header>$contexts<xbrli:unit id="usd"><xbrli:measure>iso4217:USD</xbrli:measure></xbrli:unit></ix:header><body>${fact("all", total)}${fact("north", "60")}${fact("south", "40")}${if (duplicate.isEmpty) "" else fact("north", duplicate)}<p>$description</p></body></html>""".getBytes(StandardCharsets.UTF_8)
  }
  "Public risk suggestions" should "reconcile geography amounts and retain the document and calculation basis" in {
    val suggestions = PublicRiskPrefill.read(document, filing(), 2025)
    suggestions.find(_.field == ProfileField.Concentration).map(_.value) should be(Some("60.0000"))
    suggestions.find(_.field == ProfileField.ConcentrationBasis).map(_.value).getOrElse("") should include("North")
    suggestions.head.sources.head.describe should include("source-hash")
    suggestions.exists(_.field == ProfileField.PriceLinked) should be(false)
  }
  it should "prefer the broadest reconciled revenue scope over an alphabetically earlier product" in {
    def scoped(prefix: String, product: String, total: String, north: String, south: String): String = {
      new String(filing(total), StandardCharsets.UTF_8)
        .replace("id=\"all\"", s"id=\"${prefix}all\"").replace("id=\"north\"", s"id=\"${prefix}north\"").replace("id=\"south\"", s"id=\"${prefix}south\"")
        .replace("contextRef=\"all\"", s"contextRef=\"${prefix}all\"").replace("contextRef=\"north\"", s"contextRef=\"${prefix}north\"").replace("contextRef=\"south\"", s"contextRef=\"${prefix}south\"")
        .replace("</xbrli:identifier></xbrli:entity>", s"</xbrli:identifier><xbrli:segment><xbrldi:explicitMember dimension=\"srt:ProductOrServiceAxis\">example:$product</xbrldi:explicitMember></xbrli:segment></xbrli:entity>")
        .replace("<xbrli:segment><xbrldi:explicitMember dimension=\"srt:StatementGeographicalAxis\">", s"<xbrli:segment><xbrldi:explicitMember dimension=\"srt:ProductOrServiceAxis\">example:$product</xbrldi:explicitMember><xbrldi:explicitMember dimension=\"srt:StatementGeographicalAxis\">")
        .replace(">60</ix:nonFraction>", s">$north</ix:nonFraction>").replace(">40</ix:nonFraction>", s">$south</ix:nonFraction>")
    }
    val broad = scoped("b", "WholeBusinessMember", "1000", "800", "200")
    val small = scoped("s", "AncillaryProductMember", "100", "60", "40")
    val contexts = "(?s)<xbrli:context.*?</xbrli:context>".r.findAllIn(small).mkString
    val facts = "(?s)<ix:nonFraction.*?</ix:nonFraction>".r.findAllIn(small).mkString
    val combined = broad.replace("</ix:header>", contexts + "</ix:header>").replace("</body>", facts + "</body>")
    val found = PublicRiskPrefill.read(document, combined.getBytes(StandardCharsets.UTF_8), 2025)
    found.find(_.field == ProfileField.Concentration).map(_.value) should be(Some("80.0000"))
    found.find(_.field == ProfileField.ConcentrationBasis).map(_.value).getOrElse("") should include("Whole Business")
  }

  it should "leave nonreconciling, ambiguous and wrong-period figures blank" in {
    PublicRiskPrefill.read(document, filing(total = "120"), 2025) should be(Nil)
    PublicRiskPrefill.read(document, filing(duplicate = "65"), 2025) should be(Nil)
    PublicRiskPrefill.read(document, filing(), 2024) should be(Nil)
  }
  it should "offer commodity classification only with the qualifying segment disclosure" in {
    val disclosure = "We have one reportable segment due to the similar nature of the exploration and production business and the fact that our marketing activities are ancillary to our operations."
    val found = PublicRiskPrefill.read(document, filing(description = disclosure), 2025)
    found.find(_.field == ProfileField.PriceLinked).map(_.value) should be(Some("100"))
    found.find(_.field == ProfileField.PriceLinked).toList.flatMap(_.sources).head.describe should include(disclosure)
    PublicRiskPrefill.read(document, filing(description = "We have one reportable segment. Commodity prices affect us."), 2025).exists(_.field == ProfileField.PriceLinked) should be(false)
  }
  "Inline financial facts" should "apply scaling while preserving annual contexts and dimensions" in {
    val facts = XbrlInstance.parseInline("10-K", "filing", filing()).facts
    facts.find(_.dimensions.get("StatementGeographicalAxis").contains("NorthMember")).map(_.amount) should be(Some(BigDecimal(60000000)))
  }
}
