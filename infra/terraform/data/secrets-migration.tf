# Ownership hand-off only. Never delete or recreate existing secret containers or
# their encryption key. See secrets/README.md before applying against an old state.
# These blocks deliberately do not import into the other state automatically.
removed {
  from = aws_secretsmanager_secret.database
  lifecycle {
    destroy = false
  }
}

removed {
  from = aws_kms_key.data
  lifecycle {
    destroy = false
  }
}

removed {
  from = aws_kms_alias.data
  lifecycle {
    destroy = false
  }
}
