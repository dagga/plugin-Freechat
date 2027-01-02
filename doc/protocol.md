# Freechat protocol

**Status: draft 1, implemented.** The code is in `src/plugins/Freechat`: `protocol` for the editions, `engine` for the timings, `transport` for the requests and inserts. The document stays a draft until the measurements below are made.

- **Anonymity (#4):** the rules of section 7 are those decided in #4 on 2026-12-15.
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

**Room name.** It is the name of the IRC channel without its `#`, with `A` to `Z` converted to lower case.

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
- The number *N* is written in decimal, without leading zeros.
- **Date hints.** The first presence edition of each day, week, month and year (UTC) is followed by fred's USK date hints of that period, `SSK@<keys>/freechat-<room>-DATEHINT-<period>`, which hold its edition number. A node which never read the member in this room starts its search for the latest edition from them (section 3.1).
  - They are inserted once the insert of the edition succeeded, after a random delay of 0 to 10 min. They name the periods of the moment of that success, even if a period ends during the delay.
  - A **presence edition**, here, is an edition with `Presence=here` which has no new message and no new topic, and is not a follow-up (section 5). It may repeat messages. No other edition is followed by hints (section 7.1).
  - An SSK cannot be replaced: the first hint of a period stays. After a restart, a node may insert the hints of the current periods again. The collision is ignored.

**Format of the date hints.** It is the one of fred's `USKDateHint`. The periods are written without leading zeros:

| Period | `<period>` | On 2026-12-31 | On 2027-01-03 |
|---|---|---|---|
| Year | `<year>` | `2026` | `2027` |
| Month | `<year>-<month>`, where **January is 0** | `2026-11` | `2027-0` |
| Day | `<year>-<month>-<day>`, with the same month | `2026-11-31` | `2027-0-3` |
| Week | `<year of the week>-WEEK-<week>` | `2027-WEEK-1` | `2027-WEEK-2` |

The weeks are those of the USA: a week starts on Sunday, and week 1 is the one which holds January 1st. The content of the four hints is the same three lines, each ended by a line feed: `HINT`, the edition number, and the day written as in the table. For example `HINT`, `1234`, `2026-11-31`.

### 3.1 Looking up the latest edition

Several rules of section 6 need the latest edition of a member, searched from a given edition *F*:

1. The node requests the four date hints of the current periods. A hint which is missing or invalid is ignored, and so is one which names an edition before *F*.
2. It requests the editions which the hints name, the highest first, then *F*, until one is found. If none is, the lookup found nothing.
3. From the edition found, it requests the editions 1 further, then 2, 4, 8 and so on further from the last one found, until one is missing.
4. It searches by halves between the last edition found and the first one missing.

Only "not found" means that an edition is missing. If the request of an edition fails for another reason, for example when the node has too few peers, the lookup ends without a result and is tried again later.

This assumes that the editions have no gap. If one is lost, the lookup may end on an edition which is not the latest: the node then goes on as usual from there. Another way to search is allowed: only the keys and the format of the hints matter to the other nodes.

## 4. Editions

### 4.1 Encoding

An edition is a text in UTF-8 made of lines `key=value`, separated by a line feed and ended by a line `End`. This is the format of fred's `SimpleFieldSet`, written and read without Base64 and without multiple values. Reading without Base64 matters: a text which starts with `=` is written `Text==…`, which a reader with Base64 enabled would misread.

- **UTF-8:** malformed UTF-8 is refused, not repaired.
- **Keys:** printable ASCII, without spaces: fred's `SimpleFieldSet` trims them. A key is made of one or more parts separated by dots, none of them empty. Upper and lower case differ. A key appears at most once.
- **Order:** the lines may come in any order, except `End`. Freechat writes them in the order of the table of section 4.2.
- **Values:** everything after the first `=`. A value never contains a line feed or a carriage return.
- **Unknown keys:** a reader ignores them. A later minor change can therefore add keys. After `Message.` or `Seen.`, a part which is not made of digits, as in `Message.Foo.Bar`, makes an unknown key, while a number is always an index: `Message.2.Foo` belongs to message 2, which must then have its other fields.
- **Strict format:** no carriage return, no empty line, no comment line starting with `#`, and nothing after the line `End`. The final line feed after `End` is optional.
- **Numbers:** decimal digits only, without a sign, from 0 to 2^63 − 1. They may have leading zeros, `Version` included, except the indices `<i>` and `<j>`.

**Filling order.** When everything does not fit, an edition keeps, in this order: the fields which are always there, the topic, the new messages, the repeated messages, then the `Seen` entries.

- **New messages:** the oldest first. The first one that does not fit, and every later one, wait for the next edition, so that their order is kept.
- **Repeated messages:** the most recent first.
- **Space left:** once a category stops, the next ones may still use the space left. A short repeated message or `Seen` entries may follow a new message that waited.

**Size.** An edition is at most **1024 bytes before compression**. It then always fits in one SSK block (`SSKBlock.DATA_LENGTH`). It is inserted as a single SSK, as raw data: without compression, without metadata or MIME type, and never through a redirect to a CHK. A reader does not follow a redirect.

### 4.2 Fields

| Key | Presence | Value |
|---|---|---|
| `Version` | always | `1`. A reader ignores an edition with another value. |
| `Room` | always | The room name. It must equal the one of the key, otherwise the edition is invalid. |
| `Time` | always | When the edition was composed, just before its first insert, in seconds since 1970-01-01 UTC, rounded down to the minute (section 7.1). |
| `Presence` | always | `here`, or `leaving` when the member leaves the room. |
| `Topic` | optional | The topic which the member sets: at most 200 bytes, with the rules of section 4.4. An empty topic clears it. |
| `TopicTime` | with `Topic` | When the member set it, in seconds UTC, rounded down to the minute. `Topic` and `TopicTime` always come together. |
| `Seen.<j>` | optional, at most 8 | The ID of a member which the author's node sees present in the room (section 6.1). |
| `Message.<i>.Number` | per message | The number of the message: see 4.3. |
| `Message.<i>.Time` | per message | When the member sent it, in seconds UTC, rounded down to the minute. |
| `Message.<i>.Text` | per message | The text: see 4.4. |
| `Message.<i>.Action` | optional | `true` for an action, IRC `/me`, or `false`. `false` if absent. |

Within an edition, `<i>` counts the messages from 0 to *n* − 1 without gaps, in the order of their `Number`. The indices `<j>` of `Seen` may have gaps: a reader reads them in increasing order, keeps the first 8 valid entries, and ignores the duplicates.

**Identity ID.** It is the routing key of the member's request URI, 32 bytes, in fred's Base64: the alphabet `A-Z a-z 0-9 ~ -`, without padding, so 43 characters. The 2 unused bits of the last character are 0, so that a member has a single ID.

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

Each member numbers its messages in a room from 0, growing by 1 per message. The number never goes back, even across restarts of the node. A number may stay unused, after a collision or a failed insert (section 5): a reader must not wait for it.

**What an edition holds:**

- the new messages since the previous edition;
- then, as long as the 1024 bytes allow, the last **2** messages of the previous editions, repeated (*initial*).

A reader drops a message whose `Number` it has already shown. Repeating messages means that a lost edition loses nothing when the next one arrives soon.

**Gaps.** If a reader sees a gap in the numbers, it fetches the editions it skipped. They stay on the network for a while. Section 6, "Lost editions", bounds this.

### 4.4 Text of a message

- UTF-8, at most **400 bytes**.
- No control character: the author's node removes the characters U+0000 to U+001F and U+007F. The IRC colour codes are removed with their parameters: `\x03` followed by a foreground colour of 1 or 2 digits and an optional background colour, and `\x04` followed by a hexadecimal colour of 6 digits and an optional second one. Otherwise the digits of the colour would stay in the text.
- Every other character is allowed. A reader must therefore escape the text for the interface which shows it.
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
| The user sets the topic | One edition with `Topic` and `TopicTime`, 2 to 8 s after, at random, as for a message: it holds the messages sent during that delay. A topic which is too long is cut to 200 bytes, between two characters. Every later edition repeats the topic, after a restart of the node too, until the member leaves the room. The `leaving` edition still repeats the topic; a member who joins the room again has no topic until it sets one. The topic belongs to the identity: after a switch (section 7.2), the editions repeat the topic which the new identity set in the room, if any. |

**One insert at a time.** In a room, an edition is inserted only once the insert of the previous one has ended. Messages which did not fit in an edition (section 4.1) go into the next one, which is inserted as soon as that insert succeeded.

**Failed inserts.** An edition whose insert failed for a transient reason is inserted again at the same edition number. For 10 min after its `Time`, or until one of its new messages is more than 5 min old, it is inserted unchanged: if the failed insert reached the network after all, the same data under the same key is accepted, where other data would collide. Later it is composed again, with a fresh `Time` and the same messages and numbers, so that readers do not take it for an old edition. The first retry comes after 15 s, and the delay doubles after each failure in a row, up to 5 min, always ± 20 % at random. If the insert can never succeed, for example because the key is refused, the edition is dropped, its new messages are reported to the user as failed, and the next edition takes the same edition number.

**Collisions.** An insert collides when its edition number already holds other data: an earlier attempt which reached the network, an edition inserted before a crash, or the same identity used on another node. The node then looks up its own latest edition from that number (section 3.1) and reads it.

- If the edition which collided is the latest one, and holds the presence and the new messages of the attempt, it was an earlier attempt: it counts as inserted.
- Otherwise the node goes on after the latest edition. The messages of the attempt, and those which wait, get new numbers, after the highest one of that edition.

**Lost counters.** A node which has no record of publishing with an identity in a room, for example after the loss of its files, does the same lookup from edition 0 before its first insert there. It goes on after the edition found and after its highest message number, or starts from 0 if it finds nothing. If the lookup fails, it is tried again with the delays above. Nothing is published in the room meanwhile.

**Late messages.** A message which could not be published within 5 min of being sent gets the time of the edition as its `Message.<i>.Time`, so that readers still show it.

## 6. Reading

**Present members.** A member is present from the first edition with `Presence=here` that the node receives, until:

- an edition with `Presence=leaving`;
- or **25 min** (*initial*) without any edition: about 2 missed presence editions. They count from the `Time` of its last edition, or from its reception if that is earlier.

**Old editions.** An edition whose `Time` is more than 25 min before its reception is old: for example the latest edition of a member who left long ago, which the first request of section 6.1 finds, or the editions which the node catches up with after it was off. An old edition does not make its author present, and its `Seen` entries are ignored. In the same way, a message whose `Time` is more than 25 min before its reception is not shown, but its number counts as shown (4.3): it is a message repeated by an edition which the node reads for the first time. An old edition still counts for the topic and for the members known in the room (6.1).

**Skipped editions.** When a node reads an edition after a later one of the same member ("Lost editions" below), its messages and its topic count, but neither its `Presence` nor its `Seen` entries do.

**Clocks.** The clocks of the nodes should therefore agree within a few minutes. The insert of a message may start up to 5 min after its `Time`, and the one of an edition without new messages up to 10 min after its own (section 5), plus the rounding: this leaves about 19 min and 14 min for the insert, the request and the difference of the clocks. A member whose clock is late by 25 min or more is never present, and none of its messages are shown. A member whose clock is early is not present for longer, since its 25 min count from the reception at the latest, and a time more than 10 min in the future is replaced ("Validation" below). Only the order of its messages may suffer. In the same way, every reader ignores an edition inserted more than 25 min after its `Time`, and a message inserted more than 25 min after its own `Time`: section 5 says what the author's node does with a message which waited that long.

**Requests.** For each member present, the node requests the next edition itself. It does not rely on fred's background polling of the USK (30 min, doubled after each empty round).

- Every **20 to 30 s**, at random, while the room is active: a message was received or sent in the last 5 min (*initial*).
- Every **1 to 2 min**, at random, otherwise.
- When a message received makes the room active, the faster rate applies at once. When a message sent does, the requests already planned do not move, and the faster rate starts after them: the requests must not follow the user's own action.
- Each request is tried once, without fred's own retries: the next one is the retry.
- All the requests use `RealTimeFlag=true`.

A request for an edition that does not exist yet fails at once. It leaves ULPR entries on its path, and these offer the edition as soon as it is inserted. Requesting again within about 14 min keeps them alive.

**Local checks.** An edition which ULPR brings stays in the datastore of the node until it is asked for. So, between two requests, the node looks for the next edition of each member present in its own datastore only, every **3 to 5 s**, at random (*initial*). This sends nothing to the network. An edition found so is read at once. It starts no request: the next one stays when it was planned, and is for the edition after it. Otherwise, the time of that request would tell the peers when the edition arrived. The only effect on the requests is the one of any message received: the room becomes active.

**Catching up.** When a request finds an edition, the node requests the next one at once: it reads the editions it missed one after the other, and the ULPR entries for the next one are set without delay. When the editions it catches up with are old, it looks up the latest one instead (6.1, "First request"), and so it does at startup for a member whose last edition read is old.

**Lost editions.** An edition which is never found must not hide its author:

- when a present member has published nothing for **12 min**, more than the interval of its presence editions, the node requests once the edition after the one it waits for;
- when a member expires, the node looks up its latest edition (section 3.1) from the edition after the one it waits for;
- a request started by a `Seen` entry (6.1) which finds nothing also requests the edition after, at most once per 10 min.

When this finds a later edition, the node reads it, then the editions it skipped, newest first, while they are not old, some message numbers are missing (4.3, "Gaps"), and at most 8 of them.

**Topic.** The topic of a room is the one with the latest `TopicTime` among the editions received, and the one received last if several have the same `TopicTime`. A topic which the later editions of the same member repeat keeps the moment it was first received: otherwise two topics of the same minute would take turns, and a topic with a `TopicTime` far in the future would always be the latest. In the first edition which the node reads of a member, nothing tells when such a topic was set: it gives way to any topic whose time is known. The topic which the user set takes part too, and wins over another one of the same minute. A topic carries no authority.

**Order.** Messages are shown by their `Time`, then in the order of reception within the same minute.

**Reading needs no presence.** The node reads a room as soon as the user is in it, including while the presence edition is delayed at startup or a switch of identity is in progress (sections 7.1 and 7.2). Reading publishes nothing.

**Validation.** A node drops an edition, and logs it, if:

- it is larger than 1024 bytes once decompressed;
- it is not a valid encoding (4.1), or a field which must be there is missing;
- its `Presence` is neither `here` nor `leaving`, or a number or a time is not a number (4.1);
- its `Version` is not `1`;
- its `Room` does not match its key;
- a text or the topic breaks 4.4, or the topic is longer than 200 bytes;
- `Topic` comes without `TopicTime`, or the reverse;
- the indices `<i>` of the messages are not 0 to *n* − 1, or an `Action` is neither `true` nor `false`;
- a `Seen` entry is not a valid identity ID, is a duplicate, or comes after 8 valid entries: only that entry is ignored, not the edition;
- its message numbers are not increasing.

A `Time`, `Message.<i>.Time` or `TopicTime` more than 10 min in the future is treated as the time of reception. A time which is not a multiple of 60 is rounded down. An edition which is dropped still uses its number: the node goes on with the next one.

### 6.1 Discovering the members who join

A node must notice that a member joined, without following everybody at the rate of present members. It combines two means (#3, options 1 and 3).

**Polling the members who may join.** For each room the user is in, the node also requests the next edition of members who are not present:

| Members | Interval |
|---|---|
| **Known in the room:** an edition of them in this room, with a `Time` in the last 30 days, was received | 10 min ± 1 min (*initial*) |
| **Others:** every identity with the context `Freechat` and a Score of 0 or more, according to the active identity | 60 min ± 6 min (*initial*) |

- **Known members:** polling every 10 min keeps the ULPR entries alive (about 14 min). The first edition of a known member who joins therefore reaches the node within about 20 s, as for a present member.
- **Others:** they are polled less often, so that the cost stays bounded. Each node polls at a random phase, so with *k* nodes in the room, one of them notices a newcomer after about 60/(*k* + 1) min on average.
- **First request:** for a member the node has never read in this room, it first looks up the latest edition, from edition 0 (section 3.1). If such a lookup found no edition less than a day before, even before a restart of the node, it requests edition 0 instead, and looks the member up again a day after that lookup. Later it requests the edition after the last one it knows. Once a day, a member who is not present is looked up again from that edition: if that edition was lost, the date hints still find the later ones.
- **Start:** when the node starts or the user joins a room, the first requests of the known members are spread over 1 min, and those of the others over 60 min. A member accepted later, for example after a switch of identity, is first requested at a random moment of its interval.

**Members seen by the others.** An edition may list, in `Seen.<j>`, the IDs of the members which the author's node sees present in the room. It lists the most recent arrivals first, then the others in turn from one edition to the next, within the space left (section 4.1). The members whom the user ignores are listed too: leaving them out would publish the ignore list.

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
  - the date hints of the old identity which are not inserted yet are cancelled;
  - the new identity publishes nothing until the old one has expired everywhere, plus a random delay of 0 to 5 min;
  - a switch therefore ends **25 to 30 min** after the last insert of the old identity, in any room. Asking for the switch again does not draw a shorter delay. An identity which never published has nothing to expire: leaving it takes no time. Switching back to the old identity before the end cancels the switch, and that identity publishes again at once. Meanwhile the node keeps reading the rooms, with the trust view of the new identity, but nothing can be sent.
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
- **Lookups:** about 5 requests when they find nothing, the 4 date hints and an edition. Otherwise about 2·log2(*n*) more, where *n* is the number of editions since the best hint: about 15 for a member present all day. There is one for each identity and room at its first request, at startup for the members whose last edition read is old, once a day for each member who is not present, and when a member expires. A restart does not repeat the lookups which found no edition in the last day: each costs a single request of edition 0 instead.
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
