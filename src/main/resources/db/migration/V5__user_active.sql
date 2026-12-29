-- V5: a deleted user keeps their row, so their username stays reserved. Proposals and the audit trail name people by username.
ALTER TABLE public.app_users ADD COLUMN active boolean DEFAULT true NOT NULL;
