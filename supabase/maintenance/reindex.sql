-- Run separately from migrations, in autocommit. Run during a sync lull:
-- plain REINDEX blocks writes and can temporarily block index reads.
-- For one-table-at-a-time execution, submit each statement separately.

REINDEX TABLE public.ota_deletions;
REINDEX TABLE public.orders;
REINDEX TABLE public.bills;
REINDEX TABLE public.order_bills;
REINDEX TABLE public.payment_advices;
REINDEX TABLE public.advice_lines;

REINDEX TABLE public.test_ota_deletions;
REINDEX TABLE public.test_orders;
REINDEX TABLE public.test_bills;
REINDEX TABLE public.test_order_bills;
REINDEX TABLE public.test_payment_advices;
REINDEX TABLE public.test_advice_lines;
