package logicov.publiccompany

import fabric.io.JsonParser
import logicov.edgar.XbrlInstance
import logicov.source.Source
import logicov.workspace.{ProfileField, ProfileSuggestion, WorkspaceDeal, WorkspaceDocument, WorkspaceStore}

import java.nio.charset.StandardCharsets
import java.time.LocalDate

object PublicRiskPrefill {
  def suggestions(store: WorkspaceStore, tenant: String, deal: WorkspaceDeal, year: Int): List[ProfileSuggestion] = {
    val manifest = deal.documents.find(_.name == "sec-source-manifest.json").map { document =>
      val (_, bytes) = store.file(tenant, deal.id, document.id)
      JsonParser(new String(bytes, StandardCharsets.UTF_8))
    }
    val annualNames = manifest.toList.flatMap(_("filings").asVector).filter(f => Set("10-K", "10-K/A").contains(f("form").asString))
      .sortBy(_("accession").asString).reverse.map(_("name").asString)
    annualNames.headOption.toList.flatMap { name => deal.documents.find(_.name == name).toList.flatMap { document =>
      val (_, bytes) = store.file(tenant, deal.id, document.id)
      read(document, bytes, year)
    }}
  }
  def read(document: WorkspaceDocument, bytes: Array[Byte], year: Int): List[ProfileSuggestion] = {
    val html = new String(bytes, StandardCharsets.UTF_8)
    val plain = html.replaceAll("(?is)<(?:script|style|ix:header)\\b[^>]*>.*?</(?:script|style|ix:header)>", " ")
      .replaceAll("<[^>]+>", " ").replaceAll("&#160;|&nbsp;", " ").replaceAll("\\s+", " ")
    val single = "(?i)[^.]{0,180}(?:one|single) reportable segment[^.]{0,650}exploration and production[^.]{0,650}\\.".r.findFirstIn(plain)
    val linked = single.filter(_.toLowerCase.contains("marketing activities are ancillary")).toList.map { excerpt =>
      ProfileSuggestion(ProfileField.PriceLinked, "100", "Proposed commodity-price-linked share: the filing identifies one exploration and production segment with ancillary marketing. Confirm this classification under your risk-rating guidance; hedging does not remove industry exposure.",
        List(Source.Upload(document.name, document.sha256, s"FY$year segment reporting", excerpt)))
    }
    val instance = XbrlInstance.parseInline("10-K", document.name, bytes)
    val annual = instance.facts.filter(f => f.isUsd && f.start.contains(LocalDate.of(year, 1, 1)) && f.end == LocalDate.of(year, 12, 31))
    val candidates = List("RevenueFromContractWithCustomerExcludingAssessedTax", "Revenues").flatMap { concept =>
      val values = annual.filter(_.concept == concept)
      values.filter(_.dimensions.contains("StatementGeographicalAxis")).groupBy(_.dimensions - "StatementGeographicalAxis").toList
        .sortBy((dimensions, facts) => (dimensions.size, -facts.map(_.amount).sum, dimensions.toList.sorted.mkString)).flatMap { (dimensions, facts) =>
          val members = facts.groupBy(_.dimensions("StatementGeographicalAxis"))
          val unambiguous = members.values.forall(v => v.map(_.amount).distinct.size == 1)
          val totals = values.filter(_.dimensions == dimensions).map(_.amount).distinct
          val amounts = members.toList.map((member, facts) => member -> facts.head.amount)
          val sum = amounts.map(_._2).sum
          if (!unambiguous || amounts.size < 2 || amounts.exists(_._2 < 0) || sum <= 0 || totals.size != 1 || (sum - totals.head).abs > totals.head.abs * BigDecimal("0.001")) Nil
          else {
            val largest = amounts.maxBy(_._2)
            def readable(value: String): String = value.stripSuffix("Member").replaceAll("([a-z])([A-Z])", "$1 $2")
            val scope = if (dimensions.isEmpty) "reported revenue" else dimensions.values.toList.sorted.map(readable).mkString(" / ") + " revenue"
            val basis = s"Largest geographic share of $scope, FY$year: ${readable(largest._1)}"
            val evidence = s"$basis. ${largest._2} / $sum; geographic amounts reconcile to the disclosed total. Confirm this concentration basis is appropriate for the scorecard."
            val source = Source.Upload(document.name, document.sha256, s"FY$year revenue disaggregation", s"$concept: " + amounts.map((member, amount) => s"$member = $amount").mkString("; ") + s"; total = $sum")
            List(List(ProfileSuggestion(ProfileField.Concentration, (largest._2 / sum * 100).setScale(4, BigDecimal.RoundingMode.HALF_UP).toString, evidence, List(source)),
              ProfileSuggestion(ProfileField.ConcentrationBasis, basis, evidence, List(source))))
          }
        }
    }
    candidates.headOption.getOrElse(Nil) ++ (if (annual.nonEmpty) linked else Nil)
  }
}
