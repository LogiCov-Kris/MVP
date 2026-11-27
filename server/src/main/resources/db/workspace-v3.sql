CREATE TABLE syndicates (
  id text PRIMARY KEY,
  lead_tenant text NOT NULL,
  borrower text NOT NULL,
  lead_bank text NOT NULL,
  revision bigint NOT NULL DEFAULT 1,
  closed_at text,
  UNIQUE (id, lead_tenant)
);
CREATE TABLE syndicate_members (
  syndicate_id text NOT NULL,
  lead_tenant text NOT NULL,
  tenant_id text NOT NULL,
  bank_name text NOT NULL,
  role text NOT NULL CHECK (role IN ('LeadArranger','Agent','Participant','LeadAndAgent')),
  deal_id text,
  PRIMARY KEY (syndicate_id, tenant_id),
  FOREIGN KEY (syndicate_id, lead_tenant) REFERENCES syndicates(id, lead_tenant),
  UNIQUE (tenant_id, deal_id),
  FOREIGN KEY (tenant_id, deal_id) REFERENCES workspace_deals(tenant_id, id),
  CHECK ((tenant_id = lead_tenant) = (role IN ('LeadArranger','LeadAndAgent')))
);
CREATE TABLE syndicate_events (
  id text PRIMARY KEY,
  actor_tenant text NOT NULL,
  syndicate_id text NOT NULL REFERENCES syndicates(id),
  lead_tenant text NOT NULL,
  revision bigint NOT NULL,
  actor text NOT NULL,
  at text NOT NULL,
  action text NOT NULL,
  detail text NOT NULL
);
GRANT SELECT, INSERT, UPDATE ON syndicates, syndicate_members TO logicov_workspace;
GRANT DELETE ON syndicate_members TO logicov_workspace;
GRANT SELECT, INSERT ON syndicate_events TO logicov_workspace;
ALTER TABLE syndicates ENABLE ROW LEVEL SECURITY;
ALTER TABLE syndicates FORCE ROW LEVEL SECURITY;
ALTER TABLE syndicate_members ENABLE ROW LEVEL SECURITY;
ALTER TABLE syndicate_members FORCE ROW LEVEL SECURITY;
ALTER TABLE syndicate_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE syndicate_events FORCE ROW LEVEL SECURITY;
CREATE POLICY member_read ON syndicates FOR SELECT TO logicov_workspace USING (
  lead_tenant = current_setting('logicov.tenant', true) OR EXISTS (
    SELECT 1 FROM syndicate_members m WHERE m.syndicate_id = id AND m.tenant_id = current_setting('logicov.tenant', true)
  )
);
CREATE POLICY lead_insert ON syndicates FOR INSERT TO logicov_workspace WITH CHECK (lead_tenant = current_setting('logicov.tenant', true));
CREATE POLICY lead_update ON syndicates FOR UPDATE TO logicov_workspace USING (lead_tenant = current_setting('logicov.tenant', true)) WITH CHECK (lead_tenant = current_setting('logicov.tenant', true));
CREATE POLICY lead_delete ON syndicate_members FOR DELETE TO logicov_workspace USING (lead_tenant = current_setting('logicov.tenant', true) AND deal_id IS NULL);
CREATE POLICY member_read ON syndicate_members FOR SELECT TO logicov_workspace USING (tenant_id = current_setting('logicov.tenant', true) OR lead_tenant = current_setting('logicov.tenant', true));
CREATE POLICY lead_insert ON syndicate_members FOR INSERT TO logicov_workspace WITH CHECK (lead_tenant = current_setting('logicov.tenant', true));
CREATE POLICY member_update ON syndicate_members FOR UPDATE TO logicov_workspace USING (tenant_id = current_setting('logicov.tenant', true) OR lead_tenant = current_setting('logicov.tenant', true)) WITH CHECK (tenant_id = current_setting('logicov.tenant', true) OR lead_tenant = current_setting('logicov.tenant', true));
CREATE POLICY member_events_read ON syndicate_events FOR SELECT TO logicov_workspace USING (lead_tenant = current_setting('logicov.tenant', true) OR actor_tenant = current_setting('logicov.tenant', true));
CREATE POLICY member_events_insert ON syndicate_events FOR INSERT TO logicov_workspace WITH CHECK (actor_tenant = current_setting('logicov.tenant', true) AND EXISTS (SELECT 1 FROM syndicates s WHERE s.id = syndicate_id AND s.lead_tenant = syndicate_events.lead_tenant));
UPDATE workspace_schema SET version = 3 WHERE id = 1;

CREATE FUNCTION guard_syndicate_member() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  state_closed text;
BEGIN
  SELECT closed_at INTO state_closed FROM syndicates WHERE id = COALESCE(NEW.syndicate_id, OLD.syndicate_id);
  IF state_closed IS NOT NULL THEN RAISE EXCEPTION 'Closed syndicate membership is locked'; END IF;
  IF TG_OP = 'UPDATE' AND current_setting('logicov.tenant', true) <> OLD.lead_tenant THEN
    IF NEW.syndicate_id <> OLD.syndicate_id OR NEW.lead_tenant <> OLD.lead_tenant OR
       NEW.tenant_id <> OLD.tenant_id OR NEW.bank_name <> OLD.bank_name OR NEW.role <> OLD.role OR
       OLD.deal_id IS NOT NULL OR NEW.deal_id IS NULL THEN
      RAISE EXCEPTION 'Only the Lead Arranger can change roles; members can only accept a pending invitation';
    END IF;
  END IF;
  IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
  RETURN NEW;
END;
$$;
CREATE TRIGGER syndicate_member_guard BEFORE INSERT OR UPDATE OR DELETE ON syndicate_members
  FOR EACH ROW EXECUTE FUNCTION guard_syndicate_member();
