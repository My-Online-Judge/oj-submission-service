-- What admins did through this service (oj-common's package audit): one row per write that asks for a permission.
CREATE TABLE t_admin_audit (
    id uuid NOT NULL PRIMARY KEY,
    created_at timestamp with time zone NOT NULL,
    user_id uuid,
    username character varying(255) NOT NULL,
    ip character varying(45),
    method character varying(10) NOT NULL,
    path character varying(512) NOT NULL,
    status integer NOT NULL
);
CREATE INDEX idx_admin_audit_created ON t_admin_audit USING btree (created_at DESC);
