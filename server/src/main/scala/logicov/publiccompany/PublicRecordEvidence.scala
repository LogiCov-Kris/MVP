package logicov.publiccompany

import fabric.io.JsonParser
import logicov.analysis.AgencyRating
import logicov.deal.{ContextDocument, DealRecord, ExecutiveOfficer}
import logicov.edgar.{OfficerSection, RatingsDisclosure}
import logicov.grid.Period
import logicov.source.Source
import logicov.workspace.{ProfileField, WorkspaceDeal, WorkspaceDocument, WorkspaceStore}

import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.format.DateTimeFormatter

object PublicRecordEvidence {
  def enrich(store: WorkspaceStore, tenant: String, deal: WorkspaceDeal, record: DealRecord): DealRecord = {
    val manifest = deal.documents.find(_.name == "sec-source-manifest.json").toList.flatMap { document =>
      val (_, bytes) = store.file(tenant, deal.id, document.id)
      JsonParser(new String(bytes, StandardCharsets.UTF_8))("filings").asVector.toList
    }
    val names = manifest.filter(f => Set("10-K", "10-K/A", "10-Q", "10-Q/A").contains(f("form").asString))
      .sortBy(_("accession").asString).reverse.map(_("name").asString)
    val documents = names.flatMap(name => deal.documents.find(_.name == name)).map { document =>
      val (_, bytes) = store.file(tenant, deal.id, document.id)
      document -> new String(bytes, StandardCharsets.UTF_8)
    }
    documents.foldLeft(record) { case (current, (document, html)) =>
      val foundRatings = ratings(document, html)
      val foundOfficers = officers(document, html)
      current.copy(profile = current.profile.copy(agencyRatings = current.profile.agencyRatings ++
        foundRatings.filterNot(r => current.profile.agencyRatings.exists(_.house == r.house))),
        officers = if (current.officers.nonEmpty) current.officers else foundOfficers,
        callFacts = terms(document, html, current) ++ current.callFacts,
        contextDocuments = current.contextDocuments ++ List(ContextDocument(document.name, excerpts(html))))
    }
  }

  def ratings(document: WorkspaceDocument, html: String): List[AgencyRating] = {
    val text = OfficerSection.plain(html)
    val date = "-(\\d{4})(\\d{2})(\\d{2})\\.".r.findFirstMatchIn(document.name).map { found =>
      LocalDate.of(found.group(1).toInt, found.group(2).toInt, found.group(3).toInt).format(DateTimeFormatter.ofPattern("MMMM d, yyyy"))
    }
    val agencies = List("S&P" -> "S&P", "Moody's" -> "Moody[’']s", "Fitch" -> "Fitch")
    agencies.flatMap { (house, pattern) =>
      val statements = ("(?i)(?:" + pattern + ")(?: Ratings)?(?:[’']s)?\\s+(?:has|upgraded|affirmed|assigned|maintains|rated)[^.]{0,650}\\.").r
        .findAllIn(text).toList
      statements.flatMap { sentence =>
        val symbols = RatingsDisclosure.Symbol.findAllIn(sentence).toList.distinct
        val selected = if (sentence.toLowerCase.contains("from") && sentence.toLowerCase.contains(" to ")) symbols.lastOption
          else Option.when(symbols.size == 1)(symbols.head)
        selected.map { rating =>
          val outlook = "(?i)\\b(stable|positive|negative) outlook\\b".r.findFirstMatchIn(sentence).map(_.group(1)).getOrElse("not stated")
          AgencyRating(house, rating, outlook, date.fold("Retained filing")(d => s"Filing for period ended $d"),
            Source.Upload(document.name, document.sha256, "Credit ratings disclosure", sentence))
        }
      }.headOption
    }
  }

  def officers(document: WorkspaceDocument, html: String): List[ExecutiveOfficer] = {
    val text = OfficerSection.plain(html)
    val certifications = "31\\.[12]\\s+([A-Z][A-Za-z .’'-]{3,70}),\\s+([^;]{5,180}?),\\s+Certification pursuant".r
    certifications.findAllMatchIn(text).map { found =>
      ExecutiveOfficer(found.group(1).trim, found.group(2).trim, None, "",
        Source.Upload(document.name, document.sha256, "Officer certifications", found.matched))
    }.filter(o => o.title.contains("Chief") && o.name.split(" ").length <= 6).toList.distinctBy(_.name)
  }

  def terms(document: WorkspaceDocument, html: String, record: DealRecord): Map[String, String] = {
    val matching = CreditDisclosures.read(document, html).filter { disclosure =>
      disclosure.suggestions.exists(e => e.field == ProfileField.Agent && e.value == record.profile.facility.agent.value) &&
        disclosure.suggestions.exists(e => e.field == ProfileField.Commitment && BigDecimal(e.value) == record.profile.commitment.value)
    }
    matching.headOption.map { disclosure =>
      val pricing = "(?i)(?:Term SOFR loans bear interest|Alternate base rate loans bear interest|[Tt]he commitment fee).{0,900}?\\.(?=\\s+[A-Z]|$)".r.findAllIn(disclosure.excerpt).toList
      Map("Borrower" -> record.borrower, "Amount" -> s"${record.profile.commitment.value} USD millions",
        "Tenor" -> record.profile.facility.maturity.value, "Administrative agent" -> record.profile.facility.agent.value,
        "Financial covenant" -> disclosure.excerpt.split("(?<=\\.)\\s+").filter(s => s.toLowerCase.contains("capitalization") || s.toLowerCase.contains("leverage ratio")).mkString(" ")) ++ Option.when(pricing.nonEmpty)("Existing pricing grid" -> pricing.mkString(" ")) ++
        Map("Facility disclosure source" -> Source.Upload(document.name, document.sha256, "Credit facility", disclosure.excerpt).describe)
    }.getOrElse(Map.empty)
  }

  def excerpts(html: String): String = {
    val text = OfficerSection.plain(html)
    val topics = "(?i)merger|competition|hedging|natural gas prices|reserve replacement|takeaway|impairment|capital expenditures|executive officer".r
    topics.findAllMatchIn(text).take(24).map(m => text.slice(math.max(0, m.start - 150), math.min(text.length, m.end + 1000))).toList.distinct.mkString("\n\n")
  }

  def periods(record: DealRecord): DealRecord = {
    val yearEnd = Period.yearEnd(record.periods.lastYear)
    val interim = record.grid.values.map(_.period).filter(p => p.start.nonEmpty && p.end.isAfter(yearEnd.end))
      .sortBy(p => (p.end.toEpochDay, -p.start.fold(0L)(_.toEpochDay))).lastOption.getOrElse(record.periods.interim)
    val latest = record.grid.values.map(_.period).filter(p => p.start.isEmpty && !p.end.isBefore(yearEnd.end))
      .sortBy(_.end.toEpochDay).lastOption.getOrElse(record.periods.latest)
    record.copy(periods = record.periods.copy(interim = interim, latest = latest))
  }
}
