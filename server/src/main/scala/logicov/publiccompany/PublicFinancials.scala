package logicov.publiccompany

import fabric.Json
import logicov.edgar.{CompanyFacts, DebtBalances, DebtMaturities, StatementExtensions, XbrlInstance}
import logicov.grid.{GoldenGrid, GridBuilder, LineItem, Period}
import logicov.source.Source

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.LocalDate
import java.time.temporal.ChronoUnit

object PublicFinancials {
  def peerGrid(raw: Json, annualEnd: LocalDate): Either[String, GoldenGrid] = {
    if (raw("facts").get("us-gaap").isEmpty) Left("No supported US GAAP financials; comparator excluded rather than applying an incompatible accounting basis.")
    else Right(grid(raw, annualEnd))
  }

  def supplement(grid: GoldenGrid, name: String, form: String, accession: String, bytes: Array[Byte],
                 protectedCells: Set[(LineItem, Period)] = Set.empty): GoldenGrid = {
    val html = new String(bytes, StandardCharsets.UTF_8)
    if (!html.contains("http://www.xbrl.org/2013/inlineXBRL")) grid
    else {
      val hash = MessageDigest.getInstance("SHA-256").digest(bytes).map(b => f"${b & 0xff}%02x").mkString
      val instance = XbrlInstance.parseInline(form, accession, bytes)
      val detailed = GridBuilder.supplement(grid, XbrlInstance.parseInline(form, accession, bytes, standardOnly = true),
        detail => Source.Upload(name, hash, "Statement detail", detail))
      val extended = StatementExtensions.supplement(detailed, instance,
        detail => Source.Upload(name, hash, "Statement extension disclosure", detail))
      val scheduled = DebtMaturities.supplement(extended, instance,
        detail => Source.Upload(name, hash, "Principal maturity schedule", detail))
      val result = DebtBalances.supplement(scheduled, instance,
        detail => Source.Upload(name, hash, "Debt note and current financing reconciliation", detail))
      result.copy(values = result.values.map { value =>
        if (protectedCells.contains(value.item -> value.period)) grid.get(value.item, value.period).getOrElse(value) else value
      })
    }
  }

  def grid(raw: Json, annualEnd: LocalDate): GoldenGrid = {
    require(raw("facts").get("us-gaap").nonEmpty, "This issuer does not supply supported US GAAP facts. A reviewed statement import is required.")
    val facts = CompanyFacts.parse(raw)
    val durations = facts.facts.filter(f => f.start.exists(s => {
      val days = ChronoUnit.DAYS.between(s, f.end)
      days >= 330 && days <= 380
    }) && f.end.compareTo(annualEnd) <= 0 && Set("10-K", "10-K/A").contains(f.form))
      .groupBy(_.end.getYear).toList.sortBy(-_._1).take(3).sortBy(_._1).map { (year, values) =>
        val dates = values.groupBy(f => f.start -> f.end).toList.sortBy { (dates, entries) =>
          (-entries.map(_.tag).distinct.size, -dates._2.toEpochDay)
        }.head._1
        Period(s"FY$year", dates._1, dates._2)
      }
    require(durations.nonEmpty, "No annual USD financial periods were found in the retained SEC facts.")
    val interim = facts.facts.filter(f => f.form == "10-Q" && f.end.isAfter(annualEnd)).map(_.end).maxOption.toList.flatMap { end =>
      val starts = facts.facts.filter(f => f.form == "10-Q" && f.end == end).flatMap(_.start).filter(_.isAfter(annualEnd))
      starts.minOption.map(start => Period.interim(s"YTD ${end.toString}", start, end))
    }
    val periods = (durations ++ interim).flatMap { period =>
      val balance = if (period.end.getMonthValue == 12 && period.end.getDayOfMonth == 31) Period.yearEnd(period.end.getYear)
        else Period.balance(period.end.toString, period.end)
      List(period, balance)
    }
    val grid = GridBuilder.fromXbrl(facts, periods)
    require(grid.values.nonEmpty, "No supported USD financial values were found. Retain this issuer for methodology review rather than creating an empty credit file.")
    grid
  }
}
