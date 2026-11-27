package logicov.workspace

import fabric.rw.*

enum SyndicateRole(val label: String, val leads: Boolean) derives RW {
  case LeadArranger extends SyndicateRole("Lead Arranger", true)
  case Agent extends SyndicateRole("Agent", false)
  case Participant extends SyndicateRole("Participant", false)
  case LeadAndAgent extends SyndicateRole("Lead Arranger and Agent", true)
}
