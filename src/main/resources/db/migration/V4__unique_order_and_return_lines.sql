-- V4: an order or return line exists once per store, so a later daily file updates it instead of adding a twin.
ALTER TABLE public.order_lines ADD CONSTRAINT uq_order_lines_store_order_line UNIQUE (store_id, order_id, line_no);
ALTER TABLE public.return_lines ADD CONSTRAINT uq_return_lines_store_return_line UNIQUE (store_id, return_id, line_no);
