-- A restaurant's own SMTP account (KAN-61). Mail for a tenant goes through this account; a tenant
-- with no row sends through the platform's system account. The password is encrypted by the
-- application (AES-GCM) before it is stored and is never returned by the API.
CREATE TABLE tenant_mail_settings (
    id                 uuid        NOT NULL,
    tenant_id          uuid        NOT NULL,
    host               text        NOT NULL,
    port               integer     NOT NULL,
    tls_mode           text        NOT NULL,
    username           text,
    password_encrypted text,
    from_address       text        NOT NULL,
    from_name          text        NOT NULL,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    version            bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_tenant_mail_settings PRIMARY KEY (id),
    CONSTRAINT fk_tenant_mail_settings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    -- One SMTP account per tenant. The unique index also serves the lookup by tenant.
    CONSTRAINT uq_tenant_mail_settings_tenant_id UNIQUE (tenant_id),
    CONSTRAINT ck_tenant_mail_settings_host CHECK (length(btrim(host)) BETWEEN 1 AND 253),
    CONSTRAINT ck_tenant_mail_settings_port CHECK (port BETWEEN 1 AND 65535),
    CONSTRAINT ck_tenant_mail_settings_tls_mode CHECK (tls_mode IN ('STARTTLS', 'IMPLICIT_TLS', 'NONE')),
    -- Either no sign-in at all, or a user name with its password.
    CONSTRAINT ck_tenant_mail_settings_credentials CHECK (
        (username IS NULL AND password_encrypted IS NULL)
        OR (username IS NOT NULL AND password_encrypted IS NOT NULL)
    ),
    CONSTRAINT ck_tenant_mail_settings_from_address CHECK (length(from_address) BETWEEN 3 AND 320),
    CONSTRAINT ck_tenant_mail_settings_from_name CHECK (length(btrim(from_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_tenant_mail_settings_version CHECK (version >= 0)
);

CREATE TRIGGER trg_tenant_mail_settings_set_updated_at
    BEFORE UPDATE ON tenant_mail_settings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
