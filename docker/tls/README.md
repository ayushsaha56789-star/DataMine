# Your certificate for the UI's address (Docker)

With `DATAMINE_TLS=on`, the UI's nginx serves HTTPS with the certificate in this folder, when there is one:

- `tls.crt`: your certificate in PEM, followed by any intermediate certificates.
- `tls.key`: its private key in PEM.

nginx runs as user 101 in its container, so on Linux let that user read the key, for example
`sudo chown 101:101 docker/tls/tls.key && sudo chmod 600 docker/tls/tls.key`. Restart the UI after a change:
`docker compose up -d --force-recreate ui`.

With no certificate here, DataMine's services make one for `DATAMINE_TLS_HOSTS`, signed by the installation's own
certificate authority (the platform-tls volume). Browsers trust it after you trust that authority:
`docker compose cp api-gateway:/app/tls/ca.crt datamine-ca.crt`, then import `datamine-ca.crt` as a trusted authority.

To keep your certificate somewhere else, set `DATAMINE_TLS_CERTS` to that folder in `.env`. Nothing in this folder
except this file is committed to git. See [docs/SETUP.md](../../docs/SETUP.md), "Encryption in transit".
