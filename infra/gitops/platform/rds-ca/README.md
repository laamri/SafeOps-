# RDS public trust bundle

Public Stockholm RDS CA certificates, downloaded over verified HTTPS from
https://truststore.pki.rds.amazonaws.com/eu-north-1/eu-north-1-bundle.pem.
No private key or credential is included. This component renders a ConfigMap in
each consuming namespace; it is not another AWS trust/key resource.

Cloud PostgreSQL clients use `verify-full` with this mounted public CA bundle.
Use the actual RDS endpoint hostname, not an arbitrary DNS alias. Review AWS CA
rotation/expiry before deployment and update this file through code review.
