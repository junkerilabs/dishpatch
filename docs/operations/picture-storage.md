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

## How an upload works

1. The browser asks the API for an upload, with the file's type and size. The API refuses a type or
   size that is not allowed before anything is sent, and names the limits.
2. The API answers an address that works for ten minutes, for one file name in the restaurant's own
   folder, and only for that type and exact size.
3. The browser sends the file there with `PUT`, straight to the provider.
4. The browser asks the API to show the picture. The API reads the file itself, checks its real
   type, size and dimensions, and only then puts it on the menu item, logo, location or
   announcement. It deletes a file it refuses.

A replaced picture is deleted by a background task, which tries again while the provider can't be
reached.

## Known limits

- Pictures are kept as they were sent. The front ends resize them when they show them.
- A file that is uploaded but never attached stays in the bucket. If that ever costs anything worth
  saving, compare the bucket's files with the `*_public_id` columns and delete the rest.
- Until its upload address stops working, the person who asked for it can send another file of the
  same type and size over the first one.
