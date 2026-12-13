-- V2: a proposal can be a plain price change (a new price), besides a percent-off discount, promotion or clearance.
ALTER TABLE public.pricing_promotion_proposals DROP CONSTRAINT ck_proposals_type;
ALTER TABLE public.pricing_promotion_proposals
    ADD CONSTRAINT ck_proposals_type CHECK (proposal_type IN ('PRICE_CHANGE', 'DISCOUNT', 'PROMOTION', 'CLEARANCE'));
