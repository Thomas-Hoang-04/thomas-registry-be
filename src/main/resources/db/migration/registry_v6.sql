ALTER TABLE scan_findings ADD COLUMN description TEXT;
ALTER TABLE scan_findings ADD COLUMN cvss_score REAL;
ALTER TABLE scan_findings ADD COLUMN cvss_vector TEXT;
ALTER TABLE scan_findings ADD COLUMN published_at TEXT;
ALTER TABLE scan_findings ADD COLUMN status TEXT;
ALTER TABLE scans ADD COLUMN db_updated_at TEXT;
