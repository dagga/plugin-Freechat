# Freechat protocol

**Status: draft 1.** Nothing implements it yet.

- **Anonymity (#4):** the rules of section 7 are those proposed in #4, and are still under discussion.
- **Discovery (#3):** the rules of section 6.1 are those chosen in #3, options 1 and 3.
- **Private messages (#9):** a design draft is in `doc/private-messages.md`, summed up in section 9. Nothing of it applies yet.

The figures marked *initial* come from the first latency measurement (epic #1, section 2). The next measurements (#5, #6) will confirm or change them.

This document describes what Freechat publishes on the network and how a node reads it. How Freechat shows rooms to the user, for example through its local IRC server, is out of its scope.

## 1. Overview

- A **member** is a Web of Trust identity with the context `Freechat`.
- A **room** is public. Anyone can join, and there is no owner and no operator.
- Each member publishes, for each room it is in, a sequence of **editions** under a USK of its own. An edition is a single SSK block. It holds the member's last messages in the room and its presence.
- A node reads a room by requesting the next edition of each member who is present.

There is no server, no index of rooms, and no history on the network. A node keeps only what it received.

## 2. Identities

- **Context.** A member publishes the WoT context `Freechat`. The user adds it to an own identity to use that identity in Freechat, as for Freetalk, Sone and Freemail. Freechat reads only the identities that have this context.
- **Trust.** A node shows the editions of an identity only if the active own identity (section 7.2) gives it a Score of 0 or more. Freechat never changes a trust value unless the user explicitly asks for it: a WoT trust is public. Ignoring a member is local to the node.

## 3. Rooms and keys

**Room name.** It is the name of the IRC channel without its `#`, converted to lower case.

- Allowed characters: `a` to `z`, `0` to `9`, `-` and `_`.
- Length: 1 to 32 characters.

Freechat refuses any other name, so that the same room always maps to the same key.

**Key.** The editions of a member in a room are published under:

```
USK@<routing key>,<crypto key>,<extra>/freechat-<room>/<edition>
```

- The keys are those of the request URI of the member's WoT identity. The member inserts with the insert URI of that identity.
- The edition numbers start at 0 and grow by 1 with each insert.
- Edition N is the SSK `SSK@<keys>/freechat-<room>-<N>`, which is what fred requests for edition N of the USK. Freechat inserts and requests this SSK directly, not through fred's USK insert, which searches for the latest edition first.
- **Date hints.** The first presence edition of each day, week, month and year (UTC) is followed by fred's USK date hints of that period, `SSK@<keys>/freechat-<room>-DATEHINT-<period>`, which hold its edition number in fred's format. They are inserted after a random delay of 0 to 10 min, and never after an edition with messages (section 7.1). A node which never read the member in this room starts its search for the latest edition from them (section 6.1, "First request").

## 4. Editions

### 4.1 Encoding

An edition is a text in UTF-8 made of lines `key=value`, separated by a line feed and ended by a line `End`. This is the format of fred's `SimpleFieldSet`, written and read without Base64 and without multiple values. Reading without Base64 matters: a text which starts with `=` is written `Text==…`, which a reader with Base64 enabled would misread.

- **Keys:** printable ASCII, without spaces: fred's `SimpleFieldSet` trims them. A key appears at most once.
- **Values:** everything after the first `=`. A value never contains a line feed or a carriage return.
- **Unknown keys:** a reader ignores them. A later minor change can therefore add keys.
- **Strict format:** no carriage return, no empty line, no comment line starting with `#`, and nothing after the line `End`. The final line feed after `End` is optional. Numbers may have leading zeros, `Version` included, except the indices `<i>` and `<j>`.

**Filling order.** When everything does not fit, an edition keeps, in this order: the fields which are always there, the topic, the new messages, the repeated messages, then the `Seen` entries.

- **New messages:** the oldest first. The first one that does not fit, and every later one, wait for the next edition, so that their order is kept.
- **Repeated messages:** the most recent first.
- **Space left:** once a category stops, the next ones may still use the space left. A short repeated message or `Seen` entries may follow a new message that waited.

**Size.** An edition is at most **1024 bytes before compression**. It then always fits in one SSK block (`SSKBlock.DATA_LENGTH`), whatever the compression. It is inserted as a single SSK: never through a redirect to a CHK.

### 4.2 Fields

| Key | Presence | Value |
|---|---|---|
| `Version` | always | `1`. A reader ignores an edition with another value. |
| `Room` | always | The room name. It must equal the one of the key, otherwise the edition is invalid. |
| `Time` | always | Time of the insert, in seconds since 1970-01-01 UTC, rounded down to the minute (section 7). |
| `Presence` | always | `here`, or `leaving` when the member leaves the room. |
| `Topic` | optional | The topic which the member sets: at most 200 bytes, with the rules of section 4.4. An empty topic clears it. |
| `TopicTime` | with `Topic` | When the member set it, in seconds UTC, rounded down to the minute. `Topic` and `TopicTime` always come together. |
| `Seen.<j>` | optional, at most 8 | The ID of a member which the author's node sees present in the room (section 6.1). |
| `Message.<i>.Number` | per message | The number of the message: see 4.3. |
| `Message.<i>.Time` | per message | When the member sent it, in seconds UTC, rounded down to the minute. |
| `Message.<i>.Text` | per message | The text: see 4.4. |
| `Message.<i>.Action` | optional | `true` for an action, IRC `/me`, or `false`. |

Within an edition, `<i>` counts the messages from 0 to *n* − 1 without gaps, in the order of their `Number`. The indices `<j>` of `Seen` may have gaps: a reader reads them in increasing order, keeps the first 8 valid entries, and ignores the duplicates.

**Example:**

```
Version=1
Room=hyphanet
Time=1797199200
Presence=here
Message.0.Number=41
Message.0.Time=1797199080
Message.0.Text=hello
Message.1.Number=42
Message.1.Time=1797199140
Message.1.Text=anyone running build 1507?
End
```

### 4.3 Message numbers and repetition

Each member numbers its messages in a room from 0, growing by 1 per message. The number never goes back, even across restarts of the node.

**What an edition holds:**

- the new messages since the previous edition;
- then, as long as the 1024 bytes allow, the last **2** messages of the previous editions, repeated (*initial*).

A reader drops a message whose `Number` it has already shown. Repeating messages means that a lost edition loses nothing when the next one arrives soon.

**Gaps.** If a reader sees a gap in the numbers, it fetches the editions it skipped. They stay on the network for a while.

### 4.4 Text of a message

- UTF-8, at most **400 bytes**.
- No control character: the author's node removes the characters U+0000 to U+001F and U+007F. The IRC colour codes are removed with their parameters: `\x03` followed by a foreground colour and an optional background colour, and `\x04` followed by a hexadecimal colour. Otherwise the digits of the colour would stay in the text.
- A text may be empty, for example an action without text.
- An IRC CTCP `ACTION` becomes `Action=true`, without its `\x01` delimiters. No other CTCP is published.

A longer line is split into several messages, without cutting a UTF-8 sequence. With 400 bytes per text, an edition always has room for one new message. A repeated message does not always fit beside it: two texts of 400 bytes with long numbers or a long room name exceed 1024 bytes. The repeated message is then left out.

## 5. Publishing

All the editions are inserted with `RealTimeFlag=true`: it was 1.5 times faster than bulk in the measurement. The date hints (section 3) are bulk inserts: nobody waits for them.

Only the active own identity publishes (section 7.2).

| Event | Edition inserted |
|---|---|
| The user sends one or more messages | One edition, **2 to 8 s** after the first new message, at random. It holds every message sent during that delay. |
| **Follow-up:** 20 to 30 s, at random, after the insert of an edition with new messages succeeded, if no other edition followed | One edition which repeats the last messages, with no new message. It catches a lost ULPR offer within about 30 s. |
| The user joins the room | One edition with `Presence=here`, at once. During the delay at startup, or while a switch of identity is pending, it waits for their end, as in the next row. |
| The node starts, for each room the active identity was in | One edition with `Presence=here`, after a random delay of 0 to 5 min (section 7.1). The delay is drawn once per start, for all the rooms. The messages and the topic sent during the delay go into that edition. When a switch of identity ends (section 7.2), the new identity publishes this edition in each room at once, since the switch already ends with a random delay. |
| The member is in the room and has published nothing for **10 min** ± 1 min (*initial*) since the insert of its last edition succeeded | One presence edition. This goes on for as long as the node runs, even when no IRC client is connected (section 7.1). |
| The user leaves the room explicitly | One edition with `Presence=leaving`, at once, with the messages not published yet; if they do not all fit, an edition with `Presence=here` publishes them first. Nothing is published when the node or Freechat shuts down, nor when the user switches to another own identity: the member then expires after 25 min (section 7.2). A part before the first edition of the member in the room since the node started or since the switch, for example during the delay at startup, publishes nothing either. |
| The user sets the topic | One edition with `Topic` and `TopicTime`, 2 to 8 s after, at random, as for a message: it holds the messages sent during that delay. Every later edition repeats the topic, after a restart of the node too, until the member leaves the room. The `leaving` edition still repeats the topic; a member who joins the room again has no topic until it sets one. The topic belongs to the identity: after a switch (section 7.2), the editions repeat the topic which the new identity set in the room, if any. |

**Failed inserts.** An edition whose insert failed for a transient reason is inserted again at the same edition number. For 10 min after its `Time` it is inserted unchanged: if the failed insert reached the network after all, the same data under the same key is accepted, where other data would collide. Later it is composed again, with a fresh `Time` and the same messages and numbers, so that readers do not take it for an old edition.

**Late messages.** A message which could not be published within 20 min of being sent gets the time of the edition as its `Message.<i>.Time`, so that readers still show it. The clocks of the nodes must therefore agree within about 20 min.

## 6. Reading

**Present members.** A member is present from the first edition with `Presence=here` that the node receives, until:

- an edition with `Presence=leaving`;
- or **25 min** (*initial*) without any edition: about 2 missed presence editions. They count from the `Time` of its last edition, or from its reception if that is earlier.

**Old editions.** An edition whose `Time` is more than 25 min before its reception is old: for example the latest edition of a member who left long ago, which the first request of section 6.1 finds, or the editions which the node catches up with after it was off. An old edition does not make its author present, and its `Seen` entries are ignored. In the same way, a message whose `Time` is more than 25 min before its reception is not shown, but its number counts as shown (4.3): it is a message repeated by an edition which the node reads for the first time. An old edition still counts for the topic and for the members known in the room (6.1).

**Clocks.** The clocks of the nodes must therefore agree within about 20 min. A member whose clock is late by 25 min or more is never present, and none of its messages are shown. A clock which is early does no harm, since a `Time` in the future is treated as the time of reception. In the same way, every reader ignores an edition inserted more than 25 min after its `Time`, and a message inserted more than 25 min after its own `Time`: section 5 says what the author's node does with a message which waited that long.

**Requests.** For each member present, the node requests the next edition itself. It does not rely on fred's background polling of the USK (30 min, doubled after each empty round).

- Every **20 to 30 s**, at random, while the room is active: a message was received or sent in the last 5 min (*initial*).
- Every **1 to 2 min**, at random, otherwise.
- All the requests use `RealTimeFlag=true`.

A request for an edition that does not exist yet fails at once. It leaves ULPR entries on its path, and these offer the edition as soon as it is inserted. Requesting again within about 14 min keeps them alive.

**Catching up.** When a request finds an edition, the node requests the next one at once: it reads the editions it missed one after the other, and the ULPR entries for the next one are set without delay. When the editions it catches up with are old, it looks up the latest one instead (6.1, "First request"), and so it does at startup for a member whose last edition read is old.

**Lost editions.** An edition which is never found must not hide its author:

- when a present member has published nothing for **12 min**, more than the interval of its presence editions, the node requests once the edition after the one it waits for;
- when a member expires, the node looks up its latest edition from the edition after the one it waits for;
- a request started by a `Seen` entry (6.1) which finds nothing also requests the edition after, at most once per 10 min.

When this finds a later edition, the node reads it, then the editions it skipped, newest first, while they are not old, some message numbers are missing (4.3, "Gaps"), and at most 8 of them.

**Topic.** The topic of a room is the one with the latest `TopicTime` among the editions received, and the one received last if several have the same `TopicTime`. A topic which the later editions of the same member repeat keeps the moment it was first received: otherwise two topics of the same minute would take turns. It carries no authority.

**Order.** Messages are shown by their `Time`, then in the order of reception within the same minute.

**Reading needs no presence.** The node reads a room as soon as the user is in it, including while the presence edition is delayed at startup or a switch of identity is in progress (sections 7.1 and 7.2). Reading publishes nothing.

**Validation.** A node drops an edition, and logs it, if:

- it is larger than 1024 bytes once decompressed;
- it is not a valid encoding (4.1);
- its `Version` is not `1`;
- its `Room` does not match its key;
- a text or the topic breaks 4.4, or the topic is longer than 200 bytes;
- `Topic` comes without `TopicTime`, or the reverse;
- the indices `<i>` of the messages are not 0 to *n* − 1, or an `Action` is neither `true` nor `false`;
- a `Seen` entry is not a valid identity ID, is a duplicate, or comes after 8 valid entries: only that entry is ignored, not the edition;
- its message numbers are not increasing.

A `Time` more than 10 min in the future is treated as the time of reception. A time which is not a multiple of 60 is rounded down.

### 6.1 Discovering the members who join

A node must notice that a member joined, without following everybody at the rate of present members. It combines two means (#3, options 1 and 3).

**Polling the members who may join.** For each room the user is in, the node also requests the next edition of members who are not present:

| Members | Interval |
|---|---|
| **Known in the room:** an edition of them in this room, with a `Time` in the last 30 days, was received | 10 min ± 1 min (*initial*) |
| **Others:** every identity with the context `Freechat` and a Score of 0 or more, according to the active identity | 60 min ± 6 min (*initial*) |

- **Known members:** polling every 10 min keeps the ULPR entries alive (about 14 min). The first edition of a known member who joins therefore reaches the node within about 20 s, as for a present member.
- **Others:** they are polled less often, so that the cost stays bounded. Each node polls at a random phase, so with *k* nodes in the room, one of them notices a newcomer after about 60/(*k* + 1) min on average.
- **First request:** for a member the node has never read in this room, it first looks up the latest edition, with a USK lookup. If such a lookup found no edition less than a day before, even before a restart of the node, it requests edition 0 instead, and looks the member up again a day after that lookup. Later it requests the edition after the last one it knows. Once a day, a member who is not present is looked up again from that edition: if that edition was lost, the date hints still find the later ones.

**Members seen by the others.** An edition may list, in `Seen.<j>`, the IDs of the members which the author's node sees present in the room. It lists the most recent arrivals first, then the others in turn from one edition to the next, within the space left (section 4.1).

A node acts on the `Seen` entries of a member once it has read the member's latest edition, that is when the request of the next one finds nothing: a member whose editions it catches up with does not start requests for each of them. Of these entries, at most **2** per edition and **8** per room and minute start a request. For the ID of a member which the node does not see present in the room:

- an own identity of the node is ignored: the node never reads its own identities, nor lists them in its `Seen` entries (7.2). Until WoT has told the node its own identities, every ID is treated as one of them;
- if the identity is not among those it polls yet, the node asks WoT for it, and goes on only if the identity has the context `Freechat` and a Score of 0 or more. An identity refused is not asked again for an hour;
- the node requests the member's next edition at once, unless it requested it in the last 20 s: the `Seen` lists of all the members present repeat the ID in each of their editions;
- the identity becomes present when one of its own editions says so, never because of the list alone.

One node noticing a newcomer is therefore enough: its next edition makes the other nodes request the newcomer's editions within about 20 s.

**Data of the node's view.** The `Seen` list reflects what the node sees, which section 7.2 allows: two own identities of a node are never in use at the same time.


## 7. Anonymity

A chat publishes when its author is present. What it must hide above all is the schedule of a pseudonym, and the link between two pseudonyms. The reasoning and the latency cost of each rule are in #4.

### 7.1 One identity

- **Delay before inserting:** 2 to 8 s, at random (section 5). It breaks the fine link between typing and inserting, and gives the time to batch. It does not hide the schedule, nor where an insert comes from.
- **Batching:** every message sent during that delay goes into the same edition. There is no minimum gap between editions.
- **Presence tied to the node:** Freechat stays present in the rooms it joined for as long as the node runs, even when no IRC client is connected. Presence then tells when the node runs, not when the person is at the screen. The messages received meanwhile are kept and shown when the client reconnects.
- **Delayed return at startup:** when the node starts, the identity rejoins its rooms after a random delay of 0 to 5 min, and no `leaving` is published at shutdown. Opennet peers see when the IP address of a node is online: without the delay, an identity reappearing the second its node restarts would be easy to match with that address. Messages which the user sends during this delay wait for its end: sending them at once would end the delay.
- **Times rounded down to the minute:** a time precise to the second, compared with the moment the edition appears on the network, would reveal the clock skew of the node, which identifies a machine.

### 7.2 Several identities on one node

A node may hold several own identities with the context `Freechat`, but **only one of them is in use at a time**, in all the rooms: the **active identity**. Two identities used at the same time from the same node would be easy to link, so there is no exception and no option to allow it.

- **Only the active identity publishes:** editions of every kind, in every room. The IRC server accepts a login only as the active identity.
- **Switching to another identity:**
  - the old identity stops publishing, without `leaving`, and expires in each room after its 25 min of silence;
  - the new identity publishes nothing until the old one has expired everywhere, plus a random delay of 0 to 5 min;
  - a switch therefore takes **25 to 30 min**. Meanwhile the node keeps reading the rooms, with the trust view of the new identity, but nothing can be sent.
- **No `leaving` at shutdown:** a `leaving` would publish the exact moment the node stops, or the exact moment of a switch.
- **Data from the node's view:** since two own identities are never in use at the same time, an edition may hold data that reflects what the node sees, such as the members it sees present in the room: every node in a room sees about the same.

### 7.3 Limits

These points must be stated to the user, in the documentation and in the welcome message of the IRC server:

- **Source tracing.** An attacker near the node, tracing the source of the inserts, can find which node an identity uses. This is a limit of Hyphanet, not of Freechat.
- **Switches of identity.** The new identity appears 25 to 30 min after the last edition of the old one, and two identities of a node are never present together. Other members can notice this pattern, all the more as switches are frequent. Switching rarely, and at a restart of the node rather than while it runs, makes it harder to notice.
- **Uptime of the node.** An identity is never present while its node is off. An attacker who sees the IP address of a node come and go, for example through many opennet nodes, can match it with the presence of an identity over time. The delay at startup and the expiry after 25 min blur each event, but not a long series. This is a limit of every service on Hyphanet which publishes while its node runs.
- **Days of activity.** The date hints (section 3) tell, for each room, on which days (UTC) a member was present. Anyone can read them, without being in the room at that time.
- **Long observation.** Two identities of the same node are never present at the same time, and their presence is tied to the uptime of the node. An observer who compares over weeks the restarts of the node and the moments when one identity disappears and the other appears can still link them. The only protection is to use them on two different nodes.

## 8. Costs

With *p* members present, each publishing *m* editions per minute:

- **Inserts:** about *p*·*m* SSK inserts per minute, plus their follow-ups.
- **Requests:** about *p*·(*p* − 1) requests every 20 s to 2 min.
- **Discovery:** for each node, one request per 10 min for each member known in the room, and one per 60 min for each other identity with the context `Freechat`. `Seen` entries add at most 8 requests per room and minute.
- **Catching up:** one more request per edition received, which usually finds nothing.
- **Lookups:** about 5 requests each, the 4 date hints and an edition, for each identity and room at its first request, at startup for the members whose last edition read is old, once a day for each member who is not present, and when a member expires. A restart does not repeat the lookups which found no edition in the last day: each costs a single request of edition 0 instead.
- **Presence:** one edition per 10 min and per room, for the active identity, for as long as the node runs (section 7.1). Members who stay present all day also stay in the requests of the others.

The load measurement (#6) will give the limit of members present per room, expected between a few dozen and about a hundred.

## 9. Private messages

**Draft, not decided:** the design is in `doc/private-messages.md`, for #9. In short:

- a member who accepts private messages publishes an X25519 key as the WoT property `Freechat.PMKey`;
- two members derive a pair secret from their keys, without any exchange, and from it a secret single-use KSK for each slot of each direction, with daily slot hints: third parties cannot tell who talks to whom;
- each slot holds one encrypted block of 1024 bytes, keyed by a root chain that a ratchet moves forward for forward secrecy, with acknowledgements and recovery after an absence;
- a first contact is announced by a `Knock` key in the room editions, random to everyone but its recipient. It starts a short probe, and the new contact stays an unacknowledged message request until the user accepts it. Section 4.2 would gain this key if the design is adopted;
- the rules of section 7 apply: only the active identity reads and writes its channels, the delay at startup and the switch delay apply to both, and times are rounded to the minute.

Until then, the IRC server refuses `PRIVMSG nick` with `531`, and the web interface refuses `/msg` and `/query`.
