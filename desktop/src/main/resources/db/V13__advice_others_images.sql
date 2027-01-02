-- "Others" on advice lines (same columns as supabase/migrations/20270102065145_advice_line_others.sql),
-- and the cheque / payment images attached to an advice on this laptop: image ids in page order.
-- The image files stay on this laptop; payment_advices.images never syncs.
-- Nullable without defaults, so existing rows stay byte-for-byte the same (the update check compares them).
alter table advice_lines add column if not exists other      numeric(14, 2);
alter table advice_lines add column if not exists other_note text;
alter table payment_advices add column if not exists images  text;
