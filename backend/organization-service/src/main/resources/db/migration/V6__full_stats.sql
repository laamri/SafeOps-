-- Simple statistics are in every plan; full statistics are a Pro and Multi-sites module.
UPDATE plan SET modules = array_append(modules, 'FULL_STATS') WHERE code IN ('PRO', 'MULTI_SITES') AND NOT ('FULL_STATS' = ANY (modules));
