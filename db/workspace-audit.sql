BEGIN READ ONLY;

-- Shared identifiers and display labels across former sites of the same organization.
SELECT organization_id, public_code, array_agg(id ORDER BY id) AS queue_ids
FROM service_queue
GROUP BY organization_id, public_code
HAVING count(DISTINCT site_id) > 1
ORDER BY organization_id, public_code;

SELECT organization_id, lower(trim(counter)) AS counter_label,
       array_agg(id ORDER BY id) AS queue_ids, array_agg(DISTINCT site_id) AS former_sites
FROM service_queue
GROUP BY organization_id, lower(trim(counter))
HAVING count(DISTINCT site_id) > 1
ORDER BY organization_id, counter_label;

SELECT organization_id, upper(trim(prefix)) AS ticket_prefix,
       array_agg(id ORDER BY id) AS queue_ids, array_agg(DISTINCT site_id) AS former_sites
FROM service_queue
GROUP BY organization_id, upper(trim(prefix))
HAVING count(DISTINCT site_id) > 1
ORDER BY organization_id, ticket_prefix;

WITH calendars AS (
    SELECT e.organization_id, e.site_id,
           coalesce(jsonb_agg(jsonb_build_array(h.day_of_week, h.opens_at, h.closes_at)
                    ORDER BY h.day_of_week, h.opens_at, h.closes_at) FILTER (WHERE h.id IS NOT NULL), '[]'::jsonb) AS hours
    FROM establishment e
    LEFT JOIN weekly_hours h ON h.organization_id = e.organization_id AND h.site_id = e.site_id
    GROUP BY e.organization_id, e.site_id
)
SELECT organization_id, jsonb_object_agg(site_id, hours ORDER BY site_id) AS conflicting_calendars
FROM calendars
GROUP BY organization_id
HAVING count(DISTINCT hours) > 1
ORDER BY organization_id;

COMMIT;
