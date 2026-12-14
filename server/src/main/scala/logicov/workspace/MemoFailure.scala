package logicov.workspace

import java.util.concurrent.TimeoutException

enum MemoFailure(val explanation: String) {
  case Evidence extends MemoFailure("Draft prose contained figures not supported by the supplied public evidence. Retry generation or enter reviewed prose for the affected section.")
  case Structure extends MemoFailure("Draft prose did not meet the required section format. Retry generation or enter reviewed prose for the affected section.")
  case Source extends MemoFailure("Public filing retrieval failed. Retry generation after the source service is available.")
  case Provider extends MemoFailure("The narrative provider did not complete the request. Retry generation; an administrator should check provider availability and account configuration if this continues.")
  case Configuration extends MemoFailure("Narrative generation configuration requires administrator review.")
  case Financial extends MemoFailure("A financial value required by the calculation is missing. Review the financial periods and sourced inputs before retrying.")
  case Timeout extends MemoFailure("Generation exceeded a processing timeout. The approved inputs are retained; retry generation.")
  case Generic extends MemoFailure("Memo generation failed. The approved revision is retained; retry generation.")
}

object MemoFailure {
  def classify(cause: Throwable): MemoFailure = {
    val causes = Iterator.iterate(Option(cause))(_.flatMap(e => Option(e.getCause))).takeWhile(_.nonEmpty).take(8).flatten.toList
    val messages = causes.flatMap(e => Option(e.getMessage)).mkString(" ").toLowerCase
    if (messages.contains("unsupported figures") || messages.contains("unverified figures")) MemoFailure.Evidence
    else if (messages.contains("six paired risks") || messages.contains("unsupported commodity wording") || messages.contains("empty or too long") || messages.contains("public narrative validation failed")) MemoFailure.Structure
    else if (messages.contains("public sec source") || messages.contains("invalid public filing") || messages.contains("invalid public proxy")) MemoFailure.Source
    else if (messages.contains("narrative request failed") || messages.contains("returned no text") || messages.contains("narrative truncated")) MemoFailure.Provider
    else if (messages.contains("not in the model registry") || messages.contains("provider approval") || messages.contains("retention approval") || messages.contains("is not set")) MemoFailure.Configuration
    else if (messages.contains("is not in the grid")) MemoFailure.Financial
    else if (causes.exists(_.isInstanceOf[TimeoutException]) || messages.contains("timed out") || messages.contains("timeout")) MemoFailure.Timeout
    else MemoFailure.Generic
  }
}
