-- Krikbuzz Live — V2 Allow VOID Prediction Status
-- Replaces the verified legacy constraint `predictions_status_check` (PENDING, SETTLED)
-- to also permit VOID for predictions on unplayed overs when an innings ends early.
-- Deliberately omits IF EXISTS so the migration fails loudly if the starting schema differs.

ALTER TABLE public.predictions
    DROP CONSTRAINT predictions_status_check;

ALTER TABLE public.predictions
    ADD CONSTRAINT predictions_status_check
    CHECK (status IN ('PENDING', 'SETTLED', 'VOID'));
