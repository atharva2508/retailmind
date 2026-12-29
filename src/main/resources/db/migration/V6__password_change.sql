-- V6: a password set by someone else must be replaced at first sign-in, and changing a password ends every older token.
ALTER TABLE public.app_users ADD COLUMN must_change_password boolean DEFAULT false NOT NULL;
ALTER TABLE public.app_users ADD COLUMN token_version integer DEFAULT 0 NOT NULL;
