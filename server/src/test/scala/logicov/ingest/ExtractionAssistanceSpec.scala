package logicov.ingest

import logicov.grid.LineItem
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import rapid.Task

import java.nio.charset.StandardCharsets
import java.time.LocalDate

class ExtractionAssistanceSpec extends AnyFlatSpec with Matchers {
  private val options = ImportOptions("Private borrower", AmountUnit.Thousands,
    List(ImportColumn(2, "FY2025", LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31))))
  private val bytes = "Account,2025\nUnusual turnover,123456\nCash,500".getBytes(StandardCharsets.UTF_8)
  private val review = StatementImporter.review("financials.csv", bytes, options)
  private val enabled = Map("LOGICOV_EXTRACTION_ENABLED" -> "true", "LOGICOV_PROVIDER_APPROVED" -> "true",
    "LOGICOV_RETENTION_APPROVED" -> "true", "LOGICOV_CONFIDENTIAL_EXTRACTION_APPROVED" -> "true")

  "Assisted mapping" should "make no request without every required approval" in {
    var calls = 0
    val complete: (String, String) => Task[String] = (_, _) => { calls += 1; Task.pure("[]") }
    (Map.empty[String, String] :: enabled.keys.toList.map(enabled - _)).foreach { env =>
      intercept[IllegalArgumentException](ExtractionAssistance.suggest(review, "source", "now", env, complete))
    }
    calls should be(0)
  }

  it should "send only unmapped labels and preserve deterministic amounts until a reviewer applies mappings" in {
    val proposal = ExtractionAssistance.suggest(review, "source", "now", enabled, (_, prompt) => {
      prompt should include("Unusual turnover")
      prompt should not include "123456"
      prompt should not include "Private borrower"
      Task.pure("""[{"label":"Unusual turnover","item":"Revenue"}]""")
    })
    proposal.sourceHash should be(review.result.sha256)
    proposal.promptHash.length should be(64)
    review.result.grid.values.map(_.item) should not contain LineItem.Revenue
    val accepted = StatementImporter.review("financials.csv", bytes,
      options.copy(mappings = proposal.mappings.map(m => m.label -> m.item).toMap))
    accepted.result.grid.values.find(_.item == LineItem.Revenue).map(_.value) should be(Some(BigDecimal("123.456")))
    accepted.result.sha256 should be(review.result.sha256)
    accepted.rows.find(_.label == "Unusual turnover").map(_.location) should be(Some("record 2, column 1"))
  }

  it should "reject invented labels, invalid items and duplicate selections" in {
    List("""[{"label":"Invented","item":"Revenue"}]""",
      """[{"label":"Unusual turnover","item":"ImaginaryItem"}]""",
      """[{"label":"Unusual turnover","item":"Revenue"},{"label":"Unusual turnover","item":"Cash"}]""").foreach { reply =>
      intercept[Exception](ExtractionAssistance.suggest(review, "source", "now", enabled, (_, _) => Task.pure(reply)))
    }
  }
}
