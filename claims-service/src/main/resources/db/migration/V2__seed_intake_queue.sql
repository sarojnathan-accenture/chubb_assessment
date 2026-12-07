INSERT INTO claims.principals (principal_id, principal_type)
VALUES ('00000000-0000-0000-0000-000000000001', 'SERVICE')
ON CONFLICT (principal_id) DO NOTHING;

INSERT INTO claims.teams (team_code, display_name)
VALUES ('INTAKE', 'Claims Intake')
ON CONFLICT (team_code) DO NOTHING;
