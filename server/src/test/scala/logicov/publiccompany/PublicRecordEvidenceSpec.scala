package logicov.publiccompany

import logicov.workspace.WorkspaceDocument
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class PublicRecordEvidenceSpec extends AnyFlatSpec with Matchers {
  private val document = WorkspaceDocument("filing", "sec-quarterly.htm", "text/html", "a" * 64, 0L, "2026-12-05")

  "Retained issuer evidence" should "extract disclosed ratings and the destination of an upgrade with exact provenance" in {
    val text = "S&amp;P has an issuer-level rating of ‘BBB-’ on our unsecured debt and an issuer credit rating of ‘BBB-’, with a stable outlook. " +
      "Moody’s has a rating of Baa3 on our senior unsecured notes, with a stable outlook. " +
      "Fitch upgraded the credit rating on our revolver as well as our senior notes from ‘BBB-’, to ‘BBB’ and maintains a stable outlook."
    val ratings = PublicRecordEvidence.ratings(document, text)
    ratings.map(r => r.house -> r.rating).toMap should be(Map("S&P" -> "BBB-", "Moody's" -> "Baa3", "Fitch" -> "BBB"))
    ratings.foreach { rating =>
      rating.outlook should be("stable")
      rating.source.describe should include(document.sha256)
    }
    PublicRecordEvidence.ratings(document, "Investment grade includes BBB- and Baa3. S&P publishes ratings.") should be(Nil)
  }

  it should "retain certified officer identities without inventing biographies" in {
    val officers = PublicRecordEvidence.officers(document,
      "31.1 Jane Example, Interim President and Chief Executive Officer, Certification pursuant to Section 302. " +
        "31.2 John Example, Chief Financial Officer and Treasurer, Certification pursuant to Section 302.")
    officers.map(_.name) should be(List("Jane Example", "John Example"))
    officers.forall(_.background.isEmpty) should be(true)
    officers.foreach(_.source.describe should include("Officer certifications"))
  }
}
