package logicov.workspace

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class MemoFailureSpec extends AnyFlatSpec with Matchers {
  "Generation failures" should "provide an actionable category without exposing exception details" in {
    MemoFailure.classify(new IllegalArgumentException("Public narrative contains unsupported figures")) should be(MemoFailure.Evidence)
    MemoFailure.classify(new RuntimeException("wrapper", new IllegalArgumentException("Public risk commentary must contain six paired risks and mitigants"))) should be(MemoFailure.Structure)
    MemoFailure.classify(new IllegalStateException("Narrative request failed: secret-provider-detail")) should be(MemoFailure.Provider)
    MemoFailure.Provider.explanation should not include "secret-provider-detail"
    MemoFailure.classify(new NoSuchElementException("CurrentDebt is not in the grid")) should be(MemoFailure.Financial)
    MemoFailure.classify(new RuntimeException("private value")) should be(MemoFailure.Generic)
  }
}
