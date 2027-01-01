# Messages to phones

The restaurant's app and the team's app can be told when something happens, even when they are
closed (KAN-371, KAN-414). Messages go through [Expo's push
service](https://docs.expo.dev/push-notifications/overview/), which passes them on to Apple and
Google. They are off until a provider is set: phones can register meanwhile, and nothing is sent.

**Proven only against a stub.** There is no Expo project yet, so the tests follow Expo's [public
reference](https://docs.expo.dev/push-notifications/sending-notifications/). Try one real iPhone and
one real Android phone before a restaurant relies on it.

## Turn it on

1. In the Expo account, give the app's project its Apple push key and its Firebase (FCM V1) key.
2. Set `PUSH_PROVIDER=expo` for both the API and the worker, and restart them.
3. When "enhanced push security" is on in the Expo account, create an access token there and set it as
   `EXPO_ACCESS_TOKEN` too. Without that setting any holder of a phone's token can write to it, so
   turn it on before launch.

`PUSH_PROVIDER=none` turns them off again. Another service can replace Expo behind `PushSender`.

## Who is told what

| Who | When | Which phones |
| --- | --- | --- |
| A signed-in diner | their order is accepted, ready for pickup, on its way, cancelled or has a new time | those they are signed in on |
| A guest | the same | the one that registered with that order's private link, for that order only |
| The team | what each person chose, at each location where they work: a new order, a cancelled order, an order that did not print, a printer offline for two minutes, a new booking, a card dispute (owners only) | those they are signed in on |

A message names the restaurant or the location, the order's number and what happened, never a guest's
name, phone, email or address. Everyone on the team starts with everything off
(`/api/v1/me/push-preferences`). In their quiet hours nothing is sent, and it is not sent later.

## Sounds

Every message arrives with the phone's usual sound, but for a new order to the team, which has the
team app's own `new-order`. `PushKind.sound()` says which kind has which.

- iPhone: the app has the file `new-order.wav`, named in its `expo-notifications` settings.
- Android: the app makes a channel `new-order` with that sound before it registers the phone. Android
  shows nothing at all for a channel that the app did not make, so a new sound goes into the app
  first, and into the backend once every phone has that version.

## How a phone is forgotten

- The app removes it when its person signs out (`DELETE /api/v1/phones/{id}`), or as soon as it has a
  connection again. The id is random and only that app has it.
- Every session of its person ends: they sign out everywhere, or their password, role or account
  changes.
- Expo says the app is no longer on it, either at once or in the receipt read 15 minutes later.
- Someone else signs in on it: it is theirs from then on.
- A guest's order is collected, delivered or cancelled.
- A person's eleventh phone replaces the one used longest ago; an order has five.

## When something is wrong

The tasks are `notification-push` and `notification-push-receipt` ([background jobs](jobs.md)).
Orders never wait for them. While Expo does not answer, a message is tried again; one that is over an
hour old is dropped, since the order has moved on.

`A push message was refused` or `not delivered` in the log, at `ERROR`, names Expo's reason:

- `InvalidCredentials`: the project's Apple or Firebase key ran out or was replaced.
- `MismatchSenderId`: the app was built with another Firebase project's file.
- `MessageRateExceeded`: one phone got too many at once.
