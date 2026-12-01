package logicov.workspace

import logicov.App
import logicov.ai.LogiCovSigil
import logicov.db.DB
import logicov.ingest.ExtractionAssistance

object WorkspaceService {
  lazy val database = new WorkspaceDatabase(DB.connections)
  lazy val store = new WorkspaceStore(database, TenantCipher.configured(App.config.production))
  lazy val syndicates = new SyndicateStore(database, store)
  lazy val workflow = new WorkspaceWorkflow(store)

  def initialize(): Unit = {
    if (!App.config.production) database.initialize()
    database.verify()
    val extraction = ExtractionAssistance.configured(sys.env)
    if (WorkspaceNarratives.configured(sys.env) != NarrativeMode.Disabled || extraction) {
      LogiCovSigil.instance.sync()
    }
    workflow
    ()
  }
}
