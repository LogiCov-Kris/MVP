package logicov.publiccompany

import fabric.io.JsonParser
import fabric.rw.*
import logicov.analysis.{AgencyRating, SpreadPeriods}
import logicov.deal.{ContextDocument, DealRecord, ExecutiveOfficer}
import logicov.edgar.{DebtBalances, OfficerSection, RatingsDisclosure, XbrlInstance}
import logicov.grid.GridCorrection
import logicov.source.Source
import logicov.workspace.{ProfileField, WorkspaceDeal, WorkspaceDocument, WorkspaceStore}

import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.format.DateTimeFormatter

object PublicRecordEvidence {
  def enrich(store: WorkspaceStore, tenant: String, deal: WorkspaceDeal, record: DealRecord): DealRecord = {
    val reviewed = record.revisions.map(r => r.original.item -> r.original.period).toSet ++
      deal.events.filter(_.action == "Grid corrected").map { event =>
        val correction = JsonParser(event.detail).as[GridCorrection]
        correction.item -> correction.period
      }
    val manifest = deal.documents.find(_.name == "sec-source-manifest.json").toList.flatMap { document =>
      val (_, bytes) = store.file(tenant, deal.id, document.id)
      JsonParser(new String(bytes, StandardCharsets.UTF_8))("filings").asVector.toList
    }
    val filings = manifest.filter(f => Set("10-K", "10-K/A", "10-Q", "10-Q/A").contains(f("form").asString))
      .sortBy(_("accession").asString).reverse
    val documents = filings.flatMap(filing => deal.documents.find(_.name == filing("name").asString).map(_ -> filing)).map { (document, filing) =>
      val (_, bytes) = store.file(tenant, deal.id, document.id)
      (document, filing, bytes)
    }
    val enriched = documents.foldLeft(record) { case (current, (document, filing, bytes)) =>
      val html = new String(bytes, StandardCharsets.UTF_8)
      val grid = PublicFinancials.supplement(current.grid, document.name, filing("form").asString, filing("accession").asString, bytes, reviewed)
      val foundRatings = ratings(document, html)
      val foundOfficers = officers(document, html)
      val schedule = if (!html.contains("http://www.xbrl.org/2013/inlineXBRL")) Nil else {
        val instance = XbrlInstance.parseInline(filing("form").asString, filing("accession").asString, bytes)
        instance.facts.filter(f => f.isUsd && f.start.isEmpty).map(_.end).maxOption.toList.flatMap { asOf =>
          DebtBalances.schedule(instance, asOf, detail => Source.Upload(document.name, document.sha256, "Reconciled debt instrument schedule", detail))
        }
      }
      current.copy(grid = grid, profile = current.profile.copy(agencyRatings = current.profile.agencyRatings ++
        foundRatings.filterNot(r => current.profile.agencyRatings.exists(_.house == r.house)),
        fundedDebt = if (current.profile.fundedDebt.nonEmpty) current.profile.fundedDebt else schedule),
        officers = if (current.officers.nonEmpty) current.officers else foundOfficers,
        callFacts = terms(document, html, current) ++ current.callFacts.filterNot { (key, value) =>
          key == "Ranking / security" && value.toLowerCase.contains("unsecured debt ratings") &&
            !"(?i)unsecured (?:revolving|credit|facility|loan)|secured by|guaranteed by".r.findFirstIn(value).nonEmpty
        },
        contextDocuments = current.contextDocuments ++ List(ContextDocument(document.name, excerpts(html))))
    }
    periods(enriched)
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
      val sentences = disclosure.excerpt.split("(?<=\\.)\\s+").toList
      val detail = List("Ranking / security" -> "(?i)unsecured (?:revolving|credit|facility|loan)|secured by|guaranteed by", "Purpose" -> "(?i)general corporate|working capital|use of proceeds",
        "Drawn status" -> "(?i)outstanding borrowings|no borrowings|borrowings outstanding", "LC sublimit" -> "(?i)letter.s? of credit",
        "Accordion" -> "(?i)increase.*commitment|incremental|accordion", "Commitment fee" -> "(?i)commitment fee").flatMap { (label, pattern) =>
        val found = sentences.filter(s => pattern.r.findFirstIn(s).nonEmpty).take(2).mkString(" ")
        Option.when(found.nonEmpty)(label -> found)
      }.toMap
      Map("Borrower" -> record.borrower, "Amount" -> s"${record.profile.commitment.value} USD millions",
        "Tenor" -> record.profile.facility.maturity.value, "Administrative agent" -> record.profile.facility.agent.value,
        "Financial covenant" -> disclosure.excerpt.split("(?<=\\.)\\s+").filter(s => s.toLowerCase.contains("capitalization") || s.toLowerCase.contains("leverage ratio")).mkString(" ")) ++ Option.when(pricing.nonEmpty)("Existing pricing grid" -> pricing.mkString(" ")) ++
        detail ++ Map("Facility disclosure source" -> Source.Upload(document.name, document.sha256, "Credit facility", disclosure.excerpt).describe)
    }.getOrElse(Map.empty)
  }

  def excerpts(html: String): String = {
    val text = OfficerSection.plain(html)
    val topics = "(?i)merger|competition|hedging|natural gas prices|reserve replacement|takeaway|impairment|capital expenditures|executive officer".r
    topics.findAllMatchIn(text).take(24).map(m => text.slice(math.max(0, m.start - 150), math.min(text.length, m.end + 1000))).toList.distinct.mkString("\n\n")
  }

  def periods(record: DealRecord): DealRecord = {
    record.copy(periods = SpreadPeriods.forGrid(record.periods.fiscalYears, record.grid))
  }
}
