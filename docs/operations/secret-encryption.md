# Secret encryption

Secrets stored in the database, such as restaurants' SMTP passwords and locations' DoorDash keys,
are encrypted with
[Google Tink](https://developers.google.com/tink) AEAD (AES-256-GCM) by `SecretCipher` (KAN-143).
The key set comes from `SECRETS_KEYSET`. Each ciphertext starts with the id of the key that made it,
and the key set keeps older keys for decryption, so keys rotate without downtime.

Each value is bound to where it is stored (for example the tenant and field), so a value copied to
another row does not decrypt.

## Make a key set

With [Tinkey](https://developers.google.com/tink/tinkey-overview), Tink's command-line tool:

```sh
tinkey create-keyset --key-template AES256_GCM --out-format json --out keyset.json
```

Put the file's contents into `SECRETS_KEYSET` in the environment's secret store, then delete the
file. Never commit a key set. Each environment gets its own.

For a local `.env` without Tinkey, Python 3 makes the same one-key AES256-GCM key set (32 random
bytes from the operating system):

```sh
python3 -c 'import base64,json,secrets; i=secrets.randbelow(2**31-1)+1; k=base64.b64encode(b"\x1a\x20"+secrets.token_bytes(32)).decode(); print(json.dumps({"primaryKeyId":i,"key":[{"keyData":{"typeUrl":"type.googleapis.com/google.crypto.tink.AesGcmKey","value":k,"keyMaterialType":"SYMMETRIC"},"status":"ENABLED","keyId":i,"outputPrefixType":"TINK"}]},separators=(",",":")))'
```

Paste the printed line after `SECRETS_KEYSET=` in `.env`, without quotes.

## Rotate the key

1. Add a new key and make it the primary one:

   ```sh
   tinkey add-key --key-template AES256_GCM --in keyset.json --in-format json \
     --out keyset-new.json --out-format json
   tinkey list-keyset --in keyset-new.json --in-format json      # note the new key's id
   tinkey promote-key --key-id <new id> --in keyset-new.json --in-format json \
     --out keyset-rotated.json --out-format json
   ```

2. Put `keyset-rotated.json` into `SECRETS_KEYSET` and deploy. New values use the new key; old
   values still decrypt with the old one.
3. The nightly re-encryption jobs move every stored value to the new key:
   `notification-mail-password-key-rotation` at 03:30 UTC for SMTP passwords,
   `location-integration-key-rotation` at 03:35 UTC for locations' integration secrets,
   `identity-operator-totp-key-rotation` at 03:40 UTC for operators' authenticator secrets,
   `identity-staff-totp-rotation` at 03:45 UTC for restaurant staff's authenticator secrets
   and the key that hashes their till PINs, and
   `printing-broker-password-key-rotation` at 03:50 UTC for the passwords of locations' own printer
   brokers. Check that all five ran in `scheduled_tasks` (`last_success`) and in the log lines `Moved N SMTP
   passwords to the primary encryption key`, `Moved N locations' integration secrets to the primary
   encryption key`, `Moved N operator authenticator secrets to the primary encryption key`,
   `Moved N staff authenticator secrets to the primary encryption key` and `Moved N printer broker
   passwords to the primary encryption key`. If any restaurant's values
   could not be moved, its job fails and `last_failure` is set: find the
   restaurant in the `Tenant job failed` log line and fix it before going on.
   The codes of gift cards (KAN-500) are encrypted too, but no job moves them: a card is found by
   its code's hash, and the code itself is read only to print the slip when the card is sold. A
   guest who lost the slip gets a new card.
4. After all five jobs have run once without failing, remove the old key (`tinkey delete-key --key-id <old id> ...`),
   update `SECRETS_KEYSET` and deploy again.

Removing a key before the jobs have moved every value makes those values unreadable; each
restaurant would then have to enter its secrets again.

The jobs visit active restaurants only. A suspended restaurant keeps its secrets on the old key, so
if it is reactivated after the old key is removed, it has to enter its SMTP password, integration
secrets and printer broker password again, and an owner or operator has to reset its staff's authenticator apps. Its
staff's till PINs stop working too: empty the restaurant's `pin_key_ciphertext` in
`staff_sign_in_settings` and delete its rows in `staff_pins`, and they choose new ones.
