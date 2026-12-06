package logicov.memo

import fabric.io.JsonParser
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import rapid.Task

class PublicNarrativesSpec extends AnyFlatSpec with Matchers {
  "Hosted public narratives" should "use only independently retrieved public evidence and supported sections" in {
    var prompts = List.empty[String]
    val company = PublicCompany("Public Example", "Manufacturing", Some("Jane Public is chief executive."), "https://www.sec.gov/example")
    val result = PublicNarratives.generate(123L, PublicNarratives.Sections ++ Set("Recommendation", "Financial Analysis"),
      _ => company, (system, prompt) => {
        prompts = prompts :+ prompt
        Task.pure("Public Example operates in its disclosed industry.")
      }).sync()
    result.keySet should be(Set(PublicNarratives.Industry, PublicNarratives.Leadership))
    prompts.size should be(2)
    prompts.forall(p => !p.contains("recommendation") && !p.contains("financial results:")) should be(true)
    prompts.exists(_.contains("Jane Public")) should be(true)
  }

  it should "make no external calls for private companies or manually supplied sections" in {
    val fetch: Long => PublicCompany = _ => fail("Unexpected public fetch")
    PublicNarratives.generate(0L, PublicNarratives.Sections, fetch).sync() should be(Map.empty)
    PublicNarratives.generate(123L, Set.empty, fetch).sync() should be(Map.empty)
  }

  it should "use filing context for financial and risk prose without receiving a deal record" in {
    val evidence = Map(PublicNarratives.Financial -> "Reported revenue fell after lower realized prices.",
      PublicNarratives.Risks -> "Commodity prices expose cash flow to volatility.")
    val company = PublicCompany("Public Example", "Energy", None, "https://www.sec.gov/example", evidence)
    val result = PublicNarratives.generate(123L, evidence.keySet, _ => company, (_, prompt) => {
      if (prompt.contains("exactly six paragraphs")) Task.pure(List.fill(6)("Risk: Commodity prices affect cash flow. Mitigant: No documented protection is established.").mkString("\n\n"))
      else Task.pure("Reported revenue fell after lower realized prices.")
    }).sync()
    result.keySet should be(evidence.keySet)
    result.values.foreach(_.basis should be(NarrativeBasis.PublicEvidence))
    result(PublicNarratives.Financial).publicEvidence should include(evidence(PublicNarratives.Financial))
  }

  it should "propagate provider failures and reject unsupported figures" in {
    val company = PublicCompany("Public Example", "Manufacturing", None, "https://www.sec.gov/example")
    intercept[IllegalStateException] {
      PublicNarratives.generate(123L, Set(PublicNarratives.Industry), _ => company,
        (_, _) => Task.error(new IllegalStateException("Provider unavailable"))).sync()
    }
    intercept[IllegalArgumentException] {
      PublicNarratives.generate(123L, Set(PublicNarratives.Industry), _ => company,
        (_, _) => Task.pure("Revenue was $987654 million.")).sync()
    }
  }

  it should "retry rejected public prose without accepting unsupported figures" in {
    val company = PublicCompany("Public Example", "Manufacturing", None, "https://www.sec.gov/example")
    var attempts = 0
    val result = PublicNarratives.generate(123L, Set(PublicNarratives.Industry), _ => company, (_, _) => {
      attempts += 1
      Task.pure(if (attempts == 1) "Revenue was $987654 million." else "Public Example operates in manufacturing.")
    }).sync()
    attempts should be(2)
    result(PublicNarratives.Industry).text should not include "987654"
  }

  it should "restrict filing retrieval to SEC locations and validate issuer identity" in {
    val data = JsonParser("""{"cik":"123","name":"Public Example","sicDescription":"Manufacturing","filings":{"recent":{"form":["10-K"],"accessionNumber":["0000000123-26-000001"],"primaryDocument":["annual.htm"]}}}""")
    val company = PublicCompany.fromSubmissions(data, 123L, url => {
      url should be("https://www.sec.gov/Archives/edgar/data/123/000000012326000001/annual.htm")
      "No officer listing."
    })
    company.officers should be(None)
    intercept[IllegalArgumentException](PublicCompany.fromSubmissions(data, 456L, _ => fail("Unexpected fetch")))
  }

  it should "use section headings instead of contents entries or later cross references" in {
    val data = JsonParser("""{"cik":"123","name":"Public Example","sicDescription":"Energy","filings":{"recent":{"form":["10-K"],"accessionNumber":["0000000123-26-000001"],"primaryDocument":["annual.htm"]}}}""")
    val html = "<div>Item 1. Business 12</div><div>ITEM 1. Business</div><p>Disclosed operating business.</p>" +
      "<div>Item 1A. Risk Factors</div><p>Disclosed commodity exposure.</p>" +
      "<div>Item 7. Management’s Discussion and Analysis of Financial Condition and Results of Operations</div>" +
      "<p>Disclosed financial trends.</p><p>See Item 1. Business and Item 1A. Risk Factors in this report.</p>"
    val company = PublicCompany.fromSubmissions(data, 123L, _ => html)
    company.excerpts(PublicNarratives.Industry) should startWith("ITEM 1. Business Disclosed operating business.")
    company.excerpts(PublicNarratives.Risks) should startWith("Item 1A. Risk Factors Disclosed commodity exposure.")
    company.excerpts(PublicNarratives.Financial) should include("Disclosed financial trends.")
  }

  it should "prefer newer certified officers over older annual appointments" in {
    val data = JsonParser("""{"cik":"123","name":"Public Example","sicDescription":"Energy","filings":{"recent":{"form":["10-Q","10-K"],"reportDate":["2026-09-30","2025-12-31"],"accessionNumber":["0000000123-26-000002","0000000123-26-000001"],"primaryDocument":["quarter.htm","annual.htm"]}}}""")
    val company = PublicCompany.fromSubmissions(data, 123L, url => {
      val name = if (url.endsWith("quarter.htm")) "Current Example" else "Previous Example"
      s"31.1 $name, President and Chief Executive Officer, Certification pursuant to Section 302."
    })
    company.officers.getOrElse("") should include("Current Example")
    company.officers.getOrElse("") should include("2026-09-30")
    company.officers.getOrElse("") should not include "Previous Example"
    company.leadershipSource.getOrElse("") should endWith("quarter.htm")
  }
}
