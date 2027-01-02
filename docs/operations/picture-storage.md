# Picture storage

Menu, logo, location and announcement pictures live in one bucket at any S3-compatible provider
(KAN-317), such as Amazon S3, Cloudflare R2, Backblaze B2, DigitalOcean Spaces or a self-hosted
server. The application uses only a signed `PUT`, a read and a delete, which all of them offer.
Until the settings are there, picture uploads answer 503 and everything else works.

## Set up the bucket

1. Make a bucket for each environment. Never share one between staging and production.
2. Make its files readable by anyone, directly or through a CDN in front of it, but don't let
   anyone list them. `MEDIA_PUBLIC_URL` is the `https` address a file's name is added to.
3. Make a login for this bucket only, which may read, write, delete and list its files. Without
   the right to list, some providers answer a missing file with "not allowed" instead of "not
   found", and attaching a picture that was never uploaded then answers 502 instead of 422.
4. Let the admin's and the console's web addresses upload from the browser with a CORS rule: method
   `PUT`, header `Content-Type`, and only those origins.
5. Set the settings from [environments](environments.md) and restart the application. Setting only
   some of them stops it at startup.

`MEDIA_BUCKET_PATH_STYLE=true` puts the bucket's name in the path instead of the host name. Some
self-hosted servers need it.

The storefront has to be told which address the browser sends files to, or it blocks every upload:
its `MEDIA_UPLOAD_ORIGIN` is `MEDIA_BUCKET_ENDPOINT` with the bucket's name in front of the host, or
the endpoint as it is with `MEDIA_BUCKET_PATH_STYLE=true` (the storefront's README, "Connect a
picture bucket"). The console needs no such setting.

## Cloudflare R2

Checked against R2's documentation on Dec 29, 2026:
[tokens](https://developers.cloudflare.com/r2/api/tokens/),
[signed addresses](https://developers.cloudflare.com/r2/api/s3/presigned-urls/),
[browser rules](https://developers.cloudflare.com/r2/buckets/cors/) and
[public buckets](https://developers.cloudflare.com/r2/buckets/public-buckets/).

1. Make the bucket in the Cloudflare dashboard, under R2 object storage.
2. In the bucket's Settings, under Custom Domains, connect an address of your own for reading, such
   as `pictures.example.com`. Its domain must be in the same Cloudflare account. The other choice,
   the `r2.dev` address, is rate limited and meant for development only. Neither lets anyone list
   the files.
3. In the same Settings, under CORS Policy, add this on the JSON tab, with the exact address of
   every restaurant's site and of the console, without a slash at the end:

   ```json
   [
     {
       "AllowedOrigins": ["https://momo.example.com", "https://console.example.com"],
       "AllowedMethods": ["PUT"],
       "AllowedHeaders": ["Content-Type"],
       "MaxAgeSeconds": 3600
     }
   ]
   ```

   A restaurant with a new domain can't upload until its address is added here.
4. Beside API Tokens, choose Manage and make a token with the permission "Object Read & Write" for
   this bucket only. It may read, write, delete and list the bucket's files and nothing else. The
   secret is shown once.
5. Set the settings and restart the application:

   | Setting | Value |
   | --- | --- |
   | `MEDIA_BUCKET_ENDPOINT` | `https://<account id>.r2.cloudflarestorage.com`, without the bucket's name. A bucket with a jurisdiction has its own, such as `https://<account id>.eu.r2.cloudflarestorage.com` |
   | `MEDIA_BUCKET_REGION` | `auto` |
   | `MEDIA_BUCKET_NAME` | the bucket's name |
   | `MEDIA_BUCKET_ACCESS_KEY_ID`, `MEDIA_BUCKET_SECRET_ACCESS_KEY` | from the token |
   | `MEDIA_BUCKET_PATH_STYLE` | `false` |
   | `MEDIA_PUBLIC_URL` | `https://` and the address from step 2 |

6. Set the storefront's `MEDIA_UPLOAD_ORIGIN` to
   `https://<bucket>.<account id>.r2.cloudflarestorage.com` and deploy it. Signed uploads don't work
   on the address from step 2.

## How an upload works

1. The browser asks the API for an upload, with the file's type and size. The API refuses a type or
   size that is not allowed before anything is sent, and names the limits.
2. The API answers an address that works for ten minutes, for one file name in the restaurant's own
   folder, and only for that type and exact size.
3. The browser sends the file there with `PUT`, straight to the provider.
4. The browser asks the API to show the picture. The API reads the file itself, checks its real
   type, size and dimensions, takes out what the file says about where, when and with what it was
   taken, and only then puts it on the menu item, logo, location or announcement. It deletes a file
   it refuses.

A replaced picture is deleted by a background task, which tries again while the provider can't be
reached.

## Known limits

- Pictures are kept as large as they were sent. The front ends resize them when they show them.
- Pictures attached before the API took the metadata out still have theirs. Uploading one again
  removes it.
- A file that is uploaded but never attached stays in the bucket. If that ever costs anything worth
  saving, compare the bucket's files with the `*_public_id` columns and delete the rest.
- Until its upload address stops working, the person who asked for it can send another file of the
  same type and size over the first one.
