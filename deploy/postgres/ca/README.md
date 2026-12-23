# Managed database CA

Production keeps the managed PostgreSQL cluster's CA certificate as `ca-certificate.crt` in the
directory that `DATABASE_CA_DIR` names in `deploy/.env`, outside the `deploy/` tree, which each
deploy rewrites. The app and the `database-setup` service check the cluster's certificate against
it. The certificate is public, but it comes from the provider's control panel, so it is not kept in
the repository. Staging's own database container doesn't use it; this empty directory is only the
default mount when `DATABASE_CA_DIR` is unset.
