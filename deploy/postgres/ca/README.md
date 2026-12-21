# Managed database CA

Production puts the managed PostgreSQL cluster's CA certificate here as `ca-certificate.crt`, or
in the directory `DATABASE_CA_DIR` names in `deploy/.env`. The app and the `database-setup`
service check the cluster's certificate against it. The certificate is public, but it comes from
the provider's control panel, so it is not kept in the repository. Staging's own database
container doesn't use it.
