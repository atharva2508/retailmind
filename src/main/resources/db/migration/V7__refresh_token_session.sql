-- One sign-in and everything refreshed from it share a session id. Using a token twice ends that session only.
-- Which older tokens belong together was never recorded, so each user's older tokens count as one session.
ALTER TABLE public.refresh_tokens ADD COLUMN session_id character varying(36);
UPDATE public.refresh_tokens SET session_id = 'before-v7-' || user_id;
ALTER TABLE public.refresh_tokens ALTER COLUMN session_id SET NOT NULL;
