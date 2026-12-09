ALTER POLICY citizen_appointments ON appointment
    USING (current_setting('tiko.role', true)='CITIZEN'
      AND owner_subject=nullif(current_setting('tiko.subject', true),'')
      AND (coalesce(current_setting('tiko.org_id', true),'')='' OR organization_id=current_setting('tiko.org_id', true)));
