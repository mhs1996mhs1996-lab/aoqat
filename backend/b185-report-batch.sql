-- Additive endpoint; existing clients and RPCs are unchanged.
-- Every event goes through the existing credential, channel, duplicate and quota checks.
CREATE FUNCTION public.aoqat_update_submit_batch(p_id uuid, p_secret text, p_events jsonb)
RETURNS integer
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path TO ''
AS $function$
DECLARE
    accepted integer := 0;
    item jsonb;
BEGIN
    IF p_id IS NULL OR p_secret IS NULL OR p_secret !~ '^[0-9a-f]{64}$'
        OR p_events IS NULL OR pg_catalog.jsonb_typeof(p_events) IS DISTINCT FROM 'array'
    THEN RETURN 0; END IF;
    IF pg_catalog.jsonb_array_length(p_events) NOT BETWEEN 1 AND 16
        OR pg_catalog.octet_length(p_events::text) > 34816
    THEN RETURN 0; END IF;
    FOR item IN
        SELECT value FROM pg_catalog.jsonb_array_elements(p_events) WITH ORDINALITY AS e(value, ord)
        ORDER BY ord
    LOOP
        IF NOT coalesce(public.aoqat_update_submit(p_id, p_secret, item), false)
        THEN EXIT; END IF;
        accepted := accepted + 1;
    END LOOP;
    RETURN accepted;
END;
$function$;

REVOKE ALL ON FUNCTION public.aoqat_update_submit_batch(uuid, text, jsonb) FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.aoqat_update_submit_batch(uuid, text, jsonb) TO anon, authenticated, service_role;
