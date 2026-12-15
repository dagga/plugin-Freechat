# Freechat protocol

**Status: draft 0.** Nothing implements it yet. Two open questions may still change it:

- the anonymity design (#4);
- how a node learns that a member joined a room (#3).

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
- **Trust.** A node shows the editions of an identity only if the own identity in use gives it a Score of 0 or more. Freechat never changes a trust value unless the user explicitly asks for it: a WoT trust is public. Ignoring a member is local to the node.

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

## 4. Editions

### 4.1 Encoding

An edition is a text in UTF-8 made of lines `key=value`, separated by a line feed and ended by a line `End`. This is the format of fred's `SimpleFieldSet`, written without Base64 and without multiple values.

- **Keys:** ASCII.
- **Values:** everything after the first `=`. A value never contains a line feed or a carriage return.
- **Unknown keys:** a reader ignores them. A later minor change can therefore add keys.

**Size.** An edition is at most **1024 bytes before compression**. It then always fits in one SSK block (`SSKBlock.DATA_LENGTH`), whatever the compression. It is inserted as a single SSK: never through a redirect to a CHK.

### 4.2 Fields

| Key | Presence | Value |
|---|---|---|
| `Version` | always | `1`. A reader ignores an edition with another value. |
| `Room` | always | The room name. It must equal the one of the key, otherwise the edition is invalid. |
| `Time` | always | Time of the insert, in seconds since 1970-01-01 UTC. Its precision is an open question (#4). |
| `Presence` | always | `here`, or `leaving` when the member leaves the room. |
| `Topic` | optional | The topic which the member sets, at most 200 bytes. |
| `TopicTime` | with `Topic` | When the member set it, in seconds UTC. |
| `Message.<i>.Number` | per message | The number of the message: see 4.3. |
| `Message.<i>.Time` | per message | When the member sent it, in seconds UTC. |
| `Message.<i>.Text` | per message | The text: see 4.4. |
| `Message.<i>.Action` | optional | `true` for an action, IRC `/me`. |

Within an edition, `<i>` counts the messages from 0, in the order of their `Number`.

**Example:**

```
Version=1
Room=hyphanet
Time=1797199200
Presence=here
Message.0.Number=41
Message.0.Time=1797199150
Message.0.Text=hello
Message.1.Number=42
Message.1.Time=1797199190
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
- No control character: the author's node removes the characters U+0000 to U+001F and U+007F, including the IRC colour and formatting codes.
- An IRC CTCP `ACTION` becomes `Action=true`, without its `\x01` delimiters. No other CTCP is published.

A longer line is split into several messages. With 400 bytes per text, an edition always has room for one new message, and also for one repeated message when it carries no topic.

## 5. Publishing

All the inserts use `RealTimeFlag=true`: it was 1.5 times faster than bulk in the measurement.

| Event | Edition inserted |
|---|---|
| The user sends one or more messages | One edition with the new messages, batched. The random delay before the insert is an open question (#4). |
| **Follow-up:** 20 to 30 s, at random, after an edition with new messages, if no other edition followed | One edition which repeats the last messages, with no new message. It catches a lost ULPR offer within about 30 s. |
| The user joins the room | One edition with `Presence=here`, at once. |
| The member is in the room and has published nothing for **10 min** ± 1 min (*initial*) | One presence edition. |
| The user leaves the room or shuts down Freechat | One edition with `Presence=leaving`. |
| The user sets the topic | One edition with `Topic` and `TopicTime`. Every later edition repeats them. |

## 6. Reading

**Present members.** A member is present from the first edition with `Presence=here` that the node receives, until:

- an edition with `Presence=leaving`;
- or **25 min** (*initial*) without any edition: about 2 missed presence editions.

**Requests.** For each member present, the node requests the next edition itself. It does not rely on fred's background polling of the USK (30 min, doubled after each empty round).

- Every **20 to 30 s**, at random, while the room is active: a message was received or sent in the last 5 min (*initial*).
- Every **1 to 2 min**, at random, otherwise.
- All the requests use `RealTimeFlag=true`.

A request for an edition that does not exist yet fails at once. It leaves ULPR entries on its path, and these offer the edition as soon as it is inserted. Requesting again within about 14 min keeps them alive.

**Members who are not present.** How a node learns that such a member joins is the open question #3.

**Topic.** The topic of a room is the one with the latest `TopicTime` among the editions received. It carries no authority.

**Validation.** A node drops an edition, and logs it, if:

- it is larger than 1024 bytes once decompressed;
- it is not a valid encoding (4.1);
- its `Version` is not `1`;
- its `Room` does not match its key;
- a text breaks 4.4;
- its message numbers are not increasing.

A `Time` more than 10 min in the future is treated as the time of reception.

## 7. Costs

With *p* members present, each publishing *m* editions per minute:

- **Inserts:** about *p*·*m* SSK inserts per minute, plus their follow-ups.
- **Requests:** about *p*·(*p* − 1) requests every 20 s to 2 min.

The load measurement (#6) will give the limit of members present per room, expected between a few dozen and about a hundred.
